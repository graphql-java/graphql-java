package graphql.contract.execution;

import graphql.ExecutionInput;
import graphql.GraphQL;
import graphql.Internal;
import graphql.contract.helper.ContractFixture;
import graphql.contract.helper.StarWarsContractFixture;
import graphql.schema.DataFetcher;
import graphql.schema.GraphQLCodeRegistry;
import graphql.schema.GraphQLInterfaceType;
import graphql.schema.GraphQLSchema;
import graphql.schema.GraphQLUnionType;
import graphql.schema.TypeResolver;
import graphql.schema.idl.RuntimeWiring;
import graphql.schema.idl.SchemaGenerator;
import graphql.schema.idl.SchemaParser;
import graphql.schema.impl.SchemaUtil;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static graphql.Scalars.GraphQLInt;
import static graphql.Scalars.GraphQLString;
import static graphql.contract.helper.ContractAssertions.assertSuccessfulData;
import static graphql.schema.FieldCoordinates.coordinates;
import static graphql.schema.GraphQLFieldDefinition.newFieldDefinition;
import static graphql.schema.GraphQLInterfaceType.newInterface;
import static graphql.schema.GraphQLObjectType.newObject;
import static org.assertj.core.api.Assertions.assertThat;

@Internal
public class TypeResolverExecutionContractTest {
    private static final ContractFixture DOCUMENTS = ContractFixture.read(
            "/graphql/contract/execution/type-resolver-execution-documents.yaml");
    @Test
    public void recordsResolversForEachInterfaceAndUnion() {
        var schema = new SchemaGenerator().makeExecutableSchema(new SchemaParser().parse(DOCUMENTS.text("records-resolvers-for-each-interface-and-union-schema")), RuntimeWiring.MOCKED_WIRING);
        var first = schema.<GraphQLInterfaceType>getTypeAs("First");
        var second = schema.<GraphQLInterfaceType>getTypeAs("Second");
        var third = schema.<GraphQLUnionType>getTypeAs("Third");
        TypeResolver firstResolver = environment -> environment.getSchema().getObjectType("A");
        TypeResolver secondResolver = environment -> environment.getSchema().getObjectType("B");
        TypeResolver unionResolver = environment -> environment.getSchema().getObjectType("C");
        var registryBuilder = GraphQLCodeRegistry.newCodeRegistry()
                .typeResolver(first, firstResolver)
                .typeResolver(second, secondResolver)
                .typeResolver(third, unionResolver);
        var firstDuringBuild = registryBuilder.getTypeResolver(first);
        var secondDuringBuild = registryBuilder.getTypeResolver(second);
        var unionDuringBuild = registryBuilder.getTypeResolver(third);
        var registry = registryBuilder.build();
        var graphQL = GraphQL.newGraphQL(schema.transform(builder -> builder.codeRegistry(registry))).build();
        var input = ExecutionInput.newExecutionInput(DOCUMENTS.text("records-resolvers-for-each-interface-and-union-query"))
                .root(Map.of("first", Map.of(), "second", Map.of(), "third", Map.of())).build();

        var result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("first", Map.of("__typename", "A"),
                "second", Map.of("__typename", "B"), "third", Map.of("__typename", "C")));
        assertThat(firstDuringBuild).isSameAs(firstResolver);
        assertThat(secondDuringBuild).isSameAs(secondResolver);
        assertThat(unionDuringBuild).isSameAs(unionResolver);
        assertThat(registry.getTypeResolver(first)).isSameAs(firstResolver);
        assertThat(registry.getTypeResolver(second)).isSameAs(secondResolver);
        assertThat(registry.getTypeResolver(third)).isSameAs(unionResolver);
    }

    @Test
    public void interfaceBuilderDeprecatedResolverStillResolvesConcreteValue() {
        var type = newInterface().name("TestInterfaceType")
                .description("description")
                .field(newFieldDefinition().name("NAME").type(GraphQLString))
                .field(newFieldDefinition().name("NAME").type(GraphQLInt))
                .typeResolver(environment -> environment.getSchema().getObjectType("Concrete"))
                .build();
        var concrete = newObject().name("Concrete").withInterface(type)
                .field(newFieldDefinition().name("NAME").type(GraphQLInt)).build();
        var query = newObject().name("Query")
                .field(newFieldDefinition().name("item").type(type)).build();
        var schema = GraphQLSchema.newSchema().query(query).additionalType(concrete).build();
        var graphQL = GraphQL.newGraphQL(schema).build();
        var input = ExecutionInput.newExecutionInput(DOCUMENTS.text("interface-builder-deprecated-resolver-still-resolves-concrete-value-query"))
                .root(Map.of("item", Map.of("NAME", 17))).build();

        var result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("item", Map.of("__typename", "Concrete", "NAME", 17)));
        assertThat(type.getName()).isEqualTo("TestInterfaceType");
        assertThat(type.getFieldDefinition("NAME").getType()).isSameAs(GraphQLInt);
    }

    @Test
    public void introspectionListsInterfaceImplementations() {
        var graphQL = StarWarsContractFixture.graphQL();
        var schema = graphQL.getGraphQLSchema();
        var type = schema.<GraphQLInterfaceType>getTypeAs("Character");

        var result = graphQL.execute(DOCUMENTS.text("introspection-lists-interface-implementations-query"));

        assertSuccessfulData(result, Map.of("__type", Map.of("possibleTypes", List.of(Map.of("name", "Droid"), Map.of("name", "Human")))));
        assertThat(schema.getImplementations(type)).containsExactly(schema.getObjectType("Droid"), schema.getObjectType("Human"));
    }

    @Test
    public void acceptsAResolvedImplementationAsAPossibleInterfaceType() {
        var original = StarWarsContractFixture.graphQL().getGraphQLSchema();
        DataFetcher<Map<String, Object>> hero = environment -> Map.of("name", "Luke");
        var registry = original.getCodeRegistry().transform(builder ->
                builder.dataFetcher(coordinates("QueryType", "hero"), hero));
        var schema = original.transform(builder -> builder.codeRegistry(registry));
        var graphQL = GraphQL.newGraphQL(schema).build();
        var type = schema.<GraphQLInterfaceType>getTypeAs("Character");

        var result = graphQL.execute(DOCUMENTS.text("accepts-a-resolved-implementation-as-a-possible-interface-type-query"));

        assertSuccessfulData(result, Map.of("hero", Map.of("__typename", "Human", "name", "Luke")));
        assertThat(schema.isPossibleType(type, schema.getObjectType("Human"))).isTrue();
    }

    @Test
    public void groupsSchemaTypesByTheInterfaceTheyImplement() {
        var graphQL = StarWarsContractFixture.graphQL();
        var schema = graphQL.getGraphQLSchema();

        var result = graphQL.execute(DOCUMENTS.text("groups-schema-types-by-the-interface-they-implement-query"));

        assertSuccessfulData(result, Map.of("__type", Map.of("possibleTypes", List.of(Map.of("name", "Droid"), Map.of("name", "Human"))),
                "hero", Map.of("__typename", "Droid")));
        assertThat(SchemaUtil.groupInterfaceImplementationsByName(schema.getAllTypesAsList()))
                .containsExactlyEntriesOf(Map.of("Character", List.of(schema.getObjectType("Droid"), schema.getObjectType("Human"))));
    }
}
