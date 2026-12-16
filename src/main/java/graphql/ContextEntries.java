package graphql;

import graphql.execution.ResultNodesInfo;
import graphql.extensions.ExtensionsBuilder;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicIntegerFieldUpdater;
import java.util.concurrent.atomic.AtomicReferenceFieldUpdater;

/**
 * The entries of a {@link GraphQLContext}, which its builder and all contexts made by that builder share.
 * <p>
 * The engine gives every request a {@link ResultNodesInfo} and an {@link ExtensionsBuilder}, but few requests ever look at them, and many have no
 * other entries either.  So these two only get into the map, which is only made, when somebody could notice that they are missing.  Every
 * access to the map has to go through {@link #get(Object)} or {@link #map()}, which see to that.
 */
@Internal
@NullMarked
final class ContextEntries {

    private static final AtomicReferenceFieldUpdater<ContextEntries, @Nullable ResultNodesInfo> UNSEEN_NODES_INFO =
            AtomicReferenceFieldUpdater.newUpdater(ContextEntries.class, ResultNodesInfo.class, "unseenNodesInfo");
    private static final AtomicIntegerFieldUpdater<ContextEntries> UNSEEN_EXTENSIONS_BUILDERS =
            AtomicIntegerFieldUpdater.newUpdater(ContextEntries.class, "unseenExtensionsBuilders");

    // these are made and changed by one thread at a time, which holds the monitor of this object, and read by all
    private volatile @Nullable ConcurrentMap<Object, Object> map;
    /** the {@link EngineKeys} that have ever been added; one that was removed stays here */
    private volatile int seenKeys;
    private volatile boolean hadExtensionsBuilder;

    // The engine sets these without the monitor, lazily since only those who get to see the request afterwards have to know.  They are reset
    // after they were put into the map, so whoever finds them reset finds them there.
    private volatile @Nullable ResultNodesInfo unseenNodesInfo;
    /** 1 or 0 */
    private volatile int unseenExtensionsBuilders;

    /**
     * @return the map with everything in it
     */
    ConcurrentMap<Object, Object> map() {
        if (unseenNodesInfo != null || unseenExtensionsBuilders != 0) {
            addUnseen();
        }
        return ownMap();
    }

    private ConcurrentMap<Object, Object> ownMap() {
        ConcurrentMap<Object, Object> map = this.map;
        return map != null ? map : makeMap();
    }

    private synchronized ConcurrentMap<Object, Object> makeMap() {
        ConcurrentMap<Object, Object> map = this.map;
        if (map == null) {
            this.map = map = new ConcurrentHashMap<>();
        }
        return map;
    }

    private synchronized void addUnseen() {
        ConcurrentMap<Object, Object> map = ownMap();
        ResultNodesInfo nodesInfo;
        // another request with the same context may set the next one at any time
        while ((nodesInfo = unseenNodesInfo) != null) {
            map.put(ResultNodesInfo.RESULT_NODES_INFO, nodesInfo);
            UNSEEN_NODES_INFO.compareAndSet(this, nodesInfo, null);
        }
        if (unseenExtensionsBuilders != 0) {
            hadExtensionsBuilder = true;
            map.putIfAbsent(ExtensionsBuilder.class, ExtensionsBuilder.newExtensionsBuilder());
            unseenExtensionsBuilders = 0;
        }
    }

    @Nullable Object get(Object key) {
        if (key == ExtensionsBuilder.class || ResultNodesInfo.RESULT_NODES_INFO.equals(key)) {
            return map().get(key);
        }
        ConcurrentMap<Object, Object> map = this.map;
        return map == null ? null : map.get(key);
    }

    void put(Object key, Object value) {
        beforeAdding(key);
        map().put(key, value);
    }

    /**
     * Has to be called before a key is added, so whoever knows that it was added also gets to see it in {@link #mayHave(int)}.
     */
    void beforeAdding(Object key) {
        int engineKey = EngineKeys.engineKeyOf(key);
        if ((seenKeys & engineKey) != engineKey) {
            addSeenKey(engineKey);
        } else if (key == ExtensionsBuilder.class) {
            hadExtensionsBuilder = true;
        }
    }

    private synchronized void addSeenKey(int engineKey) {
        seenKeys |= engineKey;
    }

    boolean mayHave(int engineKeys) {
        return (seenKeys & engineKeys) != 0;
    }

    void putNodesInfo(ResultNodesInfo nodesInfo) {
        UNSEEN_NODES_INFO.lazySet(this, nodesInfo);
    }

    void addExtensionsBuilderIfAbsent() {
        if (!hadExtensionsBuilder || map().get(ExtensionsBuilder.class) == null) {
            UNSEEN_EXTENSIONS_BUILDERS.lazySet(this, 1);
        }
    }

    /**
     * @return true if nobody has the extensions builder yet, not even one from an earlier request
     */
    boolean hasUnseenExtensionsBuilder() {
        return unseenExtensionsBuilders != 0 && !hadExtensionsBuilder;
    }
}
