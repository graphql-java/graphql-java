package graphql.execution;

import com.google.common.collect.Maps;
import graphql.EngineKeys;
import graphql.EngineRunningState;
import graphql.ExecutionResult;
import graphql.ExecutionResultImpl;
import graphql.GraphQLContext;
import graphql.GraphQLError;
import graphql.Internal;
import graphql.Profiler;
import graphql.SerializationError;
import graphql.TrivialDataFetcher;
import graphql.TypeMismatchError;
import graphql.UnresolvedTypeError;
import graphql.collect.ImmutableMapWithNullValues;
import graphql.execution.incremental.AlternativeCallContext;
import graphql.execution.instrumentation.FieldCallbacks;
import graphql.execution.instrumentation.FieldFetchingInstrumentationContext;
import graphql.execution.instrumentation.Instrumentation;
import graphql.execution.instrumentation.InstrumentationState;
import graphql.execution.instrumentation.dataloader.ExhaustedDataLoaderDispatchStrategy;
import graphql.execution.instrumentation.dataloader.PerLevelDataLoaderDispatchStrategy;
import graphql.execution.instrumentation.parameters.InstrumentationFieldFetchParameters;
import graphql.execution.instrumentation.tracing.TracingInstrumentation;
import graphql.execution.instrumentation.tracing.TracingSupport;
import graphql.execution.reactive.ReactiveSupport;
import graphql.extensions.ExtensionsBuilder;
import graphql.introspection.Introspection;
import graphql.normalized.ExecutableNormalizedField;
import graphql.schema.Coercing;
import graphql.schema.CoercingSerializeException;
import graphql.schema.DataFetcher;
import graphql.schema.DataFetchingEnvironment;
import graphql.schema.GraphQLFieldDefinition;
import graphql.schema.GraphQLObjectType;
import graphql.schema.GraphQLSchema;
import graphql.schema.LightDataFetcher;
import graphql.util.FpKit;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.reactivestreams.Publisher;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.OptionalInt;
import java.util.OptionalLong;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Flow;
import java.util.concurrent.atomic.AtomicIntegerFieldUpdater;
import java.util.function.BiFunction;
import java.util.function.Supplier;

import static graphql.Assert.assertNotNull;
import static graphql.GraphQLUnusualConfiguration.CancellationConfig.CANCELLATION_FUTURE_KEY;
import static graphql.GraphQLUnusualConfiguration.CancellationConfig.CAPTURE_PARTIAL_RESULTS_ON_CANCEL;
import static graphql.execution.Async.asCompletionException;
import static graphql.execution.ResultNodesInfo.MAX_RESULT_NODES;
import static graphql.schema.DataFetchingEnvironmentImpl.newFieldEnvironment;

/**
 * Executes objects the way {@link AsyncExecutionStrategy} does, with the same results and the same calls to user code in the
 * same order, but without describing each step to somebody who may be watching.  {@link #of(ExecutionStrategy, ExecutionContext, ExecutionStrategyParameters)}
 * decides whether anybody is; if so the methods of {@link ExecutionStrategy} do the work.  An instrumentation may watch the fetching of
 * fields though.
 * <p>
 * <b>Places.</b>  A {@link Frame} stands for an object or a list under construction.  Every value in the response has a place, which is a
 * frame and an index in it, and paths, step infos and environments are derived from the place when user code or an error asks for them.
 * <p>
 * <b>Futures.</b>  An object or list with parts that are not ready yet is its own promise: the frame is stored where the value will be.  It counts the
 * parts it waits for and completes when there are none left, so the only futures are those of data fetchers.  An object waits twice, as
 * the DataLoader dispatching depends on it: until its fields are fetched and their completion has started, and until their values are ready.
 * A counter starts with the number of all parts, and those that turn out to be ready are taken off together at the end.  A frame that is
 * abandoned because of an exception does not get to that end and therefore never completes.
 * <p>
 * <b>What user code keeps.</b>  Environments and step infos can outlive the request, and they lead to frames.  So a frame lets go of all values as soon as
 * it is complete, see {@link Frame#release()}.
 * <p>
 * <b>Depth.</b>  Objects in objects take stack, and documents may be deep.  So only the methods that really have to are active while the objects below are
 * executed: {@link #startFields}, {@link #completeFetched}, {@link #completeValue} and {@link #completeObject} or {@link #completeList}.
 * <p>
 * <b>Plain objects.</b>  Most objects in a big response only have scalars that are read from a map or a getter, and nothing special happens to them.
 * These are written straight into the response map, see {@link #executePlainObject(PlainObject)}, and get a frame only when it turns out that they do need
 * one.  That idea, and those of taking values of the built-in scalars as they are and of tracing without environments, come from the planned
 * engine in graphql-java#4587.
 * <p>
 * Values that are futures in {@link ExecutionStrategy} are {@link Promise}s here even if they are ready, because a few things depend on it: whether
 * cancellation is checked again and which kind of list is returned.
 * <p>
 * <b>Partial results.</b>  When they were asked for, there is a future that is completed by a cancellation, and every object and list looks for it at
 * the moment at which it starts to wait.  It can appear at any time, for example with another request that has the same context.  An object with
 * such a future gives up on the fields that are not fetched when it is completed, see {@link #stopWaitingForFields}.
 */
@Internal
@NullMarked
final class PlannedExecution {

    /** instead of a fetched value, for a field that needs nothing more for now: it is finished, or somebody else is going to do that */
    private static final Object STARTED = new Object();
    private static final @Nullable Object[] NO_VALUES = {};
    /** makes {@link ObjectFrame#missingFields} so negative that it never becomes zero */
    private static final int GIVEN_UP = 1 << 30;
    private static final VarHandle VALUES = MethodHandles.arrayElementVarHandle(Object[].class);

    private static final AtomicIntegerFieldUpdater<Frame> STATE = AtomicIntegerFieldUpdater.newUpdater(Frame.class, "state");
    private static final AtomicIntegerFieldUpdater<Frame> MISSING_VALUES = AtomicIntegerFieldUpdater.newUpdater(Frame.class, "missingValues");
    private static final AtomicIntegerFieldUpdater<ObjectFrame> MISSING_FIELDS = AtomicIntegerFieldUpdater.newUpdater(ObjectFrame.class, "missingFields");

    // the ones that are most used, and that need no description of the steps other than the environment
    private static final int SUPPORTED_CALLBACKS = FieldCallbacks.FIELD_FETCH | FieldCallbacks.FIELD_FETCHING | FieldCallbacks.INSTRUMENT_DATA_FETCHER;

    private static final ExecutionStepInfoFactory STEP_INFO_FACTORY = new ExecutionStepInfoFactory();
    private static final ResolveType RESOLVE_TYPE = new ResolveType();

    private final AsyncExecutionStrategy strategy;
    private final ExecutionContext executionContext;
    /** the one of the {@link NonNullableFieldValidator}, which is another one if a custom strategy has transformed the context */
    private final ExecutionContext nonNullContext;
    private final ExecutionStrategyParameters parameters;
    private final SelectionPlan selection;
    private final PlannedField[] fields;

    private final GraphQLSchema schema;
    private final GraphQLContext graphQLContext;
    private final Locale locale;
    private final EngineRunningState engineRunningState;
    private final ResultNodesInfo resultNodesInfo;
    private final DataLoaderDispatchStrategy dispatcher;
    private final @Nullable AlternativeCallContext alternativeCallContext;
    private final ValueUnboxer valueUnboxer;
    private final boolean defaultUnboxing;
    private final ResponseMapFactory responseMapFactory;
    private final boolean defaultResponseMaps;
    private final boolean subscription;
    private final @Nullable Instrumentation fetchInstrumentation;
    /** instead of the instrumentation, if that is our own tracing */
    private final @Nullable TracingSupport tracing;
    /** if values that are only read from the source object can be taken as they are */
    private final boolean plainReads;

    private PlannedExecution(AsyncExecutionStrategy strategy, ExecutionContext executionContext, ExecutionStrategyParameters parameters, SelectionPlan selection, PlannedField[] fields) {
        this.strategy = strategy;
        this.executionContext = executionContext;
        this.nonNullContext = parameters.getNonNullFieldValidator().getExecutionContext();
        this.parameters = parameters;
        this.selection = selection;
        this.fields = fields;
        this.schema = executionContext.getGraphQLSchema();
        this.graphQLContext = executionContext.getGraphQLContext();
        this.locale = executionContext.getLocale();
        this.engineRunningState = executionContext.getEngineRunningState();
        this.resultNodesInfo = executionContext.getResultNodesInfo();
        this.dispatcher = executionContext.getDataLoaderDispatcherStrategy();
        this.alternativeCallContext = parameters.getAlternativeCallContext();
        this.valueUnboxer = executionContext.getValueUnboxer();
        this.defaultUnboxing = valueUnboxer.getClass() == DefaultValueUnboxer.class;
        this.responseMapFactory = executionContext.getResponseMapFactory();
        this.defaultResponseMaps = responseMapFactory == ResponseMapFactory.DEFAULT;
        this.subscription = executionContext.isSubscriptionOperation();
        this.tracing = tracingOf(executionContext);
        this.fetchInstrumentation = tracing == null && executionContext.isObserved(SUPPORTED_CALLBACKS) ? executionContext.getInstrumentation() : null;
        this.plainReads = defaultUnboxing && fetchInstrumentation == null;
    }

    /**
     * @param strategy         the strategy that has been asked to execute an object
     * @param executionContext the execution context
     * @param parameters       the parameters with the object and its fields
     *
     * @return the execution to use instead of the methods of the strategy, or null if the difference could be noticed
     */
    static @Nullable PlannedExecution of(ExecutionStrategy strategy, ExecutionContext executionContext, ExecutionStrategyParameters parameters) {
        SelectionPlan selection = strategy.getClass() == AsyncExecutionStrategy.class ? OwnSelectionSet.planOf(parameters.getFields()) : null;
        if (selection == null
                || executionContext.isObserved(FieldCallbacks.ALL & ~SUPPORTED_CALLBACKS)
                // objects are always executed by the query strategy, which may have been given another exception handler
                || strategy != executionContext.getQueryStrategy()
                || selection.getExecutionPlan() != executionContext.getExecutionPlan()
                || parameters.getNonNullFieldValidator().getClass() != NonNullableFieldValidator.class
                || selection.getObjectType() != parameters.getExecutionStepInfo().getUnwrappedNonNullType()
                || executionContext.getProfiler() != Profiler.NO_OP
                || executionContext.getEngineRunningState().isObserved()
                || !supportsLevels(executionContext.getDataLoaderDispatcherStrategy())
                || !selection.getExecutionPlan().hasStableFieldDefinitions()
                || !ExecutionPlan.canShareSelections(executionContext)) {
            return null;
        }
        PlannedField[] fields = selection.getPlannedFields();
        return fields == null ? null : new PlannedExecution((AsyncExecutionStrategy) strategy, executionContext, parameters, selection, fields);
    }

    /**
     * These exact classes only, since a derived class can do anything.
     */
    private static @Nullable TracingSupport tracingOf(ExecutionContext executionContext) {
        InstrumentationState state = executionContext.getInstrumentationState();
        return state != null && state.getClass() == TracingSupport.class && executionContext.getInstrumentation().getClass() == TracingInstrumentation.class
                ? (TracingSupport) state
                : null;
    }

    private static boolean supportsLevels(DataLoaderDispatchStrategy dispatcher) {
        return dispatcher == DataLoaderDispatchStrategy.NO_OP
                || dispatcher instanceof PerLevelDataLoaderDispatchStrategy
                || dispatcher instanceof ExhaustedDataLoaderDispatchStrategy;
    }

    // ---------------------------------------------------------------------------------------------------- entry points

    /**
     * Does what {@link AsyncExecutionStrategy#execute(ExecutionContext, ExecutionStrategyParameters)} does.
     */
    CompletableFuture<ExecutionResult> executeOperation() {
        if (selection.hasSchemaFields()) {
            Optional<ExecutionResult> isNotSensible = Introspection.isIntrospectionSensible(selection, executionContext);
            if (isNotSensible.isPresent()) {
                return CompletableFuture.completedFuture(isNotSensible.get());
            }
        }
        OperationFrame frame = new OperationFrame(this, selection, fields, parameters);
        CompletableFuture<ExecutionResult> executionResult = frame.getExecutionResult();
        dispatcher.executionStrategy(executionContext, parameters, fields.length);
        // each field does that too, but there may be none
        executionContext.throwIfCancelled();
        if (isPlainObject(selection)) {
            LinkedHashMap<String, @Nullable Object> response = newResponse(fields.length);
            if (startPlainFields(new PlainObject(frame), response) == null) {
                frame.response = response;
            }
        } else {
            startFields(frame, 0);
        }
        dispatcher.finishedFetching(executionContext, parameters);
        awaitFields(frame, getCancellationFuture());
        return executionResult;
    }

    /**
     * Does what {@link ExecutionStrategy#executeObject(ExecutionContext, ExecutionStrategyParameters)} does.
     *
     * @return a map or a future of one
     */
    Object executeObject() {
        OutermostFrame frame = new OutermostFrame(this, selection, fields, parameters);
        Object result;
        if (isPlainObject(selection)) {
            result = executePlainObject(new PlainObject(frame));
        } else {
            beginObject(frame.level);
            startFields(frame, 0);
            result = finishObject(frame);
        }
        return result == frame ? frame.toFuture() : result;
    }

    // ---------------------------------------------------------------------------------------------------- objects

    private void beginObject(int level) {
        executionContext.throwIfCancelled();
        dispatcher.executeObject(level, alternativeCallContext);
    }

    /**
     * All fields have been started.
     *
     * @return the response map, or the frame if it is a promise
     */
    private Object finishObject(ObjectFrame frame) {
        CompletableFuture<?> cancellation = getCancellationFuture();
        if (frame.hasAsyncFields || frame.isPromised || cancellation != null) {
            frame.isUnshared = !frame.hasAsyncFields;
            awaitFields(frame, cancellation);
            return frame;
        }
        dispatcher.executeObjectOnFieldValuesDone(frame.level, alternativeCallContext);
        if (!frame.hasPromises) {
            Map<String, @Nullable Object> response = createResponseMap(frame);
            frame.release();
            return response;
        }
        awaitValues(frame);
        return frame;
    }

    /**
     * Fetches the fields from the given one on and completes those whose value is there.
     */
    private void startFields(ObjectFrame frame, int from) {
        PlannedField[] fields = frame.fields;
        for (int index = from; index < fields.length; index++) {
            executionContext.throwIfCancelled();
            PlannedField field = fields[index];
            Object unboxed = startField(frame, index, field);
            if (unboxed != STARTED) {
                storeStarted(frame, index, completeFetched(frame, index, field, unboxed, frame.takeFromFuture()));
            }
        }
    }

    private static void storeStarted(ObjectFrame frame, int index, @Nullable Object value) {
        store(frame, index, value);
        frame.readyFields++;
    }

    /**
     * @return true if these were the last fields the object was waiting for
     */
    private static boolean fieldsDone(ObjectFrame frame, int count) {
        return MISSING_FIELDS.addAndGet(frame, -count) == 0;
    }

    /**
     * All fields have been started.
     *
     * @param cancellation the future that ends the waiting early, if any
     */
    private void awaitFields(ObjectFrame frame, @Nullable CompletableFuture<?> cancellation) {
        if (cancellation != null) {
            frame.outcome = cancellation;
        }
        if (!frame.hasAsyncFields || fieldsDone(frame, frame.readyFields + 1)) {
            afterFields(frame);
        } else if (cancellation != null) {
            cancellation.handle((result, exception) -> {
                stopWaitingForFields(frame);
                return null;
            });
        }
    }

    /**
     * Goes on with the values that are there and nulls for the fields that are not fetched yet, unless they are all fetched.  When those arrive later
     * they are completed as usual, but {@link #storeAsync} drops them.
     */
    private void stopWaitingForFields(ObjectFrame frame) {
        int missing;
        do {
            missing = frame.missingFields;
            if (missing <= 0) {
                return;
            }
        } while (!MISSING_FIELDS.compareAndSet(frame, missing, missing - GIVEN_UP));
        // the old array may still be written to
        @Nullable Object[] values = new Object[frame.values.length];
        for (int i = 0; i < values.length; i++) {
            Object value = VALUES.getAcquire(frame.values, i);
            if (value instanceof Failure && ((Failure) value).whileFetching) {
                return; // see isAbandoned()
            }
            values[i] = value;
            frame.hasPromises |= isPromise(value);
        }
        frame.values = values;
        afterFields(frame);
    }

    /**
     * After a cancellation {@link Async.CombinedBuilder#await(CompletableFuture, Async.CombinedBuilder.OnCancel)} still waits for the values, but
     * then never completes if one of them has failed.
     *
     * @return true if that is the case for this frame, which has just got the last value it was waiting for
     */
    private static boolean isAbandoned(Frame frame) {
        return frame.isCancelled && firstFailure(frame, false) != null;
    }

    /**
     * Like {@link ExecutionStrategy#getCancellationFuture(ExecutionContext)}.
     */
    private @Nullable CompletableFuture<Void> getCancellationFuture() {
        return graphQLContext.mayHave(EngineKeys.CANCELLATION_FUTURE) && capturesPartialResults() ? graphQLContext.get(CANCELLATION_FUTURE_KEY) : null;
    }

    /**
     * The fields of an object are all fetched and their completion has started, now its values have to become ready.
     */
    private void afterFields(ObjectFrame frame) {
        Throwable fieldFailure = frame.hasFailedFields ? firstFailure(frame, true) : null;
        Throwable failure = executionContext.possibleCancellation(fieldFailure);
        if (failure != null && (fieldFailure != null || !capturesPartialResults())) {
            Object outcome = frame.outcomeOf(failure);
            frame.release();
            settle(frame, outcome);
            if (fieldFailure != null) {
                frame.onFieldsException(dispatcher, alternativeCallContext, fieldFailure);
            }
            return;
        }
        try {
            frame.onFieldsDone(dispatcher, alternativeCallContext);
        } catch (Throwable e) {
            CompletionException wrapped = asCompletionException(e);
            frame.onFieldsException(dispatcher, alternativeCallContext, wrapped);
            frame.release();
            settle(frame, new Failure(wrapped, false));
            return;
        }
        awaitValues(frame);
    }

    private Map<String, @Nullable Object> createResponseMap(ObjectFrame frame) {
        Map<String, @Nullable Object> response = frame.getResponse();
        if (response != null) {
            return response;
        }
        PlannedField[] fields = frame.fields;
        @Nullable Object[] values = frame.values;
        if (!defaultResponseMaps) {
            return responseMapFactory.createInsertionOrdered(frame.selection.getKeys(), Arrays.asList(values));
        }
        Map<String, @Nullable Object> map = newResponse(values.length);
        for (int i = 0; i < values.length; i++) {
            map.put(fields[i].resultKey, values[i]);
        }
        return map;
    }

    private static LinkedHashMap<String, @Nullable Object> newResponse(int size) {
        return Maps.newLinkedHashMapWithExpectedSize(size);
    }

    // ---------------------------------------------------------------------------------------------------- plain objects

    /**
     * Only to be asked after {@link SelectionPlan#getPlannedFields()}.
     */
    private boolean isPlainObject(SelectionPlan selection) {
        return plainReads && defaultResponseMaps && selection.hasOnlyPlainLeaves();
    }

    /**
     * Executes an object of which all fields are {@link PlannedField#isPlainRead} and leaves.
     *
     * @return the response map, or the frame if it is a promise
     */
    private Object executePlainObject(PlainObject object) {
        beginObject(object.level);
        LinkedHashMap<String, @Nullable Object> response = newResponse(object.fields.length);
        ObjectFrame frame = startPlainFields(object, response);
        if (frame == null && getCancellationFuture() != null) {
            frame = object.toFrame(response);
        }
        if (frame != null) {
            return finishObject(frame);
        }
        dispatcher.executeObjectOnFieldValuesDone(object.level, alternativeCallContext);
        return response;
    }

    /**
     * Reads the fields and puts their values into the response.  At the first value that is anything out of the ordinary, or that is not allowed,
     * {@link #continueWithFrame} takes over with what is there so far.
     *
     * @return null if the response is complete, otherwise the frame that has the fields
     */
    private @Nullable ObjectFrame startPlainFields(PlainObject object, LinkedHashMap<String, @Nullable Object> response) {
        PlannedField[] fields = object.fields;
        Object source = object.source;
        Map<?, ?> properties = source instanceof Map ? (Map<?, ?>) source : null;
        TracingSupport tracing = this.tracing;
        for (int index = 0; index < fields.length; index++) {
            executionContext.throwIfCancelled();
            PlannedField field = fields[index];
            if (countNodeAndCheckLimit()) {
                ObjectFrame frame = object.toFrame(response);
                return continueWithFrame(frame, index, completeFetched(frame, index, field, null, false));
            }
            long startNanos = tracing != null ? System.nanoTime() : 0;
            Object fetched = null;
            Exception fetchException = null;
            try {
                if (field.typeName != null) {
                    fetched = field.typeName;
                } else if (properties != null) {
                    fetched = properties.get(field.propertyName);
                } else {
                    object.currentField = index;
                    fetched = assertNotNull(field.propertyReader).read(source, object);
                }
            } catch (Exception e) {
                fetchException = e;
            }
            if (fetchException != null || !isPlainValue(fetched, field.type)) {
                ObjectFrame frame = object.toFrame(response);
                FieldEnvironment environment = tracing != null ? new TracedFieldEnvironment(frame, index, startNanos) : new FieldEnvironment(frame, index);
                Object unboxed = afterFetching(frame, index, field, environment, null, fetched, fetchException);
                if (unboxed != STARTED) {
                    return continueWithFrame(frame, index, completeFetched(frame, index, field, unboxed, frame.takeFromFuture()));
                }
                startFields(frame, index + 1);
                return frame;
            }
            dispatcher.fieldFetched(object.level + 1, alternativeCallContext);
            if (tracing != null) {
                trace(tracing, object.getPath(), object.selection.getObjectType(), field, startNanos);
            }
            if (fetched != null && fetched.getClass() != field.type.serializedClass) {
                try {
                    fetched = serialize(field.type, fetched);
                } catch (Exception e) {
                    ObjectFrame frame = object.toFrame(response);
                    return continueWithFrame(frame, index, failedLeaf(frame, index, field.type, e));
                }
                if (fetched instanceof CompletableFuture) {
                    return continueWithFrame(object.toFrame(response), index, fetched);
                }
            }
            if (fetched == null && field.type.nonNull) {
                ObjectFrame frame = object.toFrame(response);
                return continueWithFrame(frame, index, completeNull(frame, index, field.type));
            }
            response.put(field.resultKey, fetched);
        }
        return null;
    }

    /**
     * @param value the completed value of the field, a promise, or a failure
     */
    private ObjectFrame continueWithFrame(ObjectFrame frame, int index, @Nullable Object value) {
        storeStarted(frame, index, value);
        startFields(frame, index + 1);
        return frame;
    }

    /**
     * @return false if the value may have to be waited for, unpacked or asked for something else before it can be serialized
     */
    private static boolean isPlainValue(@Nullable Object value, PlannedType type) {
        return value == null
                || value.getClass() == type.serializedClass
                || !(value instanceof CompletionStage
                || value instanceof DataFetcherResult
                || value instanceof Flow.Publisher
                || value instanceof Publisher
                || value instanceof Optional
                || value instanceof OptionalInt
                || value instanceof OptionalLong
                || value instanceof OptionalDouble);
    }

    private @Nullable Object failedLeaf(ObjectFrame frame, int index, PlannedType type, Exception exception) {
        if (exception instanceof CoercingSerializeException) {
            addError(new SerializationError(pathOf(frame, index), (CoercingSerializeException) exception));
            return completeNull(frame, index, type);
        }
        return failedField(frame, exception);
    }

    private static void trace(TracingSupport tracing, ResultPath parentPath, GraphQLObjectType parentType, PlannedField field, long startNanos) {
        if (tracing.isTraced(field.dataFetcher instanceof TrivialDataFetcher)) {
            long endNanos = System.nanoTime();
            tracing.addField(parentPath.segment(field.resultKey), parentType.getName(), field.getPrintedType(), field.definition.getName(), startNanos, endNanos);
        }
    }

    // ---------------------------------------------------------------------------------------------------- fetching

    /**
     * @return the fetched value for {@link #completeFetched}, which comes from a future if {@link ObjectFrame#takeFromFuture()} says so, or {@link #STARTED}
     */
    private @Nullable Object startField(ObjectFrame frame, int index, PlannedField field) {
        if (countNodeAndCheckLimit()) {
            return null;
        }
        if (field.isPlainRead && plainReads && tracing == null) {
            return startPlainField(frame, index, field);
        }
        DataFetcher<?> dataFetcher = field.dataFetcher;
        if (dataFetcher == null) {
            GraphQLFieldDefinition definition = field.definition;
            dataFetcher = schema.getCodeRegistry().getDataFetcher(frame.selection.getObjectType().getName(), definition.getName(), definition);
        }
        FieldEnvironment environment = null;
        DataFetchingEnvironment made = null;
        boolean instrumented = false;
        if (fetchInstrumentation != null) {
            ObservedFieldEnvironment observed = new ObservedFieldEnvironment(frame, index);
            environment = observed;
            DataFetcher<?> original = dataFetcher;
            dataFetcher = beginFetching(fetchInstrumentation, observed, field, original);
            instrumented = dataFetcher != original;
        } else if (tracing != null && tracing.isTraced(dataFetcher instanceof TrivialDataFetcher)) {
            environment = new TracedFieldEnvironment(frame, index, System.nanoTime());
        }
        Object fetched = null;
        Exception fetchException = null;
        try {
            if (field.hasArguments) {
                // even if the data fetcher never reads them
                environment = coerceArguments(frame, index, field, environment);
            }
            if (field.typeName != null && !instrumented) {
                fetched = field.typeName;
            } else if (field.propertyReader != null && !instrumented) {
                // the reader does not keep the supplier, so the frame can serve all of its fields
                frame.currentField = index;
                fetched = field.propertyReader.read(frame.source, environment != null ? environment : frame);
            } else if (dataFetcher instanceof LightDataFetcher) {
                if (environment == null) {
                    environment = newEnvironment(frame, index, field, null);
                }
                fetched = ((LightDataFetcher<?>) dataFetcher).get(field.definition, frame.source, environment);
            } else {
                made = environment != null ? environment.get()
                        : createEnvironment(frame, index, frame.source, frame.localContext, field.hasArguments ? frame.currentArguments : null);
                fetched = dataFetcher.get(made);
            }
        } catch (Exception e) {
            fetchException = e;
        }
        return afterFetching(frame, index, field, environment, made, fetched, fetchException);
    }

    /**
     * Does what {@link #startField} does for a field that is just read from the source object while no instrumentation watches.
     */
    private @Nullable Object startPlainField(ObjectFrame frame, int index, PlannedField field) {
        Object fetched = null;
        Exception fetchException = null;
        try {
            if (field.typeName != null) {
                fetched = field.typeName;
            } else if (frame.source instanceof Map) {
                fetched = ((Map<?, ?>) frame.source).get(field.propertyName);
            } else {
                // the reader does not keep the supplier, so the frame can serve all of its fields
                frame.currentField = index;
                fetched = assertNotNull(field.propertyReader).read(frame.source, frame);
            }
        } catch (Exception e) {
            fetchException = e;
        }
        if (fetched != null && fetched.getClass() == field.type.serializedClass) {
            dispatcher.fieldFetched(frame.level + 1, alternativeCallContext);
            frame.values[index] = fetched;
            frame.readyFields++;
            return STARTED;
        }
        return afterFetching(frame, index, field, null, null, fetched, fetchException);
    }

    /**
     * @param environment    the supplier of the environment if there is one
     * @param made           the environment if it was made without a supplier
     * @param fetched        what the data fetcher returned
     * @param fetchException or what it threw
     *
     * @return the same as {@link #startField}
     */
    private @Nullable Object afterFetching(ObjectFrame frame, int index, PlannedField field, @Nullable FieldEnvironment environment, @Nullable DataFetchingEnvironment made,
                                           @Nullable Object fetched, @Nullable Exception fetchException) {
        if (fetchException == null) {
            try {
                fetched = Async.toCompletableFutureOrMaterializedObject(fetched);
            } catch (Exception e) {
                fetchException = e;
            }
        }
        dispatcher.fieldFetched(frame.level + 1, alternativeCallContext);
        FieldFetchingInstrumentationContext fetchContext = environment != null ? environment.getFetchContext() : null;
        if (fetchContext != null) {
            fetchContext.onDispatched();
            fetchContext.onFetchedValue(fetchException != null ? CompletableFuture.failedFuture(fetchException) : fetched);
        }

        if (fetchException == null) {
            if (!subscription) {
                fetched = ReactiveSupport.fetchedObject(fetched);
            }
            if (!(fetched instanceof CompletableFuture)) {
                if (fetchContext != null) {
                    fetchContext.onCompleted(fetched, null);
                }
                Object unboxed = unboxFetched(fetched, frame.localContext);
                return unboxed instanceof CompletableFuture ? awaitUnboxed(frame, index, (CompletableFuture<?>) unboxed) : unboxed;
            }
        }

        if (fetchException != null) {
            beginAsyncFields(frame);
            onFetched(frame, index, environment != null ? environment : newEnvironment(frame, index, field, made), null, fetchException);
            return STARTED;
        }
        CompletableFuture<?> future = (CompletableFuture<?>) assertNotNull(fetched);
        boolean isReady = Async.isPlainValue(future);
        if (isReady && engineRunningState.ifCancelledMakeException() == null) {
            return unboxReady(frame, index, fetchContext, future.join());
        }
        FieldEnvironment fieldEnvironment = environment != null ? environment : newEnvironment(frame, index, field, made);
        beginAsyncFields(frame);
        if (isReady) {
            onFetched(frame, index, fieldEnvironment, future.join(), null);
        } else {
            future.handle(fieldEnvironment);
        }
        return STARTED;
    }

    /**
     * Does what {@link #onFetched} does with the value of a future, but nobody has to wait for this field.
     *
     * @return the same as {@link #startField}
     */
    private @Nullable Object unboxReady(ObjectFrame frame, int index, @Nullable FieldFetchingInstrumentationContext fetchContext, @Nullable Object fetched) {
        frame.isPromised = true;
        try {
            if (fetchContext != null) {
                fetchContext.onCompleted(fetched, null);
            }
            Object unboxed = unboxFetched(fetched, frame.localContext);
            frame.isFromFuture = true;
            return unboxed;
        } catch (Throwable e) {
            storeStarted(frame, index, failedField(frame, e));
            return STARTED;
        }
    }

    /**
     * A {@link ValueUnboxer} can turn the fetched value into a future.  The field counts as fetched, so a failure is not for the
     * {@link DataFetcherExceptionHandler}, but its value has yet to arrive.  That value is not unboxed as a fetched one again.
     *
     * @return the same as {@link #startField}
     */
    private @Nullable Object awaitUnboxed(ObjectFrame frame, int index, CompletableFuture<?> future) {
        if (Async.isPlainValue(future)) {
            frame.isPromised = true;
            frame.isFromFuture = true;
            return future.join();
        }
        beginAsyncFields(frame);
        future.handle((value, exception) -> {
            if (exception != null) {
                failField(frame, index, exception);
            } else {
                completeAsyncField(frame, index, value);
            }
            return null;
        });
        return STARTED;
    }

    /**
     * @return the data fetcher to use
     */
    private DataFetcher<?> beginFetching(Instrumentation instrumentation, ObservedFieldEnvironment environment, PlannedField field, DataFetcher<?> dataFetcher) {
        // the strategy parameters are not accessible to anybody, so they need not be those of the field
        InstrumentationFieldFetchParameters fetchParameters = new InstrumentationFieldFetchParameters(executionContext, field.definition, environment, parameters, dataFetcher instanceof TrivialDataFetcher);
        InstrumentationState state = executionContext.getInstrumentationState();
        environment.fetchContext = FieldFetchingInstrumentationContext.nonNullCtx(instrumentation.beginFieldFetching(fetchParameters, state));
        return instrumentation.instrumentDataFetcher(dataFetcher, fetchParameters, state);
    }

    /**
     * From here on another thread may finish a field.
     */
    private static void beginAsyncFields(ObjectFrame frame) {
        if (!frame.hasAsyncFields) {
            frame.hasAsyncFields = true;
            // one more, so that nothing is done before all fields have been started
            MISSING_FIELDS.lazySet(frame, frame.fields.length + 1);
        }
    }

    /**
     * From here on the arguments are settled, so that it does not matter what user code does to the context afterwards.
     *
     * @param environment the environment of the field if it already has one
     *
     * @return the environment, or null if the field still has none and its arguments are in {@link ObjectFrame#currentArguments}
     */
    private @Nullable FieldEnvironment coerceArguments(ObjectFrame frame, int index, PlannedField field, @Nullable FieldEnvironment environment) {
        frame.currentArguments = null;
        ImmutableMapWithNullValues<String, @Nullable Object> shared = environment != null && environment.isMade() ? null : getSharedArgumentValues(frame.isRepeated, field);
        if (shared == null) {
            FieldEnvironment own = environment != null ? environment : new FieldEnvironment(frame, index);
            own.get().getArguments();
            return own;
        }
        if (environment != null) {
            environment.setArguments(shared);
        } else {
            frame.currentArguments = shared;
        }
        return environment;
    }

    /**
     * For the field that is being fetched, after {@link #coerceArguments}.
     *
     * @param made the environment if there already is one
     */
    private static FieldEnvironment newEnvironment(ObjectFrame frame, int index, PlannedField field, @Nullable DataFetchingEnvironment made) {
        FieldEnvironment environment = new FieldEnvironment(frame, index);
        if (made != null) {
            environment.environmentOrArguments = made;
        } else if (field.hasArguments && frame.currentArguments != null) {
            // there are none if they could not be coerced
            environment.setArguments(frame.currentArguments);
        }
        return environment;
    }

    /**
     * @param unboxed    the value of a data fetcher after {@link #unboxFetched}, or of the future that came out of that
     * @param fromFuture if {@link ExecutionStrategy} does this in the callback of a future
     *
     * @return the completed value, a promise, or a failure
     */
    private @Nullable Object completeFetched(ObjectFrame frame, int index, PlannedField field, @Nullable Object unboxed, boolean fromFuture) {
        try {
            if (fromFuture) {
                dispatcher.startComplete(alternativeCallContext);
            }
            Object value = completeValue(frame, index, field.type, field, FetchedValue.getFetchedValue(unboxed), FetchedValue.getLocalContext(unboxed, frame.localContext));
            if (fromFuture) {
                dispatcher.stopComplete(alternativeCallContext);
            }
            return value;
        } catch (Exception e) {
            return failedField(frame, e);
        } catch (Error e) {
            if (!fromFuture) {
                throw e;
            }
            return failedField(frame, e);
        }
    }

    /**
     * A field that fails right away makes the object fail as if it had been asynchronous.
     */
    private static Failure failedField(ObjectFrame frame, Throwable exception) {
        frame.isPromised = true;
        frame.hasFailedFields = true;
        return new Failure(asCompletionException(exception), true);
    }

    private void onFetched(ObjectFrame frame, int index, FieldEnvironment environment, @Nullable Object result, @Nullable Throwable exception) {
        try {
            FieldFetchingInstrumentationContext fetchContext = environment.getFetchContext();
            Throwable failure = engineRunningState.possibleCancellation(exception);
            if (failure != null) {
                CompletableFuture<DataFetcherResult<Object>> handled = strategy.handleFetchingException(environment.get(), failure);
                if (fetchContext != null) {
                    handled = handled.thenApply(handledResult -> {
                        fetchContext.onExceptionHandled(handledResult);
                        fetchContext.onCompleted(result, exception);
                        return handledResult;
                    });
                }
                handled.handle((handledResult, handlerFailure) -> {
                    if (handlerFailure != null) {
                        failField(frame, index, handlerFailure);
                    } else {
                        unboxAsyncField(frame, index, handledResult);
                    }
                    return null;
                });
                return;
            }
            if (fetchContext != null) {
                fetchContext.onCompleted(result, null);
            }
        } catch (Throwable e) {
            failField(frame, index, e);
            return;
        }
        unboxAsyncField(frame, index, result);
    }

    private void unboxAsyncField(ObjectFrame frame, int index, @Nullable Object fetched) {
        Object unboxed;
        try {
            unboxed = unboxFetched(fetched, frame.localContext);
        } catch (Throwable e) {
            failField(frame, index, e);
            return;
        }
        completeAsyncField(frame, index, unboxed);
    }

    private void completeAsyncField(ObjectFrame frame, int index, @Nullable Object unboxed) {
        storeAsync(frame, index, completeFetched(frame, index, frame.fields[index], unboxed, true));
        if (fieldsDone(frame, 1)) {
            afterFields(frame);
        }
    }

    private void failField(ObjectFrame frame, int index, Throwable failure) {
        storeAsync(frame, index, new Failure(asCompletionException(failure), true));
        frame.hasFailedFields = true;
        if (fieldsDone(frame, 1)) {
            afterFields(frame);
        }
    }

    /**
     * Any user code can read the count or set the limit, so this is done for each node just before it is made.
     *
     * @return true if the response has more nodes than it may have
     */
    private boolean countNodeAndCheckLimit() {
        Integer limit = graphQLContext.mayHave(EngineKeys.MAX_RESULT_NODES) ? graphQLContext.get(MAX_RESULT_NODES) : null;
        if (limit == null) {
            resultNodesInfo.countUnlimitedNode();
            return false;
        }
        if (resultNodesInfo.incrementAndGetResultNodesCount() > limit) {
            resultNodesInfo.maxResultNodesExceeded();
            return true;
        }
        return false;
    }

    /**
     * @return a {@link FetchedValue} if the data fetcher returned more than a value, otherwise the value
     */
    private @Nullable Object unboxFetched(@Nullable Object fetched, @Nullable Object parentLocalContext) {
        if (!(fetched instanceof DataFetcherResult)) {
            return unbox(fetched);
        }
        DataFetcherResult<?> result = (DataFetcherResult<?>) fetched;
        List<GraphQLError> errors = result.getErrors();
        if (alternativeCallContext != null) {
            alternativeCallContext.addErrors(errors);
        } else {
            executionContext.addErrors(errors);
        }
        Map<Object, @Nullable Object> extensions = result.getExtensions();
        if (extensions != null) {
            ExtensionsBuilder extensionsBuilder = graphQLContext.get(ExtensionsBuilder.class);
            if (extensionsBuilder != null) {
                extensionsBuilder.addValues(extensions);
            }
        }
        Object localContext = result.getLocalContext();
        return new FetchedValue(unbox(result.getData()), errors, localContext != null ? localContext : parentLocalContext);
    }

    private @Nullable Object unbox(@Nullable Object value) {
        return defaultUnboxing ? DefaultValueUnboxer.unboxValue(value) : valueUnboxer.unbox(value);
    }

    // ---------------------------------------------------------------------------------------------------- completing

    /**
     * @param parent       the object or list the value belongs to
     * @param index        the index of the value in it
     * @param type         the type of the value
     * @param field        the field the value was fetched for
     * @param fetched      the value
     * @param localContext the local context
     *
     * @return the completed value or a promise
     */
    private @Nullable Object completeValue(Frame parent, int index, PlannedType type, PlannedField field, @Nullable Object fetched, @Nullable Object localContext) {
        Object value = unbox(fetched);
        if (value == null) {
            return completeNull(parent, index, type);
        }
        switch (type.kind) {
            case SCALAR:
            case ENUM:
                return completeLeaf(parent, index, type, value);
            case LIST:
                return completeList(parent, index, type, field, value, localContext);
            default:
                return completeObject(parent, index, type, field, fetched, value, localContext);
        }
    }

    private @Nullable Object completeNull(Frame parent, int index, PlannedType type) {
        if (!type.nonNull) {
            return null;
        }
        ExecutionStepInfo stepInfo = stepInfoOf(parent, index);
        NonNullableFieldWasNullException exception = NonNullableFieldWasNullException.signal(stepInfo, null);
        NonNullableFieldWasNullError error = new NonNullableFieldWasNullError(exception);
        if (alternativeCallContext != null) {
            alternativeCallContext.addError(error);
        } else {
            nonNullContext.addError(error, stepInfo.getPath());
        }
        return nonNullContext.propagateErrorsOnNonNullContractFailure() ? new Failure(exception, false) : null;
    }

    private @Nullable Object completeLeaf(Frame parent, int index, PlannedType type, Object value) {
        if (value.getClass() == type.serializedClass) {
            return value;
        }
        Object serialized;
        try {
            serialized = serialize(type, value);
        } catch (CoercingSerializeException e) {
            addError(new SerializationError(pathOf(parent, index), e));
            serialized = null;
        }
        return serialized != null ? serialized : completeNull(parent, index, type);
    }

    private @Nullable Object serialize(PlannedType type, Object value) {
        Coercing<?, ?> coercing = type.coercing;
        return coercing != null
                ? coercing.serialize(value, graphQLContext, locale)
                : assertNotNull(type.enumType).serialize(value, graphQLContext, locale);
    }

    private @Nullable Object completeObject(Frame parent, int index, PlannedType type, PlannedField field, @Nullable Object fetched, Object value, @Nullable Object localContext) {
        Supplier<ExecutionStepInfo> stepInfo = null;
        try {
            GraphQLObjectType objectType = type.objectType;
            if (objectType == null) {
                stepInfo = new StepInfo(parent, index);
                objectType = RESOLVE_TYPE.resolveType(executionContext, field.mergedField, fetched, stepInfo, type.type, localContext, type.typeResolution);
            }
            // asked for each object because any user code can change it
            if (ExecutionPlan.canShareSelections(executionContext)) {
                SelectionPlan selection = assertNotNull(field.subSelections).get(objectType);
                PlannedField[] fields = selection.getPlannedFields();
                if (fields != null && isPlainObject(selection)) {
                    PlainObject object = plainObjectIn(parent);
                    object.start(index, selection, fields, value, localContext, stepInfo);
                    return executePlainObject(object);
                }
                if (fields != null) {
                    ObjectFrame object = new ObjectFrame(parent, index, selection, fields, value, localContext, stepInfo);
                    beginObject(object.level);
                    startFields(object, 0);
                    return finishObject(object);
                }
            }
            return executeWithStrategy(parent, index, field, objectType, value, localContext, stepInfo);
        } catch (UnresolvedTypeException e) {
            ExecutionStepInfo info = stepInfo != null ? stepInfo.get() : stepInfoOf(parent, index);
            addError(new UnresolvedTypeError(info.getPath(), info, e));
            return completeNull(parent, index, type);
        }
    }

    private Object executeWithStrategy(Frame parent, int index, PlannedField field, GraphQLObjectType objectType, Object value, @Nullable Object localContext, @Nullable Supplier<ExecutionStepInfo> stepInfo) {
        // the step info keeps its coerced arguments, so it has to be the one the type resolver was given
        ExecutionStepInfo unresolvedStepInfo = stepInfo != null ? stepInfo.get() : stepInfoOf(parent, index);
        ExecutionStrategyParameters valueParameters = parameters.transform(builder -> builder
                .executionStepInfo(unresolvedStepInfo)
                .path(unresolvedStepInfo.getPath())
                .field(field.mergedField)
                .source(value)
                .localContext(localContext));
        return strategy.completeValueForObject(executionContext, valueParameters, objectType, value);
    }

    private static PlainObject plainObjectIn(Frame parent) {
        if (!(parent instanceof ListFrame)) {
            return new PlainObject(parent);
        }
        // only one thread adds the elements of a list, one after the other
        ListFrame list = (ListFrame) parent;
        PlainObject object = list.plainElement;
        if (object == null) {
            list.plainElement = object = new PlainObject(parent);
        }
        return object;
    }

    private void addError(GraphQLError error) {
        if (alternativeCallContext != null) {
            alternativeCallContext.addError(error);
        } else {
            executionContext.addError(error);
        }
    }

    // ---------------------------------------------------------------------------------------------------- lists

    private @Nullable Object completeList(Frame parent, int index, PlannedType type, PlannedField field, Object value, @Nullable Object localContext) {
        if (!FpKit.isIterable(value)) {
            addError(new TypeMismatchError(pathOf(parent, index), type.type));
            return completeNull(parent, index, type);
        }
        Iterable<@Nullable Object> elements = FpKit.toIterable(value);
        PlannedType elementType = assertNotNull(type.elementType);
        ListFrame frame = new ListFrame(parent, index, FpKit.toSize(elements).orElse(4));
        int size = 0;
        for (Object element : elements) {
            if (countNodeAndCheckLimit()) {
                // whatever has been started is left to itself
                frame.release();
                return null;
            }
            int elementIndex = size++;
            Object unboxed = unboxFetched(element, localContext);
            Object completed = completeValue(frame, elementIndex, elementType, field, FetchedValue.getFetchedValue(unboxed), FetchedValue.getLocalContext(unboxed, localContext));
            if (elementIndex == frame.values.length) {
                frame.values = Arrays.copyOf(frame.values, elementIndex * 2 + 1);
            }
            store(frame, elementIndex, completed);
        }
        frame.plainElement = null;
        if (size != frame.values.length) {
            frame.values = Arrays.copyOf(frame.values, size);
        }
        CompletableFuture<?> cancellation = getCancellationFuture();
        if (frame.hasPromises || cancellation != null) {
            frame.outcome = cancellation;
            awaitValues(frame);
            return frame;
        }
        @Nullable Object[] values = frame.values;
        frame.release();
        switch (size) {
            case 0:
                return Collections.emptyList();
            case 1:
                return Collections.singletonList(values[0]);
            default:
                return Arrays.asList(values);
        }
    }

    // ---------------------------------------------------------------------------------------------------- waiting

    /**
     * Stores a completed value.  If it is a promise then the frame will be one too.
     */
    private static void store(Frame frame, int index, @Nullable Object value) {
        frame.values[index] = value;
        if (isPromise(value)) {
            frame.hasPromises = true;
        }
    }

    private static boolean isPromise(@Nullable Object value) {
        return value instanceof Promise || value instanceof CompletableFuture;
    }

    /**
     * Stores the completed value of a field that was not ready when the object started to wait, unless the object has {@link #stopWaitingForFields stopped waiting}.
     */
    private static void storeAsync(ObjectFrame frame, int index, @Nullable Object value) {
        @Nullable Object[] values = frame.values;
        // if this is not the array from the beginning then the count says that it is too late
        VarHandle.acquireFence();
        if (frame.missingFields > 0) {
            VALUES.setRelease(values, index, value);
            if (isPromise(value)) {
                frame.hasPromises = true;
            }
        }
    }

    /**
     * All values have been added, so the frame is ready as soon as the last of them is.
     */
    private void awaitValues(Frame frame) {
        CompletableFuture<?> cancellation = (CompletableFuture<?>) frame.outcome;
        if (frame.hasPromises && !valuesDone(frame, claimPromises(frame))) {
            if (cancellation != null) {
                // the values may be there by the time this is called, even if they only came because of the cancellation
                cancellation.handle((result, exception) -> frame.isCancelled = true);
            }
            return;
        }
        settle(frame, completedValueOf(frame));
    }

    /**
     * Makes the frame wait for all values that are not ready.
     *
     * @return the number of values that are ready
     */
    private int claimPromises(Frame frame) {
        @Nullable Object[] values = frame.values;
        frame.isUnshared = false;
        MISSING_VALUES.lazySet(frame, values.length);
        int ready = 0;
        for (int i = 0; i < values.length; i++) {
            Object value = values[i];
            if (value instanceof CompletableFuture) {
                if (awaitFuture(frame, i, (CompletableFuture<?>) value)) {
                    ready++;
                }
            } else if (!(value instanceof Frame) || !((Frame) value).claim()) {
                ready++;
            }
        }
        return ready;
    }

    /**
     * A value itself can be a future when a {@link Coercing} returns one or when {@link ExecutionStrategy} has executed an object.
     *
     * @return true if it is ready
     */
    private boolean awaitFuture(Frame frame, int index, CompletableFuture<?> future) {
        boolean isReady = future.isDone();
        future.handle((result, exception) -> {
            frame.values[index] = exception != null ? new Failure(asCompletionException(exception), false) : result;
            if (!isReady && valuesDone(frame, 1) && !isAbandoned(frame)) {
                settle(frame, completedValueOf(frame));
            }
            return null;
        });
        return isReady;
    }

    /**
     * @return true if these were the last values the frame was waiting for
     */
    private static boolean valuesDone(Frame frame, int count) {
        // when nothing is ready then it is somebody else who finds the last one
        return count != 0 && MISSING_VALUES.addAndGet(frame, -count) == 0;
    }

    /**
     * Gives a frame its value and does the same for the frames around it that were only waiting for this one.
     */
    private void settle(Frame frame, @Nullable Object value) {
        Frame current = frame;
        Object outcome = value;
        while (true) {
            current.outcome = outcome;
            if (current.isUnshared) {
                STATE.lazySet(current, Frame.READY);
                return;
            }
            if (STATE.getAndSet(current, Frame.READY) == Frame.RUNNING) {
                // nobody waits yet, whoever is still busy with it will see that it is ready
                return;
            }
            Frame parent = current.parent;
            if (parent == null) {
                current.deliver();
                return;
            }
            if (!valuesDone(parent, 1) || isAbandoned(parent)) {
                return;
            }
            current = parent;
            outcome = completedValueOf(current);
        }
    }

    /**
     * All values are ready.
     *
     * @return the map or list, null or a failure
     */
    private @Nullable Object completedValueOf(Frame frame) {
        Throwable failure = firstFailure(frame, false);
        if (failure == null) {
            AbortExecutionException cancellation = engineRunningState.ifCancelledMakeException();
            if (cancellation != null && capturesPartialResults()) {
                executionContext.addError(cancellation);
            } else {
                failure = cancellation;
            }
        }
        @Nullable Object[] values = frame.values;
        for (int i = 0; i < values.length; i++) {
            if (values[i] instanceof Frame) {
                values[i] = ((Frame) values[i]).takeOutcome();
            }
        }
        Object value = failure != null ? frame.outcomeOf(failure)
                : frame instanceof ListFrame ? new ArrayList<>(Arrays.asList(values))
                : createResponseMapOrFail((ObjectFrame) frame);
        frame.release();
        return value;
    }

    private Object createResponseMapOrFail(ObjectFrame frame) {
        try {
            return createResponseMap(frame);
        } catch (Throwable e) {
            return new Failure(asCompletionException(e), false);
        }
    }

    /**
     * Any user code can change this, so it is only asked for when it matters.
     *
     * @return true if a cancelled request keeps the values that are there
     */
    private boolean capturesPartialResults() {
        return graphQLContext.getBoolean(CAPTURE_PARTIAL_RESULTS_ON_CANCEL);
    }

    private static @Nullable Throwable firstFailure(Frame frame, boolean whileFetching) {
        for (Object value : frame.values) {
            Object outcome = value instanceof Frame && !whileFetching ? ((Frame) value).outcome : value;
            if (outcome instanceof Failure && (((Failure) outcome).whileFetching || !whileFetching)) {
                return ((Failure) outcome).exception;
            }
        }
        return null;
    }

    // ---------------------------------------------------------------------------------------------------- places

    private static ResultPath pathOf(Frame parent, int index) {
        return parent instanceof ObjectFrame
                ? parent.getPath().segment(((ObjectFrame) parent).fields[index].resultKey)
                : parent.getPath().segment(index);
    }

    private ExecutionStepInfo stepInfoOf(Frame parent, int index) {
        return stepInfoOf(parent, index, null);
    }

    /**
     * @param arguments the arguments if they are known, otherwise they are coerced when somebody asks the step info for them
     */
    private ExecutionStepInfo stepInfoOf(Frame parent, int index, @Nullable ImmutableMapWithNullValues<String, @Nullable Object> arguments) {
        ResultPath path = pathOf(parent, index);
        if (parent instanceof ObjectFrame) {
            ObjectFrame object = (ObjectFrame) parent;
            PlannedField field = object.fields[index];
            return ExecutionStepInfo.newExecutionStepInfo()
                    .type(field.definition.getType())
                    .fieldDefinition(field.definition)
                    .fieldContainer(object.selection.getObjectType())
                    .field(field.mergedField)
                    .path(path)
                    .parentInfo(object.getStepInfo())
                    .arguments(argumentsOf(object.isRepeated, field, arguments))
                    .build();
        }
        return STEP_INFO_FACTORY.newExecutionStepInfoForListElement(parent.getStepInfo(), path);
    }

    private Supplier<ImmutableMapWithNullValues<String, @Nullable Object>> argumentsOf(boolean isRepeated, PlannedField field, @Nullable ImmutableMapWithNullValues<String, @Nullable Object> known) {
        if (known != null) {
            return () -> known;
        }
        if (!field.hasArguments) {
            return ImmutableMapWithNullValues::emptyMap;
        }
        // user code may be called for the values, so they are coerced once for each step info, like ExecutionStepInfoFactory does
        return FpKit.intraThreadMemoize(() -> {
            ImmutableMapWithNullValues<String, @Nullable Object> shared = getSharedArgumentValues(isRepeated, field);
            return shared != null ? shared
                    : field.getPreparedArguments(schema.getCodeRegistry()).getValues(executionContext.getCoercedVariables(), graphQLContext, locale);
        });
    }

    /**
     * Coerces the arguments for all objects at once if there is no way to tell the difference.
     *
     * @param isRepeated {@link ObjectFrame#isRepeated} of the object that has the field
     *
     * @return the values or null if they have to be coerced on each fetch, or if there is only this one
     */
    private @Nullable ImmutableMapWithNullValues<String, @Nullable Object> getSharedArgumentValues(boolean isRepeated, PlannedField field) {
        PreparedArguments arguments = field.getPreparedArguments(schema.getCodeRegistry());
        if (!arguments.dependOnlyOnVariables(graphQLContext)) {
            return null;
        }
        if (arguments.areConstant()) {
            return arguments.getValues(executionContext.getCoercedVariables(), graphQLContext, locale);
        }
        return isRepeated && field.isKept ? executionContext.getArgumentValues(field, arguments) : null;
    }

    /**
     * @param arguments the arguments if they are known
     */
    private DataFetchingEnvironment createEnvironment(ObjectFrame frame, int index, @Nullable Object source, @Nullable Object localContext, @Nullable ImmutableMapWithNullValues<String, @Nullable Object> arguments) {
        PlannedField field = frame.fields[index];
        GraphQLObjectType parentType = frame.selection.getObjectType();
        StepInfo stepInfo = arguments != null ? new StepInfoWithArguments(frame, index, arguments) : new StepInfo(frame, index);
        return newFieldEnvironment(executionContext, field.definition, parentType, field.mergedField, source, localContext,
                frame.level + 1, alternativeCallContext, stepInfo, stepInfo::getNormalizedField);
    }

    /**
     * A value that would be a future in {@link ExecutionStrategy}.
     */
    private abstract static class Promise {
    }

    private static final class Failure extends Promise {
        final Throwable exception;
        /** if the field itself failed, as opposed to its value */
        final boolean whileFetching;

        Failure(Throwable exception, boolean whileFetching) {
            this.exception = exception;
            this.whileFetching = whileFetching;
        }
    }

    /**
     * An object or list under construction, and the promise of it.
     */
    private abstract static class Frame extends Promise {
        static final int RUNNING = 0;
        static final int AWAITED = 1;
        static final int READY = 2;

        final PlannedExecution execution;
        final @Nullable Frame parent;
        final int indexInParent;
        @Nullable Object[] values;
        // derived from the parent when asked for; immutable, so it does not matter if two threads do that
        @Nullable ResultPath path;
        @Nullable ExecutionStepInfo stepInfo;

        // written before a counter is changed and read after it has become zero
        boolean hasPromises;
        /** if no other thread can know this frame yet, so that it needs no atomic operation */
        boolean isUnshared;
        /** if the future that ends the waiting early was completed while this was waiting for its values */
        boolean isCancelled;
        /** the value or failure once this is ready, and before that the future that ends the waiting early, if any */
        @Nullable Object outcome;

        volatile int state;
        volatile int missingValues;

        Frame(PlannedExecution execution, @Nullable Frame parent, int indexInParent, int size) {
            this.execution = execution;
            this.parent = parent;
            this.indexInParent = indexInParent;
            this.values = new Object[size];
        }

        /**
         * @return true if whoever makes this frame ready will tell its parent, false if it is ready already
         */
        boolean claim() {
            return state != READY && STATE.compareAndSet(this, RUNNING, AWAITED);
        }

        /**
         * The value has been made, or there will be none.  What is left is the place, which environments and step infos lead to.
         */
        void release() {
            values = NO_VALUES;
        }

        /**
         * @return the outcome, which nobody else is going to ask for
         */
        @Nullable Object takeOutcome() {
            Object outcome = this.outcome;
            this.outcome = null;
            return outcome;
        }

        ResultPath getPath() {
            ResultPath path = this.path;
            if (path == null) {
                this.path = path = pathOf(assertNotNull(parent), indexInParent);
            }
            return path;
        }

        ExecutionStepInfo getStepInfo() {
            ExecutionStepInfo stepInfo = this.stepInfo;
            if (stepInfo == null) {
                this.stepInfo = stepInfo = createStepInfo();
            }
            return stepInfo;
        }

        ExecutionStepInfo createStepInfo() {
            return execution.stepInfoOf(assertNotNull(parent), indexInParent);
        }

        /**
         * @param failure the failure of one of the values
         *
         * @return what that makes of this object or list: null, or a failure too
         */
        @Nullable Object outcomeOf(Throwable failure) {
            Throwable cause = failure instanceof CompletionException ? failure.getCause() : failure;
            if (cause instanceof NonNullableFieldWasNullException) {
                NonNullableFieldWasNullException nonNullException = (NonNullableFieldWasNullException) cause;
                ExecutionStepInfo parentInfo = nonNullException.getExecutionStepInfo().getParent();
                return parentInfo != null && parentInfo.isNonNullType()
                        ? new Failure(NonNullableFieldWasNullException.signal(parentInfo, nonNullException), false)
                        : null;
            }
            if (cause instanceof AbortExecutionException) {
                execution.executionContext.addError((AbortExecutionException) cause);
                return null;
            }
            return new Failure(failure, false);
        }

        /**
         * Hands the outcome to whoever is outside of this execution.
         */
        void deliver() {
            throw new IllegalStateException("only for the outermost frame");
        }
    }

    private static final class ListFrame extends Frame {
        /** used for one element after the other while they are added */
        @Nullable PlainObject plainElement;

        ListFrame(Frame parent, int indexInParent, int expectedSize) {
            super(parent.execution, parent, indexInParent, expectedSize);
        }

        @Override
        void release() {
            super.release();
            plainElement = null;
        }
    }

    /**
     * Also supplies the environment of the field that is being read at the moment.
     */
    private static class ObjectFrame extends Frame implements Supplier<DataFetchingEnvironment> {
        final SelectionPlan selection;
        final PlannedField[] fields;
        @Nullable Object source;
        @Nullable Object localContext;
        final int level;
        /** if there may be other objects at the same place of the operation */
        final boolean isRepeated;
        /** the step info before the type was resolved, if it was asked for */
        final @Nullable Supplier<ExecutionStepInfo> unresolvedStepInfo;
        int currentField;
        /** of the field that is being fetched, unless it has none or its environment has them */
        @Nullable ImmutableMapWithNullValues<String, @Nullable Object> currentArguments;
        /** the number of fields that are done when they have all been started, not counting those that have been asynchronous */
        int readyFields;

        /** if some fields may be finished by somebody else */
        boolean hasAsyncFields;
        /** if this is a promise although no field was asynchronous */
        boolean isPromised;
        /** if the value that has just been fetched comes from a future */
        boolean isFromFuture;
        boolean hasFailedFields;
        volatile int missingFields;

        ObjectFrame(Frame parent, int indexInParent, SelectionPlan selection, PlannedField[] fields, Object source, @Nullable Object localContext, @Nullable Supplier<ExecutionStepInfo> unresolvedStepInfo) {
            super(parent.execution, parent, indexInParent, fields.length);
            this.selection = selection;
            this.fields = fields;
            this.source = source;
            this.localContext = localContext;
            this.level = levelBelow(parent);
            this.isRepeated = !(parent instanceof ObjectFrame) || ((ObjectFrame) parent).isRepeated;
            this.unresolvedStepInfo = unresolvedStepInfo;
        }

        ObjectFrame(PlannedExecution execution, SelectionPlan selection, PlannedField[] fields, ExecutionStrategyParameters parameters, boolean isRepeated) {
            super(execution, null, 0, fields.length);
            this.selection = selection;
            this.fields = fields;
            this.source = parameters.getSource();
            this.localContext = parameters.getLocalContext();
            this.path = parameters.getPath();
            this.stepInfo = parameters.getExecutionStepInfo();
            this.level = path.getLevel();
            this.isRepeated = isRepeated;
            this.unresolvedStepInfo = null;
        }

        static int levelBelow(Frame frame) {
            // the elements of a list are on the level of the list
            Frame enclosing = frame;
            while (enclosing instanceof ListFrame) {
                enclosing = assertNotNull(enclosing.parent);
            }
            return ((ObjectFrame) enclosing).level + 1;
        }

        @Override
        ExecutionStepInfo createStepInfo() {
            ExecutionStepInfo unresolved = unresolvedStepInfo != null ? unresolvedStepInfo.get() : super.createStepInfo();
            return unresolved.changeTypeWithPreservedNonNull(selection.getObjectType());
        }

        @Override
        public DataFetchingEnvironment get() {
            return execution.createEnvironment(this, currentField, source, localContext, fields[currentField].hasArguments ? currentArguments : null);
        }

        boolean takeFromFuture() {
            if (!isFromFuture) {
                return false;
            }
            isFromFuture = false;
            return true;
        }

        /**
         * @return the finished response, if it was made without storing values here
         */
        @Nullable Map<String, @Nullable Object> getResponse() {
            return null;
        }

        @Override
        void release() {
            super.release();
            source = null;
            if (missingFields >= 0) {
                localContext = null;
            } // otherwise there are fields that will still be completed
        }

        void onFieldsDone(DataLoaderDispatchStrategy dispatcher, @Nullable AlternativeCallContext alternativeCallContext) {
            dispatcher.executeObjectOnFieldValuesDone(level, alternativeCallContext);
        }

        void onFieldsException(DataLoaderDispatchStrategy dispatcher, @Nullable AlternativeCallContext alternativeCallContext, Throwable exception) {
            dispatcher.executeObjectOnFieldValuesDone(level, alternativeCallContext);
        }
    }

    /**
     * The place of an object that has no frame, or not yet.  It is reused for all elements of a list.
     * <p>
     * Also supplies the environment of the field that is being read at the moment, which only few getters ask for.
     */
    private static final class PlainObject implements Supplier<DataFetchingEnvironment> {
        private final @Nullable Frame parent;
        final int level;
        private int indexInParent;
        SelectionPlan selection;
        PlannedField[] fields;
        @Nullable Object source;
        @Nullable Object localContext;
        @Nullable Supplier<ExecutionStepInfo> unresolvedStepInfo;
        int currentField;
        private @Nullable ObjectFrame frame;
        private @Nullable ResultPath path;

        @SuppressWarnings("NullAway") // start() is called before anything else
        PlainObject(Frame parent) {
            this.parent = parent;
            this.level = ObjectFrame.levelBelow(parent);
        }

        /**
         * @param frame the frame of the object, for one that has it from the beginning
         */
        PlainObject(ObjectFrame frame) {
            this.parent = null;
            this.level = frame.level;
            this.selection = frame.selection;
            this.fields = frame.fields;
            this.source = frame.source;
            this.localContext = frame.localContext;
            this.frame = frame;
        }

        void start(int indexInParent, SelectionPlan selection, PlannedField[] fields, Object source, @Nullable Object localContext, @Nullable Supplier<ExecutionStepInfo> unresolvedStepInfo) {
            this.indexInParent = indexInParent;
            this.selection = selection;
            this.fields = fields;
            this.source = source;
            this.localContext = localContext;
            this.unresolvedStepInfo = unresolvedStepInfo;
            this.frame = null;
            this.path = null;
        }

        ResultPath getPath() {
            ResultPath path = this.path;
            if (path == null) {
                this.path = path = frame != null ? frame.getPath() : pathOf(assertNotNull(parent), indexInParent);
            }
            return path;
        }

        private ObjectFrame getFrame() {
            ObjectFrame frame = this.frame;
            if (frame == null) {
                this.frame = frame = new ObjectFrame(assertNotNull(parent), indexInParent, selection, fields, assertNotNull(source), localContext, unresolvedStepInfo);
            }
            return frame;
        }

        /**
         * @param response the values of the first fields
         */
        ObjectFrame toFrame(Map<String, @Nullable Object> response) {
            ObjectFrame frame = getFrame();
            for (Object value : response.values()) {
                frame.values[frame.readyFields++] = value;
            }
            return frame;
        }

        @Override
        public DataFetchingEnvironment get() {
            ObjectFrame frame = getFrame();
            return frame.execution.createEnvironment(frame, currentField, source, localContext, null);
        }
    }

    /**
     * An object that somebody else is waiting for.
     */
    private static final class OutermostFrame extends ObjectFrame {
        private @Nullable CompletableFuture<@Nullable Object> future;

        OutermostFrame(PlannedExecution execution, SelectionPlan selection, PlannedField[] fields, ExecutionStrategyParameters parameters) {
            super(execution, selection, fields, parameters, true);
        }

        CompletableFuture<@Nullable Object> toFuture() {
            CompletableFuture<@Nullable Object> future = new CompletableFuture<>();
            this.future = future;
            if (!claim()) {
                deliver();
            }
            return future;
        }

        @Override
        void deliver() {
            CompletableFuture<@Nullable Object> future = assertNotNull(this.future);
            this.future = null;
            Object outcome = takeOutcome();
            if (outcome instanceof Failure) {
                future.completeExceptionally(((Failure) outcome).exception);
            } else {
                future.complete(outcome);
            }
        }
    }

    /**
     * The root object of an operation.
     */
    private static final class OperationFrame extends ObjectFrame {
        private @Nullable CompletableFuture<ExecutionResult> executionResult = new CompletableFuture<>();
        @Nullable Map<String, @Nullable Object> response;

        OperationFrame(PlannedExecution execution, SelectionPlan selection, PlannedField[] fields, ExecutionStrategyParameters parameters) {
            super(execution, selection, fields, parameters, false);
            STATE.lazySet(this, AWAITED);
        }

        CompletableFuture<ExecutionResult> getExecutionResult() {
            return assertNotNull(executionResult);
        }

        @Override
        @Nullable Map<String, @Nullable Object> getResponse() {
            return response;
        }

        @Override
        void release() {
            super.release();
            response = null;
        }

        @Override
        void onFieldsDone(DataLoaderDispatchStrategy dispatcher, @Nullable AlternativeCallContext alternativeCallContext) {
            dispatcher.executionStrategyOnFieldValuesInfo(Collections.emptyList(), execution.parameters);
        }

        @Override
        void onFieldsException(DataLoaderDispatchStrategy dispatcher, @Nullable AlternativeCallContext alternativeCallContext, Throwable exception) {
            dispatcher.executionStrategyOnFieldValuesException(exception, execution.parameters);
        }

        @Override
        Object outcomeOf(Throwable failure) {
            // the whole operation has no data, see deliver()
            return new Failure(failure, false);
        }

        @SuppressWarnings("unchecked")
        @Override
        void deliver() {
            CompletableFuture<ExecutionResult> executionResult = getExecutionResult();
            this.executionResult = null;
            Object outcome = takeOutcome();
            if (outcome instanceof Failure) {
                execution.strategy.handleNonNullException(execution.executionContext, executionResult, ((Failure) outcome).exception);
            } else {
                executionResult.complete(new ExecutionResultImpl(outcome, execution.executionContext.getErrors()));
            }
        }
    }

    /**
     * Creates the environment of a field when it is first asked for.  It also is the callback for a future with the fetched value.
     */
    private static class FieldEnvironment implements Supplier<DataFetchingEnvironment>, BiFunction<@Nullable Object, @Nullable Throwable, @Nullable Object> {
        final ObjectFrame frame;
        final int index;
        // the frame does not have these any more if somebody keeps this supplier and uses it later
        private final @Nullable Object source;
        private final @Nullable Object localContext;
        /** the environment, or before it is made the arguments, if they are known; in one field as there may be very many of these objects */
        private @Nullable Object environmentOrArguments;

        FieldEnvironment(ObjectFrame frame, int index) {
            this.frame = frame;
            this.index = index;
            this.source = frame.source;
            this.localContext = frame.localContext;
        }

        boolean isMade() {
            return environmentOrArguments instanceof DataFetchingEnvironment;
        }

        /**
         * To be called before anybody asks for the environment
         */
        void setArguments(ImmutableMapWithNullValues<String, @Nullable Object> arguments) {
            environmentOrArguments = arguments;
        }

        @SuppressWarnings("unchecked")
        @Override
        public DataFetchingEnvironment get() {
            Object known = environmentOrArguments;
            if (known instanceof DataFetchingEnvironment) {
                return (DataFetchingEnvironment) known;
            }
            DataFetchingEnvironment environment = frame.execution.createEnvironment(frame, index, source, localContext, (ImmutableMapWithNullValues<String, @Nullable Object>) known);
            environmentOrArguments = environment;
            return environment;
        }

        /**
         * @return the context of an instrumentation that watches the fetching
         */
        @Nullable FieldFetchingInstrumentationContext getFetchContext() {
            return null;
        }

        @Override
        public @Nullable Object apply(@Nullable Object result, @Nullable Throwable exception) {
            frame.execution.onFetched(frame, index, this, result, exception);
            return null;
        }
    }

    private static final class ObservedFieldEnvironment extends FieldEnvironment {
        @Nullable FieldFetchingInstrumentationContext fetchContext;

        ObservedFieldEnvironment(ObjectFrame frame, int index) {
            super(frame, index);
        }

        @Override
        @Nullable FieldFetchingInstrumentationContext getFetchContext() {
            return fetchContext;
        }
    }

    /**
     * What {@link TracingInstrumentation} does for a field.
     */
    private static final class TracedFieldEnvironment extends FieldEnvironment implements FieldFetchingInstrumentationContext {
        private final long startNanos;

        TracedFieldEnvironment(ObjectFrame frame, int index, long startNanos) {
            super(frame, index);
            this.startNanos = startNanos;
        }

        @Override
        FieldFetchingInstrumentationContext getFetchContext() {
            return this;
        }

        @Override
        public void onDispatched() {
        }

        @Override
        public void onCompleted(@Nullable Object result, @Nullable Throwable exception) {
            trace(assertNotNull(frame.execution.tracing), frame.getPath(), frame.selection.getObjectType(), frame.fields[index], startNanos);
        }
    }

    /**
     * Supplies the step info of a value, always the same one because that keeps the coerced arguments.
     */
    private static class StepInfo implements Supplier<ExecutionStepInfo> {
        private final Frame frame;
        private final int index;
        private @Nullable ExecutionStepInfo stepInfo;

        StepInfo(Frame frame, int index) {
            this.frame = frame;
            this.index = index;
        }

        @Nullable ImmutableMapWithNullValues<String, @Nullable Object> getArguments() {
            return null;
        }

        /**
         * Only for the field of an object.
         */
        ExecutableNormalizedField getNormalizedField() {
            ObjectFrame object = (ObjectFrame) frame;
            return object.execution.executionContext.getNormalizedQueryTree().get()
                    .getNormalizedField(object.fields[index].mergedField, object.selection.getObjectType(), get().getPath());
        }

        @Override
        public ExecutionStepInfo get() {
            ExecutionStepInfo stepInfo = this.stepInfo;
            if (stepInfo == null) {
                this.stepInfo = stepInfo = frame.execution.stepInfoOf(frame, index, getArguments());
            }
            return stepInfo;
        }
    }

    private static final class StepInfoWithArguments extends StepInfo {
        private final ImmutableMapWithNullValues<String, @Nullable Object> arguments;

        StepInfoWithArguments(Frame frame, int index, ImmutableMapWithNullValues<String, @Nullable Object> arguments) {
            super(frame, index);
            this.arguments = arguments;
        }

        @Override
        ImmutableMapWithNullValues<String, @Nullable Object> getArguments() {
            return arguments;
        }
    }
}
