package graphql.contract.helper;

import graphql.Internal;
import graphql.schema.GraphQLScalarType;
import graphql.schema.idl.MockedWiringFactory;
import graphql.schema.idl.ScalarWiringEnvironment;

import static graphql.Scalars.GraphQLString;

@Internal
public final class ScalarAstFixtureWiring extends MockedWiringFactory {
    @Override
    public boolean providesScalar(ScalarWiringEnvironment environment) {
        return environment.getScalarTypeDefinition().getName().equals("Scalar");
    }

    @Override
    public GraphQLScalarType getScalar(ScalarWiringEnvironment environment) {
        var definition = environment.getScalarTypeDefinition();
        return GraphQLScalarType.newScalar()
                .name(definition.getName())
                .definition(definition)
                .extensionDefinitions(environment.getExtensions())
                .coercing(GraphQLString.getCoercing())
                .build();
    }
}
