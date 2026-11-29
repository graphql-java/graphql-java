package graphql.contract.helper;

import graphql.Internal;
import graphql.schema.GraphQLAppliedDirectiveArgument;
import graphql.schema.GraphQLDirective;
import graphql.schema.GraphQLFieldDefinition;
import graphql.schema.GraphQLInputObjectField;
import graphql.schema.GraphQLInputObjectType;
import graphql.schema.GraphQLObjectType;
import graphql.schema.GraphQLScalarType;
import graphql.schema.GraphQLSchemaElement;
import graphql.schema.GraphQLTypeReference;
import graphql.schema.GraphQLTypeVisitorStub;
import graphql.util.TraversalControl;
import graphql.util.TraverserContext;

import java.util.function.BiFunction;

@Internal
public final class SchemaNodeEditor extends GraphQLTypeVisitorStub {
    private BiFunction<GraphQLFieldDefinition, TraverserContext<GraphQLSchemaElement>, TraversalControl> field = (node, context) -> TraversalControl.CONTINUE;
    private BiFunction<GraphQLObjectType, TraverserContext<GraphQLSchemaElement>, TraversalControl> object = (node, context) -> TraversalControl.CONTINUE;
    private BiFunction<GraphQLTypeReference, TraverserContext<GraphQLSchemaElement>, TraversalControl> reference = (node, context) -> TraversalControl.CONTINUE;
    private BiFunction<GraphQLDirective, TraverserContext<GraphQLSchemaElement>, TraversalControl> directive = (node, context) -> TraversalControl.CONTINUE;
    private BiFunction<GraphQLAppliedDirectiveArgument, TraverserContext<GraphQLSchemaElement>, TraversalControl> appliedArgument = (node, context) -> TraversalControl.CONTINUE;
    private BiFunction<GraphQLScalarType, TraverserContext<GraphQLSchemaElement>, TraversalControl> scalar = (node, context) -> TraversalControl.CONTINUE;
    private BiFunction<GraphQLInputObjectType, TraverserContext<GraphQLSchemaElement>, TraversalControl> input = (node, context) -> TraversalControl.CONTINUE;
    private BiFunction<GraphQLInputObjectField, TraverserContext<GraphQLSchemaElement>, TraversalControl> inputField = (node, context) -> TraversalControl.CONTINUE;

    public SchemaNodeEditor field(BiFunction<GraphQLFieldDefinition, TraverserContext<GraphQLSchemaElement>, TraversalControl> callback) {
        field = callback;
        return this;
    }

    @Override
    public TraversalControl visitGraphQLFieldDefinition(GraphQLFieldDefinition node, TraverserContext<GraphQLSchemaElement> context) {
        return field.apply(node, context);
    }

    public SchemaNodeEditor object(BiFunction<GraphQLObjectType, TraverserContext<GraphQLSchemaElement>, TraversalControl> callback) {
        object = callback;
        return this;
    }

    @Override
    public TraversalControl visitGraphQLObjectType(GraphQLObjectType node, TraverserContext<GraphQLSchemaElement> context) {
        return object.apply(node, context);
    }

    public SchemaNodeEditor reference(BiFunction<GraphQLTypeReference, TraverserContext<GraphQLSchemaElement>, TraversalControl> callback) {
        reference = callback;
        return this;
    }

    @Override
    public TraversalControl visitGraphQLTypeReference(GraphQLTypeReference node, TraverserContext<GraphQLSchemaElement> context) {
        return reference.apply(node, context);
    }

    public SchemaNodeEditor directive(BiFunction<GraphQLDirective, TraverserContext<GraphQLSchemaElement>, TraversalControl> callback) {
        directive = callback;
        return this;
    }

    @Override
    public TraversalControl visitGraphQLDirective(GraphQLDirective node, TraverserContext<GraphQLSchemaElement> context) {
        return directive.apply(node, context);
    }

    public SchemaNodeEditor appliedArgument(BiFunction<GraphQLAppliedDirectiveArgument, TraverserContext<GraphQLSchemaElement>, TraversalControl> callback) {
        appliedArgument = callback;
        return this;
    }

    @Override
    public TraversalControl visitGraphQLAppliedDirectiveArgument(GraphQLAppliedDirectiveArgument node, TraverserContext<GraphQLSchemaElement> context) {
        return appliedArgument.apply(node, context);
    }

    public SchemaNodeEditor scalar(BiFunction<GraphQLScalarType, TraverserContext<GraphQLSchemaElement>, TraversalControl> callback) {
        scalar = callback;
        return this;
    }

    @Override
    public TraversalControl visitGraphQLScalarType(GraphQLScalarType node, TraverserContext<GraphQLSchemaElement> context) {
        return scalar.apply(node, context);
    }

    public SchemaNodeEditor input(BiFunction<GraphQLInputObjectType, TraverserContext<GraphQLSchemaElement>, TraversalControl> callback) {
        input = callback;
        return this;
    }

    @Override
    public TraversalControl visitGraphQLInputObjectType(GraphQLInputObjectType node, TraverserContext<GraphQLSchemaElement> context) {
        return input.apply(node, context);
    }

    public SchemaNodeEditor inputField(BiFunction<GraphQLInputObjectField, TraverserContext<GraphQLSchemaElement>, TraversalControl> callback) {
        inputField = callback;
        return this;
    }

    @Override
    public TraversalControl visitGraphQLInputObjectField(GraphQLInputObjectField node, TraverserContext<GraphQLSchemaElement> context) {
        return inputField.apply(node, context);
    }
}
