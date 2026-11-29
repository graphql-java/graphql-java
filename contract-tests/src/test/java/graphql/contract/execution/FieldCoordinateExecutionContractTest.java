package graphql.contract.execution;

import graphql.AssertException;
import graphql.ExecutionInput;
import graphql.ExecutionResult;
import graphql.GraphQL;
import graphql.Internal;
import graphql.contract.helper.ContractFixture;
import graphql.contract.helper.StarWarsContractFixture;
import graphql.schema.DataFetcher;
import graphql.schema.FieldCoordinates;
import graphql.schema.GraphQLCodeRegistry;
import graphql.schema.GraphQLFieldDefinition;
import graphql.schema.GraphQLFieldsContainer;
import graphql.schema.GraphQLInterfaceType;
import graphql.schema.GraphQLObjectType;
import graphql.schema.GraphQLSchema;
import graphql.schema.GraphQLTypeUtil;
import graphql.schema.SingletonPropertyDataFetcher;
import graphql.schema.idl.RuntimeWiring;
import graphql.schema.idl.SchemaGenerator;
import graphql.schema.idl.SchemaParser;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiFunction;

import static graphql.contract.helper.ContractAssertions.assertSuccessfulData;
import static graphql.schema.FieldCoordinates.coordinates;
import static graphql.schema.FieldCoordinates.systemCoordinates;
import static org.assertj.core.api.Assertions.assertThat;

@Internal
public class FieldCoordinateExecutionContractTest {
    private static final ContractFixture DOCUMENTS = ContractFixture.read(
            "/graphql/contract/execution/field-coordinate-execution-documents.yaml");
    private static final FieldCoordinates STANDARD = coordinates("Foo", "Bar");
    private static final FieldCoordinates SYSTEM = systemCoordinates("__typename");

    @Test
    public void getsParentTypeNameFromCoordinates() {
        var captured = new AtomicReference<FieldCoordinates>();
        var graphQL = coordinateGraphQL(false, captured);

        var result = graphQL.execute(DOCUMENTS.text("gets-parent-type-name-from-coordinates-query"));

        assertThat(verifyCoordinates(result, captured, false).getTypeName()).isEqualTo(STANDARD.getTypeName()).isEqualTo("Foo");
    }

    @Test
    public void getsFieldNameFromCoordinates() {
        var captured = new AtomicReference<FieldCoordinates>();
        var graphQL = coordinateGraphQL(false, captured);

        var result = graphQL.execute(DOCUMENTS.text("gets-parent-type-name-from-coordinates-query"));

        assertThat(verifyCoordinates(result, captured, false).getFieldName()).isEqualTo(STANDARD.getFieldName()).isEqualTo("Bar");
    }

    @Test
    public void systemCoordinatesHaveNoParentTypeName() {
        var captured = new AtomicReference<FieldCoordinates>();
        var graphQL = coordinateGraphQL(true, captured);

        var result = graphQL.execute(DOCUMENTS.text("system-coordinates-have-no-parent-type-name-query"));

        assertThat(verifyCoordinates(result, captured, true).getTypeName()).isEqualTo(SYSTEM.getTypeName()).isNull();
    }

    @Test
    public void getsSystemFieldNameFromCoordinates() {
        var captured = new AtomicReference<FieldCoordinates>();
        var graphQL = coordinateGraphQL(true, captured);

        var result = graphQL.execute(DOCUMENTS.text("system-coordinates-have-no-parent-type-name-query"));

        assertThat(verifyCoordinates(result, captured, true).getFieldName()).isEqualTo(SYSTEM.getFieldName()).isEqualTo("__typename");
    }

    @Test
    public void coordinatesForSameFieldCompareEqual() {
        var captured = new AtomicReference<FieldCoordinates>();
        var graphQL = coordinateGraphQL(false, captured);

        var result = graphQL.execute(DOCUMENTS.text("gets-parent-type-name-from-coordinates-query"));

        var actual = verifyCoordinates(result, captured, false);

        assertThat(actual).isEqualTo(STANDARD);
        assertThat(coordinates("Foo", "Bar")).isEqualTo(actual).isEqualTo(STANDARD);
    }

    @Test
    public void standardAndSystemCoordinatesCompareUnequal() {
        var captured = new AtomicReference<FieldCoordinates>();
        var graphQL = coordinateGraphQL(true, captured);

        var result = graphQL.execute(DOCUMENTS.text("system-coordinates-have-no-parent-type-name-query"));

        var actual = verifyCoordinates(result, captured, true);

        assertThat(actual).isNotEqualTo(STANDARD);
        assertThat(coordinates("Foo", actual.getFieldName())).isNotEqualTo(actual);
    }

    @Test
    public void coordinatesForSameFieldHaveSameHashCode() {
        var captured = new AtomicReference<FieldCoordinates>();
        var graphQL = coordinateGraphQL(false, captured);

        var result = graphQL.execute(DOCUMENTS.text("gets-parent-type-name-from-coordinates-query"));

        var actual = verifyCoordinates(result, captured, false);

        assertThat(actual.hashCode()).isEqualTo(STANDARD.hashCode()).isEqualTo(coordinates("Foo", "Bar").hashCode());
    }

    @Test
    public void standardAndSystemCoordinatesHaveDifferentHashCodes() {
        var captured = new AtomicReference<FieldCoordinates>();
        var graphQL = coordinateGraphQL(true, captured);

        var result = graphQL.execute(DOCUMENTS.text("system-coordinates-have-no-parent-type-name-query"));

        var actual = verifyCoordinates(result, captured, true);

        assertThat(actual.hashCode()).isNotEqualTo(STANDARD.hashCode());
        assertThat(coordinates("Foo", actual.getFieldName()).hashCode()).isNotEqualTo(actual.hashCode());
    }

    @Test
    public void coordinatesForSameFieldHaveSameStringRepresentation() {
        var captured = new AtomicReference<FieldCoordinates>();
        var graphQL = coordinateGraphQL(false, captured);

        var result = graphQL.execute(DOCUMENTS.text("gets-parent-type-name-from-coordinates-query"));

        var actual = verifyCoordinates(result, captured, false);

        assertThat(actual.toString()).isEqualTo(STANDARD.toString()).isEqualTo(coordinates("Foo", "Bar").toString());
    }

    @Test
    public void standardAndSystemCoordinatesHaveDifferentStringRepresentations() {
        var captured = new AtomicReference<FieldCoordinates>();
        var graphQL = coordinateGraphQL(true, captured);

        var result = graphQL.execute(DOCUMENTS.text("system-coordinates-have-no-parent-type-name-query"));

        var actual = verifyCoordinates(result, captured, true);

        assertThat(actual.toString()).isNotEqualTo(STANDARD.toString());
        assertThat(coordinates("Foo", actual.getFieldName()).toString()).isNotEqualTo(actual.toString());
    }

    @Test
    public void distinguishesSystemAndUserDataFetchers() {
        var schema = schema(DOCUMENTS.text("distinguishes-system-and-user-data-fetchers-schema"));
        var field = coordinates("Query", "field");
        DataFetcher<String> user = environment -> "user";
        DataFetcher<String> system = environment -> "system";
        var registry = GraphQLCodeRegistry.newCodeRegistry().dataFetcher(field, user).dataFetcher(SYSTEM, system).build();

        var graphQL = GraphQL.newGraphQL(schema.transform(builder -> builder.codeRegistry(registry))).build();
        var result = graphQL.execute(DOCUMENTS.text("distinguishes-system-and-user-data-fetchers-query"));

        assertSuccessfulData(result, Map.of("field", "user", "__typename", "system"));
        assertThat(registry.hasDataFetcher(field)).isTrue();
        assertThat(registry.hasDataFetcher(SYSTEM)).isTrue();
        assertThat(registry.getDataFetcher(field, schema.getQueryType().getField("field"))).isSameAs(user);
        assertThat(registry.getDataFetcher(SYSTEM, schema.getIntrospectionTypenameFieldDefinition())).isSameAs(system);
    }

    @Test
    public void registersSystemAndUserFetchersOnlyWhenAbsent() {
        var schema = schema(DOCUMENTS.text("distinguishes-system-and-user-data-fetchers-schema"));
        var field = coordinates("Query", "field");
        DataFetcher<String> user = environment -> "user";
        DataFetcher<String> system = environment -> "system";
        var initial = GraphQLCodeRegistry.newCodeRegistry()
                .dataFetcherIfAbsent(field, user)
                .dataFetcherIfAbsent(SYSTEM, system)
                .build();
        var updated = GraphQLCodeRegistry.newCodeRegistry(initial)
                .dataFetcherIfAbsent(field, environment -> "replacement user")
                .dataFetcherIfAbsent(SYSTEM, environment -> "replacement system")
                .build();

        var originalGraphQL = GraphQL.newGraphQL(schema.transform(builder -> builder.codeRegistry(initial))).build();
        var updatedGraphQL = GraphQL.newGraphQL(schema.transform(builder -> builder.codeRegistry(updated))).build();

        var originalResult = originalGraphQL.execute(DOCUMENTS.text("distinguishes-system-and-user-data-fetchers-query"));
        var updatedResult = updatedGraphQL.execute(DOCUMENTS.text("distinguishes-system-and-user-data-fetchers-query"));

        var expected = Map.of("field", "user", "__typename", "system");
        assertSuccessfulData(originalResult, expected);
        assertSuccessfulData(updatedResult, expected);
        assertThat(initial.getDataFetcher(field, schema.getQueryType().getField("field"))).isSameAs(user);
        assertThat(initial.getDataFetcher(SYSTEM, schema.getIntrospectionTypenameFieldDefinition())).isSameAs(system);
        assertThat(updated.getDataFetcher(field, schema.getQueryType().getField("field"))).isSameAs(user);
        assertThat(updated.getDataFetcher(SYSTEM, schema.getIntrospectionTypenameFieldDefinition())).isSameAs(system);
    }

    @Test
    public void getsFieldsByStandardAndSystemCoordinates() {
        var graphQL = StarWarsContractFixture.graphQL();
        var schema = graphQL.getGraphQLSchema();

        var result = graphQL.execute(DOCUMENTS.text("gets-fields-by-standard-and-system-coordinates-query"));

        assertSuccessfulData(result, Map.of("hero", Map.of("__typename", "Droid"), "__typename", "QueryType",
                "__type", Map.of("name", "Character"), "__schema", Map.of("queryType", Map.of("name", "QueryType"))));
        var hero = schema.getFieldDefinition(coordinates("QueryType", "hero"));
        assertThat(hero.getName()).isEqualTo("hero");
        assertThat(hero.getType()).isInstanceOf(GraphQLInterfaceType.class);
        assertThat(GraphQLTypeUtil.simplePrint(hero.getType())).isEqualTo("Character");
        assertThat(schema.getFieldDefinition(coordinates("X", "hero"))).isNull();
        assertThat(schema.getFieldDefinition(coordinates("QueryType", "X"))).isNull();
        assertThat(failureOf(() -> schema.getFieldDefinition(coordinates("Episode", "JEDI")))).isInstanceOf(AssertException.class);
        assertThat(schema.getFieldDefinition(systemCoordinates("__typename"))).isSameAs(schema.getIntrospectionTypenameFieldDefinition());
        assertThat(schema.getFieldDefinition(systemCoordinates("__type"))).isSameAs(schema.getIntrospectionTypeFieldDefinition());
        assertThat(schema.getFieldDefinition(systemCoordinates("__schema"))).isSameAs(schema.getIntrospectionSchemaFieldDefinition());
        assertThat(failureOf(() -> schema.getFieldDefinition(systemCoordinates("__junk")))).isInstanceOf(AssertException.class);
    }

    private static GraphQL coordinateGraphQL(boolean system, AtomicReference<FieldCoordinates> captured) {
        var schema = schema(DOCUMENTS.text("coordinate-graph-ql-schema"));
        DataFetcher<String> fetcher = environment -> {
            var field = environment.getFieldDefinition();
            captured.set(system ? systemCoordinates(field.getName())
                    : coordinates((GraphQLFieldsContainer) environment.getParentType(), field));
            return system ? "Foo" : "value";
        };
        var registry = GraphQLCodeRegistry.newCodeRegistry().dataFetcher(system ? SYSTEM : STANDARD, fetcher).build();
        return GraphQL.newGraphQL(schema.transform(builder -> builder.codeRegistry(registry))).build();
    }

    private static FieldCoordinates verifyCoordinates(ExecutionResult result, AtomicReference<FieldCoordinates> captured, boolean system) {
        assertSuccessfulData(result, system ? Map.of("__typename", "Foo") : Map.of("Bar", "value"));
        assertThat(captured.get()).isNotNull();
        return captured.get();
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(booleans = {false, true})
    public void registryFindsOperationFetchers(boolean useCoordinates) {
        var schema = schema(DOCUMENTS.text("registry-finds-operation-fetchers-schema"));
        DataFetcher<String> a = environment -> "A";
        DataFetcher<String> b = environment -> "B";
        DataFetcher<String> d = environment -> "D";
        DataFetcher<String> e = environment -> "E";
        var registryBuilder = GraphQLCodeRegistry.newCodeRegistry()
                .dataFetcher(coordinates("Parent1", "A"), a)
                .dataFetcher(coordinates("Parent2", "B"), b)
                .dataFetchers("Parent3", Map.of("fieldD", d, "fieldE", e));
        var duringBuild = List.of(
                dataFetcher(schema, useCoordinates, "Parent1", "A", registryBuilder::getDataFetcher, registryBuilder::getDataFetcher),
                dataFetcher(schema, useCoordinates, "Parent2", "B", registryBuilder::getDataFetcher, registryBuilder::getDataFetcher),
                dataFetcher(schema, useCoordinates, "Parent3", "fieldD", registryBuilder::getDataFetcher, registryBuilder::getDataFetcher),
                dataFetcher(schema, useCoordinates, "Parent3", "fieldE", registryBuilder::getDataFetcher, registryBuilder::getDataFetcher),
                dataFetcher(schema, useCoordinates, "Parent2", "A", registryBuilder::getDataFetcher, registryBuilder::getDataFetcher));
        var registry = registryBuilder.build();
        var graphQL = GraphQL.newGraphQL(schema.transform(builder -> builder.codeRegistry(registry))).build();
        var input = ExecutionInput.newExecutionInput(DOCUMENTS.text("registry-finds-operation-fetchers-query"))
                .root(Map.of("p1", Map.of(), "p2", Map.of("A", "fallback"), "p3", Map.of())).build();

        var result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("p1", Map.of("A", "A"), "p2", Map.of("A", "fallback", "B", "B"),
                "p3", Map.of("fieldD", "D", "fieldE", "E")));
        var defaultFetcher = SingletonPropertyDataFetcher.singleton();
        assertThat(duringBuild).containsExactly(a, b, d, e, defaultFetcher);
        assertThat(List.of(
                dataFetcher(schema, useCoordinates, "Parent1", "A", registry::getDataFetcher, registry::getDataFetcher),
                dataFetcher(schema, useCoordinates, "Parent2", "B", registry::getDataFetcher, registry::getDataFetcher),
                dataFetcher(schema, useCoordinates, "Parent3", "fieldD", registry::getDataFetcher, registry::getDataFetcher),
                dataFetcher(schema, useCoordinates, "Parent3", "fieldE", registry::getDataFetcher, registry::getDataFetcher),
                dataFetcher(schema, useCoordinates, "Parent2", "A", registry::getDataFetcher, registry::getDataFetcher)
        )).containsExactly(a, b, d, e, defaultFetcher);
    }

    private static DataFetcher<?> dataFetcher(GraphQLSchema schema, boolean useCoordinates, String typeName, String fieldName,
                                              BiFunction<FieldCoordinates, GraphQLFieldDefinition, DataFetcher<?>> byCoordinates,
                                              BiFunction<GraphQLObjectType, GraphQLFieldDefinition, DataFetcher<?>> byDefinition) {
        var type = schema.getObjectType(typeName);
        var field = type.getFieldDefinition(fieldName);
        return useCoordinates ? byCoordinates.apply(coordinates(typeName, fieldName), field) : byDefinition.apply(type, field);
    }

    private static GraphQLSchema schema(String sdl) {
        return new SchemaGenerator().makeExecutableSchema(new SchemaParser().parse(sdl), RuntimeWiring.MOCKED_WIRING);
    }

    private static @Nullable RuntimeException failureOf(Runnable action) {
        try {
            action.run();
            return null;
        } catch (RuntimeException failure) {
            return failure;
        }
    }
}
