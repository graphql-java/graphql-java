package graphql;


import graphql.execution.ResultPath;
import graphql.language.SourceLocation;
import graphql.schema.CoercingSerializeException;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.util.Collections;
import java.util.List;
import java.util.Map;

import static graphql.Assert.assertNotNull;
import static java.lang.String.format;

@PublicApi
@NullMarked
public class SerializationError implements GraphQLError {

    private final String message;
    private final List<Object> path;
    private final CoercingSerializeException exception;
    private final @Nullable List<SourceLocation> locations;

    /**
     * Creates an error that has no source location unless the exception carries one.
     *
     * @param path      the path of the value in the result
     * @param exception the exception that prevented the value from being serialized
     */
    public SerializationError(ResultPath path, CoercingSerializeException exception) {
        this(path, exception, null);
    }

    /**
     * @param path           the path of the value in the result
     * @param exception      the exception that prevented the value from being serialized
     * @param sourceLocation the location of the field in the query, used when the exception does not carry locations of its own
     */
    public SerializationError(ResultPath path, CoercingSerializeException exception, @Nullable SourceLocation sourceLocation) {
        this.path = assertNotNull(path).toList();
        this.exception = assertNotNull(exception);
        this.message = mkMessage(path, exception);
        this.locations = mkLocations(exception, sourceLocation);
    }

    private String mkMessage(ResultPath path, CoercingSerializeException exception) {
        return format("Can't serialize value (%s) : %s", path, exception.getMessage());
    }

    private @Nullable List<SourceLocation> mkLocations(CoercingSerializeException exception, @Nullable SourceLocation sourceLocation) {
        List<SourceLocation> exceptionLocations = exception.getLocations();
        if (exceptionLocations != null) {
            return exceptionLocations;
        }
        return sourceLocation == null ? null : Collections.singletonList(sourceLocation);
    }

    public CoercingSerializeException getException() {
        return exception;
    }

    @Override
    public String getMessage() {
        return message;
    }

    @Override
    public @Nullable List<SourceLocation> getLocations() {
        return locations;
    }

    @Override
    public ErrorType getErrorType() {
        return ErrorType.DataFetchingException;
    }

    @Override
    public List<Object> getPath() {
        return path;
    }

    @Override
    public @Nullable Map<String, Object> getExtensions() {
        return exception.getExtensions();
    }

    @Override
    public String toString() {
        return "SerializationError{" +
                "path=" + path +
                ", exception=" + exception +
                '}';
    }

    @SuppressWarnings("EqualsWhichDoesntCheckParameterClass")
    @Override
    public boolean equals(Object o) {
        return GraphqlErrorHelper.equals(this, o);
    }

    @Override
    public int hashCode() {
        return GraphqlErrorHelper.hashCode(this);
    }
}
