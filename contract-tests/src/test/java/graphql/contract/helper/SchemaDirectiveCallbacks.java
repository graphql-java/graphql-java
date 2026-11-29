package graphql.contract.helper;

import graphql.Internal;
import graphql.schema.GraphQLArgument;
import graphql.schema.GraphQLFieldDefinition;
import graphql.schema.GraphQLObjectType;
import graphql.schema.idl.SchemaDirectiveWiring;
import graphql.schema.idl.SchemaDirectiveWiringEnvironment;

import java.util.function.Function;

@Internal
public final class SchemaDirectiveCallbacks implements SchemaDirectiveWiring {
    private final Function<SchemaDirectiveWiringEnvironment<GraphQLFieldDefinition>, GraphQLFieldDefinition> field;
    private final Function<SchemaDirectiveWiringEnvironment<GraphQLObjectType>, GraphQLObjectType> object;
    private final Function<SchemaDirectiveWiringEnvironment<GraphQLArgument>, GraphQLArgument> argument;

    public SchemaDirectiveCallbacks(Function<SchemaDirectiveWiringEnvironment<GraphQLFieldDefinition>, GraphQLFieldDefinition> field,
                                    Function<SchemaDirectiveWiringEnvironment<GraphQLObjectType>, GraphQLObjectType> object,
                                    Function<SchemaDirectiveWiringEnvironment<GraphQLArgument>, GraphQLArgument> argument) {
        this.field = field;
        this.object = object;
        this.argument = argument;
    }

    public static SchemaDirectiveCallbacks withField(
            Function<SchemaDirectiveWiringEnvironment<GraphQLFieldDefinition>, GraphQLFieldDefinition> field) {
        return new SchemaDirectiveCallbacks(field, SchemaDirectiveWiringEnvironment::getElement, SchemaDirectiveWiringEnvironment::getElement);
    }

    @Override
    public GraphQLFieldDefinition onField(SchemaDirectiveWiringEnvironment<GraphQLFieldDefinition> environment) {
        return field.apply(environment);
    }

    @Override
    public GraphQLObjectType onObject(SchemaDirectiveWiringEnvironment<GraphQLObjectType> environment) {
        return object.apply(environment);
    }

    @Override
    public GraphQLArgument onArgument(SchemaDirectiveWiringEnvironment<GraphQLArgument> environment) {
        return argument.apply(environment);
    }
}
