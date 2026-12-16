package graphql.execution;

import graphql.Assert;
import graphql.PublicApi;
import graphql.util.IdGenerator;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

/**
 * This opaque identifier is used to identify a unique query execution
 */
@PublicApi
@NullMarked
public class ExecutionId {

    /**
     * Create an unique identifier from the given string
     *
     * @return a query execution identifier
     */
    public static ExecutionId generate() {
        return new ExecutionId(IdGenerator.uuid());
    }

    /**
     * Create an identifier from the given string
     *
     * @param id the string to wrap
     *
     * @return a query identifier
     */
    public static ExecutionId from(String id) {
        return new ExecutionId(id);
    }

    // a string or a generated UUID
    private final Object value;
    // Turning a UUID into a string is only done when someone asks for it. A data race is harmless since every thread makes an equal string.
    private @Nullable String id;

    private ExecutionId(Object value) {
        this.value = Assert.assertNotNull(value, "You must provided a non null id");
    }

    @Override
    public String toString() {
        String id = this.id;
        if (id == null) {
            id = value.toString();
            this.id = id;
        }
        return id;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (o == null || getClass() != o.getClass()) return false;

        ExecutionId that = (ExecutionId) o;

        return toString().equals(that.toString());
    }

    @Override
    public int hashCode() {
        return toString().hashCode();
    }
}
