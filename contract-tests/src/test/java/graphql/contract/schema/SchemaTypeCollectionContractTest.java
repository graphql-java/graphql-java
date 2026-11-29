package graphql.contract.schema;

import graphql.DirectivesUtil;
import graphql.Internal;
import graphql.contract.helper.SchemaNodeEditor;
import graphql.contract.helper.TypeCollectionFixture;
import graphql.schema.GraphQLCodeRegistry;
import graphql.schema.GraphQLInterfaceType;
import graphql.schema.GraphQLObjectType;
import graphql.schema.GraphQLSchema;
import graphql.schema.GraphQLTypeReference;
import graphql.schema.GraphQLUnionType;
import graphql.schema.SchemaTransformer;
import graphql.util.TraversalControl;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static graphql.Scalars.GraphQLString;
import static graphql.schema.GraphQLFieldDefinition.newFieldDefinition;
import static graphql.schema.GraphQLInterfaceType.newInterface;
import static graphql.schema.GraphQLObjectType.newObject;
import static graphql.schema.GraphQLSchema.newSchema;
import static graphql.schema.GraphQLTypeReference.typeRef;
import static graphql.util.TreeTransformerUtil.deleteNode;
import static org.assertj.core.api.Assertions.assertThat;

@Internal
public class SchemaTypeCollectionContractTest {
    @Test
    @DisplayName("all references are replaced")
    public void case4009() {
        var schema = TypeCollectionFixture.SCHEMA_WITH_REFERENCES;
        var cacheEnabled = schema.getDirective("cache").getArgument("enabled");
        var appliedCacheEnabled = schema.getSchemaAppliedDirective("cache").getArgument("enabled");

        assertResolvedReferences(schema);
        assertThat(cacheEnabled.getType()).isNotInstanceOf(GraphQLTypeReference.class);
        assertThat(appliedCacheEnabled.getType()).isNotInstanceOf(GraphQLTypeReference.class);
    }

    @Test
    @DisplayName("all references are replaced with deprecated directiveWithArg")
    public void case4010() {
        var schema = TypeCollectionFixture.SCHEMA_WITH_REFERENCES;
        var cacheEnabled = DirectivesUtil.directiveWithArg(schema.getDirectives(), "cache", "enabled").orElseThrow();

        assertResolvedReferences(schema);
        assertThat(cacheEnabled.getType()).isNotInstanceOf(GraphQLTypeReference.class);
    }

    @Test
    @DisplayName("can rebuild schema after removing root type that made an implemented interface reachable")
    public void case4011() {
        var schema = schemaWithObjectImplementingInterfaceThroughTypeReference();
        var node = schema.getType("Node");

        var rebuilt = newSchema(schema).mutation((GraphQLObjectType) null).build();

        assertThat(rebuilt.getMutationType()).isNull();
        assertThat(rebuilt.getType("Node")).isSameAs(node);
        assertThat(rebuilt.getObjectType("Person").getInterfaces()).containsExactly((GraphQLInterfaceType) node);
    }

    @Test
    @DisplayName("can transform schema after deleting root type that made an implemented interface reachable")
    public void case4012() {
        var schema = schemaWithObjectImplementingInterfaceThroughTypeReference();
        var node = schema.getType("Node");
        var visitor = new SchemaNodeEditor().object((object, context) -> object.getName().equals("Mutation")
                ? deleteNode(context) : TraversalControl.CONTINUE);

        var transformed = SchemaTransformer.transformSchemaWithDeletes(schema, visitor);

        assertThat(transformed.getMutationType()).isNull();
        assertThat(transformed.getType("Node")).isSameAs(node);
        assertThat(transformed.getObjectType("Person").getInterfaces()).containsExactly((GraphQLInterfaceType) node);
    }

    @Test
    @DisplayName("can rebuild schema after removing root type that made a union member reachable")
    public void case4013() {
        var schema = schemaWithUnionMemberThroughTypeReference();
        var cat = schema.getObjectType("Cat");

        var rebuilt = newSchema(schema).mutation((GraphQLObjectType) null).build();

        assertThat(rebuilt.getMutationType()).isNull();
        assertThat(rebuilt.getType("Cat")).isSameAs(cat);
        assertThat(rebuilt.<GraphQLUnionType>getTypeAs("Pet").getTypes()).containsExactly(cat);
    }

    @Test
    @DisplayName("can rebuild schema after removing root type that made an interface implemented by another interface reachable")
    public void case4014() {
        var schema = schemaWithInterfaceImplementingInterfaceThroughTypeReference();
        var node = schema.<GraphQLInterfaceType>getTypeAs("Node");

        var rebuilt = newSchema(schema).mutation((GraphQLObjectType) null).build();

        assertThat(rebuilt.getMutationType()).isNull();
        assertThat(rebuilt.getType("Node")).isSameAs(node);
        assertThat(rebuilt.<GraphQLInterfaceType>getTypeAs("NamedNode").getInterfaces()).containsExactly(node);
    }

    private static void assertResolvedReferences(GraphQLSchema schema) {
        var pet = schema.<GraphQLUnionType>getTypeAs("Pet");
        var person = schema.getObjectType("Person");
        assertThat(schema.getAllTypesAsList()).noneMatch(GraphQLTypeReference.class::isInstance);
        assertThat(pet.getTypes()).noneMatch(GraphQLTypeReference.class::isInstance);
        assertThat(person.getInterfaces()).noneMatch(GraphQLTypeReference.class::isInstance);
    }

    private static GraphQLSchema schemaWithObjectImplementingInterfaceThroughTypeReference() {
        var node = newInterface()
                .name("Node")
                .field(newFieldDefinition().name("id").type(GraphQLString))
                .build();
        var person = newObject()
                .name("Person")
                .withInterface(typeRef("Node"))
                .field(newFieldDefinition().name("id").type(GraphQLString))
                .build();
        var query = newObject()
                .name("Query")
                .field(newFieldDefinition().name("person").type(person))
                .build();
        var mutation = newObject()
                .name("Mutation")
                .field(newFieldDefinition().name("node").type(node))
                .build();
        var codeRegistry = GraphQLCodeRegistry.newCodeRegistry()
                .typeResolver(node, environment -> person)
                .build();
        return newSchema()
                .query(query)
                .mutation(mutation)
                .codeRegistry(codeRegistry)
                .build();
    }

    private static GraphQLSchema schemaWithUnionMemberThroughTypeReference() {
        var cat = newObject()
                .name("Cat")
                .field(newFieldDefinition().name("name").type(GraphQLString))
                .build();
        var pet = GraphQLUnionType.newUnionType()
                .name("Pet")
                .possibleType(typeRef("Cat"))
                .build();
        var query = newObject()
                .name("Query")
                .field(newFieldDefinition().name("pet").type(pet))
                .build();
        var mutation = newObject()
                .name("Mutation")
                .field(newFieldDefinition().name("cat").type(cat))
                .build();
        var codeRegistry = GraphQLCodeRegistry.newCodeRegistry()
                .typeResolver(pet, environment -> cat)
                .build();
        return newSchema()
                .query(query)
                .mutation(mutation)
                .codeRegistry(codeRegistry)
                .build();
    }

    private static GraphQLSchema schemaWithInterfaceImplementingInterfaceThroughTypeReference() {
        var node = newInterface()
                .name("Node")
                .field(newFieldDefinition().name("id").type(GraphQLString))
                .build();
        var namedNode = newInterface()
                .name("NamedNode")
                .withInterface(typeRef("Node"))
                .field(newFieldDefinition().name("id").type(GraphQLString))
                .field(newFieldDefinition().name("name").type(GraphQLString))
                .build();
        var query = newObject()
                .name("Query")
                .field(newFieldDefinition().name("node").type(namedNode))
                .build();
        var mutation = newObject()
                .name("Mutation")
                .field(newFieldDefinition().name("node").type(node))
                .build();
        var codeRegistry = GraphQLCodeRegistry.newCodeRegistry()
                .typeResolver(node, environment -> null)
                .typeResolver(namedNode, environment -> null)
                .build();
        return newSchema()
                .query(query)
                .mutation(mutation)
                .codeRegistry(codeRegistry)
                .build();
    }
}
