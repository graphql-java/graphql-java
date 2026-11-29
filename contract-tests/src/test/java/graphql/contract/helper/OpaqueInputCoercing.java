package graphql.contract.helper;

import graphql.GraphQLContext;
import graphql.Internal;
import graphql.schema.Coercing;

import java.util.Locale;

@Internal
public final class OpaqueInputCoercing implements Coercing<Object, Object> {
    @Override
    public Object parseValue(Object input, GraphQLContext context, Locale locale) {
        return input;
    }
}
