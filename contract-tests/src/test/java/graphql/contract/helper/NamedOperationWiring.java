package graphql.contract.helper;

import graphql.Internal;
import graphql.Scalars;
import graphql.schema.DataFetcher;
import graphql.schema.DataFetcherFactories;
import graphql.schema.DataFetcherFactory;
import graphql.schema.GraphQLScalarType;
import graphql.schema.TypeResolver;
import graphql.schema.idl.FieldWiringEnvironment;
import graphql.schema.idl.InterfaceWiringEnvironment;
import graphql.schema.idl.ScalarWiringEnvironment;
import graphql.schema.idl.UnionWiringEnvironment;
import graphql.schema.idl.WiringFactory;

import java.util.List;
import java.util.Map;

@Internal
public final class NamedOperationWiring implements WiringFactory {
    private final String name;

    public NamedOperationWiring(String name) {
        this.name = name;
    }

    @Override
    public boolean providesScalar(ScalarWiringEnvironment environment) {
        return name.equals(environment.getScalarTypeDefinition().getName());
    }

    @Override
    public GraphQLScalarType getScalar(ScalarWiringEnvironment environment) {
        return GraphQLScalarType.newScalar().name(name).coercing(Scalars.GraphQLString.getCoercing()).build();
    }

    @Override
    public boolean providesTypeResolver(InterfaceWiringEnvironment environment) {
        return name.equals(environment.getInterfaceTypeDefinition().getName());
    }

    @Override
    public TypeResolver getTypeResolver(InterfaceWiringEnvironment environment) {
        return resolution -> resolution.getSchema().getObjectType("Droid");
    }

    @Override
    public boolean providesTypeResolver(UnionWiringEnvironment environment) {
        return name.equals(environment.getUnionTypeDefinition().getName());
    }

    @Override
    public TypeResolver getTypeResolver(UnionWiringEnvironment environment) {
        return resolution -> resolution.getSchema().getObjectType("Human");
    }

    @Override
    public boolean providesDataFetcher(FieldWiringEnvironment environment) {
        return name.equals("friends") && name.equals(environment.getFieldDefinition().getName());
    }

    @Override
    public DataFetcher<?> getDataFetcher(FieldWiringEnvironment environment) {
        return fetch -> List.of(Map.of("name", "computed friend", "age", 42));
    }

    @Override
    public boolean providesDataFetcherFactory(FieldWiringEnvironment environment) {
        return name.equals("cyborg") && name.equals(environment.getFieldDefinition().getName());
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T> DataFetcherFactory<T> getDataFetcherFactory(FieldWiringEnvironment environment) {
        return DataFetcherFactories.useDataFetcher(fetch -> (T) Map.of("name", "computed cyborg"));
    }
}
