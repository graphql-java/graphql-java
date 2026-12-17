package graphql.contract.helper;

import graphql.Internal;
import graphql.schema.DataFetcher;
import graphql.schema.PropertyDataFetcher;
import graphql.schema.idl.FieldWiringEnvironment;
import graphql.schema.idl.WiringFactory;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

@Internal
public final class OperationFieldWiring implements WiringFactory {
    private final Set<String> explicitFields;
    private final Set<String> queried = new LinkedHashSet<>();
    private final Set<String> explicit = new LinkedHashSet<>();
    private final List<String> fallback = new ArrayList<>();
    private final Set<String> fetchedWithFallback = new LinkedHashSet<>();

    public OperationFieldWiring(Set<String> explicitFields) {
        this.explicitFields = Set.copyOf(explicitFields);
    }

    @Override
    public boolean providesDataFetcher(FieldWiringEnvironment environment) {
        queried.add(coordinate(environment));
        return explicitFields.contains(environment.getFieldDefinition().getName());
    }

    @Override
    public DataFetcher<?> getDataFetcher(FieldWiringEnvironment environment) {
        explicit.add(coordinate(environment));
        return PropertyDataFetcher.fetching(environment.getFieldDefinition().getName());
    }

    @Override
    public DataFetcher<?> getDefaultDataFetcher(FieldWiringEnvironment environment) {
        String name = environment.getFieldDefinition().getName();
        fallback.add(name);
        DataFetcher<?> property = PropertyDataFetcher.fetching(name);
        return fetching -> {
            fetchedWithFallback.add(name);
            return property.get(fetching);
        };
    }

    public Set<String> queried() {
        return Set.copyOf(queried);
    }

    public Set<String> explicit() {
        return Set.copyOf(explicit);
    }

    public List<String> fallback() {
        return List.copyOf(fallback);
    }

    public Set<String> fetchedWithFallback() {
        return Set.copyOf(fetchedWithFallback);
    }

    private static String coordinate(FieldWiringEnvironment environment) {
        String type = environment.getParentType().getName();
        return type + "." + environment.getFieldDefinition().getName() + " registered="
                + (environment.getRegistry().getTypeOrNull(type) != null);
    }
}
