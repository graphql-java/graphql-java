package graphql.contract.helper;

import graphql.Internal;
import org.dataloader.ValueCache;

import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

@Internal
public final class AsyncUserValueCache implements ValueCache<String, Map<String, String>> {
    private final Map<String, Map<String, String>> entries = new ConcurrentHashMap<>(
            Map.of("a", Map.of("id", "cachedA", "name", "cachedAName")));

    @Override
    public CompletableFuture<Map<String, String>> get(String key) {
        return CompletableFuture.supplyAsync(() -> {
            Map<String, String> value = entries.get(key);
            if (value == null) {
                throw new IllegalStateException("Cache miss for " + key);
            }
            return value;
        });
    }

    @Override
    public CompletableFuture<Map<String, String>> set(String key, Map<String, String> value) {
        return CompletableFuture.supplyAsync(() -> {
            entries.put(key, value);
            return value;
        });
    }

    @Override
    public CompletableFuture<Void> delete(String key) {
        entries.remove(key);
        return CompletableFuture.completedFuture(null);
    }

    @Override
    public CompletableFuture<Void> clear() {
        entries.clear();
        return CompletableFuture.completedFuture(null);
    }
}
