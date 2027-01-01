package graphql.execution;

import graphql.ErrorType;
import graphql.GraphQLError;
import graphql.GraphQLException;
import graphql.PublicApi;
import graphql.language.SourceLocation;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.util.Collections;
import java.util.List;

/**
 * The input map to One Of Input Types MUST only have 1 entry
 */
@PublicApi
@NullMarked
public class OneOfTooManyKeysException extends GraphQLException implements GraphQLError {

    private final @Nullable List<SourceLocation> sourceLocations;

    public OneOfTooManyKeysException(String message) {
        this(message, null);
    }

    /**
     * @param message        the error message
     * @param sourceLocation the location of the offending value, or null if it is not known
     */
    public OneOfTooManyKeysException(String message, @Nullable SourceLocation sourceLocation) {
        super(message);
        this.sourceLocations = sourceLocation == null ? null : Collections.singletonList(sourceLocation);
    }

    @Override
    public @Nullable List<SourceLocation> getLocations() {
        return sourceLocations;
    }

    @Override
    public ErrorType getErrorType() {
        return ErrorType.ValidationError;
    }
}
