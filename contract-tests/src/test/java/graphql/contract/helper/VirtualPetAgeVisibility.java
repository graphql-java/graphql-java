package graphql.contract.helper;

import graphql.Internal;
import graphql.Scalars;
import graphql.schema.GraphQLFieldDefinition;
import graphql.schema.GraphQLFieldsContainer;
import graphql.schema.visibility.GraphqlFieldVisibility;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

@Internal
public final class VirtualPetAgeVisibility implements GraphqlFieldVisibility {

    private static final GraphQLFieldDefinition AGE = GraphQLFieldDefinition.newFieldDefinition().name("age").type(Scalars.GraphQLInt).build();

    @Override
    public List<GraphQLFieldDefinition> getFieldDefinitions(GraphQLFieldsContainer container) {
        if (!container.getName().equals("Pet")) {
            return container.getFieldDefinitions();
        }
        List<GraphQLFieldDefinition> fields = new ArrayList<>(container.getFieldDefinitions());
        fields.add(AGE);
        return fields;
    }

    @Override
    public @Nullable GraphQLFieldDefinition getFieldDefinition(GraphQLFieldsContainer container, String name) {
        return container.getName().equals("Pet") && name.equals("age") ? AGE : container.getFieldDefinition(name);
    }
}
