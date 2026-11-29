package graphql.contract.schema;

import graphql.Internal;
import graphql.contract.helper.SchemaVisitorFallback;
import graphql.schema.GraphQLArgument;
import graphql.schema.GraphQLEnumType;
import graphql.schema.GraphQLEnumValueDefinition;
import graphql.schema.GraphQLFieldDefinition;
import graphql.schema.GraphQLInputObjectField;
import graphql.schema.GraphQLInputObjectType;
import graphql.schema.GraphQLInterfaceType;
import graphql.schema.GraphQLList;
import graphql.schema.GraphQLNonNull;
import graphql.schema.GraphQLObjectType;
import graphql.schema.GraphQLSchemaElement;
import graphql.schema.GraphQLUnionType;
import graphql.util.DefaultTraverserContext;
import graphql.util.TraversalControl;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static graphql.Scalars.GraphQLString;
import static org.assertj.core.api.Assertions.assertThat;

@Internal
public class SchemaVisitorFallbackContractTest {

    @Test
    @DisplayName("visitGraphQLScalarType scalar type")
    public void case3302() {
        var node = GraphQLString;
        var visitor = new SchemaVisitorFallback();
        var context = DefaultTraverserContext.<GraphQLSchemaElement>dummy();

        var control = visitor.visitGraphQLScalarType(node, context);

        assertThat(control).isEqualTo(TraversalControl.QUIT);
        assertThat(visitor.getElement()).isSameAs(node);
        assertThat(visitor.getContext()).isSameAs(context);
    }

    @Test
    @DisplayName("visitGraphQLArgument scalar type")
    public void case3303() {
        var node = GraphQLArgument.newArgument().name("arg").type(GraphQLString).build();
        var visitor = new SchemaVisitorFallback();
        var context = DefaultTraverserContext.<GraphQLSchemaElement>dummy();

        var control = visitor.visitGraphQLArgument(node, context);

        assertThat(control).isEqualTo(TraversalControl.QUIT);
        assertThat(visitor.getElement()).isSameAs(node);
        assertThat(visitor.getContext()).isSameAs(context);
    }

    @Test
    @DisplayName("visitGraphQLInterfaceType scalar type")
    public void case3304() {
        var node = GraphQLInterfaceType.newInterface().name("Interface").build();
        var visitor = new SchemaVisitorFallback();
        var context = DefaultTraverserContext.<GraphQLSchemaElement>dummy();

        var control = visitor.visitGraphQLInterfaceType(node, context);

        assertThat(control).isEqualTo(TraversalControl.QUIT);
        assertThat(visitor.getElement()).isSameAs(node);
        assertThat(visitor.getContext()).isSameAs(context);
    }

    @Test
    @DisplayName("visitGraphQLEnumType scalar type")
    public void case3305() {
        var node = GraphQLEnumType.newEnum().name("Enum").value("VALUE").build();
        var visitor = new SchemaVisitorFallback();
        var context = DefaultTraverserContext.<GraphQLSchemaElement>dummy();

        var control = visitor.visitGraphQLEnumType(node, context);

        assertThat(control).isEqualTo(TraversalControl.QUIT);
        assertThat(visitor.getElement()).isSameAs(node);
        assertThat(visitor.getContext()).isSameAs(context);
    }

    @Test
    @DisplayName("visitGraphQLEnumValueDefinition scalar type")
    public void case3306() {
        var node = GraphQLEnumValueDefinition.newEnumValueDefinition().name("VALUE").build();
        var visitor = new SchemaVisitorFallback();
        var context = DefaultTraverserContext.<GraphQLSchemaElement>dummy();

        var control = visitor.visitGraphQLEnumValueDefinition(node, context);

        assertThat(control).isEqualTo(TraversalControl.QUIT);
        assertThat(visitor.getElement()).isSameAs(node);
        assertThat(visitor.getContext()).isSameAs(context);
    }

    @Test
    @DisplayName("visitGraphQLFieldDefinition scalar type")
    public void case3307() {
        var node = GraphQLFieldDefinition.newFieldDefinition().name("field").type(GraphQLString).build();
        var visitor = new SchemaVisitorFallback();
        var context = DefaultTraverserContext.<GraphQLSchemaElement>dummy();

        var control = visitor.visitGraphQLFieldDefinition(node, context);

        assertThat(control).isEqualTo(TraversalControl.QUIT);
        assertThat(visitor.getElement()).isSameAs(node);
        assertThat(visitor.getContext()).isSameAs(context);
    }

    @Test
    @DisplayName("visitGraphQLInputObjectField scalar type")
    public void case3308() {
        var node = GraphQLInputObjectField.newInputObjectField().name("field").type(GraphQLString).build();
        var visitor = new SchemaVisitorFallback();
        var context = DefaultTraverserContext.<GraphQLSchemaElement>dummy();

        var control = visitor.visitGraphQLInputObjectField(node, context);

        assertThat(control).isEqualTo(TraversalControl.QUIT);
        assertThat(visitor.getElement()).isSameAs(node);
        assertThat(visitor.getContext()).isSameAs(context);
    }

    @Test
    @DisplayName("visitGraphQLInputObjectType scalar type")
    public void case3309() {
        var node = GraphQLInputObjectType.newInputObject().name("Input").build();
        var visitor = new SchemaVisitorFallback();
        var context = DefaultTraverserContext.<GraphQLSchemaElement>dummy();

        var control = visitor.visitGraphQLInputObjectType(node, context);

        assertThat(control).isEqualTo(TraversalControl.QUIT);
        assertThat(visitor.getElement()).isSameAs(node);
        assertThat(visitor.getContext()).isSameAs(context);
    }

    @Test
    @DisplayName("visitGraphQLList scalar type")
    public void case3310() {
        var node = GraphQLList.list(GraphQLString);
        var visitor = new SchemaVisitorFallback();
        var context = DefaultTraverserContext.<GraphQLSchemaElement>dummy();

        var control = visitor.visitGraphQLList(node, context);

        assertThat(control).isEqualTo(TraversalControl.QUIT);
        assertThat(visitor.getElement()).isSameAs(node);
        assertThat(visitor.getContext()).isSameAs(context);
    }

    @Test
    @DisplayName("visitGraphQLNonNull scalar type")
    public void case3311() {
        var node = GraphQLNonNull.nonNull(GraphQLString);
        var visitor = new SchemaVisitorFallback();
        var context = DefaultTraverserContext.<GraphQLSchemaElement>dummy();

        var control = visitor.visitGraphQLNonNull(node, context);

        assertThat(control).isEqualTo(TraversalControl.QUIT);
        assertThat(visitor.getElement()).isSameAs(node);
        assertThat(visitor.getContext()).isSameAs(context);
    }

    @Test
    @DisplayName("visitGraphQLObjectType scalar type")
    public void case3312() {
        var node = GraphQLObjectType.newObject().name("Object").build();
        var visitor = new SchemaVisitorFallback();
        var context = DefaultTraverserContext.<GraphQLSchemaElement>dummy();

        var control = visitor.visitGraphQLObjectType(node, context);

        assertThat(control).isEqualTo(TraversalControl.QUIT);
        assertThat(visitor.getElement()).isSameAs(node);
        assertThat(visitor.getContext()).isSameAs(context);
    }

    @Test
    @DisplayName("visitGraphQLUnionType scalar type")
    public void case3314() {
        var node = GraphQLUnionType.newUnionType().name("Union").possibleType(GraphQLObjectType.newObject().name("Object").build()).build();
        var visitor = new SchemaVisitorFallback();
        var context = DefaultTraverserContext.<GraphQLSchemaElement>dummy();

        var control = visitor.visitGraphQLUnionType(node, context);

        assertThat(control).isEqualTo(TraversalControl.QUIT);
        assertThat(visitor.getElement()).isSameAs(node);
        assertThat(visitor.getContext()).isSameAs(context);
    }
}
