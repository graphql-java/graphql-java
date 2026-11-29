package graphql.contract.helper;

import graphql.Internal;

@Internal
public final class FailsOnInitialization {
    private static final String VALUE = failToInitialize();

    private static String failToInitialize() {
        throw new IllegalStateException("fixture initialization failed");
    }

    public String getValue() {
        return VALUE;
    }
}
