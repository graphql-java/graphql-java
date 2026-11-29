package graphql.contract.helper;

import graphql.Internal;

@Internal
public interface SecondPropertyTrait {
    String getMethodYouMustAlsoImplement();

    default String getMethodThatIsAlsoADefault() {
        return "methodThatIsAlsoADefault";
    }
}
