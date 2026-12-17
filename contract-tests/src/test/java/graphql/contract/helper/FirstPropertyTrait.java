package graphql.contract.helper;

import graphql.Internal;

@Internal
public interface FirstPropertyTrait {
    String getMethodYouMustImplement();

    default String getMethodThatIsADefault() {
        return "methodThatIsADefault";
    }
}
