package graphql.contract.schema;

import graphql.Internal;
import graphql.contract.helper.ContractFixture;
import graphql.schema.GraphQLCodeRegistry;
import graphql.schema.GraphQLInterfaceType;
import graphql.schema.GraphQLSchema;
import graphql.schema.GraphQLTypeReference;
import graphql.schema.idl.RuntimeWiring;
import graphql.schema.idl.SchemaGenerator;
import graphql.schema.idl.SchemaParser;
import graphql.schema.idl.SchemaPrinter;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static graphql.Scalars.GraphQLString;
import static graphql.schema.GraphQLArgument.newArgument;
import static graphql.schema.GraphQLFieldDefinition.newFieldDefinition;
import static graphql.schema.GraphQLInterfaceType.newInterface;
import static graphql.schema.GraphQLObjectType.newObject;
import static org.assertj.core.api.Assertions.assertThat;

@Internal
public class SchemaInterfaceImplementationContractTest {
    private static final ContractFixture DOCUMENTS = ContractFixture.read(
            "/graphql/contract/schema/schema-interface-implementation-documents.yaml");
    @Test
    @DisplayName("Simple interface implementing interface")
    public void case268() {
        var schema = parseSchema(DOCUMENTS.text("case268-schema"));

        assertThat(schema.getQueryType()).isNotNull();
    }

    @Test
    @DisplayName("Transitively implemented interfaces defined in implementing interface")
    public void case270() {
        var schema = parseSchema(DOCUMENTS.text("case270-schema"));

        assertThat(schema.getQueryType()).isNotNull();
    }

    @Test
    @DisplayName("Transitively implemented interfaces defined in implementing type")
    public void case271() {
        var schema = parseSchema(DOCUMENTS.text("case271-schema"));

        assertThat(schema.getQueryType()).isNotNull();
    }

    @Test
    @DisplayName("When interface extension implements interface and declares required field, then parsing is successful")
    public void case275() {
        var schema = parseSchema(DOCUMENTS.text("case275-schema"));

        assertThat(schema.getQueryType()).isNotNull();
    }

    @Test
    @DisplayName("When object extension implements all transitive interfaces, then parsing is successful")
    public void case277() {
        var schema = parseSchema(DOCUMENTS.text("case277-schema"));

        assertThat(schema.getQueryType()).isNotNull();
    }

    @Test
    @DisplayName("When interface extension implements all transitive interfaces, then parsing is successful")
    public void case279() {
        var schema = parseSchema(DOCUMENTS.text("case279-schema"));

        assertThat(schema.getQueryType()).isNotNull();
    }

    @Test
    @DisplayName("When interface implements transitive interface declared in extension, then parsing succeeds")
    public void case283() {
        var schema = parseSchema(DOCUMENTS.text("case283-schema"));

        assertThat(schema.getQueryType()).isNotNull();
    }

    @Test
    @DisplayName("When field required by new extension implementation is declared in original interface type, then parsing succeeds")
    public void case284() {
        var schema = parseSchema(DOCUMENTS.text("case284-schema"));

        assertThat(schema.getQueryType()).isNotNull();
    }

    @Test
    @DisplayName("When type declares interface and extension declares required field, then parsing succeeds")
    public void case285() {
        var schema = parseSchema(DOCUMENTS.text("case285-schema"));

        assertThat(schema.getQueryType()).isNotNull();
    }

    @Test
    @DisplayName("When interface implements interface and redefines nullable field as non-null, then parsing succeeds")
    public void case290() {
        var schema = parseSchema(DOCUMENTS.text("case290-schema"));

        assertThat(schema.getQueryType()).isNotNull();
    }

    @Test
    @DisplayName("When interface extension implements interface and redefines nullable field as non-null, then parsing succeeds")
    public void case291() {
        var schema = parseSchema(DOCUMENTS.text("case291-schema"));

        assertThat(schema.getQueryType()).isNotNull();
    }

    @Test
    @DisplayName("interface type has a reference to implemented interfaces")
    public void case298() {
        var schema = parseSchema(DOCUMENTS.text("case298-schema"));
        var resourceType = (GraphQLInterfaceType) schema.getType("Resource");

        assertThat(resourceType.getInterfaces()).hasSize(1);
        assertThat(resourceType.getInterfaces().get(0)).isInstanceOf(GraphQLInterfaceType.class);
        assertThat(resourceType.getInterfaces().get(0).getName()).isEqualTo("Node");
    }

    @Test
    @DisplayName("GraphQLInterfaceType can can implement interfaces")
    public void case299() {
        var node1Type = newInterface()
                .name("Node1")
                .field(newFieldDefinition().name("id1").type(GraphQLString).build())
                .build();
        var node2Type = newInterface()
                .name("Node2")
                .field(newFieldDefinition().name("id2").type(GraphQLString).build())
                .build();
        var resource = newInterface()
                .name("Resource")
                .field(newFieldDefinition().name("id1").type(GraphQLString).build())
                .field(newFieldDefinition().name("id2").type(GraphQLString).build())
                .withInterface(GraphQLTypeReference.typeRef("Node1"))
                .withInterface(node2Type)
                .build();
        var image = newObject()
                .name("Image")
                .field(newFieldDefinition().name("id1").type(GraphQLString).build())
                .field(newFieldDefinition().name("id2").type(GraphQLString).build())
                .withInterface(resource)
                .withInterface(node1Type)
                .withInterface(node2Type)
                .build();
        var query = newObject()
                .name("Query")
                .field(newFieldDefinition().name("image").type(image).build())
                .build();
        var codeRegistry = GraphQLCodeRegistry.newCodeRegistry()
                .typeResolver(node1Type, environment -> null)
                .typeResolver(node2Type, environment -> null)
                .typeResolver(resource, environment -> null)
                .build();
        var schema = GraphQLSchema.newSchema()
                .codeRegistry(codeRegistry)
                .query(query)
                .additionalType(node1Type)
                .build();
        var printedSchema = new SchemaPrinter().print(schema);
        assertThat(printedSchema).contains(DOCUMENTS.text("case299-schema"));
    }

    @Test
    @DisplayName("When programmatically created interface implement interface correctly, then creation succeeds")
    public void case301() {
        var interface1 = newInterface()
                .name("Interface1")
                .field(
                        newFieldDefinition().name("field1").type(GraphQLString)
                                .argument(newArgument().name("arg1").type(GraphQLString))
                )
                .field(newFieldDefinition().name("field2").type(GraphQLString))
                .field(
                        newFieldDefinition().name("field3").type(GraphQLString)
                                .argument(newArgument().name("arg3").type(GraphQLString))
                )
                .field(newFieldDefinition().name("field4").type(GraphQLString))
                .build();
        var interface2 = newInterface()
                .name("Interface2")
                .field(
                        newFieldDefinition().name("field1").type(GraphQLString)
                                .argument(newArgument().name("arg1").type(GraphQLString))
                )
                .field(newFieldDefinition().name("field2").type(GraphQLString))
                .field(
                        newFieldDefinition().name("field3").type(GraphQLString)
                                .argument(newArgument().name("arg3").type(GraphQLString))
                )
                .field(newFieldDefinition().name("field4").type(GraphQLString))
                .withInterface(interface1)
                .build();
        var query = newObject()
                .name("Query")
                .field(newFieldDefinition().name("interface2").type(interface2).build())
                .build();
        var codeRegistry = GraphQLCodeRegistry.newCodeRegistry()
                .typeResolver(interface1, environment -> null)
                .typeResolver(interface2, environment -> null)
                .build();
        assertThat(GraphQLSchema.newSchema()
                .codeRegistry(codeRegistry)
                .query(query)
                .build()).isNotNull();
    }

    @Test
    @DisplayName("When programmatically created type implement all transitive interfaces, then creation succeeds")
    public void case303() {
        var interface1 = newInterface()
                .name("Interface1")
                .field(newFieldDefinition().name("field1").type(GraphQLString))
                .build();
        var interface2 = newInterface()
                .name("Interface2")
                .field(newFieldDefinition().name("field1").type(GraphQLString))
                .field(newFieldDefinition().name("field2").type(GraphQLString))
                .withInterface(interface1)
                .build();
        var type = newObject()
                .name("Type")
                .field(newFieldDefinition().name("field1").type(GraphQLString))
                .field(newFieldDefinition().name("field2").type(GraphQLString))
                .withInterface(interface1)
                .withInterface(interface2)
                .build();
        var query = newObject()
                .name("Query")
                .field(newFieldDefinition().name("find").type(type).build())
                .build();
        var codeRegistry = GraphQLCodeRegistry.newCodeRegistry()
                .typeResolver(interface1, environment -> null)
                .typeResolver(interface2, environment -> null)
                .build();
        assertThat(GraphQLSchema.newSchema()
                .codeRegistry(codeRegistry)
                .query(query)
                .build()).isNotNull();
    }

    private static GraphQLSchema parseSchema(String sdl) {
        return new SchemaGenerator().makeExecutableSchema(new SchemaParser().parse(sdl), RuntimeWiring.MOCKED_WIRING);
    }
}
