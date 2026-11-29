package graphql.contract.helper;

import graphql.Internal;
import graphql.schema.GraphQLFieldDefinition;
import graphql.schema.GraphQLFieldsContainer;
import graphql.schema.GraphQLInputFieldsContainer;
import graphql.schema.GraphQLInputObjectField;
import graphql.schema.visibility.GraphqlFieldVisibility;
import org.jspecify.annotations.Nullable;

import java.util.List;

import static graphql.schema.visibility.DefaultGraphqlFieldVisibility.DEFAULT_FIELD_VISIBILITY;

@Internal
public final class ScopedFieldVisibility implements GraphqlFieldVisibility {
    private final String type;
    private final GraphqlFieldVisibility delegate;

    public ScopedFieldVisibility(String type, GraphqlFieldVisibility delegate) {
        this.type = type;
        this.delegate = delegate;
    }

    @Override
    public List<GraphQLFieldDefinition> getFieldDefinitions(GraphQLFieldsContainer container) {
        return visibilityFor(container.getName()).getFieldDefinitions(container);
    }

    @Override
    public @Nullable GraphQLFieldDefinition getFieldDefinition(GraphQLFieldsContainer container, String name) {
        return visibilityFor(container.getName()).getFieldDefinition(container, name);
    }

    @Override
    public List<GraphQLInputObjectField> getFieldDefinitions(GraphQLInputFieldsContainer container) {
        return visibilityFor(container.getName()).getFieldDefinitions(container);
    }

    @Override
    public @Nullable GraphQLInputObjectField getFieldDefinition(GraphQLInputFieldsContainer container, String name) {
        return visibilityFor(container.getName()).getFieldDefinition(container, name);
    }

    private GraphqlFieldVisibility visibilityFor(String name) {
        return type.equals(name) ? delegate : DEFAULT_FIELD_VISIBILITY;
    }
}
