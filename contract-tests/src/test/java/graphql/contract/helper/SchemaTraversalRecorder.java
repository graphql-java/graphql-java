package graphql.contract.helper;

import graphql.Internal;
import graphql.schema.GraphQLAppliedDirective;
import graphql.schema.GraphQLAppliedDirectiveArgument;
import graphql.schema.GraphQLArgument;
import graphql.schema.GraphQLDirective;
import graphql.schema.GraphQLEnumType;
import graphql.schema.GraphQLEnumValueDefinition;
import graphql.schema.GraphQLFieldDefinition;
import graphql.schema.GraphQLInputObjectField;
import graphql.schema.GraphQLInputObjectType;
import graphql.schema.GraphQLInterfaceType;
import graphql.schema.GraphQLList;
import graphql.schema.GraphQLNonNull;
import graphql.schema.GraphQLObjectType;
import graphql.schema.GraphQLScalarType;
import graphql.schema.GraphQLSchemaElement;
import graphql.schema.GraphQLTypeReference;
import graphql.schema.GraphQLTypeUtil;
import graphql.schema.GraphQLTypeVisitorStub;
import graphql.schema.GraphQLUnionType;
import graphql.util.TraversalControl;
import graphql.util.TraverserContext;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

@Internal
public final class SchemaTraversalRecorder extends GraphQLTypeVisitorStub {
    private final List<String> visits = new ArrayList<>();
    private final @Nullable String exitField;

    public SchemaTraversalRecorder() {
        this(null);
    }

    public SchemaTraversalRecorder(@Nullable String exitField) {
        this.exitField = exitField;
    }

    public List<String> getVisits() {
        return List.copyOf(visits);
    }

    @Override
    public TraversalControl visitGraphQLType(GraphQLSchemaElement node, TraverserContext<GraphQLSchemaElement> context) {
        visits.add("fallback: " + GraphQLTypeUtil.simplePrint(node));
        return super.visitGraphQLType(node, context);
    }

    @Override
    public TraversalControl visitGraphQLArgument(GraphQLArgument node, TraverserContext<GraphQLSchemaElement> context) {
        visits.add("argument: " + node.getName());
        return super.visitGraphQLArgument(node, context);
    }

    @Override
    public TraversalControl visitGraphQLScalarType(GraphQLScalarType node, TraverserContext<GraphQLSchemaElement> context) {
        visits.add("scalar: " + node.getName());
        return super.visitGraphQLScalarType(node, context);
    }

    @Override
    public TraversalControl visitGraphQLAppliedDirective(GraphQLAppliedDirective node, TraverserContext<GraphQLSchemaElement> context) {
        visits.add("appliedDirective: " + node.getName());
        return super.visitGraphQLAppliedDirective(node, context);
    }

    @Override
    public TraversalControl visitGraphQLAppliedDirectiveArgument(GraphQLAppliedDirectiveArgument node, TraverserContext<GraphQLSchemaElement> context) {
        visits.add("appliedArgument: " + node.getName());
        return super.visitGraphQLAppliedDirectiveArgument(node, context);
    }

    @Override
    public TraversalControl visitGraphQLEnumType(GraphQLEnumType node, TraverserContext<GraphQLSchemaElement> context) {
        visits.add("enum: " + node.getName());
        return super.visitGraphQLEnumType(node, context);
    }

    @Override
    public TraversalControl visitGraphQLEnumValueDefinition(GraphQLEnumValueDefinition node, TraverserContext<GraphQLSchemaElement> context) {
        visits.add("enum value: " + node.getName());
        return super.visitGraphQLEnumValueDefinition(node, context);
    }

    @Override
    public TraversalControl visitGraphQLFieldDefinition(GraphQLFieldDefinition node, TraverserContext<GraphQLSchemaElement> context) {
        visits.add("field: " + node.getName());
        var control = super.visitGraphQLFieldDefinition(node, context);
        return node.getName().equals(exitField) ? TraversalControl.QUIT : control;
    }

    @Override
    public TraversalControl visitGraphQLDirective(GraphQLDirective node, TraverserContext<GraphQLSchemaElement> context) {
        visits.add("directive: " + node.getName());
        return super.visitGraphQLDirective(node, context);
    }

    @Override
    public TraversalControl visitGraphQLInputObjectField(GraphQLInputObjectField node, TraverserContext<GraphQLSchemaElement> context) {
        visits.add("input object field: " + node.getName());
        return super.visitGraphQLInputObjectField(node, context);
    }

    @Override
    public TraversalControl visitGraphQLInputObjectType(GraphQLInputObjectType node, TraverserContext<GraphQLSchemaElement> context) {
        visits.add("input object: " + node.getName());
        return super.visitGraphQLInputObjectType(node, context);
    }

    @Override
    public TraversalControl visitGraphQLInterfaceType(GraphQLInterfaceType node, TraverserContext<GraphQLSchemaElement> context) {
        visits.add("interface: " + node.getName());
        return super.visitGraphQLInterfaceType(node, context);
    }

    @Override
    public TraversalControl visitGraphQLList(GraphQLList node, TraverserContext<GraphQLSchemaElement> context) {
        visits.add("list: " + GraphQLTypeUtil.simplePrint(node.getWrappedType()));
        return super.visitGraphQLList(node, context);
    }

    @Override
    public TraversalControl visitGraphQLNonNull(GraphQLNonNull node, TraverserContext<GraphQLSchemaElement> context) {
        visits.add("nonNull: " + GraphQLTypeUtil.simplePrint(node.getWrappedType()));
        return super.visitGraphQLNonNull(node, context);
    }

    @Override
    public TraversalControl visitGraphQLObjectType(GraphQLObjectType node, TraverserContext<GraphQLSchemaElement> context) {
        visits.add("object: " + node.getName());
        return super.visitGraphQLObjectType(node, context);
    }

    @Override
    public TraversalControl visitGraphQLTypeReference(GraphQLTypeReference node, TraverserContext<GraphQLSchemaElement> context) {
        visits.add("reference: " + node.getName());
        return super.visitGraphQLTypeReference(node, context);
    }

    @Override
    public TraversalControl visitGraphQLUnionType(GraphQLUnionType node, TraverserContext<GraphQLSchemaElement> context) {
        visits.add("union: " + node.getName());
        return super.visitGraphQLUnionType(node, context);
    }
}
