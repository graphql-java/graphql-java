package graphql.contract.helper;

import graphql.Internal;

import java.util.AbstractList;

@Internal
public final class ThrowingOutputList extends AbstractList<Object> {

    @Override
    public Object get(int index) {
        throw new IllegalStateException("Simulated failure");
    }

    @Override
    public int size() {
        return 1;
    }
}
