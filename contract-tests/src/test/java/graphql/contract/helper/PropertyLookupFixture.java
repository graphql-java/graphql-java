package graphql.contract.helper;

import graphql.Internal;
import graphql.schema.DataFetchingEnvironment;

@Internal
@SuppressWarnings("unused")
public class PropertyLookupFixture {
    public final String publicField = "publicFieldValue";
    private final String privateField = "privateFieldValue";

    private String getPrivateProperty() {
        return "privateValue";
    }

    public String getPublicProperty() {
        return "publicValue";
    }

    public String recordProperty() {
        return "recordProperty";
    }

    public String recordArgumentMethod(DataFetchingEnvironment environment) {
        return "recordArgumentMethod";
    }

    public String recordLike() {
        return "recordLike";
    }

    public String getRecordLike() {
        return "getter";
    }

    public static boolean success() {
        return false;
    }

    public boolean getSuccess() {
        return true;
    }

    public static String message() {
        return "static record-like method";
    }

    public static String getFoo() {
        return "foo";
    }

    private String getId() {
        return "aValue";
    }

    public String getMethodWithDFE(DataFetchingEnvironment environment) {
        return "methodWithDFE";
    }

    public String getMethodWithDFE() {
        return "wrong overload";
    }

    public String getMethodWithoutDFE() {
        return "methodWithoutDFE";
    }

    private String getDefaultMethodWithDFE(DataFetchingEnvironment environment) {
        return "defaultMethodWithDFE";
    }

    private String getDefaultMethodWithDFE() {
        return "wrong overload";
    }

    private String getDefaultMethodWithoutDFE() {
        return "defaultMethodWithoutDFE";
    }

    public String getMethodWithTooManyArgs(DataFetchingEnvironment environment, String other) {
        return "wrong number of arguments";
    }

    private String getDefaultMethodWithTooManyArgs(DataFetchingEnvironment environment, String other) {
        return "wrong number of arguments";
    }

    public String getMethodWithOneArgButNotDataFetchingEnvironment(String other) {
        return "wrong argument type";
    }

    private String getDefaultMethodWithOneArgButNotDataFetchingEnvironment(String other) {
        return "wrong argument type";
    }

    public String getMethodUsesDataFetchingEnvironment(DataFetchingEnvironment environment) {
        return environment.getArgument("argument1");
    }

    private String getDefaultMethodUsesDataFetchingEnvironment(DataFetchingEnvironment environment) {
        return environment.getArgument("argument2");
    }

    @Override
    public int hashCode() {
        return 666;
    }

    @Override
    public String toString() {
        return "toString";
    }
}
