package graphql.execution;

import graphql.Internal;
import graphql.PublicApi;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.util.concurrent.atomic.AtomicIntegerFieldUpdater;

/**
 * This class is used to track the number of result nodes that have been created during execution.
 * After each execution the GraphQLContext contains a ResultNodeInfo object under the key {@link ResultNodesInfo#RESULT_NODES_INFO}
 * <p>
 * The number of result can be limited (and should be for security reasons) by setting the maximum number of result nodes
 * in the GraphQLContext under the key {@link ResultNodesInfo#MAX_RESULT_NODES} to an Integer
 * </p>
 */
@PublicApi
@NullMarked
public class ResultNodesInfo {

    public static final String MAX_RESULT_NODES = "__MAX_RESULT_NODES";
    public static final String RESULT_NODES_INFO = "__RESULT_NODES_INFO";

    private volatile boolean maxResultNodesExceeded;

    // The thread that starts a request makes most of its nodes, and while there is no limit it counts them apart since that needs no atomic
    // operation.  With a limit all threads use the shared counter, so only one of them can get each number.
    // Whoever keeps this object after the request must not keep the thread, which leads to its task, so there is only an owner while the operation is
    // being started.
    private static final AtomicIntegerFieldUpdater<ResultNodesInfo> NODES_OF_OWNER = AtomicIntegerFieldUpdater.newUpdater(ResultNodesInfo.class, "nodesOfOwner");
    private static final AtomicIntegerFieldUpdater<ResultNodesInfo> SHARED_NODES = AtomicIntegerFieldUpdater.newUpdater(ResultNodesInfo.class, "sharedNodes");
    private @Nullable Thread owner;
    private volatile int nodesOfOwner;
    private volatile int sharedNodes;

    @Internal
    public int incrementAndGetResultNodesCount() {
        return SHARED_NODES.incrementAndGet(this) + nodesOfOwner;
    }

    /**
     * The current thread is going to make most of the nodes, until it calls {@link #stopCountingApart()}.
     */
    @Internal
    void startCountingApart() {
        owner = Thread.currentThread();
    }

    @Internal
    void stopCountingApart() {
        owner = null;
    }

    /**
     * Counts a node when there is no limit to compare with.
     */
    @Internal
    void countUnlimitedNode() {
        if (Thread.currentThread() == owner) {
            // nobody else writes it
            NODES_OF_OWNER.lazySet(this, nodesOfOwner + 1);
        } else {
            SHARED_NODES.incrementAndGet(this);
        }
    }

    @Internal
    public void maxResultNodesExceeded() {
        this.maxResultNodesExceeded = true;
    }

    /**
     * The number of result nodes created.
     * Note: this can be higher than max result nodes because
     * a each node that exceeds the number of max nodes is set to null,
     * but still is a result node (with value null)
     *
     * @return number of result nodes created
     */
    public int getResultNodesCount() {
        return sharedNodes + nodesOfOwner;
    }

    /**
     * If the number of result nodes has exceeded the maximum allowed numbers.
     *
     * @return true if the number of result nodes has exceeded the maximum allowed numbers
     */
    public boolean isMaxResultNodesExceeded() {
        return maxResultNodesExceeded;
    }
}
