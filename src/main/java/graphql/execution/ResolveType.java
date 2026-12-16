package graphql.execution;

import graphql.Assert;
import graphql.Internal;
import graphql.TypeResolutionEnvironment;
import graphql.normalized.ExecutableNormalizedField;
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
        return resolveType(executionContext, field, source, () -> executionStepInfo, fieldType, localContext, null);
    }

    /**
     * @param known what is known about resolving this field type in this schema, or null
     */
    GraphQLObjectType resolveType(ExecutionContext executionContext, MergedField field, Object source, Supplier<ExecutionStepInfo> executionStepInfo, GraphQLType fieldType, Object localContext, @Nullable PlannedTypeResolution known) {
        Assert.assertTrue(fieldType instanceof GraphQLInterfaceType || fieldType instanceof GraphQLUnionType,
                () -> "The passed in fieldType MUST be an interface or union type : " + fieldType.getClass().getName());
        TypeResolutionEnvironment env = TypeResolutionParameters.newParameters()
                .field(field)
                .fieldType(fieldType)
                .value(source)
                .argumentValues(() -> executionStepInfo.get().getArguments())
                .selectionSet(() -> buildSelectionSet(executionContext, field, (GraphQLOutputType) fieldType, executionStepInfo))
                .context(executionContext.getContext())
                .graphQLContext(executionContext.getGraphQLContext())
                .localContext(localContext)
                .schema(executionContext.getGraphQLSchema())
                .build();
        GraphQLNamedOutputType abstractType = (GraphQLNamedOutputType) fieldType;
        TypeResolver typeResolver = known != null
                ? known.getTypeResolver(env.getSchema(), abstractType)
                : PlannedTypeResolution.findTypeResolver(env.getSchema().getCodeRegistry(), abstractType);
        return resolveAbstractType(env, typeResolver, abstractType, known);
    }

    private DataFetchingFieldSelectionSet buildSelectionSet(ExecutionContext executionContext, MergedField field, GraphQLOutputType fieldType, Supplier<ExecutionStepInfo> executionStepInfo) {
        Supplier<ExecutableNormalizedField> normalizedFieldSupplier = () -> executionContext.getNormalizedQueryTree().get().getNormalizedField(field, executionStepInfo.get().getObjectType(), executionStepInfo.get().getPath());
        return DataFetchingFieldSelectionSetImpl.newCollector(executionContext.getGraphQLSchema(), fieldType, normalizedFieldSupplier);
    }

    private GraphQLObjectType resolveAbstractType(TypeResolutionEnvironment env, TypeResolver typeResolver, GraphQLNamedOutputType abstractType, @Nullable PlannedTypeResolution known) {
        GraphQLObjectType result = typeResolver.getType(env);
        if (result == null) {
            throw new UnresolvedTypeException(abstractType);
        }
        if (known != null && known.isKnownAsPossible(result)) {
            return result;
        }
        if (!env.getSchema().isPossibleType(abstractType, result)) {
            throw new UnresolvedTypeException(abstractType, result);
        }
        // a type that is not the one in the schema passes too, but there could be any number of those
        if (known != null && env.getSchema().getType(result.getName()) == result) {
            known.addPossible(result);
        }
        return result;
    }

}
