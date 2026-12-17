package graphql.contract.helper;

import graphql.Internal;

@Internal
public final class AmbiguousLambdaPropertySource {
    public String getRecordLike() {
        return "getRecordLike";
    }

    public String recordLike() {
        return "recordLike";
    }

    public String gettingConfused() {
        return "gettingConfused";
    }

    public String getTingConfused() {
        return "getTingConfused";
    }

    public boolean issues() {
        return true;
    }

    public boolean isSues() {
        return false;
    }
}
