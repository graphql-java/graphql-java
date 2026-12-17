package graphql.contract.helper;

import graphql.Internal;

@Internal
public class InheritedPropertyLookupFixture extends PropertyLookupFixture {
    public static String getBar() {
        return "bar";
    }
}
