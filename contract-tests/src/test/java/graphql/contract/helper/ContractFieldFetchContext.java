package graphql.contract.helper;

import graphql.Internal;
import graphql.execution.instrumentation.FieldFetchingInstrumentationContext;

import java.util.List;

@Internal
public final class ContractFieldFetchContext implements FieldFetchingInstrumentationContext {
    private final String name;
    private final List<String> events;

    public ContractFieldFetchContext(String name, List<String> events) {
        this.name = name;
        this.events = events;
    }

    @Override
    public void onDispatched() {
        events.add(name + "-dispatched");
    }

    @Override
    public void onFetchedValue(Object value) {
        events.add(name + "-fetched-" + value);
    }

    @Override
    public void onCompleted(Object result, Throwable failure) {
        events.add(name + "-completed-" + result);
    }
}
