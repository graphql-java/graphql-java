package graphql.contract.helper;

import graphql.ErrorClassification;
import graphql.GraphQLError;
import graphql.Internal;

import java.util.Map;

@Internal
public final class StructuredErrorClassification implements ErrorClassification {
    @Override
    public Object toSpecification(GraphQLError error) {
        return Map.of("statusCode", 200, "reason", "Bad juj ju");
    }
}
