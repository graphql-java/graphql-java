package graphql.contract.helper;

import graphql.Internal;

@Internal
public class FirstTraitPropertySource implements FirstPropertyTrait {
    @Override
    public String getMethodYouMustImplement() {
        return "methodYouMustImplement";
    }
}
