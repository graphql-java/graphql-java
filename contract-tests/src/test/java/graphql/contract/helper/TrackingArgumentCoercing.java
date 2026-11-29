package graphql.contract.helper;

import graphql.GraphQLContext;
import graphql.Internal;
import graphql.execution.CoercedVariables;
import graphql.language.Value;
import graphql.schema.Coercing;
import graphql.schema.CoercingParseLiteralException;

import java.util.List;
import java.util.Locale;

@Internal
public final class TrackingArgumentCoercing implements Coercing<String, String> {

    private final List<String> events;
    private final boolean rejectDuringExecution;
    private boolean executing;

    public TrackingArgumentCoercing(List<String> events, boolean rejectDuringExecution) {
        this.events = events;
        this.rejectDuringExecution = rejectDuringExecution;
    }

    public void beginExecution() {
        events.clear();
        executing = true;
    }

    @Override
    public String parseLiteral(Value<?> literal, CoercedVariables variables, GraphQLContext context, Locale locale) {
        if (executing && rejectDuringExecution) {
            throw new CoercingParseLiteralException("Cannot coerce this argument");
        }
        events.add("coerce");
        return "coerced";
    }
}
