package graphql.contract.helper;

import graphql.Internal;

@Internal
public final class LegacyInputDefault {
    public final int foo = 3;

    public String getBar() {
        return "HELLO";
    }
}
