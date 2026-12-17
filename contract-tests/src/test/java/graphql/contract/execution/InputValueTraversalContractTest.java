package graphql.contract.execution;

import graphql.AssertException;
import graphql.ExecutionInput;
import graphql.ExecutionResult;
import graphql.GraphQL;
import graphql.Internal;
import graphql.analysis.values.ValueTraverser;
import graphql.analysis.values.ValueVisitor;
import graphql.contract.helper.ContractFixture;
import graphql.contract.helper.ContractSchema;
import graphql.contract.helper.CountingInputValueVisitor;
import graphql.contract.helper.InputValueTransformingVisitor;
import graphql.schema.DataFetchingEnvironment;
import graphql.schema.GraphQLInputSchemaElement;
import graphql.schema.GraphQLNamedSchemaElement;
import graphql.schema.idl.RuntimeWiring;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;

import static graphql.analysis.values.ValueVisitor.ABSENCE_SENTINEL;
import static org.assertj.core.api.Assertions.assertThat;

@Internal
public class InputValueTraversalContractTest {
    private static final ContractFixture DOCUMENTS = ContractFixture.read(
            "/graphql/contract/execution/input-value-traversal-documents.yaml");
    private static final String COMPLEX_SCHEMA = DOCUMENTS.text("complex-schema");
    private static final String COMPLEX_QUERY = DOCUMENTS.text("complex-query");
    private static final String RECURSIVE_INPUT = DOCUMENTS.text("recursive-input");
    private static final String RECURSIVE_QUERY = DOCUMENTS.text("recursive-query");

    @Test
    public void unchangedValuesKeepTheirIdentityAndVisitEveryInputKind() {
        var original = new AtomicReference<DataFetchingEnvironment>();
        var traversed = new AtomicReference<DataFetchingEnvironment>();
        var visitor = new CountingInputValueVisitor();
        var graphQL = graphQL(COMPLEX_SCHEMA, env -> {
            original.set(env);
            traversed.set(ValueTraverser.visitPreOrder(env, visitor));
        });
        var input = ExecutionInput.newExecutionInput(COMPLEX_QUERY).variables(Map.of("arg1", complexInput())).build();

        var result = graphQL.execute(input);

        verifySuccessfulField(result);
        assertThat(traversed.get()).isSameAs(original.get());
        assertThat(visitor.getVisits()).containsExactlyInAnyOrderEntriesOf(
                Map.of("scalar", 13, "enum", 5, "list", 6, "object", 5, "objectField", 14));

        var env = original.get();
        var args = new LinkedHashMap<>(env.getArguments());
        args.put("noFieldData", "wat");
        assertThat(ValueTraverser.visitPreOrder(args, env.getFieldDefinition(), new CountingInputValueVisitor())).isSameAs(args);
        var inputObject = args.get("arg1");
        assertThat(ValueTraverser.visitPreOrder(inputObject, env.getFieldDefinition().getArgument("arg1"), new CountingInputValueVisitor()))
                .isSameAs(inputObject);
    }

    @Test
    public void traversesAndRewritesScalarAndEnumValuesInNestedArguments() {
        var actual = new AtomicReference<Map<String, Object>>();
        var visitor = new InputValueTransformingVisitor((value, elements) -> rewrittenScalar(value),
                value -> new StringBuilder(((String) value).toLowerCase(Locale.ROOT)).reverse().toString(),
                (value, field) -> value, (value, argument) -> value, (value, directive) -> value);
        var graphQL = graphQL(COMPLEX_SCHEMA, env -> {
            var arguments = new LinkedHashMap<>(env.getArguments());
            arguments.put("noFieldData", "wat");
            actual.set(ValueTraverser.visitPreOrder(arguments, env.getFieldDefinition(), visitor));
        });
        var input = ExecutionInput.newExecutionInput(COMPLEX_QUERY).variables(Map.of("arg1", complexInput())).build();

        var result = graphQL.execute(input);

        verifySuccessfulField(result);
        assertThat(actual.get()).hasSize(5)
                .containsEntry("arg1", rewrittenComplexInput()).containsEntry("arg2", null)
                .containsEntry("stringArg", "OLLEH").containsEntry("enumArg", "eulb").containsEntry("noFieldData", "wat");
    }

    private static Map<String, Object> complexInput() {
        var inner = Map.of("innerListField", List.of(6, 7, 8), "innerStringField", "Inner", "innerEnumField", "RED");
        return Map.of("complexListField", List.of(List.of(Map.of(
                        "objectField", inner, "complexListField", List.of(List.of()), "stringField", "There", "enumField", "GREEN"))),
                "objectField", Map.of("innerStringField", "World", "innerEnumField", "BLUE"),
                "listField", List.of(1, 2, 3, 4, 5), "stringField", "Hello", "enumField", "RED");
    }

    private static Map<String, Object> rewrittenComplexInput() {
        var inner = Map.of("innerListField", List.of(6000, 7000, 8000), "innerStringField", "RENNI", "innerEnumField", "der");
        return Map.of("complexListField", List.of(List.of(Map.of(
                        "objectField", inner, "complexListField", List.of(List.of()), "stringField", "EREHT", "enumField", "neerg"))),
                "objectField", Map.of("innerStringField", "DLROW", "innerEnumField", "eulb"),
                "listField", List.of(1000, 2000, 3000, 4000, 5000), "stringField", "OLLEH", "enumField", "der");
    }

    private static @Nullable Object rewrittenScalar(@Nullable Object value) {
        if (value instanceof String string) {
            return new StringBuilder(string.toUpperCase(Locale.ROOT)).reverse().toString();
        }
        if (value instanceof Integer number) {
            return number * 1000;
        }
        return value;
    }

    @Test
    public void replacesAnElementInTheMiddleOfAList() {
        var actual = new AtomicReference<Map<String, Object>>();
        var visitor = InputValueTransformingVisitor.forScalars((value, elements) -> Integer.valueOf(3).equals(value) ? 33 : value);
        var graphQL = graphQL(DOCUMENTS.text("replaces-an-element-in-the-middle-of-a-list-schema"), env ->
                actual.set(ValueTraverser.visitPreOrder(env, visitor).getArguments()));

        var result = graphQL.execute(DOCUMENTS.text("replaces-an-element-in-the-middle-of-a-list-query"));

        verifySuccessfulField(result);
        assertThat(actual.get()).containsExactlyEntriesOf(Map.of("arg", List.of(1, 2, 33, 4)));
    }

    @Test
    public void replacesValuesInNestedObjectsUsingAllFieldArgumentEntryPoints() {
        List<Object> observed = new ArrayList<>();
        var visitor = InputValueTransformingVisitor.forScalars((value, elements) -> Integer.valueOf(42).equals(value) ? 24 : value);
        var graphQL = graphQL(DOCUMENTS.text("replaces-values-in-nested-objects-using-all-field-argument-entry-points-schema") + RECURSIVE_INPUT,
                env -> captureArgumentTransformations(env, "arg", visitor, observed));

        var result = graphQL.execute(RECURSIVE_QUERY);

        verifySuccessfulField(result);
        var expectedArg = Map.of("name", "Tess", "age", 24,
                "input", Map.of("name", "Tom", "age", 33, "input", Map.of("name", "Ted", "age", 24)));
        var expected = Map.<String, Object>of("arg", expectedArg);
        assertThat(observed).containsExactly(expected, expected, true, expectedArg);
    }

    @Test
    public void replacesOrRemovesFieldArgumentsAndRejectsRemovingAnIsolatedArgument() {
        String sdl = DOCUMENTS.text("replaces-or-removes-field-arguments-and-rejects-removing-an-isolated-argument-schema") + RECURSIVE_INPUT;
        String query = DOCUMENTS.text("replaces-or-removes-field-arguments-and-rejects-removing-an-isolated-argument-query");
        List<Object> observed = new ArrayList<>();
        var rejected = new AtomicReference<AssertException>();
        var visitor = InputValueTransformingVisitor.forArguments(InputValueTraversalContractTest::rewriteArgument);
        var graphQL = graphQL(sdl, env -> {
            captureArgumentTransformations(env, "arg2", visitor, observed);
            rejected.set(absenceFailure(() -> ValueTraverser.visitPreOrder(Map.of(), env.getFieldDefinition().getArgument("removeArg"), visitor)));
        });

        var result = graphQL.execute(query);

        verifySuccessfulField(result);
        var expectedArg = Map.of("name", "Harry Potter", "age", 54);
        var expected = Map.<String, Object>of("arg1", Map.of("name", "Tess", "age", 42), "arg2", expectedArg);
        assertThat(observed).containsExactly(expected, expected, true, expectedArg);
        assertThat(rejected.get()).hasMessageContaining("ABSENCE_SENTINEL");
    }

    private static void captureArgumentTransformations(DataFetchingEnvironment environment, String argument, ValueVisitor visitor,
                                                       List<Object> observed) {
        var arguments = environment.getArguments();
        var definition = environment.getFieldDefinition();
        observed.add(ValueTraverser.visitPreOrder(arguments, definition, visitor));
        var rewritten = ValueTraverser.visitPreOrder(environment, visitor);
        observed.add(rewritten.getArguments());
        observed.add(rewritten.getFieldDefinition() == definition);
        observed.add(ValueTraverser.visitPreOrder(arguments.get(argument), definition.getArgument(argument), visitor));
    }

    private static @Nullable Object rewriteArgument(@Nullable Object value, String name) {
        return switch (name) {
            case "arg2" -> Map.of("name", "Harry Potter", "age", 54);
            case "removeArg" -> ABSENCE_SENTINEL;
            default -> value;
        };
    }

    @Test
    public void rewritesAppliedDirectiveArgumentsAndRejectsRemovingAnIsolatedDirectiveArgument() {
        String sdl = DOCUMENTS.text("rewrites-applied-directive-arguments-and-rejects-removing-an-isolated-directive-argument-schema") + RECURSIVE_INPUT;
        List<Object> observed = new ArrayList<>();
        var rejected = new AtomicReference<AssertException>();
        var visitor = new InputValueTransformingVisitor((value, elements) -> "Tom Riddle".equals(value) ? "Happy Potter" : value,
                UnaryOperator.identity(), (value, field) -> value, (value, argument) -> value, InputValueTraversalContractTest::rewriteArgument);
        var graphQL = graphQL(sdl, env -> {
            var directive = env.getFieldDefinition().getAppliedDirective("d");
            var first = directive.getArgument("arg1");
            var second = directive.getArgument("arg2");
            var removed = directive.getArgument("removeArg");
            observed.add(ValueTraverser.visitPreOrder(first.getValue(), first, visitor));
            observed.add(ValueTraverser.visitPreOrder(second.getValue(), second, visitor));
            rejected.set(absenceFailure(() -> ValueTraverser.visitPreOrder(removed.getValue(), removed, visitor)));
        });

        var result = graphQL.execute(DOCUMENTS.text("rewrites-applied-directive-arguments-and-rejects-removing-an-isolated-directive-argument-query"));

        verifySuccessfulField(result);
        assertThat(observed).containsExactly(Map.of("name", "Happy Potter", "age", 42), Map.of("name", "Harry Potter", "age", 54));
        assertThat(rejected.get()).hasMessageContaining("ABSENCE_SENTINEL");
    }

    @Test
    public void replacesDefinedObjectFieldsWithExplicitNulls() {
        String sdl = DOCUMENTS.text("replaces-defined-object-fields-with-explicit-nulls-schema");
        String query = DOCUMENTS.text("replaces-defined-object-fields-with-explicit-nulls-query");
        var actual = new AtomicReference<Map<String, Object>>();
        var visitor = InputValueTransformingVisitor.forFields((value, field) -> field.equals("leaveAloneField") ? value : null);
        var graphQL = graphQL(sdl, env -> actual.set(ValueTraverser.visitPreOrder(env, visitor).getArgument("arg")));

        var result = graphQL.execute(query);

        verifySuccessfulField(result);
        assertThat(actual.get()).hasSize(4).containsEntry("listField", null).containsEntry("objectField", null)
                .containsEntry("stringField", null).containsEntry("leaveAloneField", "ok");
    }

    @Test
    public void replacesNullsAndVisitsNewlyCreatedDescendants() {
        String sdl = DOCUMENTS.text("replaces-nulls-and-visits-newly-created-descendants-schema");
        var actual = new AtomicReference<Map<String, Object>>();
        var visitor = InputValueTransformingVisitor.forFields((value, field) -> switch (field) {
            case "listField" -> List.of("a", "b", "c");
            case "objectField" -> Map.of("listField", List.of("x", "y", "z"), "stringField", List.of("will be overwritten"));
            case "stringField" -> "stringValue";
            default -> value;
        });
        var graphQL = graphQL(sdl, env -> actual.set(ValueTraverser.visitPreOrder(env, visitor).getArgument("arg")));

        var result = graphQL.execute(DOCUMENTS.text("replaces-nulls-and-visits-newly-created-descendants-query"));

        verifySuccessfulField(result);
        var rewrittenList = List.of("a", "b", "c");
        assertThat(actual.get()).containsExactlyInAnyOrderEntriesOf(Map.of("listField", rewrittenList,
                "objectField", Map.of("listField", rewrittenList, "stringField", "stringValue"), "stringField", "stringValue"));
    }

    @Test
    public void absenceSentinelRemovesArgumentsObjectFieldsAndListElements() {
        String sdl = DOCUMENTS.text("absence-sentinel-removes-arguments-object-fields-and-list-elements-schema");
        String query = DOCUMENTS.text("absence-sentinel-removes-arguments-object-fields-and-list-elements-query");
        var actual = new AtomicReference<Map<String, Object>>();
        var visitor = new InputValueTransformingVisitor(InputValueTraversalContractTest::removeScalar, UnaryOperator.identity(),
                (value, field) -> field.equals("otherInput") || field.equals("gone") ? ABSENCE_SENTINEL : value,
                (value, argument) -> value, (value, directive) -> value);
        var graphQL = graphQL(sdl, env -> actual.set(ValueTraverser.visitPreOrder(env, visitor).getArguments()));

        var result = graphQL.execute(query);

        verifySuccessfulField(result);
        assertThat(actual.get()).containsExactlyEntriesOf(Map.of("arg",
                Map.of("name", "Tess", "extraInput", Map.of("name", "Tom"), "listInput", List.of(1, 2, 3, 5, 6, 8))));
    }

    private static @Nullable Object removeScalar(@Nullable Object value, ValueVisitor.InputElements elements) {
        if (elements.getLastInputValueDefinition().getName().equals("age") || "Gone-ski".equals(value)
                || Integer.valueOf(4).equals(value) || Integer.valueOf(7).equals(value)) {
            return ABSENCE_SENTINEL;
        }
        return value;
    }

    @Test
    public void exposesWrappedAndUnwrappedPathsToRecursiveInputFields() {
        String sdl = DOCUMENTS.text("exposes-wrapped-and-unwrapped-paths-to-recursive-input-fields-schema");
        String query = DOCUMENTS.text("exposes-wrapped-and-unwrapped-paths-to-recursive-input-fields-query");
        var seen = new AtomicReference<ValueVisitor.InputElements>();
        var original = new AtomicReference<DataFetchingEnvironment>();
        var traversed = new AtomicReference<DataFetchingEnvironment>();
        var visitor = InputValueTransformingVisitor.forScalars((value, elements) -> {
            if ("Ted".equals(value)) {
                seen.set(elements);
            }
            return value;
        });
        var graphQL = graphQL(sdl, env -> {
            original.set(env);
            traversed.set(ValueTraverser.visitPreOrder(env, visitor));
        });

        var result = graphQL.execute(query);

        verifySuccessfulField(result);
        assertThat(traversed.get()).isSameAs(original.get());
        var elements = seen.get();
        assertThat(elements.getLastInputValueDefinition().getName()).isEqualTo("name");
        assertThat(elements.getInputElements()).map(InputValueTraversalContractTest::describe).containsExactly(
                "arg", "Input!", "Input", "objectField", "[[Input!]]!", "[[Input!]]", "[Input!]", "Input!", "Input",
                "objectField", "[[Input!]]!", "[[Input!]]", "[Input!]", "Input!", "Input", "name", "String");
        assertThat(elements.getUnwrappedInputElements()).map(InputValueTraversalContractTest::describe).containsExactly(
                "arg", "Input", "objectField", "Input", "objectField", "Input", "name", "String");
    }

    @Test
    public void exposesAppliedDirectivesOnVisitedInputFields() {
        String sdl = DOCUMENTS.text("exposes-applied-directives-on-visited-input-fields-schema");
        List<String> seen = new ArrayList<>();
        var original = new AtomicReference<DataFetchingEnvironment>();
        var traversed = new AtomicReference<DataFetchingEnvironment>();
        var visitor = InputValueTransformingVisitor.forScalars((value, elements) -> {
            var directive = elements.getLastInputValueDefinition().getAppliedDirective("d");
            if (directive != null) {
                var path = elements.getInputElements().stream().map(InputValueTraversalContractTest::describe).toList();
                seen.add(String.join(":", path) + "@" + directive.getArgument("name").getValue());
            }
            return value;
        });
        var graphQL = graphQL(sdl, env -> {
            original.set(env);
            traversed.set(ValueTraverser.visitPreOrder(env, visitor));
        });

        var result = graphQL.execute(RECURSIVE_QUERY);

        verifySuccessfulField(result);
        assertThat(traversed.get()).isSameAs(original.get());
        assertThat(seen).containsExactly("arg:Input!:Input:name:String@nameDirective", "arg:Input!:Input:age:Int@ageDirective",
                "arg:Input!:Input:input:Input:name:String@nameDirective", "arg:Input!:Input:input:Input:age:Int@ageDirective",
                "arg:Input!:Input:input:Input:input:Input:name:String@nameDirective", "arg:Input!:Input:input:Input:input:Input:age:Int@ageDirective");
    }

    @Test
    public void rewritesOnlyInputFieldsCarryingTheAppliedDirective() {
        String sdl = DOCUMENTS.text("rewrites-only-input-fields-carrying-the-applied-directive-schema");
        String query = DOCUMENTS.text("rewrites-only-input-fields-carrying-the-applied-directive-query");
        var actual = new AtomicReference<Map<String, Object>>();
        var visitor = InputValueTransformingVisitor.forScalars((value, elements) ->
                elements.getLastInputValueDefinition().hasAppliedDirective("stripHtml")
                        ? String.valueOf(value).replaceAll("<!--.*?-->", "").replaceAll("<.*?>", "") : value);
        var graphQL = graphQL(sdl, env -> actual.set(ValueTraverser.visitPreOrder(env, visitor).getArguments()));

        var result = graphQL.execute(query);

        verifySuccessfulField(result);
        assertThat(actual.get()).containsExactlyEntriesOf(Map.of("arg", Map.of("name", "Tess", "age", 42,
                "input", Map.of("name", "Tom", "age", 33, "input", Map.of("name", "Ted", "age", 42)))));
    }

    private static String describe(GraphQLInputSchemaElement element) {
        return element instanceof GraphQLNamedSchemaElement named ? named.getName() : element.toString();
    }

    private static GraphQL graphQL(String sdl, Consumer<DataFetchingEnvironment> onField) {
        var wiring = RuntimeWiring.newRuntimeWiring().type("Query", type -> type.dataFetcher("field", env -> {
            onField.accept(env);
            return "visited";
        })).build();
        return ContractSchema.graphQL(sdl, wiring);
    }

    private static void verifySuccessfulField(ExecutionResult result) {
        assertThat(result.getErrors()).isEmpty();
        assertThat(result.<Map<String, Object>>getData()).containsExactlyEntriesOf(Map.of("field", "visited"));
    }

    private static @Nullable AssertException absenceFailure(Supplier<@Nullable Object> call) {
        try {
            call.get();
            return null;
        } catch (AssertException failure) {
            return failure;
        }
    }
}
