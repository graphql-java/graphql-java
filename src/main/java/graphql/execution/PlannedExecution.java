package graphql.execution;

import com.google.common.collect.Maps;
import graphql.ExecutionResult;
import graphql.Internal;
import graphql.SerializationError;
import graphql.TypeResolutionEnvironment;
import graphql.UnresolvedTypeError;
import graphql.execution.instrumentation.FieldFetchingInstrumentationContext;
import graphql.execution.instrumentation.SimpleInstrumentationContext;
import graphql.execution.instrumentation.dataloader.PerLevelDataLoaderDispatchStrategy;
import graphql.execution.instrumentation.tracing.TracingInstrumentation;
import graphql.execution.instrumentation.tracing.TracingSupport;
import graphql.execution.reactive.ReactiveSupport;
import graphql.schema.CoercingSerializeException;
import graphql.schema.DataFetcher;
import graphql.schema.DataFetchingEnvironment;
import graphql.schema.GraphQLEnumType;
import graphql.schema.GraphQLFieldDefinition;
import graphql.schema.GraphQLList;
import graphql.schema.GraphQLNamedOutputType;
import graphql.schema.GraphQLObjectType;
import graphql.schema.GraphQLScalarType;
import graphql.schema.GraphQLType;
import graphql.schema.GraphQLTypeUtil;
import graphql.schema.LightDataFetcher;
import graphql.schema.SingletonPropertyDataFetcher;
import graphql.schema.TypeResolver;
import graphql.util.FpKit;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.lang.invoke.MethodHandle;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;
import java.util.function.Supplier;

import static graphql.Assert.assertNotNull;
import static graphql.execution.Async.exceptionallyCompletedFuture;
import static graphql.execution.FieldFetching.incrementAndCheckMaxNodesExceeded;

/**
 * Executes ordered slots directly. The strategy still owns user extension points and error policies.
 * Observers retain FieldValueInfo. Per-level dispatch separates pending fetches from pending child values.
 */
@Internal
@NullMarked
public final class PlannedExecution {
    private static final ResolveType RESOLVE_TYPE = new ResolveType();
    private final ExecutionContext context;
    private final ExecutionStrategy strategy;
    private final DataLoaderDispatchStrategy dispatcher;
    private final @Nullable PlannedExecutionTrace trace;
    private final boolean perLevel;
    private final boolean tracing;
    private final boolean flat;
    private final boolean defaultUnboxer;

    public PlannedExecution(ExecutionContext context, ExecutionStrategy strategy) {
        this.context = context;
        this.strategy = strategy;
        this.dispatcher = context.getDataLoaderDispatcherStrategy();
        this.trace = context.getGraphQLContext().get(PlannedExecutionTrace.class);
        this.tracing = context.getInstrumentation().getClass() == TracingInstrumentation.class;
        this.perLevel = dispatcher.getClass() == PerLevelDataLoaderDispatchStrategy.class;
        this.flat = context.getResponseMapFactory() == FlatResponseMapFactory.INSTANCE;
        this.defaultUnboxer = context.getValueUnboxer() == ValueUnboxer.DEFAULT;
    }

    public static CompletableFuture<ExecutionResult> executeQuery(AsyncExecutionStrategy query, ExecutionContext context,
                                                                  ExecutionStrategyParameters parameters, PlannedSelectionSet selection) {
        DataLoaderDispatchStrategy dispatcher = context.getDataLoaderDispatcherStrategy();
        dispatcher.executionStrategy(context, parameters, selection.size());
        PlannedExecution execution = new PlannedExecution(context, query);
        PlannedExecutionTrace.route(context, execution.perLevel ? "queryPerLevel" : "query");
        PlannedFrame root = new PlannedFrame(selection, parameters);
        // The exact built-in per-level dispatcher uses first-level fieldFetched callbacks
        // to start the first batch, even while asynchronous root values are outstanding.
        List<@Nullable Object> slots = Arrays.asList(execution.perLevel
                ? execution.fetchFields(root, selection, new Object[selection.size()]) : execution.resolve(root));
        dispatcher.finishedFetching(context, parameters);
        CompletableFuture<ExecutionResult> result = new CompletableFuture<>();
        PlannedAwait fetches = execution.perLevel ? PlannedAwait.collect(slots, true) : null;
        if (fetches == null) {
            execution.finishQuery(query, parameters, selection, result, slots, null);
        } else {
            fetches.whenReady((values, error) -> execution.finishQuery(query, parameters, selection, result, values, error));
        }
        return result;
    }

    private void finishQuery(AsyncExecutionStrategy query, ExecutionStrategyParameters parameters, PlannedSelectionSet selection,
                             CompletableFuture<ExecutionResult> result, List<@Nullable Object> slots, @Nullable Throwable failure) {
        try {
            Throwable fetchFailure = perLevel ? context.possibleCancellation(failure) : failure;
            if (fetchFailure != null) {
                completeQuery(query, selection, result, slots, fetchFailure);
                return;
            }
            if (perLevel) {
                dispatcher.executionStrategyOnFieldValuesInfo(List.of(), parameters);
            }
            PlannedAwait pending = PlannedAwait.collect(slots, false);
            if (pending == null) {
                completeQuery(query, selection, result, slots, null);
            } else {
                pending.whenReady((values, error) -> completeQuery(query, selection, result, values, error));
            }
        } catch (Throwable error) {
            dispatcher.executionStrategyOnFieldValuesException(error, parameters);
            result.completeExceptionally(error);
        }
    }

    private void completeQuery(AsyncExecutionStrategy query, PlannedSelectionSet selection, CompletableFuture<ExecutionResult> result,
                               List<@Nullable Object> slots, @Nullable Throwable error) {
        try {
            query.handleResults(context, selection.getKeys(), result).accept(error == null ? slots : null, error);
        } catch (Throwable failure) {
            result.completeExceptionally(failure);
        }
    }

    public Object executeObject(ExecutionStrategyParameters parameters, PlannedSelectionSet selection) {
        return executeObject(new PlannedFrame(selection, parameters), null);
    }

    private Object executeObject(PlannedFrame frame, @Nullable MethodHandle reader) {
        record("object");
        PlannedSelectionSet selection = frame.getSelection();
        if (perLevel) {
            return executeLevel(frame);
        }
        if (!tracing && selection.hasOnlyProperties() && defaultUnboxer
                && context.getResponseMapFactory() == ResponseMapFactory.DEFAULT && frame.getSource() instanceof Map<?, ?> source) {
            return projectMap(frame, selection, source, reader);
        }
        @Nullable Object[] slots = resolve(frame);
        if (!hasFuture(slots)) {
            return assembleObject(selection.getKeys(), slots);
        }
        return combine(Arrays.asList(slots), selection.getKeys());
    }

    private Object projectMap(PlannedFrame frame, PlannedSelectionSet selection, Map<?, ?> source, @Nullable MethodHandle reader) {
        LinkedHashMap<String, @Nullable Object> result = Maps.newLinkedHashMapWithExpectedSize(selection.size());
        boolean pending;
        if (reader == null) {
            record(selection.getProjection() == null ? "nestedProperties" : "projection");
            pending = readMap(frame, selection, source, result);
        } else {
            record("compiled");
            pending = PlannedProjection.readCompiled(reader, this, frame, source, result);
        }
        // Only asynchronous rows need a writable slot buffer. Never read the source twice.
        return pending ? combine(new ArrayList<>(result.values()), selection.getKeys()) : result;
    }

    private boolean readMap(PlannedFrame frame, PlannedSelectionSet selection, Map<?, ?> source, LinkedHashMap<String, @Nullable Object> result) {
        boolean pending = false;
        for (int i = 0; i < selection.size(); i++) {
            PlannedField field = selection.getField(i);
            Object value = readSlot(frame, source, field);
            result.put(field.getKey(), value);
            pending |= value instanceof CompletableFuture;
        }
        return pending;
    }

    private Map<String, @Nullable Object> assembleObject(List<String> keys, @Nullable Object[] slots) {
        if (flat && slots.length <= FlatResponseMapFactory.MAX_FIELDS) {
            return new FlatResponseMap(keys, slots);
        }
        if (context.getResponseMapFactory() != ResponseMapFactory.DEFAULT) {
            return context.getResponseMapFactory().createInsertionOrdered(keys, Arrays.asList(slots));
        }
        Map<String, @Nullable Object> result = Maps.newLinkedHashMapWithExpectedSize(slots.length);
        for (int i = 0; i < slots.length; i++) {
            result.put(keys.get(i), slots[i]);
        }
        return result;
    }

    private static boolean hasFuture(@Nullable Object[] slots) {
        for (Object slot : slots) {
            if (slot instanceof CompletableFuture) {
                return true;
            }
        }
        return false;
    }

    // The built-in per-level dispatcher counts object starts and completed fetch phases.
    private Object executeLevel(PlannedFrame frame) {
        record("level");
        ExecutionStrategyParameters parameters = frame.dispatchParameters(context, strategy.executionStepInfoFactory);
        List<String> keys = frame.getSelection().getKeys();
        dispatcher.executeObject(context, parameters, keys.size());
        List<@Nullable Object> slots = Arrays.asList(resolve(frame));
        PlannedAwait fetches = PlannedAwait.collect(slots, true);
        if (fetches == null) {
            dispatcher.executeObjectOnFieldValuesInfo(List.of(), parameters);
            return combine(slots, keys);
        }
        CompletableFuture<@Nullable Object> result = new CompletableFuture<>();
        fetches.whenReady((resolved, failure) -> finishLevel(parameters, resolved, keys, failure, result));
        return result;
    }

    private void finishLevel(ExecutionStrategyParameters parameters, List<@Nullable Object> slots, List<String> keys,
                             @Nullable Throwable failure, CompletableFuture<@Nullable Object> result) {
        try {
            if (failure != null) {
                dispatcher.executeObjectOnFieldValuesException(failure, parameters);
                finishSlots(slots, keys, failure, result);
                return;
            }
            dispatcher.executeObjectOnFieldValuesInfo(List.of(), parameters);
            PlannedAwait pending = PlannedAwait.collect(slots, false);
            if (pending == null) {
                finishSlots(slots, keys, null, result);
                return;
            }
            pending.whenReady((values, error) -> finishSlots(values, keys, error, result));
        } catch (Throwable error) {
            result.completeExceptionally(error);
        }
    }

    private @Nullable Object[] resolve(PlannedFrame frame) {
        PlannedSelectionSet selection = frame.getSelection();
        @Nullable Object[] slots = new @Nullable Object[selection.size()];
        if (tracing) {
            return traceFields(frame, selection, slots);
        }
        PlannedProjection projection = selection.getProjection();
        if (projection != null && defaultUnboxer && frame.getSource() instanceof Map<?, ?> source) {
            record("projection");
            projection.read(this, frame, source, slots);
            return slots;
        }
        Object value = frame.getSource();
        PlannedGetters getters = projection != null && defaultUnboxer && value != null ? frame.getters(value) : null;
        if (getters != null && value != null) {
            readGetters(frame, getters, value, slots);
            return slots;
        }
        for (int i = 0; i < slots.length; i++) {
            context.throwIfCancelled();
            slots[i] = resolveField(frame, selection.getField(i));
        }
        return slots;
    }

    // Only the exact built-in tracer may use a known projection. Capture immutable response
    // paths up front so a delayed property can finish after the cursor has moved on.
    private @Nullable Object[] traceFields(PlannedFrame frame, PlannedSelectionSet selection, @Nullable Object[] slots) {
        if (!defaultUnboxer || selection.getProjection() == null || !(frame.getSource() instanceof Map<?, ?> source)
                || !(context.getInstrumentationState() instanceof TracingSupport tracer) || tracer.getClass() != TracingSupport.class) {
            return fetchFields(frame, selection, slots);
        }
        ResultPath path = frame.path(context, strategy.executionStepInfoFactory);
        for (int i = 0; i < slots.length; i++) {
            context.throwIfCancelled();
            PlannedField field = selection.getField(i);
            slots[i] = incrementAndCheckMaxNodesExceeded(context) ? limited(frame, field) : traceProperty(frame, path, field, tracer, source);
        }
        return slots;
    }

    private @Nullable Object traceProperty(PlannedFrame frame, ResultPath path, PlannedField field, TracingSupport tracer, Map<?, ?> source) {
        GraphQLFieldDefinition definition = assertNotNull(field.getDefinition());
        TracingSupport.TracingContext timing = tracer.beginPlannedField(path.segment(field.getKey()), frame.getSelection().getParent(), definition, true);
        Object raw = readOnce(source, field.getName());
        if (field.isCanonical(raw)) {
            timing.onEnd();
            return raw;
        }
        ExecutionStrategyParameters parameters = frame.fieldParameters(field, context, strategy.executionStepInfoFactory);
        FieldFetchingInstrumentationContext callback = FieldFetchingInstrumentationContext.nonNullCtx(
                FieldFetchingInstrumentationContext.adapter(SimpleInstrumentationContext.whenCompleted((value, failure) -> timing.onEnd())));
        Object value = FieldFetching.handleFetchedValue(strategy, context, parameters, environment(definition, parameters), callback, asFutureOrValue(raw));
        return finish(parameters, field, value);
    }

    // First-level DataLoader dispatch needs normal fetch callbacks.
    private @Nullable Object[] fetchFields(PlannedFrame frame, PlannedSelectionSet selection, @Nullable Object[] slots) {
        for (int i = 0; i < slots.length; i++) {
            PlannedField field = selection.getField(i);
            ExecutionStrategyParameters parameters = frame.fieldParameters(field, context, strategy.executionStepInfoFactory);
            slots[i] = finish(parameters, field, strategy.fetchField(context, parameters));
        }
        return slots;
    }

    private void readGetters(PlannedFrame frame, PlannedGetters getters, Object source, @Nullable Object[] slots) {
        for (int i = 0; i < slots.length; i++) {
            context.throwIfCancelled();
            PlannedField field = frame.getSelection().getField(i);
            Function<Object, @Nullable Object> getter = getters.get(i);
            if (getter == null) {
                slots[i] = resolveField(frame, field);
                getters.bind(i, field, source);
            } else {
                slots[i] = readGetter(frame, field, getter, source);
            }
        }
    }

    private @Nullable Object readGetter(PlannedFrame frame, PlannedField field,
                                        Function<Object, @Nullable Object> getter, Object source) {
        if (incrementAndCheckMaxNodesExceeded(context)) {
            return limited(frame, field);
        }
        record("getter");
        Object raw;
        try {
            raw = getter.apply(source);
        } catch (Exception error) {
            raw = exceptionallyCompletedFuture(error);
        }
        if (field.isCanonical(raw)) {
            record("scalar");
            return raw;
        }
        return unusualProperty(frame, field, raw);
    }

    /** The hidden class has already proved that the field uses the built-in String scalar. */
    public @Nullable Object readString(PlannedFrame frame, Map<?, ?> source, int index, String name) {
        context.throwIfCancelled();
        if (incrementAndCheckMaxNodesExceeded(context)) {
            return limited(frame, frame.getSelection().getField(index));
        }
        Object raw = readOnce(source, name);
        if (raw instanceof String) {
            record("scalar");
            return raw;
        }
        return unusualProperty(frame, frame.getSelection().getField(index), raw);
    }

    public @Nullable Object readSlot(PlannedFrame frame, Map<?, ?> source, PlannedField field) {
        return readSlot(frame, source, field, field.getName());
    }

    /** Entry point for a generated reader when a property is not a String. */
    public @Nullable Object readProperty(PlannedFrame frame, Map<?, ?> source, int index, String name) {
        return readSlot(frame, source, frame.getSelection().getField(index), name);
    }

    private @Nullable Object readSlot(PlannedFrame frame, Map<?, ?> source, PlannedField field, String name) {
        context.throwIfCancelled();
        if (incrementAndCheckMaxNodesExceeded(context)) {
            return limited(frame, field);
        }
        Object raw = readOnce(source, name);
        if (field.isCanonical(raw)) {
            record("scalar");
            return raw;
        }
        return unusualProperty(frame, field, raw);
    }

    private @Nullable Object limited(PlannedFrame frame, PlannedField field) {
        return complete(frame.fieldParameters(field, context, strategy.executionStepInfoFactory), field, null);
    }

    private static @Nullable Object readOnce(Map<?, ?> source, String name) {
        try {
            return source.get(name);
        } catch (Exception e) {
            return exceptionallyCompletedFuture(e);
        }
    }

    private @Nullable Object unusualProperty(PlannedFrame frame, PlannedField field, @Nullable Object raw) {
        return propertyValue(frame, field, assertNotNull(field.getDefinition()), raw);
    }

    private @Nullable Object resolveField(PlannedFrame frame, PlannedField field) {
        GraphQLFieldDefinition definition = assertNotNull(field.getDefinition());
        if (incrementAndCheckMaxNodesExceeded(context)) {
            return complete(frame.fieldParameters(field, context, strategy.executionStepInfoFactory), field, null);
        }
        DataFetcher<?> fetcher = field.fetcher();
        if (fetcher == SingletonPropertyDataFetcher.singleton() && definition.getArguments().isEmpty()
                && frame.getSource() instanceof Map<?, ?> map && defaultUnboxer) {
            return resolveProperty(frame, field, definition, map);
        }
        if (frame.isListCursor() && defaultUnboxer && definition.getArguments().isEmpty() && !(fetcher instanceof LightDataFetcher)) {
            return resolveListField(frame, field, fetcher);
        }
        ExecutionStrategyParameters parameters = frame.fieldParameters(field, context, strategy.executionStepInfoFactory);
        Supplier<DataFetchingEnvironment> environment = environment(definition, parameters);
        Object raw = FieldFetching.invoke(context, parameters, definition, environment, fetcher, fetcher);
        return fetched(parameters, field, environment, raw);
    }

    // This path is entered only with the no-op profiler. Arguments and light fetchers retain normal invocation.
    private @Nullable Object resolveListField(PlannedFrame frame, PlannedField field, DataFetcher<?> fetcher) {
        PlannedRow row = frame.snapshot();
        PlannedEnvironment metadata = new PlannedEnvironment(strategy, context, field, row);
        DataFetchingEnvironment environment = frame.environment(context, field, metadata);
        Object raw;
        try {
            raw = Async.toCompletableFutureOrMaterializedObject(fetcher.get(environment));
        } catch (Exception e) {
            raw = exceptionallyCompletedFuture(e);
        }
        if (raw instanceof CompletableFuture<?> future && canReadNow(future)) {
            record("completedFuture");
            Object value = future.getNow(null);
            return field.isCanonical(value) ? value
                    : complete(metadata.parameters(), field, strategy.unboxPossibleDataFetcherResult(context, metadata.parameters(), value));
        }
        if (field.isCanonical(raw)) {
            record("scalar");
            return raw;
        }
        if (raw instanceof CompletableFuture<?> future && future.getClass() == CompletableFuture.class
                && !context.getEngineRunningState().hasObserver()) {
            return awaitFetch(future, metadata::parameters, field, () -> environment);
        }
        return fetched(metadata.parameters(), field, () -> environment, raw);
    }

    private boolean canReadNow(CompletableFuture<?> future) {
        return (perLevel || dispatcher == DataLoaderDispatchStrategy.NO_OP) && future.getClass() == CompletableFuture.class
                && !context.getEngineRunningState().hasObserver() && future.isDone()
                && !future.isCompletedExceptionally() && context.possibleCancellation(null) == null;
    }

    private Supplier<DataFetchingEnvironment> environment(GraphQLFieldDefinition definition, ExecutionStrategyParameters parameters) {
        return FpKit.intraThreadMemoize(() -> FieldFetching.createEnvironment(strategy, definition, context, parameters));
    }

    private @Nullable Object resolveProperty(PlannedFrame frame, PlannedField field, GraphQLFieldDefinition definition, Map<?, ?> map) {
        Object raw = readOnce(map, definition.getName());
        if (field.isCanonical(raw)) {
            record("scalar");
            return raw;
        }
        return propertyValue(frame, field, definition, raw);
    }

    private static @Nullable Object asFutureOrValue(@Nullable Object raw) {
        try {
            return Async.toCompletableFutureOrMaterializedObject(raw);
        } catch (Exception e) {
            return exceptionallyCompletedFuture(e);
        }
    }

    private @Nullable Object propertyValue(PlannedFrame frame, PlannedField field, GraphQLFieldDefinition definition, @Nullable Object raw) {
        raw = asFutureOrValue(raw);
        if (!context.isSubscriptionOperation()) {
            raw = ReactiveSupport.fetchedObject(raw);
        }
        if (raw instanceof CompletableFuture || raw instanceof DataFetcherResult) {
            ExecutionStrategyParameters parameters = frame.fieldParameters(field, context, strategy.executionStepInfoFactory);
            return fetched(parameters, field, environment(definition, parameters), raw);
        }
        Object fetched = DefaultValueUnboxer.unboxValue(raw);
        if (fetched instanceof CompletableFuture) {
            return finish(frame.fieldParameters(field, context, strategy.executionStepInfoFactory), field, fetched);
        }
        return completeField(frame, null, field, fetched);
    }

    private @Nullable Object fetched(ExecutionStrategyParameters parameters, PlannedField field, Supplier<DataFetchingEnvironment> environment,
                                     @Nullable Object raw) {
        if (raw instanceof CompletableFuture<?> future && future.getClass() == CompletableFuture.class
                && !context.getEngineRunningState().hasObserver()) {
            if (canReadNow(future)) {
                record("completedFuture");
                return complete(parameters, field, strategy.unboxPossibleDataFetcherResult(context, parameters, future.getNow(null)));
            }
            return awaitFetch(future, () -> parameters, field, environment);
        }
        Object value = FieldFetching.handleFetchedValue(strategy, context, parameters, environment, FieldFetchingInstrumentationContext.NOOP, raw);
        return finish(parameters, field, value);
    }

    // The pending value and completion form one fetch phase. Only the exceptional path
    // needs an additional callback for an asynchronous exception handler.
    @SuppressWarnings("FutureReturnValueIgnored")
    private Object awaitFetch(CompletableFuture<?> raw, Supplier<ExecutionStrategyParameters> parameters, PlannedField field,
                              Supplier<DataFetchingEnvironment> environment) {
        record("async");
        CompletableFuture<@Nullable Object> result = new CompletableFuture<>();
        raw.whenComplete((value, failure) -> fetchedValue(parameters, field, environment, result, value, failure));
        return perLevel ? new PlannedFetch(result) : result;
    }

    @SuppressWarnings("FutureReturnValueIgnored")
    private void fetchedValue(Supplier<ExecutionStrategyParameters> parameters, PlannedField field,
                              Supplier<DataFetchingEnvironment> environment, CompletableFuture<@Nullable Object> result,
                              @Nullable Object value, @Nullable Throwable failure) {
        try {
            Throwable error = context.possibleCancellation(failure);
            if (error == null && (perLevel || dispatcher == DataLoaderDispatchStrategy.NO_OP) && defaultUnboxer && field.isCanonical(value)) {
                result.complete(value);
                return;
            }
            ExecutionStrategyParameters current = parameters.get();
            if (error == null) {
                finishFetch(current, field, result, value, null);
                return;
            }
            strategy.handleFetchingException(environment.get(), current, error)
                    .whenComplete((handled, handlerFailure) -> finishFetch(current, field, result, handled, handlerFailure));
        } catch (Throwable error) {
            result.completeExceptionally(error);
        }
    }

    private void finishFetch(ExecutionStrategyParameters parameters, PlannedField field,
                             CompletableFuture<@Nullable Object> result, @Nullable Object value, @Nullable Throwable failure) {
        if (failure != null) {
            result.completeExceptionally(failure);
            return;
        }
        try {
            Object unboxed = strategy.unboxPossibleDataFetcherResult(context, parameters, value);
            if (perLevel) {
                result.complete(complete(parameters, field, unboxed));
                return;
            }
            Object child = completeDispatched(parameters, field, unboxed);
            deliver(result, child);
        } catch (Throwable error) {
            result.completeExceptionally(error);
        }
    }

    // Complete the fetch phase before publishing the result, including on a nested asynchronous value.
    @SuppressWarnings("FutureReturnValueIgnored")
    private static void deliver(CompletableFuture<@Nullable Object> result, @Nullable Object child) {
        if (!(child instanceof CompletableFuture<?> pending)) {
            result.complete(child);
            return;
        }
        pending.whenComplete((value, failure) -> {
            if (failure == null) {
                result.complete(value);
            } else {
                result.completeExceptionally(failure);
            }
        });
    }

    private @Nullable Object finish(ExecutionStrategyParameters parameters, PlannedField field, @Nullable Object value) {
        if (value instanceof CompletableFuture<?> future) {
            record("async");
            if (perLevel) {
                return new PlannedFetch(future.thenApply(result -> complete(parameters, field, result)));
            }
            return future.thenCompose(result -> completeAsync(parameters, field, result));
        }
        return complete(parameters, field, value);
    }

    private CompletableFuture<@Nullable Object> completeAsync(ExecutionStrategyParameters parameters, PlannedField field, @Nullable Object value) {
        return Async.toCompletableFuture(completeDispatched(parameters, field, value));
    }

    private @Nullable Object completeDispatched(ExecutionStrategyParameters parameters, PlannedField field, @Nullable Object value) {
        dispatcher.startComplete(parameters);
        try {
            return complete(parameters, field, value);
        } finally {
            dispatcher.stopComplete(parameters);
        }
    }

    private @Nullable Object complete(ExecutionStrategyParameters parameters, PlannedField field, @Nullable Object value) {
        return completeField(null, parameters, field, value);
    }

    private @Nullable Object completeField(@Nullable PlannedFrame frame, @Nullable ExecutionStrategyParameters parameters,
                                           PlannedField field, @Nullable Object fetched) {
        try {
            Object value = context.getValueUnboxer().unbox(FetchedValue.getFetchedValue(fetched));
            GraphQLType type = assertNotNull(field.getType());
            if (value == null || type instanceof GraphQLScalarType || type instanceof GraphQLEnumType) {
                return leaf(frame, parameters, field, type, value);
            }
            if (frame != null && !perLevel && type instanceof GraphQLObjectType concrete) {
                PlannedSelectionSet selection = field.child(context, frame.getSelection(), concrete, strategy.fieldCollector);
                return executeObject(new PlannedFrame(selection, frame, field, fetched, value), null);
            }
            ExecutionStrategyParameters child = step(parameters(frame, parameters, field), field, fetched);
            return composite(child, type, value);
        } catch (Exception e) {
            return exceptionallyCompletedFuture(e);
        }
    }

    private ExecutionStrategyParameters parameters(@Nullable PlannedFrame frame, @Nullable ExecutionStrategyParameters parameters, PlannedField field) {
        return parameters == null ? assertNotNull(frame).fieldParameters(field, context, strategy.executionStepInfoFactory) : parameters;
    }

    private ExecutionStrategyParameters step(ExecutionStrategyParameters parameters, PlannedField field, @Nullable Object fetched) {
        GraphQLObjectType parent = parameters.getExecutionStepInfo().getUnwrappedNonNullTypeAs();
        ExecutionStepInfo step = strategy.createExecutionStepInfo(context, parameters, assertNotNull(field.getDefinition()), parent);
        return parameters.transform(step, FetchedValue.getLocalContext(fetched, parameters.getLocalContext()), FetchedValue.getFetchedValue(fetched));
    }

    private @Nullable Object leaf(@Nullable PlannedFrame frame, @Nullable ExecutionStrategyParameters parameters, PlannedField field,
                                  GraphQLType type, @Nullable Object value) {
        Object serialized = null;
        try {
            if (value != null) {
                serialized = serialize(type, value);
            }
        } catch (CoercingSerializeException e) {
            parameters = parameters(frame, parameters, field);
            context.addError(new SerializationError(parameters.getPath(), e));
        }
        if (serialized != null || !GraphQLTypeUtil.isNonNull(assertNotNull(field.getDefinition()).getType())) {
            return serialized;
        }
        return strategy.completeValueForNull(step(parameters(frame, parameters, field), field, null));
    }

    private @Nullable Object serialize(GraphQLType type, Object value) {
        if (type instanceof GraphQLScalarType scalar) {
            record("scalar");
            return scalar.getCoercing().serialize(value, context.getGraphQLContext(), context.getLocale());
        }
        record("enum");
        return ((GraphQLEnumType) type).serialize(value, context.getGraphQLContext(), context.getLocale());
    }

    private @Nullable Object composite(ExecutionStrategyParameters parameters, GraphQLType type, Object value) {
        if (type instanceof GraphQLList list) {
            return list(parameters, list, value);
        }
        GraphQLObjectType resolved;
        try {
            resolved = strategy.resolveType(context, parameters, type);
        } catch (UnresolvedTypeException e) {
            context.addError(new UnresolvedTypeError(parameters.getPath(), parameters.getExecutionStepInfo(), e));
            return strategy.completeValueForNull(parameters);
        }
        PlannedSelectionSet selection = children(parameters, resolved);
        ExecutionStepInfo step = parameters.getExecutionStepInfo();
        if (resolved != type) {
            step = step.changeTypeWithPreservedNonNull(resolved);
        }
        return executeObject(parameters.transform(step, selection, value), selection);
    }

    private PlannedSelectionSet children(ExecutionStrategyParameters parameters, GraphQLObjectType type) {
        PlannedSelectionSet parent = (PlannedSelectionSet) parameters.getFields();
        return parent.children(context, assertNotNull(parameters.getField()), type, strategy.fieldCollector);
    }

    private @Nullable Object list(ExecutionStrategyParameters parameters, GraphQLList list, Object value) {
        record("list");
        Iterable<@Nullable Object> items = strategy.toIterable(context, parameters, value);
        if (items == null) {
            return strategy.completeValueForNull(parameters);
        }
        GraphQLType type = GraphQLTypeUtil.unwrapNonNull(list.getWrappedType());
        int size = items instanceof Collection<?> collection ? collection.size() : 1;
        List<@Nullable Object> results = new ArrayList<>(size);
        if (type instanceof GraphQLObjectType concrete) {
            return objectList(parameters, concrete, items, size, results);
        }
        if (GraphQLTypeUtil.isInterfaceOrUnion(type) && defaultUnboxer && !perLevel) {
            return abstractList(parameters, (GraphQLNamedOutputType) type, items, results);
        }
        Class<?> canonical = PlannedField.canonicalClass(type);
        boolean pending = false;
        for (Object item : items) {
            if (incrementAndCheckMaxNodesExceeded(context)) {
                return null;
            }
            if (defaultUnboxer && item != null && item.getClass() == canonical) {
                results.add(item);
                continue;
            }
            Object fetched = strategy.unboxPossibleDataFetcherResult(context, parameters, item);
            Object element = context.getValueUnboxer().unbox(FetchedValue.getFetchedValue(fetched));
            Object result = element != null && element.getClass() == canonical
                    ? element : element(parameters, type, results.size(), fetched, element);
            pending |= result instanceof CompletableFuture;
            results.add(result);
        }
        return pending ? combine(results, null) : results;
    }

    // Type resolution reads the field arguments, declaring type and response keys. The list step
    // already has all three. Only a resolver inside the element or an error needs an indexed path.
    private @Nullable Object abstractList(ExecutionStrategyParameters list, GraphQLNamedOutputType type, Iterable<@Nullable Object> items,
                                          List<@Nullable Object> results) {
        TypeResolutionEnvironment template = RESOLVE_TYPE.parameters(context, assertNotNull(list.getField()), list.getExecutionStepInfo(), type).build();
        TypeResolver resolver = null;
        PlannedFrame first = null;
        PlannedFrame second = null;
        for (Object item : items) {
            if (incrementAndCheckMaxNodesExceeded(context)) {
                return null;
            }
            Object fetched = strategy.unboxPossibleDataFetcherResult(context, list, item);
            Object source = FetchedValue.getFetchedValue(fetched);
            Object value = DefaultValueUnboxer.unboxValue(source);
            if (value == null) {
                results.add(element(list, type, results.size(), fetched, null));
                continue;
            }
            if (resolver == null) {
                resolver = RESOLVE_TYPE.listResolver(template);
            }
            TypeResolutionEnvironment environment = template.forListElement(source, FetchedValue.getLocalContext(fetched, list.getLocalContext()));
            GraphQLObjectType resolved;
            try {
                resolved = RESOLVE_TYPE.resolveAbstractType(environment, resolver, type, parentType(first), parentType(second));
            } catch (UnresolvedTypeException failure) {
                results.add(unresolvedElement(list, results.size(), fetched, failure));
                continue;
            }
            PlannedFrame frame;
            if (PlannedSelectionSet.requiresCollection(context)) {
                frame = new PlannedFrame(children(list, resolved), list);
            } else if (first != null && first.getSelection().getParent() == resolved) {
                frame = first;
            } else {
                frame = second != null && second.getSelection().getParent() == resolved
                        ? second : new PlannedFrame(children(list, resolved), list);
                second = first;
                first = frame;
            }
            frame.moveTo(list, results.size(), fetched, value);
            results.add(executeObject(frame, null));
        }
        return combine(results, null);
    }

    private static @Nullable GraphQLObjectType parentType(@Nullable PlannedFrame frame) {
        return frame == null ? null : frame.getSelection().getParent();
    }

    private @Nullable Object unresolvedElement(ExecutionStrategyParameters list, int index, @Nullable Object fetched, UnresolvedTypeException failure) {
        ExecutionStrategyParameters element = PlannedFrame.elementParameters(strategy.executionStepInfoFactory, list, index, fetched);
        context.addError(new UnresolvedTypeError(element.getPath(), element.getExecutionStepInfo(), failure));
        return strategy.completeValueForNull(element);
    }

    private @Nullable Object objectList(ExecutionStrategyParameters list, GraphQLObjectType type, Iterable<@Nullable Object> items,
                                         int size, List<@Nullable Object> results) {
        PlannedFrame frame = null;
        MethodHandle reader = null;
        boolean previousDynamic = false;
        for (Object item : items) {
            if (incrementAndCheckMaxNodesExceeded(context)) {
                return null;
            }
            Object fetched = strategy.unboxPossibleDataFetcherResult(context, list, item);
            Object value = context.getValueUnboxer().unbox(FetchedValue.getFetchedValue(fetched));
            if (value == null) {
                results.add(element(list, type, results.size(), fetched, null));
                continue;
            }
            boolean dynamic = PlannedSelectionSet.requiresCollection(context);
            if (frame == null || dynamic || previousDynamic) {
                PlannedSelectionSet selection = children(list, type);
                reader = !dynamic && value instanceof Map ? batchReader(selection, size) : null;
                frame = new PlannedFrame(selection, list);
                previousDynamic = dynamic;
            }
            frame.moveTo(list, results.size(), fetched, value);
            results.add(executeObject(frame, reader));
        }
        return combine(results, null);
    }

    private @Nullable MethodHandle batchReader(PlannedSelectionSet selection, int size) {
        PlannedProjection projection = selection.getProjection();
        if (projection == null || !defaultUnboxer || perLevel || tracing) {
            return null;
        }
        return projection.readerForBatch(context, size);
    }

    private @Nullable Object element(ExecutionStrategyParameters list, GraphQLType type, int index, @Nullable Object fetched, @Nullable Object value) {
        ExecutionStrategyParameters parameters = PlannedFrame.elementParameters(strategy.executionStepInfoFactory, list, index, fetched);
        if (value == null) {
            return strategy.completeValueForNull(parameters);
        }
        if (type instanceof GraphQLScalarType scalar) {
            record("scalar");
            return strategy.completeValueForScalar(context, parameters, scalar, value);
        }
        if (type instanceof GraphQLEnumType enumeration) {
            record("enum");
            return strategy.completeValueForEnum(context, parameters, enumeration, value);
        }
        return composite(parameters, type, value);
    }

    private Object combine(List<@Nullable Object> slots, @Nullable List<String> keys) {
        if (slots.size() == 1 && slots.get(0) instanceof CompletableFuture<?> only) {
            return singleSlot(only, slots, keys);
        }
        PlannedAwait pending = PlannedAwait.collect(slots, false);
        if (pending == null) {
            return assemble(slots, keys);
        }
        CompletableFuture<@Nullable Object> result = new CompletableFuture<>();
        pending.whenReady((values, failure) -> finishSlots(values, keys, failure, result));
        return result;
    }

    // One slot has no sibling callbacks to coordinate. Finish through the same cancellation,
    // non-null propagation and response factory path as the general case.
    @SuppressWarnings("FutureReturnValueIgnored")
    private Object singleSlot(CompletableFuture<?> only, List<@Nullable Object> slots, @Nullable List<String> keys) {
        CompletableFuture<@Nullable Object> result = new CompletableFuture<>();
        only.whenComplete((value, failure) -> {
            slots.set(0, value);
            finishSlots(slots, keys, failure, result);
        });
        return result;
    }

    private void finishSlots(List<@Nullable Object> values, @Nullable List<String> keys, @Nullable Throwable failure,
                             CompletableFuture<@Nullable Object> result) {
        try {
            Throwable error = context.possibleCancellation(failure);
            if (error != null) {
                strategy.handleValueException(result, error, context);
                return;
            }
            result.complete(assemble(values, keys));
        } catch (Throwable error) {
            result.completeExceptionally(error);
        }
    }

    private Object assemble(List<@Nullable Object> values, @Nullable List<String> keys) {
        return keys == null ? values : context.getResponseMapFactory().createInsertionOrdered(keys, values);
    }

    private void record(String path) {
        if (trace != null) {
            trace.record(path);
        }
    }
}
