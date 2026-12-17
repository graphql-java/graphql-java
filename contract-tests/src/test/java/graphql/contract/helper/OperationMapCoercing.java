package graphql.contract.helper;

import graphql.GraphQLContext;
import graphql.Internal;
import graphql.execution.CoercedVariables;
import graphql.language.IntValue;
import graphql.language.ObjectValue;
import graphql.language.StringValue;
import graphql.language.Value;
import graphql.language.VariableReference;
import graphql.schema.Coercing;
import graphql.schema.CoercingParseLiteralException;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

@Internal
public final class OperationMapCoercing implements Coercing<Object, Object> {
    @Override
    public Object parseLiteral(Value<?> value, CoercedVariables variables, GraphQLContext context, Locale locale) {
        if (value instanceof ObjectValue object) {
            Map<String, Object> values = new LinkedHashMap<>();
            object.getObjectFields().forEach(field ->
                    values.put(field.getName(), parseLiteral(field.getValue(), variables, context, locale)));
            return values;
        }
        if (value instanceof IntValue integer) {
            return integer.getValue();
        }
        if (value instanceof StringValue string) {
            return string.getValue();
        }
        if (value instanceof VariableReference reference) {
            return variables.get(reference.getName());
        }
        throw new CoercingParseLiteralException("Unsupported map value");
    }

    @Override
    public Object serialize(Object value, GraphQLContext context, Locale locale) {
        return value;
    }
}
