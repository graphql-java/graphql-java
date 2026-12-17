package graphql.contract.helper;

import graphql.GraphQLContext;
import graphql.Internal;
import graphql.schema.Coercing;
import graphql.schema.CoercingParseValueException;
import graphql.schema.CoercingSerializeException;

import java.util.Locale;
import java.util.Map;

@Internal
public final class ExecutionFailureCoercing implements Coercing<String, String> {
    @Override
    public String parseValue(Object input, GraphQLContext context, Locale locale) {
        throw CoercingParseValueException.newCoercingParseValueException()
                .message("parseValue message").extensions(Map.of("parseValue", true)).build();
    }

    @Override
    public String serialize(Object value, GraphQLContext context, Locale locale) {
        throw CoercingSerializeException.newCoercingSerializeException()
                .message("serialize message").extensions(Map.of("serialize", true)).build();
    }
}
