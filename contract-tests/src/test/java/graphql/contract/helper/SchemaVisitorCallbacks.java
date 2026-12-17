package graphql.contract.helper;

import graphql.Internal;
import graphql.schema.GraphQLObjectType;
import graphql.schema.GraphQLSchemaElement;
import graphql.schema.visitor.GraphQLSchemaTraversalControl;
import graphql.schema.visitor.GraphQLSchemaVisitor;

import java.util.function.BiFunction;

@Internal
public final class SchemaVisitorCallbacks implements GraphQLSchemaVisitor {
    private BiFunction<GraphQLSchemaElement, SchemaElementVisitorEnvironment, GraphQLSchemaTraversalControl> elementCallback =
            (element, environment) -> environment.ok();
    private BiFunction<GraphQLObjectType, ObjectVisitorEnvironment, GraphQLSchemaTraversalControl> objectCallback =
            (element, environment) -> environment.ok();

    public SchemaVisitorCallbacks element(BiFunction<GraphQLSchemaElement, SchemaElementVisitorEnvironment, GraphQLSchemaTraversalControl> callback) {
        this.elementCallback = callback;
        return this;
    }

    public SchemaVisitorCallbacks object(BiFunction<GraphQLObjectType, ObjectVisitorEnvironment, GraphQLSchemaTraversalControl> callback) {
        this.objectCallback = callback;
        return this;
    }

    @Override
    public GraphQLSchemaTraversalControl visitSchemaElement(GraphQLSchemaElement element, SchemaElementVisitorEnvironment environment) {
        return elementCallback.apply(element, environment);
    }

    @Override
    public GraphQLSchemaTraversalControl visitObjectType(GraphQLObjectType objectType, ObjectVisitorEnvironment environment) {
        return objectCallback.apply(objectType, environment);
    }
}
