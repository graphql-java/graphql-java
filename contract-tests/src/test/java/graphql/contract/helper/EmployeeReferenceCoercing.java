package graphql.contract.helper;

import graphql.GraphQLContext;
import graphql.Internal;
import graphql.execution.CoercedVariables;
import graphql.language.IntValue;
import graphql.language.ObjectField;
import graphql.language.ObjectValue;
import graphql.language.StringValue;
import graphql.language.Value;
import graphql.schema.Coercing;

import java.math.BigInteger;
import java.util.List;
import java.util.Locale;

@Internal
public final class EmployeeReferenceCoercing implements Coercing<Object, Object> {

    @Override
    public Object parseLiteral(Value<?> literal, CoercedVariables variables, GraphQLContext context, Locale locale) {
        return literal;
    }

    @Override
    public Object parseValue(Object input, GraphQLContext context, Locale locale) {
        return input;
    }

    @Override
    public Value<?> valueToLiteral(Object input, GraphQLContext context, Locale locale) {
        List<?> reference = (List<?>) input;
        return ObjectValue.newObjectValue()
                .objectField(ObjectField.newObjectField().name("ref").value(StringValue.of((String) reference.get(0))).build())
                .objectField(ObjectField.newObjectField().name("department").value(IntValue.newIntValue((BigInteger) reference.get(1)).build()).build())
                .build();
    }
}
