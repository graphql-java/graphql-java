package graphql.execution;

import graphql.EngineKeys;
import graphql.GraphQLContext;
import graphql.Internal;
import graphql.collect.ImmutableMapWithNullValues;
import graphql.execution.values.InputInterceptor;
import graphql.language.Argument;
import graphql.language.Value;
import graphql.schema.GraphQLArgument;
import graphql.schema.GraphQLCodeRegistry;
import graphql.schema.GraphQLInputType;
import graphql.schema.InputValueWithState;
import graphql.schema.visibility.GraphqlFieldVisibility;
import graphql.util.NodeLookup;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;

import static graphql.execution.ValuesResolverConversion.isNullValue;
import static graphql.schema.GraphQLTypeUtil.isNonNull;

/**
 * The arguments of one field (or directive) in a document, with everything done in advance that depends only on the
 * schema and the document. {@link #getValues} gives the same result as
 * {@link ValuesResolver#getArgumentValues(GraphQLCodeRegistry, List, List, CoercedVariables, GraphQLContext, Locale)}: the
 * same values in the same order, the same calls to custom scalars and the same exceptions.
 * <p>
 * Prepare a field once and evaluate it for every object it is executed on. An instance is immutable and may be kept as
 * long as the document and the schema it was prepared from.
 */
@Internal
@NullMarked
public final class PreparedArguments {
    private static final PreparedArguments NONE = new PreparedArguments(new PreparedArgument[0], null);
    // rough sizes in bytes
    private static final int SIZE = 100;
    private static final int ARGUMENT_SIZE = 100;

    private final PreparedArgument[] arguments;
    private final @Nullable GraphqlFieldVisibility fieldVisibility;
    private final boolean dependOnlyOnVariables;
    // true if an interceptor may be asked
    private final boolean interceptable;
    private final @Nullable ImmutableMapWithNullValues<String, @Nullable Object> constantValues;

    private PreparedArguments(PreparedArgument[] arguments, @Nullable GraphqlFieldVisibility fieldVisibility) {
        this.arguments = arguments;
        this.fieldVisibility = fieldVisibility;
        boolean onlyConstants = true;
        boolean onlyVariables = true;
        boolean interceptable = false;
        for (PreparedArgument argument : arguments) {
            onlyConstants &= argument.isConstant();
            onlyVariables &= argument.dependsOnlyOnVariables();
            interceptable |= argument.interceptable;
        }
        this.dependOnlyOnVariables = onlyVariables;
        this.interceptable = interceptable;
        this.constantValues = onlyConstants ? constantValues(arguments) : null;
    }

    public static PreparedArguments prepare(GraphQLCodeRegistry codeRegistry, List<GraphQLArgument> definitions, List<Argument> arguments) {
        if (definitions.isEmpty()) {
            return NONE;
        }
        GraphqlFieldVisibility fieldVisibility = codeRegistry.getFieldVisibility();
        PreparedArgument[] prepared = new PreparedArgument[definitions.size()];
        int count = 0;
        NodeLookup<Argument> lookup = new NodeLookup<>(arguments);
        for (GraphQLArgument definition : definitions) {
            Argument argument = lookup.get(definition.getName());
            // a field may have many more arguments than anybody gives it, and those that have no value take no part
            if (argument != null || definition.hasSetDefaultValue() || isNonNull(definition.getType())) {
                prepared[count++] = new PreparedArgument(definition, argument, fieldVisibility);
            }
        }
        if (count == 0) {
            return NONE;
        }
        return new PreparedArguments(count == prepared.length ? prepared : Arrays.copyOf(prepared, count), fieldVisibility);
    }

    /**
     * @return the size in bytes, more or less
     */
    int getSize() {
        return this == NONE ? 0 : SIZE + ARGUMENT_SIZE * arguments.length;
    }

    private static ImmutableMapWithNullValues<String, @Nullable Object> constantValues(PreparedArgument[] arguments) {
        ImmutableMapWithNullValues.Builder<String, @Nullable Object> values = ImmutableMapWithNullValues.builderWithExpectedSize(arguments.length);
        for (PreparedArgument argument : arguments) {
            if (!argument.isAbsent()) {
                values.put(argument.name, argument.constant);
            }
        }
        return values.build();
    }

    /**
     * When true, {@link #getValues} returns equal values, holding the same instances, each time it is called with the same
     * variables, and never calls code outside this library. The caller can evaluate the arguments once per request and
     * share the immutable result between all objects. It does not promise that the evaluation succeeds.
     * <p>
     * It is false when there is an {@link InputInterceptor} that can replace default values each time, and any user code may add one to the
     * context, so this has to be asked each time. It is also false when a custom scalar has to be called, and when a literal creates lists or input objects, which each
     * data fetcher receives as its own modifiable copy.
     *
     * @return true if one evaluation per request is enough
     */
    public boolean dependOnlyOnVariables(GraphQLContext graphQLContext) {
        return dependOnlyOnVariables && findInterceptor(graphQLContext) == null;
    }

    /**
     * @return true if {@link #getValues} just returns what it already has, unless an interceptor may be asked
     */
    boolean areConstant() {
        return constantValues != null;
    }

    private @Nullable InputInterceptor findInterceptor(GraphQLContext graphQLContext) {
        return interceptable && graphQLContext.mayHave(EngineKeys.INPUT_INTERCEPTOR) ? graphQLContext.get(InputInterceptor.class) : null;
    }

    public ImmutableMapWithNullValues<String, @Nullable Object> getValues(CoercedVariables variables, GraphQLContext graphQLContext, Locale locale) {
        InputInterceptor inputInterceptor = findInterceptor(graphQLContext);
        if (constantValues != null && inputInterceptor == null) {
            return constantValues;
        }
        ImmutableMapWithNullValues.Builder<String, @Nullable Object> values = ImmutableMapWithNullValues.builderWithExpectedSize(arguments.length);
        for (PreparedArgument argument : arguments) {
            addValue(argument, values, inputInterceptor, variables, graphQLContext, locale);
        }
        return values.build();
    }

    private void addValue(PreparedArgument argument,
                          ImmutableMapWithNullValues.Builder<String, @Nullable Object> values,
                          @Nullable InputInterceptor inputInterceptor,
                          CoercedVariables variables,
                          GraphQLContext graphQLContext,
                          Locale locale) {
        String variableName = argument.variableName;
        if (variableName != null) {
            Object value = variables.get(variableName);
            if (value != null || variables.containsKey(variableName)) {
                if (argument.nonNull && isNullValue(value)) {
                    throw new NonNullableValueCoercedAsNullException(argument.definition);
                }
                values.put(argument.name, value);
                if (argument.checkOneOf) {
                    ValuesResolverOneOfValidation.validateOneOfInputTypes(argument.definition.getType(), value, argument.value, locale);
                }
                return;
            }
        } else if (argument.provided) {
            Object value = providedValue(argument, inputInterceptor, variables, graphQLContext, locale);
            values.put(argument.name, value);
            if (argument.checkOneOf) {
                ValuesResolverOneOfValidation.validateOneOfInputTypes(argument.definition.getType(), value, argument.value, locale);
            }
            return;
        }
        if (argument.hasDefault) {
            boolean useConstant = argument.hasConstant() && (inputInterceptor == null || !argument.interceptable);
            values.put(argument.name, useConstant ? argument.constant : defaultValue(argument, inputInterceptor, graphQLContext, locale));
        } else if (argument.nonNull) {
            throw new NonNullableValueCoercedAsNullException(argument.definition);
        }
    }

    private @Nullable Object providedValue(PreparedArgument argument,
                                           @Nullable InputInterceptor inputInterceptor,
                                           CoercedVariables variables,
                                           GraphQLContext graphQLContext,
                                           Locale locale) {
        Value<?> literal = argument.value;
        if (literal == null) {
            // only possible in documents that were not parsed
            if (argument.nonNull) {
                throw new NonNullableValueCoercedAsNullException(argument.definition);
            }
            return null;
        }
        if (argument.hasConstant()) {
            return argument.constant;
        }
        return ValuesResolverConversion.literalToInternalValue(inputInterceptor, fieldVisibility, argument.definition.getType(), literal, variables, graphQLContext, locale);
    }

    private @Nullable Object defaultValue(PreparedArgument argument,
                                          @Nullable InputInterceptor inputInterceptor,
                                          GraphQLContext graphQLContext,
                                          Locale locale) {
        InputValueWithState defaultValue = argument.definition.getArgumentDefaultValue();
        GraphQLInputType type = argument.definition.getType();
        return ValuesResolverConversion.defaultValueToInternalValue(inputInterceptor, fieldVisibility, defaultValue, type, graphQLContext, locale);
    }
}
