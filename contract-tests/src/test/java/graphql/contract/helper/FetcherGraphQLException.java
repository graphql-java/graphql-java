package graphql.contract.helper;

import graphql.ErrorType;
import graphql.GraphQLError;
import graphql.Internal;
import graphql.language.SourceLocation;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.Map;

@Internal
public final class FetcherGraphQLException extends RuntimeException implements GraphQLError {

    private final @Nullable Map<String, Object> extensions;

    public FetcherGraphQLException(@Nullable Map<String, Object> extensions) {
        super("fetcher failed");
        this.extensions = extensions;
    }

    @Override
    public @Nullable List<SourceLocation> getLocations() {
        return null;
    }

    @Override
    public ErrorType getErrorType() {
        return ErrorType.DataFetchingException;
    }

    @Override
    public @Nullable Map<String, Object> getExtensions() {
        return extensions;
    }
}
