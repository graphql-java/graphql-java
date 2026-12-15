package graphql.execution;

import graphql.Assert;
import graphql.Internal;
import graphql.TypeResolutionEnvironment;
import graphql.normalized.ExecutableNormalizedField;
import graphql.normalized.ExecutableNormalizedOperation;
import graphql.schema.DataFetchingFieldSelectionSet;
import graphql.schema.DataFetchingFieldSelectionSetImpl;
import graphql.schema.GraphQLInterfaceType;
import graphql.schema.GraphQLNamedOutputType;
import graphql.schema.GraphQLObjectType;
import graphql.schema.GraphQLOutputType;
import graphql.schema.GraphQLType;
import graphql.schema.GraphQLUnionType;
import graphql.schema.TypeResolver;
import org.jspecify.annotations.Nullable;

import java.util.function.Supplier;

@Internal
public class ResolveType {

    public GraphQLObjectType resolveType(ExecutionContext executionContext, MergedField field, Object source, ExecutionStepInfo executionStepInfo, GraphQLType fieldType, Object localContext) {
        return resolveType(parameters(executionContext, field, executionStepInfo, fieldType)
                .value(source).localContext(localContext).build());
    }

    /** One synchronous list can share its arguments and immutable selection metadata. */
    @SuppressWarnings("deprecation")
    public TypeResolutionParameters.Builder parameters(ExecutionContext executionContext, MergedField field,
                                                       ExecutionStepInfo executionStepInfo, GraphQLType fieldType) {
        Assert.assertTrue(fieldType instanceof GraphQLInterfaceType || fieldType instanceof GraphQLUnionType,
                () -> "The passed in fieldType MUST be an interface or union type : " + fieldType.getClass().getName());
        DataFetchingFieldSelectionSet fieldSelectionSet = buildSelectionSet(executionContext, field, (GraphQLOutputType) fieldType, executionStepInfo);
        return TypeResolutionParameters.newParameters()
                .field(field)
                .fieldType(fieldType)
                .argumentValues(executionStepInfo::getArguments)
                .selectionSet(fieldSelectionSet)
                .context(executionContext.getContext())
                .graphQLContext(executionContext.getGraphQLContext())
                .schema(executionContext.getGraphQLSchema());
    }

    public GraphQLObjectType resolveType(TypeResolutionEnvironment env) {
        GraphQLType fieldType = env.getFieldType();
        if (fieldType instanceof GraphQLInterfaceType) {
            return resolveTypeForInterface(env, (GraphQLInterfaceType) fieldType);
        } else {
            return resolveTypeForUnion(env, (GraphQLUnionType) fieldType);
        }
    }

    private DataFetchingFieldSelectionSet buildSelectionSet(ExecutionContext executionContext, MergedField field, GraphQLOutputType fieldType, ExecutionStepInfo executionStepInfo) {
        Supplier<ExecutableNormalizedOperation> normalizedQuery = executionContext.getNormalizedQueryTree();
        Supplier<ExecutableNormalizedField> normalizedFieldSupplier = () -> normalizedQuery.get().getNormalizedField(field, executionStepInfo.getObjectType(), executionStepInfo.getPath());
        return DataFetchingFieldSelectionSetImpl.newCollector(executionContext.getGraphQLSchema(), fieldType, normalizedFieldSupplier);
    }

    public GraphQLObjectType resolveTypeForInterface(TypeResolutionEnvironment env, GraphQLInterfaceType abstractType) {
        TypeResolver typeResolver = env.getSchema().getCodeRegistry().getTypeResolver(abstractType);
        return resolveAbstractType(env, typeResolver, abstractType, null, null);
    }

    public GraphQLObjectType resolveTypeForUnion(TypeResolutionEnvironment env, GraphQLUnionType abstractType) {
        TypeResolver typeResolver = env.getSchema().getCodeRegistry().getTypeResolver(abstractType);
        return resolveAbstractType(env, typeResolver, abstractType, null, null);
    }

    public TypeResolver listResolver(TypeResolutionEnvironment template) {
        if (template.getFieldType() instanceof GraphQLInterfaceType interfaceType) {
            return template.getSchema().getCodeRegistry().getTypeResolver(interfaceType);
        }
        return template.getSchema().getCodeRegistry().getTypeResolver((GraphQLUnionType) template.getFieldType());
    }

    public GraphQLObjectType resolveAbstractType(TypeResolutionEnvironment env, TypeResolver typeResolver,
                                                GraphQLNamedOutputType abstractType, @Nullable GraphQLObjectType first,
                                                @Nullable GraphQLObjectType second) {
        GraphQLObjectType result = typeResolver.getType(env);
        if (result == null) {
            throw new UnresolvedTypeException(abstractType);
        }
        // A repeated concrete type in one list has already passed membership validation.
        // The resolver itself is still called once for every element.
        if (result != first && result != second && !env.getSchema().isPossibleType(abstractType, result)) {
            throw new UnresolvedTypeException(abstractType, result);
        }
        return result;
    }

}
