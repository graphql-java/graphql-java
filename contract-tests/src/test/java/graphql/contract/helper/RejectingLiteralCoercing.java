package graphql.contract.helper;

import graphql.GraphQLContext;
import graphql.Internal;
import graphql.execution.CoercedVariables;
import graphql.language.Value;
import graphql.schema.Coercing;
import graphql.schema.CoercingParseLiteralException;

import java.util.Locale;
import java.util.Map;

@Internal
public final class RejectingLiteralCoercing implements Coercing<String, String> {
    @Override
    public String parseLiteral(Value<?> value, CoercedVariables variables, GraphQLContext context, Locale locale) {
        throw CoercingParseLiteralException.newCoercingParseLiteralException()
                .message("parseLiteral message")
                .extensions(Map.of("parseLiteral", true))
                .build();
    }
}
