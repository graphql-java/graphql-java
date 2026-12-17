package graphql.contract.helper;

import graphql.Internal;
import graphql.analysis.values.ValueVisitor;
import graphql.schema.GraphQLEnumType;
import graphql.schema.GraphQLInputObjectField;
import graphql.schema.GraphQLInputObjectType;
import graphql.schema.GraphQLList;
import graphql.schema.GraphQLScalarType;
import org.jspecify.annotations.Nullable;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Internal
public final class CountingInputValueVisitor implements ValueVisitor {
    private final Map<String, Integer> visits = new LinkedHashMap<>();

    public Map<String, Integer> getVisits() {
        return Map.copyOf(visits);
    }

    @Override
    public @Nullable Object visitScalarValue(@Nullable Object value, GraphQLScalarType type, InputElements elements) {
        visits.merge("scalar", 1, Integer::sum);
        return value;
    }

    @Override
    public @Nullable Object visitEnumValue(@Nullable Object value, GraphQLEnumType type, InputElements elements) {
        visits.merge("enum", 1, Integer::sum);
        return value;
    }

    @Override
    public @Nullable Object visitInputObjectFieldValue(@Nullable Object value, GraphQLInputObjectType type,
                                                       GraphQLInputObjectField field, InputElements elements) {
        visits.merge("objectField", 1, Integer::sum);
        return value;
    }

    @Override
    public @Nullable Map<String, @Nullable Object> visitInputObjectValue(@Nullable Map<String, @Nullable Object> value,
                                                                       GraphQLInputObjectType type, InputElements elements) {
        visits.merge("object", 1, Integer::sum);
        return value;
    }

    @Override
    public @Nullable List<@Nullable Object> visitListValue(@Nullable List<@Nullable Object> value, GraphQLList type, InputElements elements) {
        visits.merge("list", 1, Integer::sum);
        return value;
    }
}
