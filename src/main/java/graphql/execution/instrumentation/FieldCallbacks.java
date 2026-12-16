package graphql.execution.instrumentation;

import graphql.Internal;
import graphql.execution.instrumentation.parameters.InstrumentationExecutionStrategyParameters;
import graphql.execution.instrumentation.parameters.InstrumentationFieldCompleteParameters;
import graphql.execution.instrumentation.parameters.InstrumentationFieldFetchParameters;
import graphql.execution.instrumentation.parameters.InstrumentationFieldParameters;
import graphql.schema.DataFetcher;
import org.jspecify.annotations.NullMarked;

/**
 * Works out which of the callbacks that happen for every object or field an {@link Instrumentation} implements.  Calling the others has no
 * effect at all, so the engine and {@link ChainedInstrumentation} can leave them out, along with the parameters they would be given.
 * <p>
 * A callback counts as implemented unless we know that the method is one of our own that does nothing.
 */
@Internal
@NullMarked
public final class FieldCallbacks {

    public static final int EXECUTION_STRATEGY = 1;
    public static final int EXECUTE_OBJECT = 1 << 1;
    public static final int FIELD_EXECUTION = 1 << 2;
    public static final int FIELD_FETCH = 1 << 3;
    public static final int FIELD_FETCHING = 1 << 4;
    public static final int FIELD_COMPLETION = 1 << 5;
    public static final int FIELD_LIST_COMPLETION = 1 << 6;
    public static final int INSTRUMENT_DATA_FETCHER = 1 << 7;
    public static final int ALL = (1 << 8) - 1;

    // the values are of a JDK type so that a class loaded by someone else never holds on to our class loader
    private static final ClassValue<Integer> IMPLEMENTED_BY_CLASS = new ClassValue<>() {
        @Override
        protected Integer computeValue(Class<?> type) {
            return findImplemented(type);
        }
    };

    private FieldCallbacks() {
    }

    /**
     * @param instrumentation the instrumentation to look at
     *
     * @return the callbacks that have to be called on this instrumentation, as a combination of the constants of this class
     */
    public static int implementedBy(Instrumentation instrumentation) {
        if (ChainedInstrumentation.isPlainChain(instrumentation)) {
            return ((ChainedInstrumentation) instrumentation).fieldCallbacksOfMembers();
        }
        return IMPLEMENTED_BY_CLASS.get(instrumentation.getClass());
    }

    private static int findImplemented(Class<?> type) {
        int legacyFetch = ifImplemented(FIELD_FETCH, type, "beginFieldFetch", InstrumentationFieldFetchParameters.class, InstrumentationState.class);
        // the default beginFieldFetching() calls beginFieldFetch()
        int fetching = legacyFetch != 0 ? FIELD_FETCHING
                : ifImplemented(FIELD_FETCHING, type, "beginFieldFetching", InstrumentationFieldFetchParameters.class, InstrumentationState.class);
        return legacyFetch
                | fetching
                | ifImplemented(EXECUTION_STRATEGY, type, "beginExecutionStrategy", InstrumentationExecutionStrategyParameters.class, InstrumentationState.class)
                | ifImplemented(EXECUTE_OBJECT, type, "beginExecuteObject", InstrumentationExecutionStrategyParameters.class, InstrumentationState.class)
                | ifImplemented(FIELD_EXECUTION, type, "beginFieldExecution", InstrumentationFieldParameters.class, InstrumentationState.class)
                | ifImplemented(FIELD_COMPLETION, type, "beginFieldCompletion", InstrumentationFieldCompleteParameters.class, InstrumentationState.class)
                | ifImplemented(FIELD_LIST_COMPLETION, type, "beginFieldListCompletion", InstrumentationFieldCompleteParameters.class, InstrumentationState.class)
                | ifImplemented(INSTRUMENT_DATA_FETCHER, type, "instrumentDataFetcher", DataFetcher.class, InstrumentationFieldFetchParameters.class, InstrumentationState.class);
    }

    private static int ifImplemented(int callback, Class<?> type, String methodName, Class<?>... parameterTypes) {
        try {
            Class<?> declaringClass = type.getMethod(methodName, parameterTypes).getDeclaringClass();
            boolean doesNothing = declaringClass == Instrumentation.class || declaringClass == SimplePerformantInstrumentation.class;
            return doesNothing ? 0 : callback;
        } catch (NoSuchMethodException | LinkageError e) {
            // a class that mentions a missing class anywhere in its methods can't be inspected, yet it might well work
            return callback;
        }
    }
}
