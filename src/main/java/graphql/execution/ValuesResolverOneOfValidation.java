package graphql.execution;

import graphql.Assert;
import graphql.Internal;
import graphql.i18n.I18n;
import graphql.language.ArrayValue;
import graphql.language.ObjectField;
import graphql.language.ObjectValue;
import graphql.language.Value;
import graphql.schema.GraphQLInputObjectField;
import graphql.schema.GraphQLInputObjectType;
import graphql.schema.GraphQLList;
import graphql.schema.GraphQLType;
import graphql.schema.GraphQLTypeUtil;

import java.util.List;
import java.util.Locale;
import java.util.Map;

import static graphql.schema.GraphQLTypeUtil.isList;

@Internal
final class ValuesResolverOneOfValidation {

    /**
     * @param type          the type of the argument
     * @param argumentValue the literal or variable reference in the document
     *
     * @return false if {@link #validateOneOfInputTypes} accepts everything the argument value can be coerced to
     */
    static boolean canFail(GraphQLType type, Value<?> argumentValue) {
        GraphQLType nullableType = GraphQLTypeUtil.unwrapNonNull(type);
        if (isList(nullableType)) {
            GraphQLType elementType = ((GraphQLList) nullableType).getWrappedType();
            if (!(argumentValue instanceof ArrayValue)) {
                return canFail(elementType, argumentValue);
            }
            for (Value<?> element : ((ArrayValue) argumentValue).getValues()) {
                if (canFail(elementType, element)) {
                    return true;
                }
            }
            return false;
        }
        if (!(nullableType instanceof GraphQLInputObjectType)) {
            return false;
        }
        GraphQLInputObjectType inputObjectType = (GraphQLInputObjectType) nullableType;
        if (inputObjectType.isOneOf() || !(argumentValue instanceof ObjectValue)) {
            return true;
        }
        List<ObjectField> objectFields = ((ObjectValue) argumentValue).getObjectFields();
        for (int i = 0; i < objectFields.size(); i++) {
            ObjectField objectField = objectFields.get(i);
            GraphQLInputObjectField fieldDefinition = inputObjectType.getField(objectField.getName());
            if (fieldDefinition == null) {
                continue;
            }
            if (indexOfField(objectFields, objectField.getName(), 0) != i || canFail(fieldDefinition.getType(), objectField.getValue())) {
                return true;
            }
        }
        return false;
    }

    static void validateOneOfInputTypes(GraphQLType type, Object inputValue, Value<?> argumentValue, Locale locale) {
        GraphQLType nullableType = GraphQLTypeUtil.unwrapNonNull(type);
        if (isList(nullableType)) {
            if (inputValue instanceof List) {
                validateOneOfInputTypesInList(((GraphQLList) nullableType).getWrappedType(), (List<?>) inputValue, argumentValue, locale);
            }
        } else if (nullableType instanceof GraphQLInputObjectType && !ValuesResolverConversion.isNullValue(inputValue)) {
            validateOneOfInputTypesInObject((GraphQLInputObjectType) nullableType, inputValue, argumentValue, locale);
        }
    }

    private static void validateOneOfInputTypesInList(GraphQLType elementType, List<?> inputList, Value<?> argumentValue, Locale locale) {
        GraphQLType nullableType = GraphQLTypeUtil.unwrapNonNull(elementType);
        if (!isList(nullableType) && !(nullableType instanceof GraphQLInputObjectType)) {
            return;
        }
        if (argumentValue instanceof ArrayValue) {
            List<Value> argumentList = ((ArrayValue) argumentValue).getValues();
            for (int i = 0; i < argumentList.size(); i++) {
                validateOneOfInputTypes(nullableType, inputList.get(i), argumentList.get(i), locale);
            }
        } else {
            // a single literal coerced into a list, or a list resolved from a variable reference
            for (Object inputElement : inputList) {
                validateOneOfInputTypes(nullableType, inputElement, argumentValue, locale);
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static void validateOneOfInputTypesInObject(GraphQLInputObjectType inputObjectType, Object inputValue, Value<?> argumentValue, Locale locale) {
        Assert.assertTrue(inputValue instanceof Map, "The coerced value for input type '%s' is unexpectedly not a map", inputObjectType.getName());
        Map<String, Object> objectMap = (Map<String, Object>) inputValue;

        validateOneOfFields(inputObjectType, argumentValue, objectMap, locale);

        if (argumentValue instanceof ObjectValue) {
            List<ObjectField> objectFields = ((ObjectValue) argumentValue).getObjectFields();
            for (GraphQLInputObjectField fieldDefinition : inputObjectType.getFields()) {
                String fieldName = fieldDefinition.getName();
                int index = indexOfField(objectFields, fieldName, 0);
                if (index < 0) {
                    continue;
                }
                if (indexOfField(objectFields, fieldName, index + 1) >= 0) {
                    long occurrences = objectFields.stream().filter(field -> field.getName().equals(fieldName)).count();
                    Assert.assertShouldNeverHappen("Input value for type '%s' has %s occurrences of field '%s'; expected at most one", inputObjectType.getName(), occurrences, fieldName);
                }
                validateOneOfInputTypes(fieldDefinition.getType(), objectMap.get(fieldName), objectFields.get(index).getValue(), locale);
            }
            return;
        }
        for (GraphQLInputObjectField fieldDefinition : inputObjectType.getFields()) {
            validateOneOfInputTypes(fieldDefinition.getType(), objectMap.get(fieldDefinition.getName()), argumentValue, locale);
        }
    }

    private static int indexOfField(List<ObjectField> objectFields, String fieldName, int from) {
        for (int i = from; i < objectFields.size(); i++) {
            if (objectFields.get(i).getName().equals(fieldName)) {
                return i;
            }
        }
        return -1;
    }

    /**
     * Checks one input object, but not the values inside it.
     */
    static void validateOneOfFields(GraphQLInputObjectType inputObjectType, Value<?> argumentValue, Map<String, Object> objectMap, Locale locale) {
        if (inputObjectType.isOneOf()) {
            validateOneOfInputTypesInternal(inputObjectType, argumentValue, objectMap, locale);
        }
    }

    private static void validateOneOfInputTypesInternal(GraphQLInputObjectType oneOfInputType, Value<?> argumentValue, Map<String, Object> objectMap, Locale locale) {
        final String fieldName;
        if (argumentValue instanceof ObjectValue) {
            List<ObjectField> objectFields = ((ObjectValue) argumentValue).getObjectFields();
            if (objectFields.size() != 1) {
                throwNotOneFieldError(oneOfInputType, locale);
            }

            fieldName = objectFields.iterator().next().getName();
        } else {
            if (objectMap.size() != 1) {
                throwNotOneFieldError(oneOfInputType, locale);
            }

            fieldName = objectMap.keySet().iterator().next();
        }

        if (objectMap.get(fieldName) == null) {
            throwValueIsNullError(oneOfInputType, locale, fieldName);
        }
    }

    private static void throwValueIsNullError(GraphQLInputObjectType oneOfInputType, Locale locale, String fieldName) {
        String msg = I18n.i18n(I18n.BundleType.Execution, locale)
                .msg("Execution.handleOneOfValueIsNullError", oneOfInputType.getName() + "." + fieldName);
        throw new OneOfNullValueException(msg);
    }

    private static void throwNotOneFieldError(GraphQLInputObjectType oneOfInputType, Locale locale) {
        String msg = I18n.i18n(I18n.BundleType.Execution, locale)
                .msg("Execution.handleOneOfNotOneFieldError", oneOfInputType.getName());
        throw new OneOfTooManyKeysException(msg);
    }
}
