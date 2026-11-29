package graphql.contract.helper;

import graphql.Internal;
import graphql.Scalars;
import graphql.schema.DataFetcher;
import graphql.schema.DataFetchingEnvironment;
import graphql.schema.GraphQLEnumType;
import graphql.schema.GraphQLInputObjectField;
import graphql.schema.GraphQLInputObjectType;
import graphql.schema.GraphQLInterfaceType;
import graphql.schema.GraphQLList;
import graphql.schema.GraphQLNonNull;
import graphql.schema.GraphQLScalarType;
import graphql.schema.GraphQLType;
import graphql.schema.GraphQLTypeUtil;
import graphql.schema.GraphQLUnionType;
import graphql.schema.TypeResolver;
import graphql.schema.idl.FieldWiringEnvironment;
import graphql.schema.idl.InterfaceWiringEnvironment;
import graphql.schema.idl.ScalarInfo;
import graphql.schema.idl.ScalarWiringEnvironment;
import graphql.schema.idl.UnionWiringEnvironment;
import graphql.schema.idl.WiringFactory;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Flow;
import java.util.concurrent.SubmissionPublisher;
import java.util.concurrent.atomic.AtomicInteger;

@Internal
public final class ValidationFixtureWiring implements WiringFactory {
    public static final String FETCH_COUNT = "validationFixtureFetchCount";

    private final Map<String, GraphQLScalarType> scalars;

    public ValidationFixtureWiring() {
        this(Map.of());
    }

    public ValidationFixtureWiring(Map<String, GraphQLScalarType> scalars) {
        this.scalars = Map.copyOf(scalars);
    }

    @Override
    public boolean providesTypeResolver(InterfaceWiringEnvironment environment) {
        return true;
    }

    @Override
    public TypeResolver getTypeResolver(InterfaceWiringEnvironment environment) {
        return resolution -> resolution.getSchema().getImplementations((GraphQLInterfaceType) resolution.getFieldType())
                .get(0);
    }

    @Override
    public boolean providesTypeResolver(UnionWiringEnvironment environment) {
        return true;
    }

    @Override
    public TypeResolver getTypeResolver(UnionWiringEnvironment environment) {
        return resolution -> resolution.getSchema()
                .getObjectType(((GraphQLUnionType) resolution.getFieldType()).getTypes().get(0).getName());
    }

    @Override
    public boolean providesScalar(ScalarWiringEnvironment environment) {
        return !ScalarInfo.isGraphqlSpecifiedScalar(environment.getScalarTypeDefinition().getName());
    }

    @Override
    public GraphQLScalarType getScalar(ScalarWiringEnvironment environment) {
        String name = environment.getScalarTypeDefinition().getName();
        GraphQLScalarType customScalar = scalars.get(name);
        if (customScalar != null) {
            return customScalar;
        }
        return GraphQLScalarType.newScalar()
                .name(name)
                .coercing(Scalars.GraphQLString.getCoercing())
                .build();
    }

    @Override
    public DataFetcher<?> getDefaultDataFetcher(FieldWiringEnvironment environment) {
        return ValidationFixtureWiring::fetch;
    }

    public static Object sampleInput(GraphQLType original, String name) {
        GraphQLType type = GraphQLTypeUtil.unwrapNonNull(original);
        if (type instanceof GraphQLList) {
            return List.of();
        }
        if (!(type instanceof GraphQLInputObjectType input)) {
            return sampleValue(type, name);
        }
        List<GraphQLInputObjectField> fields = input.isOneOf()
                ? List.of(input.getFieldDefinitions().get(0))
                : input.getFieldDefinitions().stream()
                        .filter(field -> field.getType() instanceof GraphQLNonNull && !field.hasSetDefaultValue()).toList();
        Map<String, Object> value = new LinkedHashMap<>();
        fields.forEach(field -> value.put(field.getName(), sampleInput(field.getType(), field.getName())));
        return value;
    }

    private static Object fetch(DataFetchingEnvironment environment) {
        AtomicInteger callCount = environment.getGraphQlContext().get(FETCH_COUNT);
        callCount.incrementAndGet();
        Object value = sampleValue(environment.getFieldType(), environment.getFieldDefinition().getName());
        if (environment.getParentType() == environment.getGraphQLSchema().getSubscriptionType()
                && environment.getExecutionStepInfo().getPath().getLevel() == 1) {
            return subscriptionValue(value);
        }
        return value;
    }

    public static Object sampleValue(GraphQLType type, String name) {
        GraphQLType unwrapped = GraphQLTypeUtil.unwrapNonNull(type);
        if (unwrapped instanceof GraphQLList list) {
            return List.of(sampleValue(list.getWrappedType(), name));
        }
        if (unwrapped instanceof GraphQLEnumType enumeration) {
            return enumeration.getValues().get(0).getName();
        }
        if (unwrapped instanceof GraphQLScalarType scalar) {
            return switch (scalar.getName()) {
                case "Boolean" -> true;
                case "Int" -> 1;
                case "Float" -> 1.0;
                default -> name;
            };
        }
        return Map.of("name", name);
    }

    private static Flow.Publisher<Object> subscriptionValue(Object value) {
        return subscriber -> {
            try (SubmissionPublisher<Object> publisher = new SubmissionPublisher<>(Runnable::run, 1)) {
                publisher.subscribe(subscriber);
                publisher.submit(value);
            }
        };
    }
}
