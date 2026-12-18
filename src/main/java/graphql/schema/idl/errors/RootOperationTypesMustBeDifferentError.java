package graphql.schema.idl.errors;

import graphql.Internal;
import graphql.language.OperationTypeDefinition;

import static java.lang.String.format;

@Internal
public class RootOperationTypesMustBeDifferentError extends BaseError {

    public RootOperationTypesMustBeDifferentError(String firstOperation, String secondOperation, String typeName, OperationTypeDefinition offendingEntry) {
        super(offendingEntry, format("The '%s' and '%s' root operation types MUST be different types, but both are '%s' %s",
                firstOperation, secondOperation, typeName, lineCol(offendingEntry)));
    }
}
