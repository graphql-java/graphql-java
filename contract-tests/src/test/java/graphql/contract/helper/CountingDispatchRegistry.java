package graphql.contract.helper;

import graphql.Internal;
import org.dataloader.DataLoaderRegistry;

import java.util.concurrent.atomic.AtomicInteger;

@Internal
public final class CountingDispatchRegistry extends DataLoaderRegistry {
    private final AtomicInteger dispatches = new AtomicInteger();

    @Override
    public void dispatchAll() {
        dispatches.incrementAndGet();
        super.dispatchAll();
    }

    public int getDispatchCount() {
        return dispatches.get();
    }
}
