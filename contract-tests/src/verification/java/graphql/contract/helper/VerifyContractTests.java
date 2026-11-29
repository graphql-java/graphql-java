package graphql.contract.helper;

import com.sun.source.tree.AssertTree;
import com.sun.source.tree.CompilationUnitTree;
import com.sun.source.tree.MemberReferenceTree;
import com.sun.source.tree.MethodInvocationTree;
import com.sun.source.tree.MethodTree;
import com.sun.source.tree.NewClassTree;
import com.sun.source.tree.Tree;
import com.sun.source.util.JavacTask;
import com.sun.source.util.TreePathScanner;
import com.sun.source.util.Trees;
import graphql.Internal;

import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.TypeElement;
import javax.lang.model.type.TypeMirror;
import javax.lang.model.util.Types;
import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaFileObject;
import javax.tools.ToolProvider;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Internal
public final class VerifyContractTests extends TreePathScanner<Void, Void> {
    private static final Set<String> TEST_ANNOTATIONS = Set.of(
            "org.junit.jupiter.api.Test",
            "org.junit.jupiter.api.RepeatedTest",
            "org.junit.jupiter.api.TestFactory",
            "org.junit.jupiter.api.TestTemplate",
            "org.junit.jupiter.params.ParameterizedTest"
    );
    private static final Map<String, Set<String>> LOWER_LEVEL_OPERATION_METHODS = Map.of(
            "graphql.execution.Execution", Set.of("execute"),
            "graphql.ParseAndValidate", Set.of("parse", "validate", "parseAndValidate"),
            "graphql.validation.Validator", Set.of("validateDocument"),
            "graphql.validation.ValidationUtil", Set.of("isValidLiteralValue")
    );
    private static final Set<String> GRAPHQL_OPERATION_METHODS = Set.of("execute", "executeAsync");
    private static final Set<String> STRATEGY_OPERATION_METHODS = Set.of("execute", "executeObject");
    private static final String EXECUTION_GUIDANCE = "Start operations with GraphQL.execute(...) or GraphQL.executeAsync(...).";
    private static final Set<String> FORBIDDEN_ASSERTION_TYPES = Set.of(
            "org.junit.jupiter.api.Assertions",
            "org.junit.jupiter.api.AssertionFailureBuilder",
            "org.opentest4j.AssertionFailedError",
            "org.junit.Assert",
            "junit.framework.Assert",
            "graphql.Assert",
            "java.lang.AssertionError"
    );

    private final Trees trees;
    private final Types types;
    private final TypeMirror executionStrategy;
    private boolean hasGraphQLInvocation;

    private VerifyContractTests(JavacTask task) {
        trees = Trees.instance(task);
        types = task.getTypes();
        executionStrategy = task.getElements().getTypeElement("graphql.execution.ExecutionStrategy").asType();
    }

    public static void main(String[] args) throws IOException {
        if (args.length == 0) {
            return;
        }

        var compiler = ToolProvider.getSystemJavaCompiler();
        var diagnostics = new DiagnosticCollector<JavaFileObject>();
        try (var fileManager = compiler.getStandardFileManager(diagnostics, null, null)) {
            var sources = fileManager.getJavaFileObjectsFromStrings(List.of(args));
            var task = (JavacTask) compiler.getTask(null, fileManager, diagnostics,
                    List.of("-proc:none", "-classpath", System.getProperty("java.class.path")), null, sources);
            List<CompilationUnitTree> units = new ArrayList<>();
            task.parse().forEach(units::add);
            task.analyze();

            var verifier = new VerifyContractTests(task);
            units.forEach(unit -> verifier.scan(unit, null));
        }
        var errors = diagnostics.getDiagnostics().stream()
                .filter(diagnostic -> diagnostic.getKind() == Diagnostic.Kind.ERROR).toList();
        if (!errors.isEmpty()) {
            errors.forEach(System.err::println);
            throw new IllegalStateException("Contract test verification failed.");
        }
    }

    @Override
    public Void visitMethod(MethodTree tree, Void unused) {
        boolean enclosingMethodHasGraphQLInvocation = hasGraphQLInvocation;
        hasGraphQLInvocation = false;
        super.visitMethod(tree, unused);
        if (!hasGraphQLInvocation && isExecutionContract() && isTestMethod()) {
            report(tree, "Call the public execution method directly in the contract test body. " + EXECUTION_GUIDANCE);
        }
        hasGraphQLInvocation = enclosingMethodHasGraphQLInvocation;
        return null;
    }

    @Override
    public Void visitAssert(AssertTree tree, Void unused) {
        reportAssertion(tree, "Java assert");
        return super.visitAssert(tree, unused);
    }

    @Override
    public Void visitMethodInvocation(MethodInvocationTree tree, Void unused) {
        checkInvocation(tree);
        return super.visitMethodInvocation(tree, unused);
    }

    @Override
    public Void visitMemberReference(MemberReferenceTree tree, Void unused) {
        checkInvocation(tree);
        return super.visitMemberReference(tree, unused);
    }

    @Override
    public Void visitNewClass(NewClassTree tree, Void unused) {
        checkInvocation(tree);
        return super.visitNewClass(tree, unused);
    }

    private boolean isTestMethod() {
        if (!(trees.getElement(getCurrentPath()) instanceof ExecutableElement method)) {
            return false;
        }
        return method.getAnnotationMirrors().stream()
                .map(annotation -> (TypeElement) annotation.getAnnotationType().asElement())
                .anyMatch(annotation -> TEST_ANNOTATIONS.contains(annotation.getQualifiedName().toString()));
    }

    private boolean isExecutionContract() {
        var packageName = getCurrentPath().getCompilationUnit().getPackageName();
        return packageName != null && packageName.toString().equals("graphql.contract.execution");
    }

    private void checkInvocation(Tree tree) {
        if (!(trees.getElement(getCurrentPath()) instanceof ExecutableElement method)
                || !(method.getEnclosingElement() instanceof TypeElement owner)) {
            return;
        }
        String type = owner.getQualifiedName().toString();
        String name = method.getSimpleName().toString();
        if (FORBIDDEN_ASSERTION_TYPES.contains(type) || isOtherAssertJAssertion(type, name)) {
            reportAssertion(tree, name.equals("<init>") ? type : type + "." + name);
        }
        if (LOWER_LEVEL_OPERATION_METHODS.getOrDefault(type, Set.of()).contains(name)
                || (STRATEGY_OPERATION_METHODS.contains(name) && types.isSubtype(owner.asType(), executionStrategy))) {
            report(tree, EXECUTION_GUIDANCE + " Found " + type + "." + name + ".");
        }
        if (tree instanceof MethodInvocationTree && type.equals("graphql.GraphQL") && GRAPHQL_OPERATION_METHODS.contains(name)) {
            hasGraphQLInvocation = true;
        }
    }

    private static boolean isOtherAssertJAssertion(String type, String name) {
        if (!type.startsWith("org.assertj.core.api.")) {
            return false;
        }
        if (type.equals("org.assertj.core.api.Assertions") && name.equals("assertThat")) {
            return false;
        }
        return name.startsWith("assert") || name.startsWith("then") || name.startsWith("failBecause")
                || name.equals("fail") || name.equals("check");
    }

    private void reportAssertion(Tree tree, String assertion) {
        report(tree, "Use org.assertj.core.api.Assertions.assertThat(...) in contract tests instead of " + assertion + ".");
    }

    private void report(Tree tree, String message) {
        trees.printMessage(Diagnostic.Kind.ERROR, message, tree, getCurrentPath().getCompilationUnit());
    }
}
