package graphql.contract.helper;

import graphql.Internal;

@Internal
public final class LinkagePropertySource {
    public String getOkThings() {
        return "ok";
    }

    public FailsOnInitialization getBrokenThings() {
        return new FailsOnInitialization();
    }
}
