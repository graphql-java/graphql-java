package graphql.contract.helper;

import graphql.ErrorType;
import graphql.GraphQLError;
import graphql.Internal;
import graphql.language.SourceLocation;

import java.util.List;
import java.util.Map;

@Internal
public final class GraphQLErrorException extends RuntimeException implements GraphQLError {

    private final String prefix;

    public GraphQLErrorException(String prefix) {
        super(prefix + "Message");
        this.prefix = prefix;
    }

    @Override
    public List<Object> getPath() {
        return List.of("bang", prefix);
    }

    @Override
    public List<SourceLocation> getLocations() {
        return List.of(new SourceLocation(999, 999));
    }

    @Override
    public ErrorType getErrorType() {
        return ErrorType.DataFetchingException;
    }

    @Override
    public Map<String, Object> getExtensions() {
        return Map.of("ext", prefix);
    }
}
