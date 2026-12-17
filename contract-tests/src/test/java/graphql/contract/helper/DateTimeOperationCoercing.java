package graphql.contract.helper;

import graphql.GraphQLContext;
import graphql.Internal;
import graphql.language.StringValue;
import graphql.schema.Coercing;
import graphql.schema.CoercingParseValueException;

import java.time.ZonedDateTime;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;

@Internal
public final class DateTimeOperationCoercing implements Coercing<ZonedDateTime, ZonedDateTime> {
    private final AtomicInteger parseCount = new AtomicInteger();

    @Override
    public ZonedDateTime parseValue(Object input, GraphQLContext context, Locale locale) {
        parseCount.incrementAndGet();
        if (input instanceof String text) {
            return ZonedDateTime.parse(text);
        }
        throw new CoercingParseValueException("Expected a string");
    }

    @Override
    public ZonedDateTime serialize(Object value, GraphQLContext context, Locale locale) {
        return (ZonedDateTime) value;
    }

    @Override
    public StringValue valueToLiteral(Object value, GraphQLContext context, Locale locale) {
        return StringValue.of(value.toString());
    }

    public int parseCount() {
        return parseCount.get();
    }
}
