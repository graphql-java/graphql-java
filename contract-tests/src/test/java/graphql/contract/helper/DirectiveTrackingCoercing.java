package graphql.contract.helper;

import graphql.GraphQLContext;
import graphql.Internal;
import graphql.execution.CoercedVariables;
import graphql.language.StringValue;
import graphql.language.Value;
import graphql.schema.Coercing;

import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

@Internal
public final class DirectiveTrackingCoercing implements Coercing<String, String> {
    private final Function<Object, Value<?>> literalConversion;
    private final String coerced;
    private final AtomicInteger parseCalls = new AtomicInteger();
    private final AtomicInteger literalCalls = new AtomicInteger();

    public DirectiveTrackingCoercing(Function<Object, Value<?>> literalConversion, String coerced) {
        this.literalConversion = literalConversion;
        this.coerced = coerced;
    }

    public DirectiveTrackingCoercing() {
        this(value -> StringValue.of((String) value), "coerced");
    }

    @Override
    public String parseValue(Object value, GraphQLContext context, Locale locale) {
        parseCalls.incrementAndGet();
        return coerced;
    }

    @Override
    public String parseLiteral(Value<?> literal, CoercedVariables variables, GraphQLContext context, Locale locale) {
        return ((StringValue) literal).getValue();
    }

    @Override
    public Value<?> valueToLiteral(Object value, GraphQLContext context, Locale locale) {
        literalCalls.incrementAndGet();
        return literalConversion.apply(value);
    }

    public int getParseCalls() {
        return parseCalls.get();
    }

    public int getLiteralCalls() {
        return literalCalls.get();
    }
}
