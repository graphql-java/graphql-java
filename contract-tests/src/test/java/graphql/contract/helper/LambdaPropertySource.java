package graphql.contract.helper;

import graphql.Internal;

@Internal
public final class LambdaPropertySource {
    private final String name;
    private final int age;

    public LambdaPropertySource(String name, int age) {
        this.name = name;
        this.age = age;
    }

    public String getName() {
        return name;
    }

    public int getAge() {
        return age;
    }

    public boolean getInteresting() {
        return false;
    }

    public boolean isInteresting() {
        return true;
    }

    public Boolean getAlone() {
        return true;
    }

    public Boolean getBooleanAndNullish() {
        return null;
    }

    public String get() {
        return "get";
    }

    public String is() {
        return "is";
    }

    public String recordLike() {
        return "recordLike";
    }

    private String privateLevelMethod() {
        return "privateLevelMethod";
    }
}
