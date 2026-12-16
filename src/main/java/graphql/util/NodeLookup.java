package graphql.util;

import com.google.common.collect.Maps;
import graphql.Internal;
import graphql.language.NamedNode;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.Map;

/**
 * Finds arguments or the fields of an object literal by name. If a name is repeated, which validation does not allow, the last one counts.
 */
@Internal
@NullMarked
public final class NodeLookup<T extends NamedNode<?>> {
    private static final int MAX_SCANNED = 8;

    private final List<T> nodes;
    private final @Nullable Map<String, T> byName;

    public NodeLookup(List<T> nodes) {
        this.nodes = nodes;
        this.byName = nodes.size() > MAX_SCANNED ? index(nodes) : null;
    }

    private static <T extends NamedNode<?>> Map<String, T> index(List<T> nodes) {
        Map<String, T> result = Maps.newHashMapWithExpectedSize(nodes.size());
        for (T node : nodes) {
            result.put(node.getName(), node);
        }
        return result;
    }

    public @Nullable T get(String name) {
        if (byName != null) {
            return byName.get(name);
        }
        // names can be very long and differ only at the end, but each knows its hash code
        int hash = name.hashCode();
        for (int i = nodes.size() - 1; i >= 0; i--) {
            T node = nodes.get(i);
            String nodeName = node.getName();
            if (nodeName != null && nodeName.hashCode() == hash && nodeName.equals(name)) {
                return node;
            }
        }
        return null;
    }
}
