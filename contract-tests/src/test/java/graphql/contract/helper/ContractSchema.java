package graphql.contract.helper;

import graphql.GraphQL;
import graphql.Internal;
import graphql.schema.idl.RuntimeWiring;
import graphql.schema.idl.SchemaGenerator;
import graphql.schema.idl.SchemaParser;
import graphql.schema.idl.TypeDefinitionRegistry;

@Internal
public final class ContractSchema {

    private ContractSchema() {
    }

    public static GraphQL.Builder graphQLBuilder(String sdl, RuntimeWiring wiring) {
        return graphQLBuilder(new SchemaParser().parse(sdl), wiring);
    }

    public static GraphQL.Builder graphQLBuilder(TypeDefinitionRegistry registry, RuntimeWiring wiring) {
        return GraphQL.newGraphQL(new SchemaGenerator().makeExecutableSchema(registry, wiring));
    }

    public static GraphQL graphQL(String sdl, RuntimeWiring wiring) {
        return graphQLBuilder(sdl, wiring).build();
    }
}
