package graphql.contract.helper;

import graphql.Internal;
import graphql.analysis.values.ValueVisitor;
import graphql.schema.GraphQLAppliedDirectiveArgument;
import graphql.schema.GraphQLArgument;
import graphql.schema.GraphQLEnumType;
import graphql.schema.GraphQLInputObjectField;
import graphql.schema.GraphQLInputObjectType;
import graphql.schema.GraphQLScalarType;
import org.jspecify.annotations.Nullable;

import java.util.function.BiFunction;
import java.util.function.UnaryOperator;

@Internal
public final class InputValueTransformingVisitor implements ValueVisitor {
    private final BiFunction<@Nullable Object, InputElements, @Nullable Object> scalar;
    private final UnaryOperator<@Nullable Object> enumeration;
    private final BiFunction<@Nullable Object, String, @Nullable Object> field;
    private final BiFunction<@Nullable Object, String, @Nullable Object> argument;
    private final BiFunction<@Nullable Object, String, @Nullable Object> directiveArgument;

    public InputValueTransformingVisitor(BiFunction<@Nullable Object, InputElements, @Nullable Object> scalar,
                                         UnaryOperator<@Nullable Object> enumeration,
                                         BiFunction<@Nullable Object, String, @Nullable Object> field,
                                         BiFunction<@Nullable Object, String, @Nullable Object> argument,
                                         BiFunction<@Nullable Object, String, @Nullable Object> directiveArgument) {
        this.scalar = scalar;
        this.enumeration = enumeration;
        this.field = field;
        this.argument = argument;
        this.directiveArgument = directiveArgument;
    }

    public static InputValueTransformingVisitor forScalars(BiFunction<@Nullable Object, InputElements, @Nullable Object> scalar) {
        return new InputValueTransformingVisitor(scalar, UnaryOperator.identity(),
                (value, field) -> value, (value, argument) -> value, (value, directive) -> value);
    }

    public static InputValueTransformingVisitor forFields(BiFunction<@Nullable Object, String, @Nullable Object> field) {
        return new InputValueTransformingVisitor((value, elements) -> value, UnaryOperator.identity(),
                field, (value, argument) -> value, (value, directive) -> value);
    }

    public static InputValueTransformingVisitor forArguments(BiFunction<@Nullable Object, String, @Nullable Object> argument) {
        return new InputValueTransformingVisitor((value, elements) -> value, UnaryOperator.identity(),
                (value, field) -> value, argument, (value, directive) -> value);
    }

    @Override
    public @Nullable Object visitScalarValue(@Nullable Object value, GraphQLScalarType type, InputElements elements) {
        return scalar.apply(value, elements);
    }

    @Override
    public @Nullable Object visitEnumValue(@Nullable Object value, GraphQLEnumType type, InputElements elements) {
        return enumeration.apply(value);
    }

    @Override
    public @Nullable Object visitInputObjectFieldValue(@Nullable Object value, GraphQLInputObjectType type,
                                                       GraphQLInputObjectField fieldDefinition, InputElements elements) {
        return field.apply(value, fieldDefinition.getName());
    }

    @Override
    public @Nullable Object visitArgumentValue(@Nullable Object value, GraphQLArgument definition, InputElements elements) {
        return argument.apply(value, definition.getName());
    }

    @Override
    public @Nullable Object visitAppliedDirectiveArgumentValue(@Nullable Object value, GraphQLAppliedDirectiveArgument definition,
                                                                InputElements elements) {
        return directiveArgument.apply(value, definition.getName());
    }
}
