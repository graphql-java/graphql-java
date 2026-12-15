package graphql.execution;

import graphql.Internal;
import graphql.Profiler;
import graphql.execution.conditional.ConditionalNodeDecision;
import graphql.execution.incremental.DeferredExecutionSupport;
import graphql.execution.instrumentation.SimplePerformantInstrumentation;
import graphql.execution.instrumentation.dataloader.ExhaustedDataLoaderDispatchStrategy;
import graphql.execution.instrumentation.dataloader.PerLevelDataLoaderDispatchStrategy;
import graphql.execution.instrumentation.tracing.TracingInstrumentation;
import graphql.introspection.Introspection;
import graphql.schema.GraphQLFieldDefinition;
import graphql.schema.GraphQLObjectType;
import graphql.schema.GraphQLSchema;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.util.Collections;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

import static graphql.schema.visibility.DefaultGraphqlFieldVisibility.DEFAULT_FIELD_VISIBILITY;

@Internal
@NullMarked
public final class PlannedSelectionSet extends MergedSelectionSet {
    public static final String ENABLED = "graphql.execution.v2";
    private static final boolean DEFAULT_ENABLED = Boolean.getBoolean(ENABLED);

    private final Map<GraphQLObjectType, Map<MergedField, PlannedSelectionSet>> selections;
    private final PlannedField[] fields;
    private final boolean hasIntrospection;
    private final boolean onlyProperties;
    private final GraphQLObjectType parent;
    private final @Nullable PlannedProjection projection;
    private final PlannedCompilation compilation;

    public static MergedSelectionSet forOperation(ExecutionContext context, GraphQLObjectType parent, FieldCollector collector,
                                                   @Nullable PlannedOperationCache cache) {
        if (!context.getGraphQLContext().getBoolean(ENABLED, DEFAULT_ENABLED)) {
            PlannedExecutionTrace.route(context, "original");
            return root(context, parent, collector);
        }
        ExecutionStrategy strategy = context.getStrategy(context.getOperationDefinition().getOperation());
        if (!isBuiltIn(strategy) || !isBuiltIn(context.getQueryStrategy())) {
            PlannedExecutionTrace.route(context, "customStrategy");
            return root(context, parent, collector);
        }
        if (strategy.getClass() != AsyncExecutionStrategy.class) {
            PlannedExecutionTrace.route(context, strategy.getClass() == AsyncSerialExecutionStrategy.class ? "serial" : "subscription");
        }
        Function<PlannedCompilation, PlannedSelectionSet> compile = compilation -> new PlannedSelectionSet(context.getGraphQLSchema(), parent,
                root(context, parent, collector).getSubFields(), new ConcurrentHashMap<>(), compilation);
        if (cache == null || requiresCollection(context)) {
            PlannedExecutionTrace.record(context, "bypass");
            return compile.apply(new PlannedCompilation());
        }
        return cache.get(context, compile);
    }

    private static MergedSelectionSet root(ExecutionContext context, GraphQLObjectType type, FieldCollector collector) {
        return collector.collectFields(parameters(context, type), context.getOperationDefinition().getSelectionSet(), context.hasIncrementalSupport());
    }

    public static boolean requiresCollection(ExecutionContext context) {
        return context.getGraphQLContext().mayHaveDynamicFields()
                && (context.hasIncrementalSupport() || context.getGraphQLContext().hasKey(ConditionalNodeDecision.class));
    }

    private static boolean isBuiltIn(ExecutionStrategy strategy) {
        Class<?> type = strategy.getClass();
        return type == AsyncExecutionStrategy.class || type == AsyncSerialExecutionStrategy.class || type == SubscriptionExecutionStrategy.class;
    }

    private PlannedSelectionSet(GraphQLSchema schema, GraphQLObjectType parent, Map<String, MergedField> subFields,
                                Map<GraphQLObjectType, Map<MergedField, PlannedSelectionSet>> selections, PlannedCompilation compilation) {
        super(Collections.unmodifiableMap(subFields));
        this.parent = parent;
        this.selections = selections;
        this.compilation = compilation;
        this.fields = new PlannedField[subFields.size()];
        boolean stableVisibility = schema.getCodeRegistry().getFieldVisibility() == DEFAULT_FIELD_VISIBILITY;
        int index = 0;
        boolean introspection = false;
        boolean properties = fields.length > 0;
        for (MergedField field : subFields.values()) {
            introspection |= field.getName().equals(Introspection.SchemaMetaFieldDef.getName())
                    || field.getName().equals(Introspection.TypeMetaFieldDef.getName());
            GraphQLFieldDefinition definition = stableVisibility ? Introspection.getFieldDefinition(schema, parent, field.getName()) : null;
            PlannedField binding = new PlannedField(field, definition, schema.getCodeRegistry(), parent.getName());
            properties &= binding.isProperty();
            fields[index++] = binding;
        }
        this.hasIntrospection = introspection;
        this.onlyProperties = properties;
        projection = PlannedProjection.forFields(fields, compilation);
    }

    public void resolveWithInfo(ExecutionContext context, DeferredExecutionSupport deferred, Async.CombinedBuilder<FieldValueInfo> futures,
                                Function<PlannedField, Object> resolve) {
        PlannedExecutionTrace.record(context, "withFieldInfo");
        for (PlannedField field : fields) {
            context.throwIfCancelled();
            if (!deferred.isDeferredField(field.getField())) {
                futures.addObject(resolve.apply(field));
            }
        }
    }

    public boolean hasOnlyProperties() {
        return onlyProperties;
    }

    public @Nullable PlannedProjection getProjection() {
        return projection;
    }

    public GraphQLObjectType getParent() {
        return parent;
    }

    @Override
    public int size() {
        return fields.length;
    }

    // Only the presence of meta-fields is structural. Their availability is checked on every request.
    public boolean hasIntrospection() {
        return hasIntrospection;
    }

    public PlannedField getField(int index) {
        return fields[index];
    }

    public boolean canUseResultSlots(ExecutionContext context) {
        DataLoaderDispatchStrategy dispatcher = context.getDataLoaderDispatcherStrategy();
        return (dispatcher == DataLoaderDispatchStrategy.NO_OP || dispatcher.getClass() == ExhaustedDataLoaderDispatchStrategy.class)
                && canCompleteDirectly(context);
    }

    public boolean canScheduleObject(ExecutionContext context) {
        return canUseResultSlots(context) || (context.getDataLoaderDispatcherStrategy().getClass() == PerLevelDataLoaderDispatchStrategy.class
                && canCompleteDirectly(context));
    }

    private boolean canCompleteDirectly(ExecutionContext context) {
        boolean tracing = context.getInstrumentation().getClass() == TracingInstrumentation.class
                && context.getDataLoaderDispatcherStrategy() == DataLoaderDispatchStrategy.NO_OP;
        return context.getGraphQLSchema().getCodeRegistry().getFieldVisibility() == DEFAULT_FIELD_VISIBILITY
                && (context.getInstrumentation() == SimplePerformantInstrumentation.INSTANCE || tracing)
                && context.getProfiler() == Profiler.NO_OP
                && !context.hasIncrementalSupport();
    }

    public PlannedSelectionSet children(ExecutionContext context, MergedField field, GraphQLObjectType type, FieldCollector collector) {
        // Deferred occurrences own their state. Custom conditions may change their answer between list elements.
        if (requiresCollection(context)) {
            return collect(context, field, type, collector);
        }
        return stableChildren(context, field, type, collector);
    }

    public PlannedSelectionSet stableChildren(ExecutionContext context, MergedField field, GraphQLObjectType type, FieldCollector collector) {
        Map<MergedField, PlannedSelectionSet> byField = selections.computeIfAbsent(type, ignored -> new ConcurrentHashMap<>());
        PlannedSelectionSet existing = byField.get(field);
        if (existing != null) {
            return existing;
        }
        PlannedSelectionSet created = collect(context, field, type, collector);
        PlannedSelectionSet concurrent = byField.putIfAbsent(field, created);
        return concurrent == null ? created : concurrent;
    }

    private PlannedSelectionSet collect(ExecutionContext context, MergedField field, GraphQLObjectType type, FieldCollector collector) {
        Map<String, MergedField> subFields = collector.collectSubFields(parameters(context, type), field, context.hasIncrementalSupport());
        return new PlannedSelectionSet(context.getGraphQLSchema(), type, subFields, selections, compilation);
    }

    private static FieldCollectorParameters parameters(ExecutionContext context, GraphQLObjectType type) {
        return FieldCollectorParameters.newParameters()
                .schema(context.getGraphQLSchema())
                .objectType(type)
                .fragments(context.getFragmentsByName())
                .variables(context.getCoercedVariables().toMap())
                .graphQLContext(context.getGraphQLContext())
                .build();
    }
}
