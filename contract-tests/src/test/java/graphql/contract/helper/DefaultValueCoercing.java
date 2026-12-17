package graphql.contract.helper;

import graphql.GraphQLContext;
import graphql.Internal;
import graphql.execution.CoercedVariables;
import graphql.language.StringValue;
import graphql.language.Value;
import graphql.schema.Coercing;

import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

@Internal
public final class DefaultValueCoercing implements Coercing<ZonedDateTime, String> {
    private final List<Object> literalInputs = new ArrayList<>();
    private final List<Object> serializeInputs = new ArrayList<>();

    @Override
    public String serialize(Object input, GraphQLContext context, Locale locale) {
        serializeInputs.add(input);
        return ((ZonedDateTime) input).toString();
    }

    @Override
    public ZonedDateTime parseValue(Object input, GraphQLContext context, Locale locale) {
        return ZonedDateTime.parse((String) input);
    }

    @Override
    public ZonedDateTime parseLiteral(Value<?> input, CoercedVariables variables, GraphQLContext context, Locale locale) {
        return ZonedDateTime.parse(((StringValue) input).getValue());
    }

    @Override
    public StringValue valueToLiteral(Object input, GraphQLContext context, Locale locale) {
        literalInputs.add(input);
        return StringValue.of((String) input);
    }

    public List<Object> getLiteralInputs() {
        return literalInputs;
    }

    public List<Object> getSerializeInputs() {
        return serializeInputs;
    }
}
