package graphql.contract.misc;

import graphql.ExecutionInput;
import graphql.ExperimentalApi;
import graphql.Internal;
import graphql.PublicApi;
import graphql.PublicSpi;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.NullUnmarked;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.lang.reflect.AnnotatedElement;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.jar.JarFile;
import java.util.regex.Pattern;
import java.util.spi.ToolProvider;

import static org.assertj.core.api.Assertions.assertThat;

@Internal
public class ArchitectureContractTest {
    private static final Pattern GUAVA_REFERENCES =
            Pattern.compile("= (?:InterfaceMethodref|Methodref|Fieldref)\\s+[^\\n]+// graphql/com/google/common/([^\\.\\n]+)\\.");
    private static final Pattern OTHER_NULLABILITY_ANNOTATIONS =
            Pattern.compile("L(?:javax/annotation|org/jetbrains/annotations)/[^/;]+;");
    private static final Set<String> ALLOWED_GUAVA_CLASSES = Set.of(
            "base/Strings", "collect/BiMap", "collect/HashBiMap", "collect/ImmutableBiMap",
            "collect/ImmutableCollection", "collect/ImmutableList", "collect/ImmutableList$Builder",
            "collect/ImmutableListMultimap", "collect/ImmutableListMultimap$Builder", "collect/ImmutableMap",
            "collect/ImmutableMap$Builder", "collect/ImmutableSet", "collect/ImmutableSet$Builder", "collect/Interner",
            "collect/Interners", "collect/Iterables", "collect/LinkedHashMultimap", "collect/Maps", "collect/Multimap",
            "collect/Sets", "collect/Sets$SetView");

    private static List<String> publishedTypes;
    private static String publishedBytecode;

    @BeforeAll
    public static void readPublishedClasses() throws Exception {
        Path jar = Path.of(ExecutionInput.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        try (JarFile library = new JarFile(jar.toFile())) {
            publishedTypes = library.stream().map(entry -> entry.getName()).filter(ArchitectureContractTest::isLibraryClass)
                    .map(ArchitectureContractTest::className).sorted().toList();
        }
        assertThat(publishedTypes).contains(ExecutionInput.class.getName());
        publishedBytecode = disassemble(jar.toString(), publishedTypes);
    }

    @Test
    public void libraryBytecodeUsesOnlyAllowedGuavaMembers() {
        List<String> referencedTypes = GUAVA_REFERENCES.matcher(publishedBytecode).results()
                .map(match -> match.group(1)).distinct().sorted().toList();

        assertThat(referencedTypes).isNotEmpty().isSubsetOf(ALLOWED_GUAVA_CLASSES);
    }

    @Test
    public void libraryDoesNotCallTheEmptyMapFactory() {
        assertThat(publishedBytecode).doesNotContain("// java/util/Map.of:()Ljava/util/Map;");
    }

    @Test
    public void libraryUsesJSpecifyForNullabilityAnnotations() {
        assertThat(OTHER_NULLABILITY_ANNOTATIONS.matcher(publishedBytecode).results().map(match -> match.group()).distinct())
                .isEmpty();
    }

    @Test
    public void publicLibraryTypesDeclareOrInheritAJSpecifyScope() throws Exception {
        List<String> missing = new ArrayList<>();
        int publicApiCount = 0;
        for (String name : publishedTypes) {
            Class<?> type = Class.forName(name, false, ExecutionInput.class.getClassLoader());
            if (isPublicApi(type)) {
                publicApiCount++;
                addIfUnmarked(missing, type);
            }
        }

        assertThat(publicApiCount).isPositive();
        assertThat(missing).isEmpty();
    }

    private static void addIfUnmarked(List<String> missing, Class<?> type) {
        if (!isNullabilityScoped(type)) {
            missing.add(type.getName());
        }
    }

    private static boolean isPublicApi(Class<?> type) {
        return type.isAnnotationPresent(PublicApi.class) || type.isAnnotationPresent(PublicSpi.class)
                || type.isAnnotationPresent(ExperimentalApi.class);
    }

    private static boolean isNullabilityScoped(Class<?> type) {
        if (type == null) {
            return false;
        }
        return hasScope(type) || hasScope(type.getPackage()) || isNullabilityScoped(type.getEnclosingClass());
    }

    private static boolean hasScope(AnnotatedElement element) {
        return element != null && (element.isAnnotationPresent(NullMarked.class) || element.isAnnotationPresent(NullUnmarked.class));
    }

    private static String disassemble(String classpath, List<String> types) {
        ToolProvider javap = ToolProvider.findFirst("javap").orElseThrow();
        StringWriter output = new StringWriter();
        StringWriter errors = new StringWriter();
        List<String> arguments = new ArrayList<>(List.of("-v", "-p", "-classpath", classpath));
        arguments.addAll(types);

        int result = javap.run(new PrintWriter(output), new PrintWriter(errors), arguments.toArray(String[]::new));

        assertThat(result).as("%s", errors).isZero();
        return output.toString();
    }

    private static boolean isLibraryClass(String name) {
        return name.startsWith("graphql/") && name.endsWith(".class") && !name.startsWith("graphql/com/")
                && !name.startsWith("graphql/org/") && !name.endsWith("package-info.class");
    }

    private static String className(String name) {
        return name.substring(0, name.length() - ".class".length()).replace('/', '.');
    }
}
