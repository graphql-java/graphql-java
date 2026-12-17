package graphql.contract.helper;

import graphql.GraphQLContext;
import graphql.Internal;
import graphql.execution.CoercedVariables;
import graphql.language.ArrayValue;
import graphql.language.BooleanValue;
import graphql.language.EnumValue;
import graphql.language.FloatValue;
import graphql.language.IntValue;
import graphql.language.NullValue;
import graphql.language.ObjectField;
import graphql.language.ObjectValue;
import graphql.language.StringValue;
import graphql.language.Value;
import graphql.language.VariableReference;
import graphql.schema.Coercing;
import graphql.schema.CoercingParseLiteralException;
import graphql.schema.GraphQLScalarType;
import org.jspecify.annotations.Nullable;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

@Internal
public final class JsonFixtureCoercing implements Coercing<Object, Object> {
    public static final GraphQLScalarType SCALAR = GraphQLScalarType.newScalar()
            .name("JSON").coercing(new JsonFixtureCoercing()).build();

    @Override
    public Object serialize(Object value, GraphQLContext context, Locale locale) {
        return value;
    }

    @Override
    public Object parseValue(Object input, GraphQLContext context, Locale locale) {
        return input;
    }

    @Override
    public @Nullable Object parseLiteral(Value<?> value, CoercedVariables variables, GraphQLContext context, Locale locale) {
        if (value instanceof NullValue) {
            return null;
        }
        if (value instanceof ObjectValue object) {
            Map<String, Object> result = new LinkedHashMap<>();
            object.getObjectFields().forEach(field -> result.put(field.getName(), parseLiteral(field.getValue(), variables, context, locale)));
            return result;
        }
        if (value instanceof ArrayValue array) {
            return array.getValues().stream().map(item -> parseLiteral(item, variables, context, locale)).toList();
        }
        if (value instanceof StringValue string) {
            return string.getValue();
        }
        if (value instanceof IntValue integer) {
            return integer.getValue();
        }
        if (value instanceof FloatValue decimal) {
            return decimal.getValue();
        }
        if (value instanceof BooleanValue bool) {
            return bool.isValue();
        }
        if (value instanceof EnumValue enumeration) {
            return enumeration.getName();
        }
        if (value instanceof VariableReference reference) {
            return variables.get(reference.getName());
        }
        throw new CoercingParseLiteralException("Unsupported JSON input " + value.getClass().getSimpleName());
    }

    @Override
    public Value<?> valueToLiteral(Object input, GraphQLContext context, Locale locale) {
        return literal(input);
    }

    private static Value<?> literal(@Nullable Object input) {
        if (input == null) {
            return NullValue.of();
        }
        if (input instanceof String string) {
            return StringValue.of(string);
        }
        if (input instanceof Boolean bool) {
            return BooleanValue.of(bool);
        }
        if (input instanceof BigInteger integer) {
            return new IntValue(integer);
        }
        if (input instanceof Number number && (number instanceof Integer || number instanceof Long)) {
            return new IntValue(BigInteger.valueOf(number.longValue()));
        }
        if (input instanceof Number number) {
            return new FloatValue(new BigDecimal(number.toString()));
        }
        if (input instanceof List<?> items) {
            ArrayValue.Builder result = ArrayValue.newArrayValue();
            items.forEach(item -> result.value(literal(item)));
            return result.build();
        }
        if (input instanceof Map<?, ?> map) {
            ObjectValue.Builder result = ObjectValue.newObjectValue();
            map.forEach((name, value) -> result.objectField(ObjectField.newObjectField()
                    .name((String) name).value(literal(value)).build()));
            return result.build();
        }
        throw new IllegalArgumentException("Unsupported JSON value " + input.getClass().getSimpleName());
    }
}
