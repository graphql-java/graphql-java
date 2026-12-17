package graphql.contract.helper;

import graphql.GraphQLContext;
import graphql.Internal;
import graphql.execution.CoercedVariables;
import graphql.language.StringValue;
import graphql.language.Value;
import graphql.schema.Coercing;
import graphql.schema.CoercingParseLiteralException;
import org.jspecify.annotations.Nullable;

import java.util.Locale;

@Internal
public final class SchemaFixtureCoercing implements Coercing<Object, Object> {
    private final boolean rejectInvalidDate;

    public SchemaFixtureCoercing(boolean rejectInvalidDate) {
        this.rejectInvalidDate = rejectInvalidDate;
    }

    @Override
    public @Nullable Object parseLiteral(Value<?> input, CoercedVariables variables, GraphQLContext context, Locale locale) {
        if (rejectInvalidDate && input instanceof StringValue string && string.getValue().equals("AFailingDate")) {
            throw new CoercingParseLiteralException("Failed!");
        }
        return null;
    }
}
