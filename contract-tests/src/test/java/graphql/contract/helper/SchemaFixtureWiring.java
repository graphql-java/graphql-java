package graphql.contract.helper;

import graphql.Internal;
import graphql.TypeResolutionEnvironment;
import graphql.schema.GraphQLObjectType;
import graphql.schema.idl.InterfaceWiringEnvironment;
import graphql.schema.idl.UnionWiringEnvironment;
import graphql.schema.idl.WiringFactory;
import graphql.schema.TypeResolver;

@Internal
public final class SchemaFixtureWiring implements WiringFactory {
    @Override
    public boolean providesTypeResolver(InterfaceWiringEnvironment environment) {
        return "InterfaceType".equals(environment.getInterfaceTypeDefinition().getName());
    }

    @Override
    public boolean providesTypeResolver(UnionWiringEnvironment environment) {
        return "InterfaceType".equals(environment.getUnionTypeDefinition().getName());
    }

    @Override
    public TypeResolver getTypeResolver(InterfaceWiringEnvironment environment) {
        return SchemaFixtureWiring::unusedTypeResolver;
    }

    @Override
    public TypeResolver getTypeResolver(UnionWiringEnvironment environment) {
        return SchemaFixtureWiring::unusedTypeResolver;
    }

    public static GraphQLObjectType unusedTypeResolver(TypeResolutionEnvironment environment) {
        throw new UnsupportedOperationException("Schema definition validation does not resolve an object value");
    }
}
