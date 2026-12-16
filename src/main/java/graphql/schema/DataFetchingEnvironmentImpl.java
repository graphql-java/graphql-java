package graphql.schema;


import com.google.common.collect.ImmutableMap;
import graphql.GraphQLContext;
import graphql.Internal;
import graphql.Profiler;
import graphql.collect.ImmutableKit;
import graphql.collect.ImmutableMapWithNullValues;
import graphql.execution.DataLoaderDispatchStrategy;
import graphql.execution.ExecutionContext;
import graphql.execution.ExecutionId;
import graphql.execution.ExecutionStepInfo;
import graphql.execution.MergedField;
import graphql.execution.directives.QueryDirectives;
import graphql.execution.directives.QueryDirectivesImpl;
import graphql.execution.incremental.AlternativeCallContext;
import graphql.execution.instrumentation.dataloader.DataLoaderDispatchingContextKeys;
import graphql.language.Document;
import graphql.language.Field;
import graphql.language.FragmentDefinition;
import graphql.language.OperationDefinition;
import graphql.normalized.ExecutableNormalizedField;
import org.dataloader.DataLoader;
import org.dataloader.DataLoaderRegistry;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.NullUnmarked;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Supplier;

import static graphql.Assert.assertNotNull;

/**
 * Most of what an environment tells is the same for every field of a request. Those values are read from the {@link ExecutionContext},
 * and only an environment that was built with other values has {@link RequestValues} of its own.
 */
@SuppressWarnings({"unchecked", "TypeParameterUnusedInFormals"})
@Internal
@NullMarked
public class DataFetchingEnvironmentImpl implements DataFetchingEnvironment {

    // one of these two is always present, and the request values win
    private final @Nullable ExecutionContext executionContext;
    private final @Nullable RequestValues requestValues;

    @Nullable
    private final Object source;
    // if null then the arguments are those of the execution step info
    private final @Nullable Supplier<Map<String, @Nullable Object>> arguments;
    @Nullable
    private final Object localContext;
    private final GraphQLFieldDefinition fieldDefinition;
    private final MergedField mergedField;
    private final GraphQLOutputType fieldType;
    private final GraphQLType parentType;
    private final Supplier<ExecutionStepInfo> executionStepInfo;
    private final int level;
    private final @Nullable AlternativeCallContext alternativeCallContext;

    // if present then the next two are made from it when they are asked for
    private final @Nullable Supplier<ExecutableNormalizedField> normalizedField;
    private volatile @Nullable DataFetchingFieldSelectionSet selectionSet;
    private volatile @Nullable QueryDirectives queryDirectives;

    private DataFetchingEnvironmentImpl(Builder builder) {
        this.executionContext = builder.executionContext;
        this.requestValues = builder.requestValues;
        this.source = builder.source;
        this.arguments = builder.arguments == null ? ImmutableKit::emptyMap : builder.arguments;
        this.localContext = builder.localContext;
        this.fieldDefinition = builder.fieldDefinition;
        this.mergedField = builder.mergedField;
        this.fieldType = builder.fieldType;
        this.parentType = builder.parentType;
        this.selectionSet = builder.selectionSet;
        this.executionStepInfo = builder.executionStepInfo;
        this.queryDirectives = builder.queryDirectives;
        this.level = builder.level;
        this.alternativeCallContext = builder.alternativeCallContext;
        this.normalizedField = null;
    }

    private DataFetchingEnvironmentImpl(ExecutionContext executionContext,
                                        GraphQLFieldDefinition fieldDefinition,
                                        GraphQLType parentType,
                                        MergedField mergedField,
                                        @Nullable Object source,
                                        @Nullable Object localContext,
                                        int level,
                                        @Nullable AlternativeCallContext alternativeCallContext,
                                        Supplier<ExecutionStepInfo> executionStepInfo,
                                        Supplier<ExecutableNormalizedField> normalizedField) {
        this.executionContext = executionContext;
        this.requestValues = null;
        this.source = source;
        this.arguments = null;
        this.localContext = localContext;
        this.fieldDefinition = fieldDefinition;
        this.mergedField = mergedField;
        this.fieldType = fieldDefinition.getType();
        this.parentType = parentType;
        this.executionStepInfo = executionStepInfo;
        this.level = level;
        this.alternativeCallContext = alternativeCallContext;
        this.normalizedField = normalizedField;
    }

    /**
     * @return a new {@link graphql.schema.DataFetchingEnvironmentImpl.Builder}
     */
    public static Builder newDataFetchingEnvironment() {
        return new Builder();
    }

    public static Builder newDataFetchingEnvironment(DataFetchingEnvironment environment) {
        return new Builder((DataFetchingEnvironmentImpl) environment);
    }

    public static Builder newDataFetchingEnvironment(ExecutionContext executionContext) {
        return new Builder(executionContext);
    }

    /**
     * Makes the environment the engine gives to the data fetcher of a field.  The arguments come from the {@link ExecutionStepInfo}, and the
     * {@link DataFetchingFieldSelectionSet} and the {@link QueryDirectives}, which few data fetchers look at, are only made when asked for.
     *
     * @param executionContext       the context of this request
     * @param fieldDefinition        the field to fetch
     * @param parentType             the type that has the field
     * @param mergedField            the field in the operation
     * @param source                 the source object
     * @param localContext           the local context
     * @param level                  the level of the field
     * @param alternativeCallContext the context of a deferred field or a subscription event, or null
     * @param executionStepInfo      a memoized supplier of the step info of the field
     * @param normalizedField        a supplier of the normalized field
     *
     * @return a new environment
     */
    public static DataFetchingEnvironment newFieldEnvironment(ExecutionContext executionContext,
                                                              GraphQLFieldDefinition fieldDefinition,
                                                              GraphQLType parentType,
                                                              MergedField mergedField,
                                                              @Nullable Object source,
                                                              @Nullable Object localContext,
                                                              int level,
                                                              @Nullable AlternativeCallContext alternativeCallContext,
                                                              Supplier<ExecutionStepInfo> executionStepInfo,
                                                              Supplier<ExecutableNormalizedField> normalizedField) {
        return new DataFetchingEnvironmentImpl(executionContext, fieldDefinition, parentType, mergedField, source, localContext, level,
                alternativeCallContext, executionStepInfo, normalizedField);
    }

    private ExecutionContext executionContext() {
        return assertNotNull(executionContext);
    }

    @SuppressWarnings("NullAway") // the step info does not say so, but an argument can be null
    private Map<String, @Nullable Object> argumentValues() {
        if (arguments != null) {
            return arguments.get();
        }
        return executionStepInfo.get().getArguments();
    }

    @Override
    @Nullable
    public <T> T getSource() {
        return (T) source;
    }

    @Override
    public Map<String, @Nullable Object> getArguments() {
        return ImmutableMapWithNullValues.copyOf(argumentValues());
    }

    @Override
    public boolean containsArgument(String name) {
        return argumentValues().containsKey(name);
    }

    @Override
    public @Nullable <T> T getArgument(String name) {
        return (T) argumentValues().get(name);
    }

    @Override
    public <T> @Nullable T getArgumentOrDefault(String name, @Nullable T defaultValue) {
        return (T) argumentValues().getOrDefault(name, defaultValue);
    }

    @Override
    public @Nullable <T> T getContext() {
        return requestValues != null ? (T) requestValues.context : executionContext().getContext();
    }

    @Override
    public GraphQLContext getGraphQlContext() {
        return requestValues != null ? requestValues.graphQLContext : executionContext().getGraphQLContext();
    }

    @Override
    public <T> @Nullable T getLocalContext() {
        return (T) localContext;
    }

    @Override
    public @Nullable <T> T getRoot() {
        return requestValues != null ? (T) requestValues.root : executionContext().getRoot();
    }

    @Override
    public GraphQLFieldDefinition getFieldDefinition() {
        return fieldDefinition;
    }

    @Override
    public List<Field> getFields() {
        return mergedField.getFields();
    }

    @Override
    public Field getField() {
        return mergedField.getSingleField();
    }

    @Override
    public MergedField getMergedField() {
        return mergedField;
    }

    @Override
    public GraphQLOutputType getFieldType() {
        return fieldType;
    }

    @Override
    public GraphQLType getParentType() {
        return parentType;
    }

    @Override
    public GraphQLSchema getGraphQLSchema() {
        return requestValues != null ? requestValues.graphQLSchema : executionContext().getGraphQLSchema();
    }

    @Override
    public Map<String, FragmentDefinition> getFragmentsByName() {
        return requestValues != null ? requestValues.fragmentsByName : executionContext().getFragmentsByName();
    }

    @Override
    public ExecutionId getExecutionId() {
        return requestValues != null ? requestValues.executionId : executionContext().getExecutionId();
    }

    @SuppressWarnings("NullAway") // only missing if it was left out when building an environment by hand
    @Override
    public DataFetchingFieldSelectionSet getSelectionSet() {
        if (selectionSet == null && normalizedField != null) {
            makeSelectionSet(normalizedField);
        }
        return selectionSet;
    }

    private synchronized void makeSelectionSet(Supplier<ExecutableNormalizedField> normalizedField) {
        if (selectionSet == null) {
            selectionSet = DataFetchingFieldSelectionSetImpl.newCollector(executionContext().getGraphQLSchema(), fieldType, normalizedField);
        }
    }

    @SuppressWarnings("NullAway") // only missing if it was left out when building an environment by hand
    @Override
    public QueryDirectives getQueryDirectives() {
        if (queryDirectives == null && normalizedField != null) {
            makeQueryDirectives();
        }
        return queryDirectives;
    }

    private synchronized void makeQueryDirectives() {
        if (queryDirectives == null) {
            ExecutionContext context = executionContext();
            queryDirectives = new QueryDirectivesImpl(mergedField, context.getGraphQLSchema(), context.getCoercedVariables(),
                    context.getNormalizedVariables(), context.getGraphQLContext(), context.getLocale());
        }
    }

    @Override
    public ExecutionStepInfo getExecutionStepInfo() {
        return executionStepInfo.get();
    }


    @Override
    public <K, V extends @Nullable Object> @Nullable DataLoader<K, V> getDataLoader(String dataLoaderName) {
        DataLoader<K, V> dataLoader = getDataLoaderRegistry().getDataLoader(dataLoaderName);
        if (dataLoader == null) {
            return null;
        }
        GraphQLContext graphQLContext = getGraphQlContext();
        if (!graphQLContext.getBoolean(DataLoaderDispatchingContextKeys.ENABLE_DATA_LOADER_CHAINING, false)
            && !graphQLContext.getBoolean(DataLoaderDispatchingContextKeys.ENABLE_DATA_LOADER_EXHAUSTED_DISPATCHING, false)) {
            return dataLoader;
        }
        return new DataLoaderWithContext<>(this, dataLoaderName, dataLoader);
    }

    @Override
    public DataLoaderRegistry getDataLoaderRegistry() {
        return requestValues != null ? requestValues.dataLoaderRegistry : executionContext().getDataLoaderRegistry();
    }

    @Override
    public Locale getLocale() {
        return requestValues != null ? requestValues.locale : executionContext().getLocale();
    }

    @Override
    public OperationDefinition getOperationDefinition() {
        return requestValues != null ? requestValues.operationDefinition : executionContext().getOperationDefinition();
    }

    @Override
    public Document getDocument() {
        return requestValues != null ? requestValues.document : executionContext().getDocument();
    }

    @Override
    public Map<String, @Nullable Object> getVariables() {
        return requestValues != null ? requestValues.variables : executionContext().getCoercedVariables().toMap();
    }


    @Override
    public Object toInternal() {
        return requestValues != null
                ? new DFEInternalState(requestValues.dataLoaderDispatchStrategy, alternativeCallContext, requestValues.profiler)
                : new DFEInternalState(executionContext().getDataLoaderDispatcherStrategy(), alternativeCallContext, executionContext().getProfiler());
    }

    @Override
    public String toString() {
        return "DataFetchingEnvironmentImpl{" +
               "executionStepInfo=" + executionStepInfo +
               '}';
    }

    public int getLevel() {
        return level;
    }

    /**
     * The values that normally come from the {@link ExecutionContext}
     */
    @NullUnmarked
    private static final class RequestValues {
        private Object context;
        private GraphQLContext graphQLContext;
        private Object root;
        private GraphQLSchema graphQLSchema;
        private ImmutableMap<String, FragmentDefinition> fragmentsByName;
        private ExecutionId executionId;
        private DataLoaderRegistry dataLoaderRegistry;
        private Locale locale;
        private OperationDefinition operationDefinition;
        private Document document;
        private ImmutableMapWithNullValues<String, @Nullable Object> variables;
        private DataLoaderDispatchStrategy dataLoaderDispatchStrategy;
        private Profiler profiler;

        RequestValues() {
            this.graphQLContext = GraphQLContext.newContext().build();
            this.fragmentsByName = ImmutableKit.emptyMap();
            this.variables = ImmutableMapWithNullValues.emptyMap();
        }

        RequestValues(ExecutionContext executionContext) {
            this.context = executionContext.getContext();
            this.graphQLContext = executionContext.getGraphQLContext();
            this.root = executionContext.getRoot();
            this.graphQLSchema = executionContext.getGraphQLSchema();
            this.fragmentsByName = ImmutableMap.copyOf(executionContext.getFragmentsByName());
            this.executionId = executionContext.getExecutionId();
            this.dataLoaderRegistry = executionContext.getDataLoaderRegistry();
            this.locale = executionContext.getLocale();
            this.operationDefinition = executionContext.getOperationDefinition();
            this.document = executionContext.getDocument();
            this.variables = ImmutableMapWithNullValues.copyOf(executionContext.getCoercedVariables().toMap());
            this.dataLoaderDispatchStrategy = executionContext.getDataLoaderDispatcherStrategy();
            this.profiler = executionContext.getProfiler();
        }

        RequestValues(RequestValues other) {
            this.context = other.context;
            this.graphQLContext = other.graphQLContext;
            this.root = other.root;
            this.graphQLSchema = other.graphQLSchema;
            this.fragmentsByName = other.fragmentsByName;
            this.executionId = other.executionId;
            this.dataLoaderRegistry = other.dataLoaderRegistry;
            this.locale = other.locale;
            this.operationDefinition = other.operationDefinition;
            this.document = other.document;
            this.variables = other.variables;
            this.dataLoaderDispatchStrategy = other.dataLoaderDispatchStrategy;
            this.profiler = other.profiler;
        }
    }

    @NullUnmarked
    public static class Builder {

        private ExecutionContext executionContext;
        private RequestValues requestValues;
        // an environment never changes, so its request values are copied before this builder changes them
        private boolean ownsRequestValues;

        private Object source;
        private Object localContext;
        private GraphQLFieldDefinition fieldDefinition;
        private MergedField mergedField;
        private GraphQLOutputType fieldType;
        private GraphQLType parentType;
        private DataFetchingFieldSelectionSet selectionSet;
        private Supplier<ExecutionStepInfo> executionStepInfo;
        private Supplier<Map<String, @Nullable Object>> arguments;
        private QueryDirectives queryDirectives;
        private AlternativeCallContext alternativeCallContext;
        private int level;

        public Builder(DataFetchingEnvironmentImpl env) {
            this.executionContext = env.executionContext;
            this.requestValues = env.requestValues;
            this.source = env.source;
            this.arguments = env.arguments != null ? env.arguments : env::argumentValues;
            this.localContext = env.localContext;
            this.fieldDefinition = env.fieldDefinition;
            this.mergedField = env.mergedField;
            this.fieldType = env.fieldType;
            this.parentType = env.parentType;
            this.selectionSet = env.getSelectionSet();
            this.executionStepInfo = env.executionStepInfo;
            this.queryDirectives = env.getQueryDirectives();
            this.alternativeCallContext = env.alternativeCallContext;
            this.level = env.level;
        }

        private Builder(ExecutionContext executionContext) {
            assertNotNull(executionContext.getGraphQLContext(), "GraphQLContext cannot be null");
            this.executionContext = executionContext;
        }

        public Builder() {
            this.requestValues = new RequestValues();
            this.ownsRequestValues = true;
        }

        private RequestValues changeRequestValues() {
            if (!ownsRequestValues) {
                this.requestValues = requestValues == null ? new RequestValues(executionContext) : new RequestValues(requestValues);
                this.ownsRequestValues = true;
            }
            return requestValues;
        }

        public Builder source(Object source) {
            this.source = source;
            return this;
        }

        public Builder arguments(Map<String, Object> arguments) {
            return arguments(() -> arguments);
        }

        public Builder arguments(Supplier<Map<String, Object>> arguments) {
            this.arguments = arguments;
            return this;
        }

        @Deprecated(since = "2021-07-05")
        public Builder context(@Nullable Object context) {
            changeRequestValues().context = context;
            return this;
        }

        public Builder graphQLContext(GraphQLContext context) {
            changeRequestValues().graphQLContext = assertNotNull(context, "GraphQLContext cannot be null");
            return this;
        }

        public Builder localContext(Object localContext) {
            this.localContext = localContext;
            return this;
        }

        public Builder root(Object root) {
            changeRequestValues().root = root;
            return this;
        }

        public Builder fieldDefinition(GraphQLFieldDefinition fieldDefinition) {
            this.fieldDefinition = fieldDefinition;
            return this;
        }

        public Builder mergedField(MergedField mergedField) {
            this.mergedField = mergedField;
            return this;
        }

        public Builder fieldType(GraphQLOutputType fieldType) {
            this.fieldType = fieldType;
            return this;
        }

        public Builder parentType(GraphQLType parentType) {
            this.parentType = parentType;
            return this;
        }

        public Builder graphQLSchema(GraphQLSchema graphQLSchema) {
            changeRequestValues().graphQLSchema = graphQLSchema;
            return this;
        }

        public Builder fragmentsByName(Map<String, FragmentDefinition> fragmentsByName) {
            changeRequestValues().fragmentsByName = ImmutableMap.copyOf(fragmentsByName);
            return this;
        }

        public Builder executionId(ExecutionId executionId) {
            changeRequestValues().executionId = executionId;
            return this;
        }

        public Builder selectionSet(DataFetchingFieldSelectionSet selectionSet) {
            this.selectionSet = selectionSet;
            return this;
        }

        public Builder executionStepInfo(ExecutionStepInfo executionStepInfo) {
            return executionStepInfo(() -> executionStepInfo);
        }

        public Builder executionStepInfo(Supplier<ExecutionStepInfo> executionStepInfo) {
            this.executionStepInfo = executionStepInfo;
            return this;
        }

        public Builder dataLoaderRegistry(DataLoaderRegistry dataLoaderRegistry) {
            changeRequestValues().dataLoaderRegistry = dataLoaderRegistry;
            return this;
        }

        public Builder locale(Locale locale) {
            changeRequestValues().locale = locale;
            return this;
        }

        public Builder operationDefinition(OperationDefinition operationDefinition) {
            changeRequestValues().operationDefinition = operationDefinition;
            return this;
        }

        public Builder document(Document document) {
            changeRequestValues().document = document;
            return this;
        }

        public Builder variables(Map<String, Object> variables) {
            changeRequestValues().variables = ImmutableMapWithNullValues.copyOf(variables);
            return this;
        }

        public Builder queryDirectives(QueryDirectives queryDirectives) {
            this.queryDirectives = queryDirectives;
            return this;
        }

        public Builder alternativeCallContext(AlternativeCallContext alternativeCallContext) {
            this.alternativeCallContext = alternativeCallContext;
            return this;
        }

        public DataFetchingEnvironment build() {
            // from here on the environment has the request values
            this.ownsRequestValues = false;
            return new DataFetchingEnvironmentImpl(this);
        }

        public Builder dataLoaderDispatchStrategy(DataLoaderDispatchStrategy dataLoaderDispatcherStrategy) {
            changeRequestValues().dataLoaderDispatchStrategy = dataLoaderDispatcherStrategy;
            return this;
        }

        public Builder profiler(Profiler profiler) {
            changeRequestValues().profiler = profiler;
            return this;
        }

        public Builder level(int level) {
            this.level = level;
            return this;
        }
    }

    @Internal
    public static class DFEInternalState {
        final DataLoaderDispatchStrategy dataLoaderDispatchStrategy;
        final Profiler profiler;
        final @Nullable AlternativeCallContext alternativeCallContext;

        public DFEInternalState(DataLoaderDispatchStrategy dataLoaderDispatchStrategy, @Nullable AlternativeCallContext alternativeCallContext, Profiler profiler) {
            this.dataLoaderDispatchStrategy = dataLoaderDispatchStrategy;
            this.alternativeCallContext = alternativeCallContext;
            this.profiler = profiler;
        }

        public DataLoaderDispatchStrategy getDataLoaderDispatchStrategy() {
            return dataLoaderDispatchStrategy;
        }

        public @Nullable AlternativeCallContext getAlternativeCallContext() {
            return alternativeCallContext;
        }

        public Profiler getProfiler() {
            return profiler;
        }
    }
}
