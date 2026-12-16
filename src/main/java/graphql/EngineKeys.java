package graphql;

import graphql.execution.ResultNodesInfo;
import graphql.execution.conditional.ConditionalNodeDecision;
import graphql.execution.values.InputInterceptor;
import org.jspecify.annotations.NullMarked;

/**
 * The settings in a {@link GraphQLContext} that the engine asks for on every field or object.  Any user code can add one at any time, so the
 * engine can't just look once per request, but most contexts never see any of them, see {@link GraphQLContext#mayHave(int)}.
 */
@Internal
@NullMarked
public final class EngineKeys {

    public static final int MAX_RESULT_NODES = 1;
    public static final int CONDITIONAL_NODE_DECISION = 1 << 1;
    public static final int INCREMENTAL_SUPPORT = 1 << 2;
    public static final int INPUT_INTERCEPTOR = 1 << 3;
    public static final int CANCELLATION_FUTURE = 1 << 4;

    private EngineKeys() {
    }

    /**
     * @return the constant that stands for the key, or 0
     */
    static int engineKeyOf(Object key) {
        if (key == ConditionalNodeDecision.class) {
            return CONDITIONAL_NODE_DECISION;
        }
        if (key == InputInterceptor.class) {
            return INPUT_INTERCEPTOR;
        }
        if (ResultNodesInfo.MAX_RESULT_NODES.equals(key)) {
            return MAX_RESULT_NODES;
        }
        if (GraphQLUnusualConfiguration.CancellationConfig.CANCELLATION_FUTURE_KEY.equals(key)) {
            return CANCELLATION_FUTURE;
        }
        return ExperimentalApi.ENABLE_INCREMENTAL_SUPPORT.equals(key) ? INCREMENTAL_SUPPORT : 0;
    }
}
