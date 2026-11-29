package graphql.contract.execution;

import graphql.AssertException;
import graphql.ExecutionInput;
import graphql.ExecutionResult;
import graphql.GraphQL;
import graphql.Internal;
import graphql.Scalars;
import graphql.contract.helper.ContractFixture;
import graphql.contract.helper.ContractSchema;
import graphql.contract.helper.DirectiveTrackingCoercing;
import graphql.contract.helper.ExecutionNormalizationCapture;
import graphql.execution.directives.QueryAppliedDirective;
import graphql.execution.directives.QueryDirectives;
import graphql.introspection.Introspection.DirectiveLocation;
import graphql.language.AstPrinter;
import graphql.language.Directive;
import graphql.language.FieldDefinition;
import graphql.language.Node;
import graphql.language.StringValue;
import graphql.normalized.ExecutableNormalizedOperation;
import graphql.normalized.NormalizedInputValue;
import graphql.schema.DataFetcher;
import graphql.schema.FieldCoordinates;
import graphql.schema.GraphQLDirective;
import graphql.schema.GraphQLObjectType;
import graphql.schema.GraphQLScalarType;
import graphql.schema.idl.RuntimeWiring;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.stream.Stream;

import static graphql.contract.helper.ContractAssertions.assertSuccessfulData;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@Internal
public class DirectiveContractTest {
    private static final ContractFixture DOCUMENTS = ContractFixture.read(
            "/graphql/contract/execution/directive-documents.yaml");
    private static final String FIELD_DIRECTIVE_SCHEMA = DOCUMENTS.text("field-directive-schema");
    private static final String BOOKS_SCHEMA = DOCUMENTS.text("books-schema");
    private static final String BOOK_FRAGMENTS = DOCUMENTS.text("book-fragments");
    private static final String OPAQUE_TAG_QUERY = DOCUMENTS.text("opaque-tag-query");

    @ParameterizedTest(name = "{0}")
    @MethodSource("directiveArgumentTypes")
    public void normalizedDirectiveArgumentsRetainTheirInputTypeWrappers(
            String type, boolean list, boolean nonNull, Object inputValue) {
        AtomicReference<NormalizedInputValue> normalized = new AtomicReference<>();
        AtomicReference<Object> resolved = new AtomicReference<>();
        String sdl = DOCUMENTS.text("normalized-directive-arguments-retain-their-input-type-wrappers-schema").formatted(type);
        GraphQLScalarType scalar = GraphQLScalarType.newScalar()
                .name("TypeName").coercing(Scalars.GraphQLString.getCoercing()).build();
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring().scalar(scalar)
                .type("Query", query -> query.dataFetcher("f", environment -> {
                    QueryDirectives directives = environment.getQueryDirectives();
                    QueryAppliedDirective tag = directives.getImmediateAppliedDirective("tag").get(0);
                    resolved.set(tag.getArgument("value").getValue());
                    normalized.set(directives.getNormalizedInputValueByImmediateAppliedDirectives().get(tag).get("value"));
                    return "value";
                })).build();
        GraphQL graphQL = ContractSchema.graphQL(sdl, wiring);
        ExecutionInput input = ExecutionInput.newExecutionInput(
                DOCUMENTS.text("normalized-directive-arguments-retain-their-input-type-wrappers-query").formatted(type))
                .variables(Map.of("value", inputValue)).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("f", "value"));
        assertThat(resolved.get()).isEqualTo(inputValue);
        NormalizedInputValue value = normalized.get();
        assertThat(value).isNotNull();
        assertThat(value.getTypeName()).isEqualTo(type);
        assertThat(value.getUnwrappedTypeName()).isEqualTo("TypeName");
        assertThat(value.isListLike()).isEqualTo(list);
        assertThat(value.isNonNullable()).isEqualTo(nonNull);
        assertThat(value.isNullable()).isEqualTo(!nonNull);
    }

    private static Stream<Arguments> directiveArgumentTypes() {
        List<String> list = List.of("value");
        return Stream.of(
                arguments("[TypeName!]!", true, true, list),
                arguments("[TypeName!]", true, false, list),
                arguments("[TypeName]!", true, true, list),
                arguments("[TypeName]", true, false, list),
                arguments("TypeName!", false, true, "value"),
                arguments("TypeName", false, false, "value"));
    }

    @Test
    public void resolverSeesRepeatableSchemaDirectivesFromAnObjectExtension() {
        String sdl = DOCUMENTS.text("resolver-sees-repeatable-schema-directives-from-an-object-extension-schema");
        AtomicReference<GraphQLObjectType> observedType = new AtomicReference<>();
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring()
                .type("Query", query -> query.dataFetcher("pTypedField", environment -> Map.of()))
                .type("PType", type -> type.dataFetcher("extendField", environment -> {
                    observedType.set((GraphQLObjectType) environment.getParentType());
                    return "extended";
                })).build();
        GraphQL graphQL = ContractSchema.graphQL(sdl, wiring);
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("resolver-sees-repeatable-schema-directives-from-an-object-extension-query")).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("pTypedField", Map.of("extendField", "extended")));
        GraphQLObjectType parentType = observedType.get();
        assertThat(parentType.getAppliedDirectives("key"))
                .extracting(directive -> directive.getArgument("dirArg").<String>getValue()).containsExactly("a", "b", "c");
        assertThat(parentType.getExtensionDefinitions()).singleElement().satisfies(extension -> {
            assertThat(extension.getDirectives()).extracting(Directive::getName).containsExactly("key");
            assertThat(extension.getFieldDefinitions()).extracting(FieldDefinition::getName).containsExactly("extendField");
        });
    }

    @Test
    public void repeatedFieldSelectionsKeepDirectiveDefaultsAndResolvedValues() {
        AtomicReference<QueryDirectives> observed = new AtomicReference<>();
        GraphQL graphQL = fieldGraphQL(observed);
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("repeated-field-selections-keep-directive-defaults-and-resolved-values-query")).variables(Map.of("var", 10)).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("f", "value"));
        QueryDirectives directives = observed.get();
        assertThat(directives.getImmediateDirectivesByName()).containsOnlyKeys("cached", "timeout", "upper");
        assertThat(directives.getImmediateAppliedDirectivesByName()).containsOnlyKeys("cached", "timeout", "upper");
        assertThat(directives.getImmediateDirective("cached"))
                .extracting(directive -> directive.getArgument("forMillis").getArgumentValue().getValue())
                .containsExactly(99, 10);
        assertThat(directives.getImmediateDirective("cached")).allSatisfy(directive -> {
            assertThat(directive.getName()).isEqualTo("cached");
            assertThat(directive.validLocations()).containsExactlyInAnyOrder(DirectiveLocation.FIELD, DirectiveLocation.QUERY);
            assertThat(AstPrinter.printAst((Node<?>) directive.getArgument("forMillis").getArgumentDefaultValue().getValue())).isEqualTo("99");
        });
        assertThat(directives.getImmediateAppliedDirective("cached")).extracting(QueryAppliedDirective::getName)
                .containsExactly("cached", "cached");
        assertThat(resolvedValues(directives, "cached", "forMillis")).containsExactly(99, 10);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("ordinaryLookups")
    public void ordinaryDirectiveLookupsDoNotConvertVariablesToLiterals(
            String name, Function<QueryDirectives, Collection<?>> lookup) {
        DirectiveTrackingCoercing coercing = new DirectiveTrackingCoercing();
        AtomicReference<Collection<?>> observed = new AtomicReference<>();
        GraphQL graphQL = opaqueTagGraphQL(coercing, environment -> {
            observed.set(lookup.apply(environment.getQueryDirectives()));
            return "value";
        });
        ExecutionInput input = ExecutionInput.newExecutionInput(OPAQUE_TAG_QUERY).variables(Map.of("value", "raw")).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("f", "value"));
        assertThat(observed.get()).isNotEmpty();
        assertThat(coercing.getParseCalls()).isEqualTo(1);
        assertThat(coercing.getLiteralCalls()).isZero();
    }

    @ParameterizedTest(name = "[{index}] normalized first={0}")
    @ValueSource(booleans = {true, false})
    public void normalizedDirectiveValuesReuseResolvedInstances(boolean normalizedFirst) {
        DirectiveTrackingCoercing coercing = new DirectiveTrackingCoercing(value -> StringValue.of((String) value), "ABC");
        AtomicReference<QueryDirectives> observed = new AtomicReference<>();
        AtomicReference<Map<?, ?>> firstResult = new AtomicReference<>();
        AtomicReference<Integer> initialLiteralCalls = new AtomicReference<>();
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring().scalar(opaque(coercing))
                .type("Query", root -> root.dataFetcher("f", environment -> {
                    QueryDirectives directives = environment.getQueryDirectives();
                    observed.set(directives);
                    firstResult.set(normalizedFirst ? directives.getNormalizedInputValueByImmediateAppliedDirectives()
                            : directives.getImmediateAppliedDirectivesByName());
                    initialLiteralCalls.set(coercing.getLiteralCalls());
                    return "value";
                })).build();
        GraphQL graphQL = ContractSchema.graphQL(FIELD_DIRECTIVE_SCHEMA
                .replace(DOCUMENTS.text("normalized-directive-values-reuse-resolved-instances-schema"), DOCUMENTS.text("normalized-directive-values-reuse-resolved-instances-schema-2")), wiring);
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("normalized-directive-values-reuse-resolved-instances-query")).variables(Map.of("var", "ABC")).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("f", "value"));
        assertThat(initialLiteralCalls.get()).isEqualTo(normalizedFirst ? 1 : 0);
        QueryDirectives directives = observed.get();
        Map<QueryAppliedDirective, Map<String, NormalizedInputValue>> normalized =
                directives.getNormalizedInputValueByImmediateAppliedDirectives();
        Map<String, List<QueryAppliedDirective>> applied = directives.getImmediateAppliedDirectivesByName();
        assertThat(normalized.keySet()).containsExactlyElementsOf(applied.values().stream().flatMap(List::stream).toList());
        List<QueryAppliedDirective> repeated = applied.get("rep");
        assertThat(repeated).extracting(directive -> normalized.get(directive).get("place").getTypeName())
                .containsExactly("Opaque", "Opaque", "Opaque");
        assertThat(repeated).extracting(directive -> AstPrinter.printAst((Node<?>) normalized.get(directive).get("place").getValue()))
                .containsExactly("\"ABC\"", "\"HELLO\"", "\"second\"");
        QueryAppliedDirective cached = applied.get("cached").get(0);
        assertThat(normalized.get(cached)).isEmpty();
        assertThat(cached.getArgument("forMillis").<Integer>getValue()).isEqualTo(99);
        assertThat(directives.getImmediateAppliedDirectivesByField().values()).containsExactly(
                List.of(repeated.get(0), cached, repeated.get(1)), List.of(repeated.get(2)));
        assertThat(directives.getNormalizedInputValueByImmediateAppliedDirectives()).isSameAs(normalized);
        assertThat(firstResult.get()).isSameAs(normalizedFirst ? normalized : applied);
        assertThat(coercing.getLiteralCalls()).isEqualTo(1);
    }

    @Test
    public void aFieldWithoutDirectivesDoesNotNormalizeUnrelatedVariables() {
        DirectiveTrackingCoercing coercing = new DirectiveTrackingCoercing();
        AtomicReference<QueryDirectives> plain = new AtomicReference<>();
        GraphQL graphQL = opaqueTagGraphQL(coercing, environment -> {
            if ("f".equals(environment.getField().getResultKey())) {
                plain.set(environment.getQueryDirectives());
            }
            return "value";
        });
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("a-field-without-directives-does-not-normalize-unrelated-variables-query")).variables(Map.of("value", "raw")).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("f", "value", "other", "value"));
        assertThat(plain.get().getNormalizedInputValueByImmediateAppliedDirectives()).isEmpty();
        assertThat(plain.get().getImmediateAppliedDirectivesByName()).isEmpty();
        assertThat(coercing.getLiteralCalls()).isZero();
    }

    @Test
    public void failedLiteralConversionLeavesOrdinaryDirectiveValuesAvailable() {
        DirectiveTrackingCoercing coercing = new DirectiveTrackingCoercing(value -> {
            throw new UnsupportedOperationException("valueToLiteral is not supported");
        }, "coerced");
        AtomicReference<QueryDirectives> observed = new AtomicReference<>();
        GraphQL graphQL = opaqueTagGraphQL(coercing, environment -> {
            observed.set(environment.getQueryDirectives());
            return "value";
        });
        ExecutionInput input = ExecutionInput.newExecutionInput(OPAQUE_TAG_QUERY).variables(Map.of("value", "raw")).build();

        ExecutionResult result = graphQL.execute(input);
        RuntimeException conversionFailure = null;
        QueryDirectives directives = observed.get();
        try {
            directives.getNormalizedInputValueByImmediateAppliedDirectives();
        } catch (RuntimeException error) {
            conversionFailure = error;
        }

        assertSuccessfulData(result, Map.of("f", "value"));
        assertThat(conversionFailure).isInstanceOf(UnsupportedOperationException.class)
                .hasMessage("valueToLiteral is not supported");
        assertThat(resolvedValues(directives, "tag", "value")).containsExactly("coerced");
        assertThat(directives.getImmediateDirective("tag").get(0).getArgument("value").getArgumentValue().getValue())
                .isEqualTo("coerced");
        assertThat(coercing.getLiteralCalls()).isEqualTo(1);
    }

    @Test
    public void literalDirectiveArgumentRetainsItsAstValueAndResolvedValue() {
        AtomicReference<QueryDirectives> observed = new AtomicReference<>();
        GraphQL graphQL = fieldGraphQL(observed);
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("literal-directive-argument-retains-its-ast-value-and-resolved-value-query")).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("f", "value"));
        QueryDirectives directives = observed.get();
        QueryAppliedDirective applied = directives.getImmediateAppliedDirective("cached").get(0);
        NormalizedInputValue normalized = directives.getNormalizedInputValueByImmediateAppliedDirectives().get(applied).get("forMillis");
        assertThat(normalized.getTypeName()).isEqualTo("Int");
        assertThat(AstPrinter.printAst((Node<?>) normalized.getValue())).isEqualTo("15");
        assertThat(applied.getArgument("forMillis").<Integer>getValue()).isEqualTo(15);
    }

    @Test
    public void repeatableDirectiveCollectsVariableAndLiteralValuesInOrder() {
        AtomicReference<QueryDirectives> observed = new AtomicReference<>();
        GraphQL graphQL = fieldGraphQL(observed);
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("repeatable-directive-collects-variable-and-literal-values-in-order-query")).variables(Map.of("var", "ABC")).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("f", "value"));
        assertThat(observed.get().getImmediateAppliedDirectivesByName()).containsOnlyKeys("rep");
        assertThat(resolvedValues(observed.get(), "rep", "place")).containsExactly("ABC", "HELLO");
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("bookQueries")
    public void mergedFieldDirectivesComeFromTheSelectedFields(
            String name, String query, List<Integer> cached, List<Integer> timeout, Map<String, Object> book) {
        AtomicReference<QueryDirectives> review = new AtomicReference<>();
        GraphQL graphQL = ContractSchema.graphQL(BOOKS_SCHEMA, bookWiring(review));
        ExecutionInput input = ExecutionInput.newExecutionInput(query).root(Map.of("books", List.of(Map.of("id", "1")))).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("books", List.of(book)));
        assertThat(review.get().getImmediateAppliedDirectivesByName()).containsOnlyKeys("cached", "timeout");
        assertThat(resolvedValues(review.get(), "cached", "forMillis")).containsExactlyElementsOf(cached);
        assertThat(resolvedValues(review.get(), "timeout", "afterMillis")).containsExactlyElementsOf(timeout);
    }

    @Test
    public void ordinaryDirectiveAccessCoercesOnceAndConvertsToLiteralOnlyOnDemand() {
        DirectiveTrackingCoercing coercing = new DirectiveTrackingCoercing(value -> {
            assertThat(value).isEqualTo("raw");
            return StringValue.of("literal");
        }, "coerced");
        AtomicReference<QueryDirectives> observed = new AtomicReference<>();
        GraphQL graphQL = opaqueTagGraphQL(coercing, environment -> {
            QueryDirectives directives = environment.getQueryDirectives();
            observed.set(directives);
            return directives.getImmediateAppliedDirective("tag").get(0).getArgument("value").getValue();
        });
        ExecutionInput input = ExecutionInput.newExecutionInput(OPAQUE_TAG_QUERY).variables(Map.of("value", "raw")).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("f", "coerced"));
        assertThat(coercing.getParseCalls()).isEqualTo(1);
        assertThat(coercing.getLiteralCalls()).isZero();

        QueryDirectives directives = observed.get();
        Map<QueryAppliedDirective, Map<String, NormalizedInputValue>> normalized =
                directives.getNormalizedInputValueByImmediateAppliedDirectives();
        QueryAppliedDirective tag = directives.getImmediateAppliedDirective("tag").get(0);
        NormalizedInputValue value = normalized.get(tag).get("value");
        assertThat(value.getTypeName()).isEqualTo("Opaque");
        assertThat(value.getValue()).isInstanceOfSatisfying(StringValue.class, literal ->
                assertThat(literal.getValue()).isEqualTo("literal"));
        assertThat(directives.getNormalizedInputValueByImmediateAppliedDirectives()).isSameAs(normalized);
        assertThat(coercing.getLiteralCalls()).isEqualTo(1);
    }

    @Test
    public void executionNormalizationPreservesCurrentFieldDirectiveArguments() {
        ExecutionNormalizationCapture capture = new ExecutionNormalizationCapture();
        AtomicReference<QueryDirectives> reviewDirectives = new AtomicReference<>();
        GraphQL graphQL = ContractSchema.graphQLBuilder(BOOKS_SCHEMA, bookWiring(reviewDirectives))
                .instrumentation(capture).build();
        ExecutionInput input = ExecutionInput.newExecutionInput(BOOK_FRAGMENTS).operationName("Books")
                .root(Map.of("books", List.of(Map.of("id", "1")))).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("books", List.of(Map.of("id", "1", "title", "title", "review", "review"))));
        ExecutableNormalizedOperation operation = capture.getOperation();
        assertThat(operation.getQueryDirectives(operation.getTopLevelFields().get(0)).getImmediateAppliedDirectivesByName())
                .isEmpty();
        var review = operation.getCoordinatesToNormalizedFields().get(FieldCoordinates.coordinates("Book", "review"));
        assertThat(review).hasSize(1);
        QueryDirectives directives = operation.getQueryDirectives(review.get(0));
        assertThat(resolvedValues(directives, "cached", "forMillis")).containsExactly(5, 10);
        assertThat(resolvedValues(directives, "timeout", "afterMillis")).containsExactly(5, 28, 10);
        assertThat(normalizedValues(reviewDirectives.get(), "cached", "forMillis")).containsExactly("5", "10");
        assertThat(normalizedValues(reviewDirectives.get(), "timeout", "afterMillis")).containsExactly("5", "28", "10");
    }

    @Test
    public void coercedOnlyExecutionTreeDoesNotSupplyNormalizedDirectiveArguments() {
        ExecutionNormalizationCapture capture = new ExecutionNormalizationCapture();
        GraphQL graphQL = ContractSchema.graphQLBuilder(BOOKS_SCHEMA, bookWiring(new AtomicReference<>()))
                .instrumentation(capture).build();
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("coerced-only-execution-tree-does-not-supply-normalized-directive-arguments-query")).root(Map.of("books", List.of(Map.of()))).variables(Map.of("timeout", 5)).build();

        ExecutionResult result = graphQL.execute(input);
        ExecutableNormalizedOperation operation = capture.getOperation();
        QueryDirectives directives = operation.getQueryDirectives(operation.getTopLevelFields().get(0));
        List<QueryAppliedDirective> applied = directives.getImmediateAppliedDirective("timeout");
        AssertException failure = null;
        try {
            directives.getNormalizedInputValueByImmediateAppliedDirectives();
        } catch (AssertException error) {
            failure = error;
        }

        assertSuccessfulData(result, Map.of("books", List.of(Map.of("title", "title"))));
        assertThat(failure).hasMessage("Normalized variables are required to compute normalized directive arguments");
        assertThat(directives.getImmediateAppliedDirective("timeout")).isSameAs(applied);
        assertThat(resolvedValues(directives, "timeout", "afterMillis")).containsExactly(5);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("fragmentQueries")
    public void duplicateFragmentSpreadsDoNotDuplicateDirectiveOccurrences(
            String scenario, String query, Map<String, Object> expected, int count) {
        AtomicReference<QueryDirectives> observed = new AtomicReference<>();
        DataFetcher<String> leaf = environment -> {
            observed.set(environment.getQueryDirectives());
            return "value";
        };
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring()
                .type("Query", root -> root.dataFetcher("leaf", leaf)
                        .dataFetcher("parent", environment -> Map.of()))
                .type("Parent", parent -> parent.dataFetcher("leaf", leaf)).build();
        GraphQL graphQL = ContractSchema.graphQL(DOCUMENTS.text("duplicate-fragment-spreads-do-not-duplicate-directive-occurrences-schema"), wiring);
        ExecutionInput input = ExecutionInput.newExecutionInput(query).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, expected);
        assertThat(observed.get().getImmediateDirectivesByName()).containsOnlyKeys("include");
        List<GraphQLDirective> included = observed.get().getImmediateDirective("include");
        assertThat(included).hasSize(count).doesNotHaveDuplicates();
    }

    private static Stream<Arguments> ordinaryLookups() {
        return Stream.of(
                lookup("getImmediateDirectivesByName", directives -> directives.getImmediateDirectivesByName().values()),
                lookup("getImmediateDirectivesByField", directives -> directives.getImmediateDirectivesByField().values()),
                lookup("getImmediateDirective", directives -> directives.getImmediateDirective("tag")),
                lookup("getImmediateAppliedDirectivesByName", directives -> directives.getImmediateAppliedDirectivesByName().values()),
                lookup("getImmediateAppliedDirectivesByField", directives -> directives.getImmediateAppliedDirectivesByField().values()),
                lookup("getImmediateAppliedDirective", directives -> directives.getImmediateAppliedDirective("tag")));
    }

    private static Arguments lookup(String name, Function<QueryDirectives, Collection<?>> lookup) {
        return Arguments.of(name, lookup);
    }

    private static Stream<Arguments> bookQueries() {
        return Stream.of(
                Arguments.of("fragment and operation directives are excluded", BOOK_FRAGMENTS, List.of(5, 10),
                        List.of(5, 28, 10), Map.of("id", "1", "title", "title", "review", "review")),
                Arguments.of("duplicate fields retain both sets of arguments", DOCUMENTS.text("book-queries-query"), List.of(10, 100), List.of(10, 100), Map.of("review", "review")));
    }

    private static Stream<Arguments> fragmentQueries() {
        return Stream.of(
                Arguments.of("two root spreads", DOCUMENTS.text("fragment-queries-query"),
                        Map.of("leaf", "value"), 1),
                Arguments.of("two nested spreads with two directive nodes", DOCUMENTS.text("fragment-queries-query-2"), Map.of("parent", Map.of("leaf", "value")), 2));
    }

    private static GraphQL fieldGraphQL(AtomicReference<QueryDirectives> observed) {
        return ContractSchema.graphQL(FIELD_DIRECTIVE_SCHEMA, RuntimeWiring.newRuntimeWiring()
                .type("Query", root -> root.dataFetcher("f", environment -> {
                    observed.set(environment.getQueryDirectives());
                    return "value";
                })).build());
    }

    private static GraphQL opaqueTagGraphQL(DirectiveTrackingCoercing coercing, DataFetcher<?> fetcher) {
        return ContractSchema.graphQL(DOCUMENTS.text("opaque-tag-graph-ql-schema"), RuntimeWiring.newRuntimeWiring().scalar(opaque(coercing))
                .type("Query", root -> root.dataFetcher("f", fetcher)).build());
    }

    private static GraphQLScalarType opaque(DirectiveTrackingCoercing coercing) {
        return GraphQLScalarType.newScalar().name("Opaque").coercing(coercing).build();
    }

    private static RuntimeWiring bookWiring(AtomicReference<QueryDirectives> review) {
        return RuntimeWiring.newRuntimeWiring().type("Book", book -> book
                .dataFetcher("review", environment -> {
                    review.set(environment.getQueryDirectives());
                    return "review";
                })
                .dataFetcher("title", environment -> "title")).build();
    }

    private static List<Object> resolvedValues(QueryDirectives directives, String name, String argument) {
        return directives.getImmediateAppliedDirective(name).stream()
                .map(directive -> directive.getArgument(argument).getValue()).toList();
    }

    private static List<String> normalizedValues(QueryDirectives directives, String name, String argument) {
        Map<QueryAppliedDirective, Map<String, NormalizedInputValue>> normalized =
                directives.getNormalizedInputValueByImmediateAppliedDirectives();
        return directives.getImmediateAppliedDirective(name).stream()
                .map(directive -> AstPrinter.printAst((Node<?>) normalized.get(directive).get(argument).getValue())).toList();
    }
}
