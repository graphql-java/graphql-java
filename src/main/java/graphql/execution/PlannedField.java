package graphql.execution;

import graphql.Internal;
import graphql.schema.DataFetcher;
import graphql.schema.DataFetcherFactory;
import graphql.schema.GraphQLCodeRegistry;
import graphql.schema.GraphQLFieldDefinition;
import graphql.schema.GraphQLObjectType;
import graphql.schema.GraphQLType;
import graphql.schema.GraphQLTypeUtil;
import graphql.schema.SingletonPropertyDataFetcher;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import static graphql.Assert.assertNotNull;
import static graphql.Scalars.GraphQLBoolean;
import static graphql.Scalars.GraphQLInt;
import static graphql.Scalars.GraphQLString;

@Internal
@NullMarked
public final class PlannedField {
    private final MergedField field;
    private final @Nullable GraphQLFieldDefinition definition;
    private final @Nullable GraphQLType type;
    private final @Nullable DataFetcherFactory<?> factory;
    private final boolean property;
    private final String name;
    private final String key;
    private final @Nullable Class<?> canonical;
    private volatile @Nullable PlannedSelectionSet concreteChild;

    public PlannedField(MergedField field, @Nullable GraphQLFieldDefinition definition, GraphQLCodeRegistry registry, String parent) {
        this.field = field;
        this.factory = definition == null ? null : registry.factoryFor(parent, definition.getName());
        this.property = definition != null && definition.getArguments().isEmpty() && factory == SingletonPropertyDataFetcher.singletonFactory();
        this.definition = definition;
        this.type = definition == null ? null : GraphQLTypeUtil.unwrapNonNull(definition.getType());
        this.name = definition == null ? field.getName() : definition.getName();
        this.key = field.getResultKey();
        this.canonical = canonicalClass(type);
    }

    public static @Nullable Class<?> canonicalClass(@Nullable GraphQLType type) {
        if (type == GraphQLString) {
            return String.class;
        }
        if (type == GraphQLInt) {
            return Integer.class;
        }
        return type == GraphQLBoolean ? Boolean.class : null;
    }

    public boolean isCanonical(@Nullable Object value) {
        return value != null && value.getClass() == canonical;
    }

    public String getName() {
        return name;
    }

    public String getKey() {
        return key;
    }

    /** This field belongs to one immutable selection variant. Only concrete object fields use this link. */
    public PlannedSelectionSet child(ExecutionContext context, PlannedSelectionSet parent, GraphQLObjectType type, FieldCollector collector) {
        if (PlannedSelectionSet.requiresCollection(context)) {
            return parent.children(context, field, type, collector);
        }
        PlannedSelectionSet current = concreteChild;
        if (current == null) {
            current = parent.stableChildren(context, field, type, collector);
            concreteChild = current;
        }
        return current;
    }

    public DataFetcher<?> fetcher() {
        return property ? SingletonPropertyDataFetcher.singleton()
                : GraphQLCodeRegistry.resolveDataFetcher(assertNotNull(factory), assertNotNull(definition));
    }

    public boolean isProperty() {
        return property;
    }

    public MergedField getField() {
        return field;
    }

    public @Nullable GraphQLFieldDefinition getDefinition() {
        return definition;
    }

    public @Nullable GraphQLType getType() {
        return type;
    }

    public ExecutionStrategyParameters parameters(ExecutionStrategyParameters parent) {
        return parent.transform(field, parent.getPath().segment(key), parent);
    }
}
