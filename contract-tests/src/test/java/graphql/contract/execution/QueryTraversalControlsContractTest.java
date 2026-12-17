package graphql.contract.execution;

import graphql.ExecutionResult;
import graphql.GraphQL;
import graphql.Internal;
import graphql.analysis.QueryReducer;
import graphql.analysis.QueryTraversalOptions;
import graphql.analysis.QueryTraverser;
import graphql.analysis.QueryVisitorFieldEnvironment;
import graphql.contract.helper.ContractFixture;
import graphql.contract.helper.ContractSchema;
import graphql.contract.helper.ExecutionContextCapture;
import graphql.contract.helper.JsonFixtureCoercing;
import graphql.contract.helper.QueryVisitorCallbacks;
import graphql.contract.helper.ValidationFixtureWiring;
import graphql.execution.ExecutionContext;
import graphql.language.Field;
import graphql.language.FragmentDefinition;
import graphql.language.Node;
import graphql.schema.GraphQLCompositeType;
import graphql.schema.GraphQLTypeUtil;
import graphql.schema.idl.RuntimeWiring;
import graphql.util.TraversalControl;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@Internal
public class QueryTraversalControlsContractTest {
    private static final ContractFixture DOCUMENTS = ContractFixture.read(
            "/graphql/contract/execution/query-traversal-controls-documents.yaml");
    private static final String TREE = DOCUMENTS.text("tree");
    private static final RuntimeWiring WIRING = RuntimeWiring.newRuntimeWiring()
            .wiringFactory(new ValidationFixtureWiring(Map.of("JSON", JsonFixtureCoercing.SCALAR))).build();

    @ParameterizedTest(name = "{0}")
    @MethodSource("variableRepresentations")
    public void visitsASelectedFragmentWithEitherVariableRepresentation(String label, boolean coerced) {
        List<FragmentDefinition> visits = new ArrayList<>();
        AtomicReference<FragmentDefinition> fragment = new AtomicReference<>();
        GraphQL graphQL = graphQL(TREE, context -> {
            fragment.set(context.getFragmentsByName().get("F1"));
            QueryTraverser traverser = root(context, fragment.get(), context.getGraphQLSchema().getQueryType(), coerced);
            var visitor = new QueryVisitorCallbacks(field -> TraversalControl.CONTINUE,
                    environment -> visits.add(environment.getFragmentDefinition()));
            traverser.visitPreOrder(visitor);
            traverser.visitPostOrder(visitor);
        });

        ExecutionResult result = graphQL.execute(DOCUMENTS.text("visits-a-selected-fragment-with-either-variable-representation-query"));

        assertThat(result.getErrors()).isEmpty();
        assertThat(fragment.get()).isNotNull();
        assertThat(visits).containsExactly(fragment.get(), fragment.get());
    }

    private static Stream<Arguments> variableRepresentations() {
        return Stream.of(arguments("Spock 792", false), arguments("Spock 793", true));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("nullableReducingOrders")
    public void preservesNullInitialAndIntermediateAccumulatorValues(String label, boolean preOrder) {
        List<String> seen = new ArrayList<>();
        AtomicReference<String> reduced = new AtomicReference<>();
        QueryReducer<String> reducer = (environment, previous) -> {
            seen.add(previous);
            return previous == null ? "seen" : null;
        };
        GraphQL graphQL = graphQL(DOCUMENTS.text("preserves-null-initial-and-intermediate-accumulator-values-schema"),
                context -> reduced.set(reduce(traverser(context), reducer, null, preOrder)));

        ExecutionResult result = graphQL.execute(DOCUMENTS.text("preserves-null-initial-and-intermediate-accumulator-values-query"));

        assertThat(result.getErrors()).isEmpty();
        assertThat(seen).containsExactly(null, "seen");
        assertThat(reduced.get()).isNull();
    }

    private static Stream<Arguments> nullableReducingOrders() {
        return Stream.of(arguments("Spock 826", true), arguments("Spock 827", false));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("reducingOrders")
    public void reducerReceivesEachFieldAndThePreviousAccumulator(String label, boolean preOrder, List<String> expected) {
        List<String> seen = new ArrayList<>();
        AtomicReference<Integer> reduced = new AtomicReference<>();
        QueryReducer<Integer> reducer = (environment, previous) -> {
            seen.add(environment.getField().getName() + "=" + previous);
            return previous + 1;
        };
        GraphQL graphQL = graphQL(TREE, context -> reduced.set(reduce(traverser(context), reducer, 1, preOrder)));

        ExecutionResult result = graphQL.execute(DOCUMENTS.text("reducer-receives-each-field-and-the-previous-accumulator-query"));

        assertThat(result.getErrors()).isEmpty();
        assertThat(seen).containsExactlyElementsOf(expected);
        assertThat(reduced.get()).isEqualTo(4);
    }

    private static Stream<Arguments> reducingOrders() {
        return Stream.of(arguments("Spock 828", true, List.of("foo=1", "subFoo=2", "bar=3")),
                arguments("Spock 829", false, List.of("subFoo=1", "foo=2", "bar=3")));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("rootFields")
    public void traversalCanStartAtANestedFieldWithItsCompositeParent(String label, String sdl, String source,
                                                                       String parent, boolean coerced, List<String> expected) {
        List<String> seen = new ArrayList<>();
        GraphQL graphQL = graphQL(sdl, context -> {
            Field outer = context.getOperationDefinition().getSelectionSet().getSelectionsOfType(Field.class).get(0);
            Field inner = outer.getSelectionSet().getSelectionsOfType(Field.class).get(0);
            GraphQLCompositeType parentType = (GraphQLCompositeType) context.getGraphQLSchema().getType(parent);
            root(context, inner, parentType, coerced).visitPreOrder(new QueryVisitorCallbacks(environment -> {
                seen.add(fieldIdentity(environment));
                return TraversalControl.CONTINUE;
            }, fragment -> { }));
        });

        ExecutionResult result = graphQL.execute(source);

        assertThat(result.getErrors()).isEmpty();
        assertThat(seen).containsExactlyElementsOf(expected);
    }

    private static Stream<Arguments> rootFields() {
        String nested = DOCUMENTS.text("root-fields-schema");
        List<String> nestedExpected = List.of("Foo.subFoo:SubFoo", "SubFoo.id:String");
        String interfaceSchema = DOCUMENTS.text("root-fields-schema-2");
        String unionSchema = DOCUMENTS.text("root-fields-schema-3");
        return Stream.of(
                arguments("Spock 840", nested, DOCUMENTS.text("root-fields-query"), "Foo", false, nestedExpected),
                arguments("Spock 841", nested, DOCUMENTS.text("root-fields-query"), "Foo", true, nestedExpected),
                arguments("Spock 859", interfaceSchema, DOCUMENTS.text("root-fields-query-2"), "SomeInterface", false, List.of("SomeInterface.hello:String")),
                arguments("Spock 860", unionSchema, DOCUMENTS.text("root-fields-query-3"), "SomeUnion", false, List.of("__typename")));
    }

    @Test
    public void configuredVisitorCanAbortTraversalBelowAField() {
        List<String> visited = new ArrayList<>();
        GraphQL graphQL = graphQL(TREE, context -> traverser(context).visitPreOrder(new QueryVisitorCallbacks(field -> {
            visited.add(field.getField().getName());
            return TraversalControl.ABORT;
        }, fragment -> { })));

        ExecutionResult result = graphQL.execute(DOCUMENTS.text("configured-visitor-can-abort-traversal-below-a-field-query"));

        assertThat(result.getErrors()).isEmpty();
        assertThat(visited).containsExactly("foo");
    }

    @Test
    public void traversalOfAnObjectLiteralOnACustomScalarVisitsItsField() {
        List<String> visited = new ArrayList<>();
        GraphQL graphQL = graphQL(DOCUMENTS.text("traversal-of-an-object-literal-on-a-custom-scalar-visits-its-field-schema"),
                context -> traverser(context).visitPreOrder(new QueryVisitorCallbacks(field -> {
                    visited.add(field.getFieldDefinition().getName());
                    return TraversalControl.CONTINUE;
                }, fragment -> { })));

        ExecutionResult result = graphQL.execute(DOCUMENTS.text("traversal-of-an-object-literal-on-a-custom-scalar-visits-its-field-query"));

        assertThat(result.getErrors()).isEmpty();
        assertThat(visited).containsExactly("field");
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("coercionCases")
    public void controlsWhetherTraversalCoercesFieldArguments(String label, boolean explicit, boolean expected) {
        String sdl = DOCUMENTS.text("controls-whether-traversal-coerces-field-arguments-schema");
        AtomicReference<Map<String, Object>> visited = new AtomicReference<>();
        QueryTraversalOptions defaults = QueryTraversalOptions.defaultOptions();
        QueryTraversalOptions options = explicit ? defaults.coerceFieldArguments(false) : defaults;
        GraphQL graphQL = graphQL(sdl, context -> documentBuilder(context).options(options).build()
                .visitPreOrder(new QueryVisitorCallbacks(field -> {
                    visited.set(field.getArguments());
                    return TraversalControl.CONTINUE;
                }, fragment -> { })));

        ExecutionResult result = graphQL.execute(input -> input.query(DOCUMENTS.text("controls-whether-traversal-coerces-field-arguments-query"))
                .variables(Map.of("test", Map.of("x", "X"))));

        assertThat(result.getErrors()).isEmpty();
        assertThat(options.isCoerceFieldArguments()).isEqualTo(expected);
        assertThat(visited.get()).isEqualTo(expected ? Map.of("input", Map.of("x", "X")) : Map.of());
    }

    private static Stream<Arguments> coercionCases() {
        return Stream.of(arguments("default", false, true), arguments("disabled", true, false));
    }

    private static <T> T reduce(QueryTraverser traverser, QueryReducer<T> reducer, T initial, boolean preOrder) {
        return preOrder ? traverser.reducePreOrder(reducer, initial) : traverser.reducePostOrder(reducer, initial);
    }

    private static String fieldIdentity(QueryVisitorFieldEnvironment environment) {
        if (environment.isTypeNameIntrospectionField()) {
            return "__typename";
        }
        return GraphQLTypeUtil.simplePrint(environment.getParentType()) + "." + environment.getField().getName()
                + ":" + GraphQLTypeUtil.simplePrint(environment.getFieldDefinition().getType());
    }

    private static QueryTraverser root(ExecutionContext context, Node<?> root, GraphQLCompositeType parent,
                                       boolean coerced) {
        QueryTraverser.Builder builder = QueryTraverser.newQueryTraverser().schema(context.getGraphQLSchema())
                .root(root).rootParentType(parent).fragmentsByName(context.getFragmentsByName());
        return (coerced ? builder.coercedVariables(context.getCoercedVariables()) : builder.variables(Map.of())).build();
    }

    private static QueryTraverser.Builder documentBuilder(ExecutionContext context) {
        return QueryTraverser.newQueryTraverser().schema(context.getGraphQLSchema()).document(context.getDocument())
                .coercedVariables(context.getCoercedVariables());
    }

    private static QueryTraverser traverser(ExecutionContext context) {
        return documentBuilder(context).build();
    }

    private static GraphQL graphQL(String sdl, Consumer<ExecutionContext> callback) {
        return ContractSchema.graphQLBuilder(sdl, WIRING).instrumentation(new ExecutionContextCapture(context -> {
            context.getGraphQLContext().put(ValidationFixtureWiring.FETCH_COUNT, new AtomicInteger());
            callback.accept(context);
        })).build();
    }
}
