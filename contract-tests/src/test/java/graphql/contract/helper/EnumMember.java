package graphql.contract.helper;

import graphql.Internal;

@Internal
public enum EnumMember {
    TWO(2),
    THREE(3);

    private final int number;

    EnumMember(int number) {
        this.number = number;
    }

    public int getNumber() {
        return number;
    }
}
