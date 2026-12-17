package graphql.contract.helper;

import graphql.GraphQLContext;
import graphql.Internal;
import graphql.schema.Coercing;
import org.jspecify.annotations.Nullable;

import java.util.Locale;

@Internal
public final class NullReturningOutputCoercing implements Coercing<Double, Double> {

    @Override
    public @Nullable Double serialize(Object value, GraphQLContext context, Locale locale) {
        return Double.valueOf((double) 0xCAFED00DL).equals(value) ? null : (double) 0xCAFEBABEL;
    }
}
