package graphql.contract.helper;

import graphql.Internal;

@Internal
public final class SecondTraitPropertySource extends FirstTraitPropertySource implements SecondPropertyTrait {
    @Override
    public String getMethodYouMustAlsoImplement() {
        return "methodYouMustAlsoImplement";
    }
}
