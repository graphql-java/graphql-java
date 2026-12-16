package graphql.execution;

import graphql.Internal;
import graphql.schema.GraphQLCodeRegistry;
import graphql.schema.GraphQLInterfaceType;
import graphql.schema.GraphQLNamedOutputType;
import graphql.schema.GraphQLObjectType;
import graphql.schema.GraphQLSchema;
import graphql.schema.GraphQLUnionType;
import graphql.schema.TypeResolver;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * What stays the same when the values of an abstract type are resolved to object types: who does it, and which types are possible.  What
 * the type resolver says is never kept.
 */
@Internal
@NullMarked
final class PlannedTypeResolution {

    private volatile @Nullable TypeResolver typeResolver;
    // most lists only ever have one or two types, so these are found without a set
    private volatile @Nullable GraphQLObjectType first;
    private volatile @Nullable GraphQLObjectType second;
    private volatile @Nullable Set<GraphQLObjectType> others;

    /**
     * @param schema       always the same schema
     * @param abstractType always the same type
     */
    TypeResolver getTypeResolver(GraphQLSchema schema, GraphQLNamedOutputType abstractType) {
        TypeResolver typeResolver = this.typeResolver;
        if (typeResolver == null) {
            this.typeResolver = typeResolver = findTypeResolver(schema.getCodeRegistry(), abstractType);
        }
        return typeResolver;
    }

    static TypeResolver findTypeResolver(GraphQLCodeRegistry codeRegistry, GraphQLNamedOutputType abstractType) {
        return abstractType instanceof GraphQLInterfaceType
                ? codeRegistry.getTypeResolver((GraphQLInterfaceType) abstractType)
                : codeRegistry.getTypeResolver((GraphQLUnionType) abstractType);
    }

    boolean isKnownAsPossible(GraphQLObjectType objectType) {
        if (objectType == first || objectType == second) {
            return true;
        }
        Set<GraphQLObjectType> others = this.others;
        return others != null && others.contains(objectType);
    }

    /**
     * @param objectType a possible type that is the one in the schema.  Others can be possible too, but there could be any number of those.
     */
    synchronized void addPossible(GraphQLObjectType objectType) {
        if (isKnownAsPossible(objectType)) {
            return;
        }
        if (first == null) {
            first = objectType;
        } else if (second == null) {
            second = objectType;
        } else {
            Set<GraphQLObjectType> others = this.others;
            if (others == null) {
                this.others = others = ConcurrentHashMap.newKeySet();
            }
            others.add(objectType);
        }
    }
}
