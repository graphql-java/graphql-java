package graphql.schema.idl;

import graphql.Assert;
import graphql.GraphQLError;
import graphql.Internal;
import graphql.language.Directive;
import graphql.language.ObjectTypeDefinition;
import graphql.language.OperationTypeDefinition;
import graphql.language.SchemaDefinition;
import graphql.language.SchemaExtensionDefinition;
import graphql.language.Type;
import graphql.language.TypeDefinition;
import graphql.language.TypeName;
import graphql.schema.idl.errors.MissingTypeError;
import graphql.schema.idl.errors.OperationRedefinitionError;
import graphql.schema.idl.errors.OperationTypesMustBeObjects;
import graphql.schema.idl.errors.QueryOperationMissingError;
import graphql.schema.idl.errors.RootOperationTypesMustBeDifferentError;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;

@Internal
public class SchemaExtensionsChecker {

    private static final List<String> ROOT_OPERATIONS = List.of("query", "mutation", "subscription");

    static Map<String, OperationTypeDefinition> gatherOperationDefs(TypeDefinitionRegistry typeRegistry) {
        List<GraphQLError> noErrors = new ArrayList<>();
        Map<String, OperationTypeDefinition> operationTypeDefinitionMap = gatherOperationDefs(noErrors, typeRegistry.schemaDefinition().orElse(null), typeRegistry.getSchemaExtensionDefinitions());
        Assert.assertTrue(noErrors.isEmpty(), "If you call this method it MUST have previously been error checked");
        return operationTypeDefinitionMap;
    }

    static Map<String, OperationTypeDefinition> gatherOperationDefs(List<GraphQLError> errors, SchemaDefinition schema, List<SchemaExtensionDefinition> schemaExtensionDefinitions) {
        Map<String, OperationTypeDefinition> operationDefs = new LinkedHashMap<>();
        if (schema != null) {
            defineOperationDefs(errors, schema.getOperationTypeDefinitions(), operationDefs);
        }
        for (SchemaExtensionDefinition schemaExtensionDefinition : schemaExtensionDefinitions) {
            defineOperationDefs(errors, schemaExtensionDefinition.getOperationTypeDefinitions(), operationDefs);
        }
        return operationDefs;
    }

    static void defineOperationDefs(List<GraphQLError> errors, Collection<OperationTypeDefinition> newOperationDefs, Map<String, OperationTypeDefinition> existingOperationDefs) {
        for (OperationTypeDefinition operationTypeDefinition : newOperationDefs) {
            OperationTypeDefinition oldEntry = existingOperationDefs.get(operationTypeDefinition.getName());
            if (oldEntry != null) {
                errors.add(new OperationRedefinitionError(oldEntry, operationTypeDefinition));
            } else {
                existingOperationDefs.put(operationTypeDefinition.getName(), operationTypeDefinition);
            }
        }
    }

    static List<OperationTypeDefinition> checkSchemaInvariants(List<GraphQLError> errors, TypeDefinitionRegistry typeRegistry) {
        /*
            https://github.com/facebook/graphql/pull/90/files#diff-fe406b08746616e2f5f00909488cce66R1000

            GraphQL type system definitions can omit the schema definition when the query
            and mutation root types are named `Query` and `Mutation`, respectively.
         */
        // schema
        SchemaDefinition schemaDef = typeRegistry.schemaDefinition().orElse(null);
        Map<String, OperationTypeDefinition> operationTypeMap = SchemaExtensionsChecker.gatherOperationDefs(errors, schemaDef, typeRegistry.getSchemaExtensionDefinitions());
        List<OperationTypeDefinition> operationTypeDefinitions = new ArrayList<>(operationTypeMap.values());

        operationTypeDefinitions
                .forEach(checkOperationTypesExist(typeRegistry, errors));

        operationTypeDefinitions
                .forEach(checkOperationTypesAreObjects(typeRegistry, errors));

        checkRootOperationTypesAreDistinct(errors, typeRegistry, schemaDef, operationTypeMap);

        // ensure we have a "query" one
        Optional<OperationTypeDefinition> query = operationTypeDefinitions.stream().filter(op -> "query".equals(op.getName())).findFirst();
        if (query.isEmpty()) {
            // its ok if they have a type named Query
            TypeDefinition<?> queryType = typeRegistry.getTypeOrNull("Query");
            if (queryType == null) {
                errors.add(new QueryOperationMissingError());
            }
        }
        return operationTypeDefinitions;
    }

    static List<Directive> gatherSchemaDirectives(TypeDefinitionRegistry typeRegistry) {
        List<GraphQLError> noErrors = new ArrayList<>();
        List<Directive> directiveList = gatherSchemaDirectives(typeRegistry, noErrors);
        Assert.assertTrue(noErrors.isEmpty(), "If you call this method it MUST have previously been error checked");
        return directiveList;
    }

    static List<Directive> gatherSchemaDirectives(TypeDefinitionRegistry typeRegistry, List<GraphQLError> errors) {
        List<Directive> directiveList = new ArrayList<>();
        SchemaDefinition schemaDefinition = typeRegistry.schemaDefinition().orElse(null);
        if (schemaDefinition != null) {
            directiveList.addAll(schemaDefinition.getDirectives());
        }
        for (SchemaExtensionDefinition schemaExtensionDefinition : typeRegistry.getSchemaExtensionDefinitions()) {
            directiveList.addAll(schemaExtensionDefinition.getDirectives());
        }
        return directiveList;
    }

    /**
     * The query, mutation and subscription root types must all be different types.
     * <p>
     * The root types are the explicitly mapped ones plus the default named ones, as they are resolved
     * in {@link SchemaGeneratorHelper#buildOperations}.
     */
    private static void checkRootOperationTypesAreDistinct(List<GraphQLError> errors,
                                                           TypeDefinitionRegistry typeRegistry,
                                                           @Nullable SchemaDefinition schemaDef,
                                                           Map<String, OperationTypeDefinition> operationTypeMap) {
        Map<String, String> firstOperationByTypeName = new LinkedHashMap<>();
        for (String operation : ROOT_OPERATIONS) {
            OperationTypeDefinition opDef = operationTypeMap.get(operation);
            String typeName = rootTypeName(operation, opDef, schemaDef, typeRegistry);
            if (typeName == null) {
                continue;
            }
            String firstOperation = firstOperationByTypeName.putIfAbsent(typeName, operation);
            if (firstOperation != null) {
                // a default named root type has no definition of its own, so the explicit one is the offending entry
                OperationTypeDefinition offendingEntry = opDef != null ? opDef : operationTypeMap.get(firstOperation);
                errors.add(new RootOperationTypesMustBeDifferentError(firstOperation, operation, typeName, offendingEntry));
            }
        }
    }

    private static @Nullable String rootTypeName(String operation,
                                                 @Nullable OperationTypeDefinition opDef,
                                                 @Nullable SchemaDefinition schemaDef,
                                                 TypeDefinitionRegistry typeRegistry) {
        if (opDef != null) {
            return opDef.getTypeName().getName();
        }
        // the mutation and subscription root types only default to their standard names when there is no schema definition
        if (schemaDef != null && !"query".equals(operation)) {
            return null;
        }
        String defaultTypeName = defaultRootTypeName(operation);
        return typeRegistry.getTypeOrNull(defaultTypeName) != null ? defaultTypeName : null;
    }

    private static String defaultRootTypeName(String operation) {
        if ("query".equals(operation)) {
            return "Query";
        }
        return "mutation".equals(operation) ? "Mutation" : "Subscription";
    }

    private static Consumer<OperationTypeDefinition> checkOperationTypesExist(TypeDefinitionRegistry typeRegistry, List<GraphQLError> errors) {
        return op -> {
            TypeName unwrapped = TypeInfo.typeInfo(op.getTypeName()).getTypeName();
            if (!typeRegistry.hasType(unwrapped)) {
                errors.add(new MissingTypeError("operation", op, op.getName(), unwrapped));
            }
        };
    }

    private static Consumer<OperationTypeDefinition> checkOperationTypesAreObjects(TypeDefinitionRegistry typeRegistry, List<GraphQLError> errors) {
        return op -> {
            // make sure it is defined as a ObjectTypeDef
            Type<?> queryType = op.getTypeName();
            TypeDefinition<?> type = typeRegistry.getTypeOrNull(queryType);
            if (type != null) {
                if (!(type instanceof ObjectTypeDefinition)) {
                    errors.add(new OperationTypesMustBeObjects(op));
                }
            }
        };
    }

}
