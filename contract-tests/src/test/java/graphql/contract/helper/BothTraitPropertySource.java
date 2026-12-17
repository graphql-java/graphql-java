package graphql.contract.helper;

import graphql.Internal;

@Internal
public final class BothTraitPropertySource implements FirstPropertyTrait, SecondPropertyTrait {
    @Override
    public String getMethodYouMustImplement() {
        return "methodYouMustImplement";
    }

    @Override
    public String getMethodYouMustAlsoImplement() {
        return "methodYouMustAlsoImplement";
    }
}
