package graphql.contract.helper;

import graphql.Internal;
import graphql.schema.GraphQLFieldDefinition;
import graphql.schema.visitor.GraphQLSchemaTraversalControl;
import graphql.schema.visitor.GraphQLSchemaVisitor;

@Internal
public final class PreserveAppliedSchemaDirective implements GraphQLSchemaVisitor {
    @Override
    public GraphQLSchemaTraversalControl visitFieldDefinition(GraphQLFieldDefinition field, FieldDefinitionVisitorEnvironment environment) {
        if (field.getAppliedDirective("RefFieldDirective") == null) {
            return environment.changeNode(field);
        }
        return environment.changeNode(field.transform(builder -> builder.clearDirectives()
                .replaceAppliedDirectives(field.getAppliedDirectives())));
    }
}
