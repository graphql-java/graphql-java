package graphql.contract.helper;

import graphql.Internal;

@Internal
public final class PropertyFetcherBean {

    public final String publicField = "publicValue";

    public String getProperty() {
        return "propertyValue";
    }

    public Boolean isBooleanField() {
        return true;
    }

    public Boolean getBooleanFieldWithGet() {
        return false;
    }
}
