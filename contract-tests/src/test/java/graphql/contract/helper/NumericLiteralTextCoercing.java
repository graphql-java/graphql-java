package graphql.contract.helper;

import graphql.GraphQLContext;
import graphql.Internal;
import graphql.execution.CoercedVariables;
import graphql.language.FloatValue;
import graphql.language.IntValue;
import graphql.language.Value;
import graphql.schema.Coercing;
import graphql.schema.CoercingParseLiteralException;

import java.util.Locale;

@Internal
public final class NumericLiteralTextCoercing implements Coercing<String, String> {
    @Override
    public String parseLiteral(Value<?> value, CoercedVariables variables, GraphQLContext context, Locale locale) {
        if (value instanceof IntValue integer) {
            return integer.getValue().toString();
        }
        if (value instanceof FloatValue decimal) {
            return decimal.getValue().toPlainString();
        }
        throw new CoercingParseLiteralException("Expected a number");
    }
}
