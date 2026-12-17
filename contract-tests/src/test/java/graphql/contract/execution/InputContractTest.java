package graphql.contract.execution;

import graphql.ErrorType;
import graphql.ExceptionWhileDataFetching;
import graphql.ExecutionInput;
import graphql.ExecutionResult;
import graphql.GraphQL;
import graphql.GraphQLError;
import graphql.Internal;
import graphql.Scalars;
import graphql.SerializationError;
import graphql.contract.helper.ContractFixture;
import graphql.contract.helper.ContractSchema;
import graphql.contract.helper.EnumMember;
import graphql.contract.helper.FixtureLightDataFetcher;
import graphql.contract.helper.OpaqueInputCoercing;
import graphql.contract.helper.RejectingLiteralCoercing;
import graphql.execution.InputValueLimits;
import graphql.execution.NonNullableValueCoercedAsNullException;
import graphql.execution.values.InputInterceptor;
import graphql.execution.values.legacycoercing.LegacyCoercingInputInterceptor;
import graphql.language.ObjectField;
import graphql.language.ObjectValue;
import graphql.language.SourceLocation;
import graphql.parser.ParserOptions;
import graphql.relay.DefaultConnectionCursor;
import graphql.schema.CoercingParseValueException;
import graphql.schema.DataFetcher;
import graphql.schema.FieldCoordinates;
import graphql.schema.GraphQLArgument;
import graphql.schema.GraphQLCodeRegistry;
import graphql.schema.GraphQLInputObjectField;
import graphql.schema.GraphQLInputObjectType;
import graphql.schema.GraphQLInputType;
import graphql.schema.GraphQLList;
import graphql.schema.GraphQLNamedType;
import graphql.schema.GraphQLObjectType;
import graphql.schema.GraphQLScalarType;
import graphql.schema.GraphQLSchema;
import graphql.schema.GraphQLTypeReference;
import graphql.schema.idl.MapEnumValuesProvider;
import graphql.schema.idl.NaturalEnumValuesProvider;
import graphql.schema.idl.RuntimeWiring;
import graphql.validation.ValidationError;
import graphql.validation.ValidationErrorType;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;
import java.util.function.Supplier;
import java.util.stream.Stream;

import static graphql.contract.helper.ContractAssertions.assertRequestError;
import static graphql.contract.helper.ContractAssertions.assertSuccessfulData;
import static graphql.contract.helper.ContractAssertions.assertSuccessfulResult;
import static graphql.schema.GraphQLNonNull.nonNull;
import static java.util.Collections.singletonList;
import static java.util.Collections.singletonMap;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@Internal
public class InputContractTest {
    private static final ContractFixture DOCUMENTS = ContractFixture.read(
            "/graphql/contract/execution/input-documents.yaml");

    private static final String LITERAL_INPUT_TYPES = DOCUMENTS.text("literal-input-types");

    private static final String RECURSIVE_INPUT_QUERY = DOCUMENTS.text("recursive-input-query");

    private static final String ARGUMENT_COERCION_TYPES = DOCUMENTS.text("argument-coercion-types");

    // Literal inputs

    @ParameterizedTest(name = "[{index}] type={0}, field={1}")
    @MethodSource("validLiterals")
    public void acceptedLiteralReachesTheFetcherWithExpectedValue(String type, String field, Object expected) {
        List<Object> argumentsSeen = new ArrayList<>();
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring()
                .type("Query", query -> query.dataFetcher("f", environment -> {
                    argumentsSeen.add(environment.getArgument("arg"));
                    return "ok";
                })).build();
        GraphQL graphQL = ContractSchema.graphQL(literalSchema(type), wiring);
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("accepted-literal-reaches-the-fetcher-with-expected-value-query") + field + DOCUMENTS.text("accepted-literal-reaches-the-fetcher-with-expected-value-query-2")).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("f", "ok"));
        assertThat(argumentsSeen).isEqualTo(singletonList(expected));
    }

    @ParameterizedTest(name = "[{index}] type={0}, field={1}")
    @MethodSource("invalidLiterals")
    public void invalidLiteralReturnsValidationErrorsBeforeFetching(
            String type, String field, List<ValidationErrorType> errorTypes) {
        AtomicInteger fetches = new AtomicInteger();
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring()
                .type("Query", query -> query.dataFetcher("f", environment -> fetches.incrementAndGet())).build();
        GraphQL graphQL = ContractSchema.graphQL(literalSchema(type), wiring);
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("accepted-literal-reaches-the-fetcher-with-expected-value-query") + field + DOCUMENTS.text("accepted-literal-reaches-the-fetcher-with-expected-value-query-2")).build();

        ExecutionResult result = graphQL.execute(input);

        assertThat(fetches).hasValue(0);
        assertRequestError(result);
        assertThat(result.getErrors()).hasOnlyElementsOfType(ValidationError.class)
                .extracting(error -> ((ValidationError) error).getValidationErrorType())
                .containsExactlyElementsOf(errorTypes);
    }

    // Variable coercion

    @ParameterizedTest(name = "{0}")
    @MethodSource("coercibleInputValues")
    public void resolverSeesTheCoercedMapEnumOrList(String scenario, String type, Object rawInput, Object expected) {
        AtomicReference<Object> capturedArgument = new AtomicReference<>();
        AtomicReference<Map<String, Object>> capturedVariables = new AtomicReference<>();
        GraphQL graphQL = variableGraphQL(type, environment -> {
            capturedArgument.set(environment.getArgument("arg"));
            capturedVariables.set(environment.getVariables());
            return "ok";
        });
        ExecutionInput input = variableRequest(type, Map.of("input", rawInput));

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("f", "ok"));
        assertThat(capturedVariables.get()).isEqualTo(Map.of("input", expected));
        assertThat(capturedArgument.get()).isEqualTo(expected);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("listVariableRepresentations")
    public void listVariablesAcceptIterableValuesAndPromoteSingletons(
            String scenario, Supplier<?> supplied, List<String> expected) {
        AtomicReference<Object> received = new AtomicReference<>();
        GraphQL graphQL = variableGraphQL("[String]", environment -> {
            received.set(environment.getArgument("arg"));
            return "ok";
        });
        ExecutionInput input = variableRequest("[String]", Map.of("input", supplied.get()));

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("f", "ok"));
        assertThat(received.get()).isEqualTo(expected);
    }

    private static Stream<Arguments> listVariableRepresentations() {
        List<String> birds = List.of("Parrot", "Cockatiel", "Pigeon");
        return Stream.of(
                arguments("array", (Supplier<?>) () -> birds.toArray(String[]::new), birds),
                arguments("list", (Supplier<?>) () -> birds, birds),
                arguments("stream", (Supplier<?>) birds::stream, birds),
                arguments("iterator", (Supplier<?>) birds::iterator, birds),
                arguments("singleton", (Supplier<?>) () -> "Parrot", List.of("Parrot")));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("invalidInputValues")
    public void variableCoercionFailureIsARequestError(
            String scenario, String type, Map<String, Object> variables, String message, boolean hasLocation) {
        AtomicInteger fetches = new AtomicInteger();
        GraphQL graphQL = variableGraphQL(type, environment -> {
            fetches.incrementAndGet();
            return "unexpected";
        });
        ExecutionInput input = variableRequest(type, variables);

        ExecutionResult result = graphQL.executeAsync(input).orTimeout(5, TimeUnit.SECONDS).join();

        assertThat(fetches).hasValue(0);
        assertRequestError(result);
        assertThat(result.toSpecification()).doesNotContainKey("data");
        assertThat(result.getErrors()).singleElement().satisfies(error -> {
            assertThat(error.getErrorType()).isEqualTo(ErrorType.ValidationError);
            assertThat(error.getLocations()).isEqualTo(hasLocation ? List.of(new SourceLocation(1, 11)) : null);
            assertThat(error.getMessage()).contains(message);
        });
    }

    @ParameterizedTest(name = "[{index}] variable type={0}, argument type={1}")
    @MethodSource("argumentTypes")
    public void validatesVariableTypesAtTheArgumentPosition(
            String variableDefinition, String argumentType, Object suppliedValue, boolean accepted) {
        AtomicReference<Object> capture = new AtomicReference<>();
        GraphQL graphQL = variableGraphQL(argumentType, environment -> {
            capture.set(environment.getArgument("arg"));
            return "ok";
        });
        ExecutionInput input = ExecutionInput.newExecutionInput(
                        DOCUMENTS.text("validates-variable-types-at-the-argument-position-query").formatted(variableDefinition))
                .variables(suppliedValue == null ? Map.of() : Map.of("input", suppliedValue))
                .build();

        ExecutionResult result = graphQL.execute(input);

        if (!accepted) {
            assertRequestError(result);
            assertThat(result.getErrors()).singleElement()
                    .isInstanceOfSatisfying(ValidationError.class, error ->
                            assertThat(error.getValidationErrorType()).isEqualTo(ValidationErrorType.VariableTypeMismatch));
            return;
        }
        assertSuccessfulData(result, Map.of("f", "ok"));
        assertThat(capture.get()).isEqualTo(suppliedValue != null ? suppliedValue : "x");
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("nullableVariableValues")
    public void nullableVariablePreservesOmissionAndExplicitNull(Map<String, Object> variables, String expected) {
        AtomicReference<Map<String, Object>> captured = new AtomicReference<>();
        GraphQL graphQL = variableGraphQL("String", environment -> {
            captured.set(environment.getVariables());
            return environment.containsArgument("arg") ? "present" : "omitted";
        });
        ExecutionInput input = variableRequest("String", variables);

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("f", expected));
        assertThat(captured.get()).isEqualTo(variables);
    }

    // Nullable and required inputs

    @ParameterizedTest(name = "[{index}] argument type={0}, variables={2}")
    @MethodSource("requiredInputPositions")
    public void variableDefaultMakesNullableVariableUsableAtRequiredPosition(
            String argumentType, String literal, Map<String, Object> variables, Object expectedArgument) {
        List<Object> argumentsSeen = new ArrayList<>();
        GraphQL graphQL = nullabilityGraphQL(argumentType, argumentsSeen);
        ExecutionInput input = nullabilityRequest("String = \"x\"", literal, variables);

        ExecutionResult result = graphQL.execute(input);

        assertResolvedArgument(result, argumentsSeen, expectedArgument);
    }

    @ParameterizedTest(name = "[{index}] variable definition={0}, variables={1}")
    @MethodSource("inputFieldDefaults")
    public void inputFieldDefaultAppliesToOmittedVariable(
            String variableDefinition, Map<String, Object> variables, Object expectedArgument) {
        List<Object> argumentsSeen = new ArrayList<>();
        GraphQL graphQL = nullabilityGraphQL("DefaultInput", argumentsSeen);
        ExecutionInput input = nullabilityRequest(variableDefinition, DOCUMENTS.text("input-field-default-applies-to-omitted-variable-query"), variables);

        ExecutionResult result = graphQL.execute(input);

        assertResolvedArgument(result, argumentsSeen, expectedArgument);
    }

    @ParameterizedTest(name = "[{index}] argument type={0}, variables={2}")
    @MethodSource("nullablePositions")
    public void nullableInputPositionsPreserveOmissionAndNull(
            String argumentType, String literal, Map<String, Object> variables, Object expectedArgument) {
        List<Object> argumentsSeen = new ArrayList<>();
        GraphQL graphQL = nullabilityGraphQL(argumentType, argumentsSeen);
        ExecutionInput input = nullabilityRequest("String", literal, variables);

        ExecutionResult result = graphQL.execute(input);

        assertResolvedArgument(result, argumentsSeen, expectedArgument);
    }

    @ParameterizedTest(name = "[{index}] variable definition={0}")
    @ValueSource(strings = {"String", "String = null"})
    public void nullableVariableWithoutNonNullDefaultIsRejectedAtRequiredPosition(String variableDefinition) {
        AtomicInteger fetches = new AtomicInteger();
        GraphQL graphQL = nullabilityGraphQL("[String!]!", "String", environment -> {
            fetches.incrementAndGet();
            return "unexpected";
        });
        ExecutionInput input = ExecutionInput.newExecutionInput(
                DOCUMENTS.text("nullable-variable-without-non-null-default-is-rejected-at-required-position-query").formatted(variableDefinition)).build();

        ExecutionResult result = graphQL.execute(input);

        assertThat(fetches).hasValue(0);
        assertRequestError(result);
        assertThat(result.getErrors()).singleElement()
                .isInstanceOfSatisfying(ValidationError.class, error ->
                        assertThat(error.getValidationErrorType()).isEqualTo(ValidationErrorType.VariableTypeMismatch));
    }

    @ParameterizedTest(name = "[{index}] operation={0}, result type={1}")
    @MethodSource("operationResultTypes")
    public void coercionErrorUsesResponseAliasAndPropagatesThroughNonNullResult(String operation, String resultType) {
        AtomicInteger fetches = new AtomicInteger();
        GraphQL graphQL = nullabilityGraphQL("[String!]!", resultType, environment -> {
            fetches.incrementAndGet();
            return "unexpected";
        });
        ExecutionInput input = ExecutionInput.newExecutionInput(
                        operation + DOCUMENTS.text("coercion-error-uses-response-alias-and-propagates-through-non-null-result-query"))
                .variables(singletonMap("v", null))
                .build();

        ExecutionResult result = graphQL.execute(input);

        assertThat(fetches).hasValue(0);
        assertThat(result.isDataPresent()).isTrue();
        assertThat(result.<Object>getData()).isEqualTo(resultType.endsWith("!") ? null : singletonMap("alias", null));
        assertCoercionError(result, "alias");
    }

    // Built-in scalars

    @ParameterizedTest(name = "{0}")
    @MethodSource("acceptedLiterals")
    public void coercesValidArgumentLiterals(String type, String literal, Object expected) {
        AtomicReference<Object> argument = new AtomicReference<>();
        GraphQL graphQL = scalarGraphQL(type, environment -> {
            Object value = environment.getArgument("input");
            argument.set(value);
            return value;
        });
        ExecutionInput input = scalarLiteralRequest(literal);

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("echo", expected));
        assertThat(argument.get()).isEqualTo(expected);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("rejectedLiterals")
    public void rejectsInvalidArgumentLiteralsBeforeFetching(String type, String literal) {
        AtomicInteger fetches = new AtomicInteger();
        GraphQL graphQL = scalarGraphQL(type, environment -> fetches.incrementAndGet());
        ExecutionInput input = scalarLiteralRequest(literal);

        ExecutionResult result = graphQL.execute(input);

        assertThat(fetches).hasValue(0);
        assertRequestError(result);
        assertThat(result.getErrors()).singleElement()
                .isInstanceOfSatisfying(ValidationError.class, error -> {
                    assertThat(error.getValidationErrorType()).isEqualTo(ValidationErrorType.WrongType);
                    assertThat(error.getQueryPath()).containsExactly("echo");
                });
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("coercibleVariables")
    public void coercesVariablesBeforeFetching(String type, Object inputValue, Object expected) {
        AtomicReference<Object> argument = new AtomicReference<>();
        GraphQL graphQL = scalarGraphQL(type, environment -> {
            Object value = environment.getArgument("input");
            argument.set(value);
            return value;
        });
        ExecutionInput input = scalarVariableRequest(type, inputValue);

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("echo", expected));
        assertThat(argument.get()).isEqualTo(expected);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("invalidVariables")
    public void rejectsInvalidVariablesBeforeFetching(String type, Object invalidValue) {
        AtomicInteger fetches = new AtomicInteger();
        GraphQL graphQL = scalarGraphQL(type, environment -> fetches.incrementAndGet());
        ExecutionInput input = scalarVariableRequest(type, invalidValue);

        ExecutionResult result = graphQL.execute(input);

        assertThat(fetches).hasValue(0);
        assertRequestError(result);
        assertThat(result.getErrors()).singleElement().satisfies(error -> {
            assertThat(error.getErrorType()).isEqualTo(ErrorType.ValidationError);
            assertThat(error.getPath()).isNull();
            assertThat(error.getMessage()).contains("Variable 'value'");
            assertThat(error.getLocations()).isNotEmpty();
        });
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("serializableValues")
    public void serializesDataFetcherValues(String type, Object rawValue, Object expected) {
        GraphQL graphQL = scalarGraphQL(type, environment -> rawValue);
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("serializes-data-fetcher-values-query")).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("echo", expected));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("invalidResultValues")
    public void reportsSerializationErrorAtTheResponseAlias(String type, Object rawValue) {
        GraphQL graphQL = scalarGraphQL(type, environment -> rawValue);
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("reports-serialization-error-at-the-response-alias-query")).build();

        ExecutionResult result = graphQL.execute(input);

        Map<String, Object> data = result.getData();
        assertThat(data).containsEntry("alias", null).containsEntry("sibling", "sibling");
        assertThat(result.getErrors()).singleElement()
                .isInstanceOfSatisfying(SerializationError.class, error ->
                        assertThat(error.getPath()).containsExactly("alias"));
    }

    @Test
    public void idCoercesArbitraryJavaObjectsToStrings() {
        Object id = new Object();
        GraphQL graphQL = scalarGraphQL("ID", environment -> environment.getArgument("input"));
        ExecutionInput input = scalarVariableRequest("ID", id);

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("echo", id.toString()));
    }

    @Test
    public void idSerializesArbitraryJavaObjectsToStrings() {
        Object id = new Object();
        GraphQL graphQL = scalarGraphQL("ID", environment -> id);
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("serializes-data-fetcher-values-query")).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("echo", id.toString()));
    }

    @Test
    public void invalidStringVariablePreservesTheEnglishCoercionMessage() {
        AtomicInteger fetches = new AtomicInteger();
        GraphQL graphQL = scalarGraphQL("String", environment -> fetches.incrementAndGet());
        ExecutionInput input = scalarVariableRequest("String", 9001);

        ExecutionResult result = graphQL.execute(input);

        assertThat(fetches).hasValue(0);
        assertRequestError(result);
        assertThat(result.getErrors()).singleElement().satisfies(error -> {
            assertThat(error.getErrorType()).isEqualTo(ErrorType.ValidationError);
            assertThat(error.getMessage()).endsWith("Expected a String input, but it was a 'Integer'");
        });
    }

    @Test
    @Timeout(10)
    public void intRejectsBigDecimalWithOutOfRangeMagnitude() {
        AtomicInteger fetches = new AtomicInteger();
        GraphQL graphQL = scalarGraphQL("Int", environment -> fetches.incrementAndGet());
        ExecutionInput input = scalarVariableRequest("Int", new BigDecimal("1E1000000000"));

        ExecutionResult result = graphQL.execute(input);

        assertThat(fetches).hasValue(0);
        assertRequestError(result);
        assertThat(result.getErrors()).singleElement().satisfies(error -> {
            assertThat(error.getErrorType()).isEqualTo(ErrorType.ValidationError);
            assertThat(error.getMessage()).contains("integer range");
        });
    }

    @Test
    public void passesEscapedStringLiteralsToTheFetcher() {
        GraphQL graphQL = scalarGraphQL("String", environment -> environment.getArgument("input"));
        ExecutionInput input = scalarLiteralRequest("\"test \\\\ \\\" \\/ \\b \\f \\n \\r \\t \\u12Aa\"");

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("echo", "test \\ \" / \b \f \n \r \t \u12Aa"));
    }

    @ParameterizedTest(name = "invalid string to {0}")
    @ValueSource(strings = {"Float", "Int"})
    public void reportsAnErrorWhenAStringArgumentIsNotANumericResult(String outputType) {
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring()
                .type("Query", query -> query.dataFetcher("convert", environment -> environment.getArgument("input")))
                .build();
        GraphQL graphQL = ContractSchema.graphQL(DOCUMENTS.text("reports-an-error-when-a-string-argument-is-not-a-numeric-result-schema") + outputType + DOCUMENTS.text("accepted-literal-reaches-the-fetcher-with-expected-value-query-2"), wiring);
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("reports-an-error-when-a-string-argument-is-not-a-numeric-result-query")).build();

        ExecutionResult result = graphQL.execute(input);

        assertThat(result.<Map<String, Object>>getData()).containsEntry("convert", null);
        assertThat(result.getErrors()).singleElement().isInstanceOfSatisfying(SerializationError.class, error ->
                assertThat(error.getPath()).containsExactly("convert"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("omissionCases")
    public void lightFetcherPreservesOmissionAndNullsInLiteralArguments(String scenario, String argumentType,
            String selection, Map<String, Object> expectedArguments) {
        AtomicReference<Map<String, Object>> argumentsSeen = new AtomicReference<>();
        DataFetcher<Integer> fetcher = new FixtureLightDataFetcher<>(environment -> {
            argumentsSeen.set(environment.getArguments());
            return 1;
        });
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring().type("Query", query -> query.dataFetcher("foo", fetcher)).build();
        GraphQL graphQL = ContractSchema.graphQL(DOCUMENTS.text("light-fetcher-preserves-omission-and-nulls-in-literal-arguments-schema").formatted(argumentType), wiring);
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("accepted-literal-reaches-the-fetcher-with-expected-value-query") + selection + DOCUMENTS.text("accepted-literal-reaches-the-fetcher-with-expected-value-query-2")).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("foo", 1));
        assertThat(argumentsSeen.get()).isEqualTo(expectedArguments);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("argumentDefaultCases")
    public void resolvesDefaultArgumentAndVariableValues(String scenario, String argumentType, String variableType,
            Object expected, boolean present) {
        AtomicReference<Map<String, Object>> argumentsSeen = new AtomicReference<>();
        GraphQL graphQL = variableGraphQL(argumentType, environment -> {
            argumentsSeen.set(environment.getArguments());
            return environment.getArgument("arg");
        });
        ExecutionInput input = variableRequest(variableType, Map.of());

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, singletonMap("f", expected));
        assertThat(argumentsSeen.get()).isEqualTo(present ? singletonMap("arg", expected) : Map.of());
    }

    @Test
    public void suppliedNullAndOperationDefaultsOverrideSchemaDefaults() {
        DataFetcher<String> fetcher = environment -> "argument=" + environment.<Object>getArgument("deleted");
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring()
                .type("Query", query -> query.dataFetcher("first", fetcher).dataFetcher("second", fetcher)).build();
        GraphQL graphQL = ContractSchema.graphQL(DOCUMENTS.text("supplied-null-and-operation-defaults-override-schema-defaults-schema"), wiring);
        String operation = DOCUMENTS.text("supplied-null-and-operation-defaults-override-schema-defaults-query");
        ExecutionInput explicitNull = ExecutionInput.newExecutionInput(operation)
                .variables(singletonMap("deleted", null)).build();
        ExecutionInput supplied = ExecutionInput.newExecutionInput(operation)
                .variables(Map.of("deleted", true)).build();
        ExecutionInput operationDefault = ExecutionInput.newExecutionInput(operation)
                .variables(Map.of("unrelated", "ignored")).build();
        ExecutionInput bothDefaults = ExecutionInput.newExecutionInput(DOCUMENTS.text("supplied-null-and-operation-defaults-override-schema-defaults-query-2")).variables(Map.of("unrelated", "ignored")).build();
        ExecutionInput literalAndSchemaDefault = ExecutionInput.newExecutionInput(DOCUMENTS.text("supplied-null-and-operation-defaults-override-schema-defaults-query-3"))
                .variables(Map.of("unrelated", "ignored")).build();

        ExecutionResult nullResult = graphQL.execute(explicitNull);
        ExecutionResult suppliedResult = graphQL.execute(supplied);
        ExecutionResult operationDefaultResult = graphQL.execute(operationDefault);
        ExecutionResult bothDefaultsResult = graphQL.execute(bothDefaults);
        ExecutionResult literalResult = graphQL.execute(literalAndSchemaDefault);

        assertSuccessfulData(nullResult, Map.of("first", "argument=null"));
        assertSuccessfulData(suppliedResult, Map.of("first", "argument=true"));
        assertSuccessfulData(operationDefaultResult, Map.of("first", "argument=false"));
        assertSuccessfulData(bothDefaultsResult, Map.of("first", "argument=true", "second", "argument=false"));
        assertSuccessfulData(literalResult, Map.of("first", "argument=false", "second", "argument=true"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("objectDefaults")
    public void mergesDefaultsFromArgumentAndInputFieldDefinitions(String scenario, String argumentDefault,
            String extraFields, Map<String, Object> expected) {
        AtomicReference<Map<String, Object>> argumentsSeen = new AtomicReference<>();
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring()
                .type("Query", query -> query.dataFetcher("f", environment -> {
                    argumentsSeen.set(environment.getArgument("arg"));
                    return "ok";
                })).build();
        GraphQL graphQL = ContractSchema.graphQL(DOCUMENTS.text("merges-defaults-from-argument-and-input-field-definitions-schema").formatted(argumentDefault, extraFields), wiring);
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("merges-defaults-from-argument-and-input-field-definitions-query")).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("f", "ok"));
        assertThat(argumentsSeen.get()).isEqualTo(expected);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("requiredAttributeDefaults")
    public void suppliesDefaultsForOmittedNonNullArgumentsAndInputFields(String scenario, String selection, String expected) {
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring()
                .type("Query", query -> query.dataFetcher("name", environment -> {
                    int number = environment.getArgument("characterNumber");
                    Map<String, String> locale = environment.getArgument("locale");
                    return "Character No. " + number + " " + locale.get("country") + "-" + locale.get("language");
                })).build();
        GraphQL graphQL = ContractSchema.graphQL(DOCUMENTS.text("supplies-defaults-for-omitted-non-null-arguments-and-input-fields-schema"), wiring);
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("accepted-literal-reaches-the-fetcher-with-expected-value-query") + selection + DOCUMENTS.text("accepted-literal-reaches-the-fetcher-with-expected-value-query-2")).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("name", expected));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("nullableInputObjectValues")
    public void preservesOmissionAndExplicitNullInInputObjectArgument(String scenario, String operation,
            Map<String, Object> variables, Map<String, Object> expected) {
        AtomicReference<Map<String, Object>> argument = new AtomicReference<>();
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring()
                .type("Mutation", mutation -> mutation.dataFetcher("mutate", environment -> {
                    argument.set(environment.getArgument("inputArg"));
                    return "resolved";
                })).build();
        GraphQL graphQL = ContractSchema.graphQL(DOCUMENTS.text("preserves-omission-and-explicit-null-in-input-object-argument-schema"), wiring);
        ExecutionInput input = ExecutionInput.newExecutionInput(operation).variables(variables).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("mutate", "resolved"));
        assertThat(argument.get()).isEqualTo(expected);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("explicitNullArgumentLiterals")
    public void preservesExplicitNullLiteralInArguments(String field, String literal, Object expected) {
        AtomicReference<Map<String, Object>> argumentsSeen = new AtomicReference<>();
        DataFetcher<Integer> fetcher = environment -> {
            argumentsSeen.set(environment.getArguments());
            return 1;
        };
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring().type("Query", query -> query
                .dataFetcher("list", fetcher).dataFetcher("scalar", fetcher).dataFetcher("complex", fetcher)).build();
        GraphQL graphQL = ContractSchema.graphQL(DOCUMENTS.text("preserves-explicit-null-literal-in-arguments-schema"), wiring);
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("accepted-literal-reaches-the-fetcher-with-expected-value-query") + field + DOCUMENTS.text("preserves-explicit-null-literal-in-arguments-query") + literal + DOCUMENTS.text("preserves-explicit-null-literal-in-arguments-query-2")).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of(field, 1));
        assertThat(argumentsSeen.get()).isEqualTo(singletonMap("arg", expected));
    }

    @Test
    public void appliesDefaultListOfObjectsDuringVariableCoercion() {
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring()
                .type("Query", query -> query.dataFetcher("listSnacks", environment -> {
                    Map<String, List<Map<String, String>>> input = environment.getArgument("input");
                    return List.of(Map.of("name", input.get("kitchen").get(0).get("pantry")));
                })).build();
        GraphQL graphQL = ContractSchema.graphQL(DOCUMENTS.text("applies-default-list-of-objects-during-variable-coercion-schema"), wiring);
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("applies-default-list-of-objects-during-variable-coercion-query"))
                .variables(Map.of("input", Map.of("startPageToken", "dummyToken"))).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("listSnacks", List.of(Map.of("name", "Cheezels"))));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("enumCases")
    public void enumValuesProviderCoercesExplicitAndDefaultArguments(String scenario, String selection,
            String resultField, int expected) {
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring()
                .type("SomeEnum", type -> type.enumValues(new NaturalEnumValuesProvider<>(EnumMember.class)))
                .type("Query", query -> query
                        .dataFetcher("field", environment -> environment.<EnumMember>getArgument("e").getNumber())
                        .dataFetcher("wrappedArgField", environment -> environment.<List<EnumMember>>getArgument("e")
                                .stream().mapToInt(EnumMember::getNumber).sum())
                        .dataFetcher("inputField", environment -> environment.<Map<String, EnumMember>>getArgument("i")
                                .get("e").getNumber())).build();
        GraphQL graphQL = ContractSchema.graphQL(DOCUMENTS.text("enum-values-provider-coerces-explicit-and-default-arguments-schema"), wiring);
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("accepted-literal-reaches-the-fetcher-with-expected-value-query") + selection + DOCUMENTS.text("accepted-literal-reaches-the-fetcher-with-expected-value-query-2")).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of(resultField, expected));
    }

    // Input interception

    @ParameterizedTest(name = "{0}")
    @MethodSource("scalarValues")
    public void detectsAndMigratesLegacyValuesDuringVariableCoercion(
            String type, Object value, Object migrated, boolean legacy) {
        Map<String, List<Object>> observed = new LinkedHashMap<>();
        InputInterceptor migrator = LegacyCoercingInputInterceptor.migratesValues(observer(observed));
        AtomicReference<Object> intercepted = new AtomicReference<>();
        GraphQL graphQL = interceptorGraphQL(type);
        ExecutionInput input = interceptedInput(type, value, recordInterceptorResult(migrator, intercepted));

        ExecutionResult result = graphQL.execute(input);

        assertThat(observed).isEqualTo(legacy ? Map.of(type, List.of(value)) : Map.of());
        assertThat(intercepted).hasValue(legacy && migrated != null ? migrated : value);
        if (migrated == null) {
            assertInterceptedInputRejected(result);
            return;
        }
        assertSuccessfulData(result, Map.of("echo", migrated));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("scalarValues")
    public void observerReportsLegacyValuesWhileUsingStrictCoercion(
            String type, Object value, Object expected, boolean legacy) {
        Map<String, List<Object>> observed = new LinkedHashMap<>();
        InputInterceptor observer = LegacyCoercingInputInterceptor.observesValues(observer(observed));
        AtomicReference<Object> intercepted = new AtomicReference<>();
        GraphQL graphQL = interceptorGraphQL(type);
        ExecutionInput input = interceptedInput(type, value, recordInterceptorResult(observer, intercepted));

        ExecutionResult result = graphQL.execute(input);

        assertThat(observed).isEqualTo(legacy ? Map.of(type, List.of(value)) : Map.of());
        assertThat(intercepted).hasValue(value);
        if (legacy || expected == null) {
            assertInterceptedInputRejected(result);
            return;
        }
        assertSuccessfulData(result, Map.of("echo", expected));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("interceptorExamples")
    public void inputInterceptorTransformsScalarVariablesAndNestedInputFields(String scenario, String operation,
                                                                                Map<String, Object> variables,
                                                                                Map<String, Object> expected) {
        AtomicReference<Map<String, Object>> argumentsSeen = new AtomicReference<>();
        GraphQL graphQL = transformingInterceptorGraphQL(environment -> {
            argumentsSeen.set(environment.getArguments());
            return "ok";
        });
        ExecutionInput input = ExecutionInput.newExecutionInput(operation).variables(variables)
                .locale(Locale.CANADA)
                .graphQLContext(context -> context.put(InputInterceptor.class, transformingInterceptor())).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("f", "ok"));
        assertThat(argumentsSeen).hasValue(expected);
    }

    @Test
    public void invalidScalarStillFailsCoercionWithAnInterceptor() {
        GraphQL graphQL = transformingInterceptorGraphQL(environment -> "not called");
        ExecutionInput input = ExecutionInput.newExecutionInput(
                        DOCUMENTS.text("invalid-scalar-still-fails-coercion-with-an-interceptor-query"))
                .variables(Map.of("value", new LinkedHashMap<>(Map.of("not", "a boolean")), "text", "sdrawkcab"))
                .locale(Locale.ENGLISH)
                .graphQLContext(context -> context.put(InputInterceptor.class, transformingInterceptor())).build();

        ExecutionResult result = graphQL.execute(input);

        assertRequestError(result);
        assertThat(result.getErrors()).singleElement().extracting(GraphQLError::getMessage).isEqualTo(
                "Variable 'value' has an invalid value: Expected a Boolean input, but it was a 'LinkedHashMap'");
    }

    // Argument and variable resolution

    @Test
    public void validOneOfVariableAllowsEitherChoiceAndRejectsBoth() {
        List<Object> choicesSeen = new ArrayList<>();
        GraphQL graphQL = resolvedArgumentGraphQL("Selection", environment -> {
            choicesSeen.add(environment.getArgument("arg"));
            return "ok";
        });
        String operation = DOCUMENTS.text("valid-one-of-variable-allows-either-choice-and-rejects-both-query");
        Map<String, Object> firstChoice = Map.of("a", "x");
        Map<String, Object> secondChoice = Map.of("b", 123);
        ExecutionInput first = ExecutionInput.newExecutionInput(operation).variables(Map.of("value", firstChoice)).build();
        ExecutionInput second = ExecutionInput.newExecutionInput(operation).variables(Map.of("value", secondChoice)).build();
        ExecutionInput both = ExecutionInput.newExecutionInput(operation)
                .variables(Map.of("value", Map.of("a", "x", "b", 123))).locale(Locale.ENGLISH).build();

        ExecutionResult firstResult = graphQL.execute(first);
        ExecutionResult secondResult = graphQL.execute(second);
        ExecutionResult rejected = graphQL.execute(both);

        assertSuccessfulData(firstResult, Map.of("echo", "ok"));
        assertSuccessfulData(secondResult, Map.of("echo", "ok"));
        assertThat(choicesSeen).containsExactly(firstChoice, secondChoice);
        assertRequestError(rejected);
        assertThat(rejected.getErrors()).singleElement().extracting(GraphQLError::getMessage)
                .isEqualTo("Exactly one key must be specified for OneOf type 'Selection'.");
    }

    @Test
    public void enumLiteralUsesTheMappedJavaValue() {
        AtomicReference<Map<String, Object>> argumentsSeen = new AtomicReference<>();
        GraphQL graphQL = resolvedArgumentGraphQL(DOCUMENTS.text("enum-literal-uses-the-mapped-java-value-field-arguments"), environment -> {
            argumentsSeen.set(environment.getArguments());
            return "ok";
        });
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("enum-literal-uses-the-mapped-java-value-query")).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("echo", "ok"));
        assertThat(argumentsSeen).hasValue(Map.of("arg", "PLUTO", "other", "mars"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("resolvedArgumentExamples")
    public void resolvesArgumentsBeforeCallingTheFetcher(String scenario, String argumentType, String operation,
                                                         Map<String, Object> variables, Map<String, Object> expected) {
        AtomicReference<Map<String, Object>> argumentsSeen = new AtomicReference<>();
        GraphQL graphQL = resolvedArgumentGraphQL(argumentType, environment -> {
            argumentsSeen.set(environment.getArguments());
            return "ok";
        });
        ExecutionInput input = ExecutionInput.newExecutionInput(operation).variables(variables).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("echo", "ok"));
        assertThat(argumentsSeen).hasValue(expected);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("rejectedArgumentExamples")
    public void rejectsInvalidArgumentsBeforeCallingTheFetcher(String scenario, String argumentType, String operation,
                                                                Map<String, Object> variables, String errorText) {
        AtomicInteger fetches = new AtomicInteger();
        GraphQL graphQL = resolvedArgumentGraphQL(argumentType, environment -> {
            fetches.incrementAndGet();
            return "unexpected";
        });
        ExecutionInput input = ExecutionInput.newExecutionInput(operation).variables(variables).locale(Locale.ENGLISH).build();

        ExecutionResult result = graphQL.execute(input);

        assertRequestError(result);
        assertThat(result.getErrors()).extracting(GraphQLError::getMessage).anySatisfy(message ->
                assertThat(message).contains(errorText));
        assertThat(fetches).hasValue(0);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("nullArgumentExamples")
    public void rejectsInvalidNullAtTheArgumentResponsePath(String scenario, String argumentType, String operation,
                                                            Map<String, Object> variables, String errorText) {
        AtomicInteger fetches = new AtomicInteger();
        GraphQL graphQL = resolvedArgumentGraphQL(argumentType, environment -> {
            fetches.incrementAndGet();
            return "unexpected";
        });
        ExecutionInput input = ExecutionInput.newExecutionInput(operation).variables(variables).locale(Locale.ENGLISH).build();

        ExecutionResult result = graphQL.execute(input);

        assertThat(result.isDataPresent()).isTrue();
        assertThat(result.<Object>getData()).isNull();
        assertThat(result.getErrors()).singleElement().satisfies(error -> {
            assertThat(error.getMessage()).contains(errorText);
            assertThat(error.getPath()).containsExactly("alias");
        });
        assertThat(fetches).hasValue(0);
    }

    // Input value limits

    @Test
    public void requestInputDepthAcceptsTheBoundaryAndRejectsOneMoreLevel() {
        GraphQL graphQL = recursiveInputGraphQL("Recursive");
        int limit = 3;
        ExecutionInput atLimit = depthLimitedRequest(nestedObjects(2), limits(limit));
        ExecutionInput overLimit = depthLimitedRequest(nestedObjects(3), limits(limit));

        ExecutionResult accepted = graphQL.execute(atLimit);
        ExecutionResult rejected = graphQL.execute(overLimit);

        assertDepthAccepted(accepted);
        assertDepthError(rejected, limit);
        assertThat(rejected.getErrors()).singleElement()
                .extracting(GraphQLError::getLocations).isEqualTo(List.of(new SourceLocation(1, 7)));
    }

    @Test
    public void requestSettingsCanRaiseOrDisableTheDefaultDepthLimit() {
        GraphQL graphQL = recursiveInputGraphQL("Recursive");
        Map<String, Object> value = nestedObjects(128);
        ExecutionInput defaultLimit = ExecutionInput.newExecutionInput(RECURSIVE_INPUT_QUERY)
                .variables(Map.of("v", value))
                .build();
        ExecutionInput raisedLimit = depthLimitedRequest(value, limits(130));
        ExecutionInput noLimit = depthLimitedRequest(value, InputValueLimits.NONE);

        ExecutionResult defaulted = graphQL.execute(defaultLimit);
        ExecutionResult raised = graphQL.execute(raisedLimit);
        ExecutionResult disabled = graphQL.execute(noLimit);

        assertDepthError(defaulted, 128);
        assertDepthAccepted(raised);
        assertDepthAccepted(disabled);
    }

    @Test
    public void untouchedInputLimitsBuilderUsesTheRequestDefaultDepth() {
        GraphQL graphQL = recursiveInputGraphQL("Recursive");
        InputValueLimits built = InputValueLimits.newInputValueLimits().build();
        Map<String, Object> atBoundary = nestedObjects(127);
        Map<String, Object> overBoundary = nestedObjects(128);
        ExecutionInput atDefault = ExecutionInput.newExecutionInput(RECURSIVE_INPUT_QUERY)
                .variables(Map.of("v", atBoundary)).build();
        ExecutionInput atBuilt = depthLimitedRequest(atBoundary, built);
        ExecutionInput overBuilt = depthLimitedRequest(overBoundary, built);
        ExecutionInput overTransformed = depthLimitedRequest(nestedObjects(4),
                InputValueLimits.DEFAULT.transform(builder -> builder.maxDepth(4)));

        ExecutionResult defaulted = graphQL.execute(atDefault);
        ExecutionResult explicit = graphQL.execute(atBuilt);
        ExecutionResult rejected = graphQL.execute(overBuilt);
        ExecutionResult transformed = graphQL.execute(overTransformed);

        assertDepthAccepted(defaulted);
        assertDepthAccepted(explicit);
        assertDepthError(rejected, 128);
        assertDepthError(transformed, 4);
    }

    @Test
    public void listNestingIncludesSingletonListCoercionInTheDepth() {
        GraphQL graphQL = recursiveInputGraphQL("[Recursive]");
        ExecutionInput explicitList = depthLimitedRequest(Map.of("next", List.of()), limits(2));
        ExecutionInput implicitList = depthLimitedRequest(Map.of("next", Map.of()), limits(2));

        ExecutionResult accepted = graphQL.execute(explicitList);
        ExecutionResult rejected = graphQL.execute(implicitList);

        assertDepthAccepted(accepted);
        assertDepthError(rejected, 2);
    }

    @Test
    public void asyncRequestReturnsTheDepthErrorAsAnExecutionResult() {
        GraphQL graphQL = recursiveInputGraphQL("Recursive");
        ExecutionInput input = depthLimitedRequest(nestedObjects(3), limits(2));

        ExecutionResult result = graphQL.executeAsync(input).orTimeout(5, TimeUnit.SECONDS).join();

        assertDepthError(result, 2);
    }

    @Test
    public void interceptorCannotIncreaseTheCoercedValuePastTheDepthLimit() {
        GraphQL graphQL = recursiveInputGraphQL("Recursive");
        Map<String, Object> shallow = Map.of("next", Map.of());
        InputInterceptor interceptor = (value, type, context, locale) ->
                shallow.equals(value) ? nestedObjects(3) : value;
        ExecutionInput input = ExecutionInput.newExecutionInput(RECURSIVE_INPUT_QUERY)
                .variables(Map.of("v", shallow))
                .graphQLContext(context -> context.put(InputValueLimits.KEY, limits(2))
                        .put(InputInterceptor.class, interceptor))
                .build();

        ExecutionResult result = graphQL.execute(input);

        assertDepthError(result, 2);
    }

    @Test
    public void normalizedDirectiveVariablesEnforceDepthWhenRequestedDuringExecution() {
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring().type("Query", type -> type.dataFetcher("echo", environment -> {
            environment.getGraphQlContext().put(InputValueLimits.KEY, limits(2));
            environment.getQueryDirectives().getNormalizedInputValueByImmediateAppliedDirectives();
            return true;
        })).build();
        GraphQL graphQL = ContractSchema.graphQL(DOCUMENTS.text("normalized-directive-variables-enforce-depth-when-requested-during-execution-schema"), wiring);
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("normalized-directive-variables-enforce-depth-when-requested-during-execution-query"))
                .variables(Map.of("v", nestedObjects(2))).locale(Locale.ENGLISH).build();

        ExecutionResult result = graphQL.execute(input);

        assertThat(result.<Object>getData()).isEqualTo(singletonMap("echo", null));
        assertThat(result.getErrors()).singleElement().isInstanceOfSatisfying(ExceptionWhileDataFetching.class, error -> {
            assertThat(error.getException()).isInstanceOf(CoercingParseValueException.class)
                    .hasMessageContaining("maximum depth of 2");
            assertThat(error.getPath()).containsExactly("echo");
        });
    }

    @Test
    public void cyclicInputObjectIsRejectedAtTheDepthLimit() {
        GraphQL graphQL = recursiveInputGraphQL("Recursive");
        Map<String, Object> cyclic = new HashMap<>();
        cyclic.put("next", cyclic);
        ExecutionInput input = depthLimitedRequest(cyclic, limits(3));

        ExecutionResult result = graphQL.execute(input);

        assertDepthError(result, 3);
    }

    @Test
    public void unusedVariableDoesNotCountTowardTheInputDepth() {
        GraphQL graphQL = recursiveInputGraphQL("Recursive");
        ExecutionInput input = ExecutionInput.newExecutionInput(RECURSIVE_INPUT_QUERY)
                .variables(Map.of("v", Map.of(), "other", nestedObjects(150)))
                .graphQLContext(context -> context.put(InputValueLimits.KEY, limits(2)))
                .build();

        ExecutionResult result = graphQL.execute(input);

        assertDepthAccepted(result);
    }

    @Test
    public void customScalarInputIsOpaqueToTheDepthLimit() {
        Map<String, Object> opaqueValue = nestedObjects(150);
        AtomicReference<Object> captured = new AtomicReference<>();
        GraphQLScalarType scalar = GraphQLScalarType.newScalar().name("Opaque")
                .coercing(new OpaqueInputCoercing()).build();
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring().scalar(scalar)
                .type("Query", query -> query.dataFetcher("echo", environment -> {
                    captured.set(environment.getArgument("arg"));
                    return true;
                })).build();
        GraphQL graphQL = ContractSchema.graphQL(DOCUMENTS.text("custom-scalar-input-is-opaque-to-the-depth-limit-schema"), wiring);
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("custom-scalar-input-is-opaque-to-the-depth-limit-query"))
                .variables(Map.of("v", opaqueValue))
                .graphQLContext(context -> context.put(InputValueLimits.KEY, limits(1))).build();

        ExecutionResult result = graphQL.execute(input);

        assertDepthAccepted(result);
        assertThat(captured.get()).isSameAs(opaqueValue);
    }

    // Validation of variable references

    @ParameterizedTest(name = "{0}")
    @MethodSource("variablePositionTypes")
    public void variableTypeAndDefaultsDetermineWhetherItsPositionIsValid(
            String scenario, String variableDefinition, String argumentDefinition, Map<String, Object> variables,
            @Nullable Object expected) {
        AtomicInteger fetches = new AtomicInteger();
        AtomicReference<Object> observed = new AtomicReference<>();
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring().type("Query", type -> type.dataFetcher("f", environment -> {
            fetches.incrementAndGet();
            observed.set(environment.getArgument("arg"));
            return "accepted";
        })).build();
        GraphQL graphQL = ContractSchema.graphQL(DOCUMENTS.text("variable-type-and-defaults-determine-whether-its-position-is-valid-schema") + argumentDefinition + DOCUMENTS.text("variable-type-and-defaults-determine-whether-its-position-is-valid-schema-2"), wiring);
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("variable-type-and-defaults-determine-whether-its-position-is-valid-query") + variableDefinition + DOCUMENTS.text("variable-type-and-defaults-determine-whether-its-position-is-valid-query-2"))
                .variables(variables).build();

        ExecutionResult result = graphQL.execute(input);

        if (expected == null) {
            assertRequestError(result);
            assertThat(fetches).hasValue(0);
            assertThat(result.getErrors()).singleElement().isInstanceOfSatisfying(ValidationError.class, error -> {
                assertThat(error.getValidationErrorType()).isEqualTo(ValidationErrorType.VariableTypeMismatch);
                assertThat(error.getQueryPath()).containsExactly("f");
            });
            return;
        }
        assertSuccessfulData(result, Map.of("f", "accepted"));
        assertThat(fetches).hasValue(1);
        assertThat(observed.get()).isEqualTo(expected);
    }

    @Test
    @SuppressWarnings("deprecation")
    public void legacyProgrammaticDefaultMakesAnEmptyInputLiteralValid() {
        GraphQLInputObjectType inputType = GraphQLInputObjectType.newInputObject().name("Input")
                .field(field -> field.name("hello").type(nonNull(Scalars.GraphQLString)).defaultValue("default"))
                .build();
        GraphQLObjectType query = GraphQLObjectType.newObject().name("Query")
                .field(field -> field.name("f").type(Scalars.GraphQLString)
                        .argument(argument -> argument.name("arg").type(inputType))).build();
        GraphQLCodeRegistry registry = GraphQLCodeRegistry.newCodeRegistry()
                .dataFetcher(FieldCoordinates.coordinates("Query", "f"), (DataFetcher<String>) environment ->
                        environment.<Map<String, String>>getArgument("arg").get("hello")).build();
        GraphQL graphQL = GraphQL.newGraphQL(GraphQLSchema.newSchema().query(query).codeRegistry(registry).build()).build();
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("legacy-programmatic-default-makes-an-empty-input-literal-valid-query")).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("f", "default"));
    }

    @ParameterizedTest(name = "required field input {0}")
    @MethodSource("invalidNullInputExamples")
    public void requiredInputFieldsAreCheckedInLiteralsAndVariables(
            String scenario, String variableDefinition, String literal, Map<String, Object> variables, boolean literalError) {
        AtomicInteger fetches = new AtomicInteger();
        String schema = DOCUMENTS.text("required-input-fields-are-checked-in-literals-and-variables-schema");
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring().type("Mutation", type ->
                type.dataFetcher("mutate", environment -> fetches.incrementAndGet())).build();
        GraphQL graphQL = ContractSchema.graphQL(schema, wiring);
        String query = DOCUMENTS.text("required-input-field-mutation").formatted(variableDefinition, literal);
        ExecutionInput input = ExecutionInput.newExecutionInput(query).variables(variables).locale(Locale.ENGLISH).build();

        ExecutionResult result = graphQL.execute(input);

        assertRequestError(result);
        assertThat(fetches).hasValue(0);
        if (literalError) {
            assertThat(result.getErrors()).singleElement().isInstanceOfSatisfying(ValidationError.class,
                    error -> assertThat(error.getValidationErrorType()).isEqualTo(ValidationErrorType.WrongType));
            return;
        }
        assertThat(result.getErrors()).singleElement().extracting(GraphQLError::getErrorType).isEqualTo(ErrorType.ValidationError);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("variableInputValidationErrors")
    public void variableInputErrorsRetainTheOriginalCoercionMessageAndLocation(
            String scenario, String query, Map<String, Object> variables, String message, SourceLocation location) {
        AtomicInteger fetches = new AtomicInteger();
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring()
                .type("Query", type -> type.dataFetcher("bar", environment -> fetches.incrementAndGet())
                        .dataFetcher("version", environment -> fetches.incrementAndGet()))
                .type("Mutation", type -> type.dataFetcher("updatePerson", environment -> fetches.incrementAndGet()))
                .build();
        String schema = DOCUMENTS.text("variable-input-errors-retain-the-original-coercion-message-and-location-schema");
        GraphQL graphQL = ContractSchema.graphQL(schema, wiring);
        ExecutionInput input = ExecutionInput.newExecutionInput(query).variables(variables).locale(Locale.ENGLISH).build();

        ExecutionResult result = graphQL.executeAsync(input).orTimeout(5, TimeUnit.SECONDS).join();

        assertRequestError(result);
        assertThat(fetches).hasValue(0);
        assertThat(result.getErrors()).singleElement().satisfies(error -> {
            assertThat(error.getErrorType()).isEqualTo(ErrorType.ValidationError);
            assertThat(error.getMessage()).isEqualTo(message);
            assertThat(error.getLocations()).containsExactly(location);
        });
    }

    @ParameterizedTest(name = "OneOf {0}")
    @MethodSource("oneOfValidationOutcomes")
    public void oneOfRejectsMultipleOrNullChoicesAndResolvesOneValidChoice(String scenario, String query,
                                                                          Map<String, Object> variables, String message,
                                                                          Map<String, String> expected) {
        AtomicInteger fetches = new AtomicInteger();
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring().type("Query", type -> type.dataFetcher("f", env -> {
            fetches.incrementAndGet();
            return env.<Map<String, Object>>getArgument("arg").entrySet().stream().map(
                    entry -> Map.of("key", entry.getKey(), "value", String.valueOf(entry.getValue()))).toList();
        })).build();
        GraphQL graphQL = ContractSchema.graphQL(DOCUMENTS.text("one-of-rejects-multiple-or-null-choices-and-resolves-one-valid-choice-schema"), wiring);
        ExecutionInput input = ExecutionInput.newExecutionInput(query).variables(variables).locale(Locale.ENGLISH).build();

        ExecutionResult result = graphQL.execute(input);

        if (message.isEmpty()) {
            assertSuccessfulData(result, Map.of("f", List.of(expected)));
            assertThat(fetches).hasValue(1);
            return;
        }
        assertRequestError(result);
        assertThat(result.getErrors()).singleElement().extracting(GraphQLError::getMessage).isEqualTo(message);
        assertThat(fetches).hasValue(0);
    }

    @ParameterizedTest(name = "nested OneOf {0}")
    @MethodSource("oneOfValidationRegressions")
    public void oneOfValidationAppliesBeforeFetchingAndWhenCoercingSingletonLists(
            String scenario, String query, Map<String, Object> variables, String message, boolean requestError) {
        AtomicInteger fetches = new AtomicInteger();
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring().type("Query", type ->
                type.dataFetcher("outer", environment -> {
                    fetches.incrementAndGet();
                    return null;
                }).dataFetcher("q", environment -> fetches.incrementAndGet())).build();
        GraphQL graphQL = ContractSchema.graphQL(DOCUMENTS.text("one-of-validation-applies-before-fetching-and-when-coercing-singleton-lists-schema"), wiring);
        ExecutionInput input = ExecutionInput.newExecutionInput(query).variables(variables).locale(Locale.ENGLISH).build();

        ExecutionResult result = graphQL.execute(input);

        assertThat(result.getErrors()).singleElement().extracting(GraphQLError::getMessage).asString().contains(message);
        assertThat(fetches).hasValue(0);
        if (requestError) {
            assertRequestError(result);
            return;
        }
        assertThat(result.isDataPresent()).isTrue();
        assertThat(result.<Object>getData()).isEqualTo(singletonMap("q", null));
    }

    @ParameterizedTest(name = "pagination argument default from {0}")
    @MethodSource("paginationSchemas")
    public void acceptsNullableInputFieldsDespiteAnOuterArgumentDefault(String scenario, GraphQL graphQL) {
        ExecutionInput input = ExecutionInput.newExecutionInput(
                DOCUMENTS.text("accepts-nullable-input-fields-despite-an-outer-argument-default-query"))
                .variables(Map.of("limit", 5, "offset", 0)).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("items", List.of("limit=5", "offset=0")));
    }

    @Test
    public void anOuterArgumentDefaultDoesNotDefaultItsRequiredInputFields() {
        AtomicInteger fetches = new AtomicInteger();
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring().type("Query", type ->
                type.dataFetcher("items", environment -> fetches.incrementAndGet())).build();
        GraphQL graphQL = ContractSchema.graphQL(DOCUMENTS.text("an-outer-argument-default-does-not-default-its-required-input-fields-schema"), wiring);
        Map<String, Object> variables = new LinkedHashMap<>(Map.of("limit", 5));
        variables.put("offset", null);
        ExecutionInput input = ExecutionInput.newExecutionInput(
                DOCUMENTS.text("accepts-nullable-input-fields-despite-an-outer-argument-default-query"))
                .variables(variables).locale(Locale.ENGLISH).build();

        ExecutionResult result = graphQL.execute(input);

        assertRequestError(result);
        assertThat(fetches).hasValue(0);
        assertThat(result.getErrors()).extracting(GraphQLError::getMessage).containsExactly(
                "Validation error (VariableTypeMismatch@[items]) : Variable 'limit' of type 'Int' used in position expecting type 'Int!'",
                "Validation error (VariableTypeMismatch@[items]) : Variable 'offset' of type 'Int' used in position expecting type 'Int!'");
    }

    @Test
    public void variablesDoNotHideRequiredAndUnknownArgumentErrors() {
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring().type("Query", type -> type.dataFetcher("User", env -> {
            String name = env.getArgument("username");
            return Map.of("id", 1, "username", name, "email", name + "@gmail.com");
        })).build();
        GraphQL graphQL = ContractSchema.graphQL(DOCUMENTS.text("variables-do-not-hide-required-and-unknown-argument-errors-schema"), wiring);
        String query = DOCUMENTS.text("variables-do-not-hide-required-and-unknown-argument-errors-query");
        Map<String, Object> variables = Map.of("friendOne", "joeyt", "friendTwo", "rossg");
        ExecutionInput valid = ExecutionInput.newExecutionInput(query).variables(variables).build();
        ExecutionInput invalid = ExecutionInput.newExecutionInput(query.replace(DOCUMENTS.text("variables-do-not-hide-required-and-unknown-argument-errors-argument"), DOCUMENTS.text("variables-do-not-hide-required-and-unknown-argument-errors-argument-2")))
                .variables(variables).build();

        ExecutionResult accepted = graphQL.execute(valid);
        ExecutionResult rejected = graphQL.execute(invalid);

        assertSuccessfulData(accepted, Map.of(
                "friendOne", Map.of("id", 1, "username", "joeyt", "email", "joeyt@gmail.com"),
                "friendTwo", Map.of("id", 1, "username", "rossg", "email", "rossg@gmail.com")));
        assertRequestError(rejected);
        assertThat(rejected.getErrors()).hasOnlyElementsOfType(ValidationError.class)
                .extracting(error -> ((ValidationError) error).getValidationErrorType())
                .containsExactly(ValidationErrorType.MissingFieldArgument, ValidationErrorType.UnknownArgument);
    }

    @Test
    public void customLiteralCoercionPreservesValidationMessageAndExtensions() {
        AtomicInteger fetches = new AtomicInteger();
        GraphQLScalarType scalar = GraphQLScalarType.newScalar().name("CustomScalar")
                .coercing(new RejectingLiteralCoercing()).build();
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring().scalar(scalar)
                .type("Query", type -> type.dataFetcher("field", environment -> fetches.incrementAndGet())).build();
        GraphQL graphQL = ContractSchema.graphQL(DOCUMENTS.text("custom-literal-coercion-preserves-validation-message-and-extensions-schema"), wiring);
        ExecutionInput input = ExecutionInput.newExecutionInput(
                DOCUMENTS.text("custom-literal-coercion-preserves-validation-message-and-extensions-query"))
                .variables(Map.of("v1", "ok")).locale(Locale.ENGLISH).build();

        ExecutionResult result = graphQL.execute(input);

        assertRequestError(result);
        assertThat(result.getErrors()).singleElement().isInstanceOfSatisfying(ValidationError.class, error -> {
            assertThat(error.getValidationErrorType()).isEqualTo(ValidationErrorType.WrongType);
            assertThat(error.getMessage()).isEqualTo("Validation error (WrongType@[field]) : argument 'arg2' with value "
                    + "'StringValue{value='bang'}' is not a valid 'CustomScalar' - parseLiteral message");
            assertThat(error.getExtensions()).isEqualTo(Map.of("parseLiteral", true));
        });
        assertThat(fetches).hasValue(0);
    }

    @Test
    public void defaultLimitRejectsFiveThousandNestedInputObjects() {
        GraphQL graphQL = recursiveInputGraphQL("Recursive");
        ExecutionInput input = ExecutionInput.newExecutionInput(RECURSIVE_INPUT_QUERY)
                .variables(Map.of("v", nestedObjects(5_000))).build();

        ExecutionResult result = graphQL.execute(input);

        assertDepthError(result, 128);
        assertThat(result.toSpecification()).doesNotContainKey("data");
    }

    @ParameterizedTest(name = "default stored as {0}")
    @ValueSource(strings = {"literal", "external", "internal"})
    public void validatedDefaultsSurviveStricterRequestAndJvmInputLimits(String representation) {
        InputValueLimits saved = InputValueLimits.getDefaultLimits();
        try {
            InputValueLimits.setDefaultLimits(limits(3));
            GraphQL graphQL = graphQLWithRecursiveDefault(representation);
            Map<String, Object> suppliedValue = nestedObjects(2);
            InputValueLimits requestLimit = limits(1);
            ExecutionInput useDefault = ExecutionInput.newExecutionInput(DOCUMENTS.text("serializes-data-fetcher-values-query"))
                    .graphQLContext(context -> context.put(InputValueLimits.KEY, requestLimit)).build();
            ExecutionInput introspect = ExecutionInput.newExecutionInput(
                    DOCUMENTS.text("validated-defaults-survive-stricter-request-and-jvm-input-limits-query"))
                    .graphQLContext(context -> context.put(InputValueLimits.KEY, requestLimit)).build();
            ExecutionInput supplied = depthLimitedRequest(suppliedValue, requestLimit);
            InputValueLimits.setDefaultLimits(requestLimit);

            ExecutionResult accepted = graphQL.execute(useDefault);
            ExecutionResult metadata = graphQL.execute(introspect);
            ExecutionResult rejected = graphQL.execute(supplied);

            assertSuccessfulData(accepted, Map.of("echo", true));
            assertSuccessfulData(metadata, Map.of("__type", Map.of(
                    "fields", List.of(Map.of("args", List.of(Map.of("defaultValue", DOCUMENTS.text("validated-defaults-survive-stricter-request-and-jvm-input-limits-query-2"))))))));
            assertDepthError(rejected, 1);
        } finally {
            InputValueLimits.setDefaultLimits(saved);
        }
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"literal", "external", "internal"})
    public void omittedInputFieldDefaultDoesNotConsumeTheSuppliedValueDepth(String representation) {
        InputValueLimits saved = InputValueLimits.getDefaultLimits();
        try {
            InputValueLimits.setDefaultLimits(limits(3));
            AtomicReference<Map<String, Object>> argumentsSeen = new AtomicReference<>();
            GraphQL graphQL = graphQLWithRecursiveInputFieldDefault(representation, environment -> {
                argumentsSeen.set(environment.getArgument("arg"));
                return true;
            });
            ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("omitted-input-field-default-does-not-consume-the-supplied-value-depth-query"))
                    .variables(Map.of("v", Map.of()))
                    .graphQLContext(context -> context.put(InputValueLimits.KEY, limits(1))).build();

            ExecutionResult result = graphQL.execute(input);

            assertSuccessfulData(result, Map.of("echo", true));
            assertThat(argumentsSeen).hasValue(Map.of("value", nestedObjects(2)));
        } finally {
            InputValueLimits.setDefaultLimits(saved);
        }
    }

    // Parameter sources

    private static Stream<Arguments> nullableVariableValues() {
        return Stream.of(
                arguments(named("omitted variable", Map.of()), "omitted"),
                arguments(named("explicit null variable", singletonMap("input", null)), "present"));
    }

    private static Stream<Arguments> variablePositionTypes() {
        return Stream.of(
                arguments("matching string types", "String", "String", Map.of("v", "input"), "input"),
                arguments("matching list types", "[String]", "[String]", Map.of("v", List.of("input")), List.of("input")),
                arguments("non-null Boolean with a default in a nullable position", "Boolean! = true", "Boolean", Map.of(), true),
                arguments("non-null scalar does not match list position", "String!", "[String]", Map.of("v", "input"), null),
                arguments("nullable variable requires a default in a non-null position", "String", "String!", Map.of(), null),
                arguments("non-null position default allows nullable reference", "String", "String! = \"x\"", Map.of(), "x"),
                arguments("variable default takes precedence over the position default", "String = \"x\"", "String! = \"y\"", Map.of(), "x"),
                arguments("non-null variable default makes a non-null position valid", "String = \"x\"", "String!", Map.of(), "x"),
                arguments("Boolean variable reference satisfies literal validation", "Boolean!", "Boolean", Map.of("v", false), false));
    }

    private static Stream<Arguments> invalidNullInputExamples() {
        String nested = DOCUMENTS.text("invalid-null-input-examples-variable");
        String required = DOCUMENTS.text("invalid-null-input-examples-variable-2");
        return Stream.of(
                arguments("C, missing literal field", "", DOCUMENTS.text("invalid-null-input-examples-query"), Map.of(), true),
                arguments("D, null literal field", "", DOCUMENTS.text("invalid-null-input-examples-query-2"), Map.of(), true),
                arguments("G, missing variable", required, DOCUMENTS.text("invalid-null-input-examples-query-3"), Map.of(), false),
                arguments("H, null variable", required, DOCUMENTS.text("invalid-null-input-examples-query-3"), singletonMap("var", null), false),
                arguments("M, variable object with null field", nested, DOCUMENTS.text("invalid-null-input-examples-variable-3"),
                        Map.of("var", singletonMap("b", null)), false),
                arguments("N, variable object with missing field", nested, DOCUMENTS.text("invalid-null-input-examples-variable-3"), Map.of("var", Map.of("a", "abc")), false),
                arguments("O, variable object with unknown field", nested, DOCUMENTS.text("invalid-null-input-examples-variable-3"),
                        Map.of("var", Map.of("a", "abc", "b", 123, "c", "xyz")), false));
    }

    private static Stream<Arguments> variableInputValidationErrors() {
        String bar = DOCUMENTS.text("variable-input-validation-errors-query");
        String missing = DOCUMENTS.text("variable-input-validation-errors-query-2");
        String update = DOCUMENTS.text("variable-input-validation-errors-query-3");
        return Stream.of(
                arguments("Issue739 / integer supplied for an input object", bar, Map.of("input", 123),
                        "Variable 'input' has an invalid value: Expected type 'Map' but was 'Integer'. Variables for input objects must be an instance of type 'Map'.",
                        new SourceLocation(1, 11)),
                arguments("Issue739 / wrong type inside variable input object", bar,
                        Map.of("input", Map.of("baz", "hi", "boom", "hi")),
                        "Variable 'input' has an invalid value: Expected a value that can be converted to type 'Int' but it was a 'String'",
                        new SourceLocation(1, 11)),
                arguments("null input field keeps the variable source location", bar, Map.of("input", singletonMap("baz", null)),
                        "Variable 'input' has an invalid value: Field 'baz' has coerced Null value for NonNull type 'String!'",
                        new SourceLocation(1, 11)),
                arguments("Issue743 / missing variable used by directive", missing, Map.of(),
                        "Variable 'isTrue' has an invalid value: Variable 'isTrue' has coerced Null value for NonNull type 'Boolean!'",
                        new SourceLocation(1, 31)),
                arguments("unrecognized enum in an input object", update,
                        Map.of("input", Map.of("name", "Name", "position", "UNKNOWN_POSITION")),
                        "Variable 'input' has an invalid value: Invalid input for enum 'PositionType'. No value found for name 'UNKNOWN_POSITION'",
                        new SourceLocation(2, 35)),
                arguments("invalid Boolean in an input object", update,
                        Map.of("input", Map.of("name", "Name", "hilarious", "sometimes")),
                        "Variable 'input' has an invalid value: Expected a Boolean input, but it was a 'String'",
                        new SourceLocation(2, 35)),
                arguments("invalid Float in an input object", update,
                        Map.of("input", Map.of("name", "Name", "laughsPerMinute", "none")),
                        "Variable 'input' has an invalid value: Expected a Number input, but it was a 'String'",
                        new SourceLocation(2, 35)));
    }

    private static Stream<Arguments> oneOfValidationOutcomes() {
        String variableQuery = DOCUMENTS.text("one-of-validation-outcomes-query");
        return Stream.of(
                arguments("string literal", DOCUMENTS.text("one-of-validation-outcomes-query-2"), Map.of(), "",
                        Map.of("key", "a", "value", "abc")),
                arguments("integer literal", DOCUMENTS.text("one-of-validation-outcomes-query-3"), Map.of(), "",
                        Map.of("key", "b", "value", "123")),
                arguments("multiple literal fields", DOCUMENTS.text("one-of-validation-outcomes-query-4"), Map.of(),
                        "Validation error (WrongType@[f]) : Exactly one key must be specified for OneOf type 'OneOf'.", Map.of()),
                arguments("multiple variable fields", variableQuery, Map.of("var", Map.of("a", "abc", "b", 123)),
                        "Exactly one key must be specified for OneOf type 'OneOf'.", Map.of()),
                arguments("null variable field", variableQuery, Map.of("var", singletonMap("a", null)),
                        "OneOf type field 'OneOf.a' must be non-null.", Map.of()));
    }

    private static Stream<Arguments> oneOfValidationRegressions() {
        return Stream.of(
                arguments("invalid variable even when its field cannot be reached",
                        DOCUMENTS.text("one-of-validation-regressions-query"),
                        Map.of("oneof", Map.of("a", 2, "b", 1)), "Exactly one key must be specified for OneOf type 'OneOf'.", true),
                arguments("singleton supplied to a list", DOCUMENTS.text("one-of-validation-regressions-query-2"),
                        Map.of(), "OneOf type field 'OneOf.a' must be non-null.", false),
                arguments("null field inside a default value",
                        DOCUMENTS.text("one-of-validation-regressions-query-3"),
                        Map.of(), "OneOf type field 'OneOf.a' must be non-null.", false));
    }

    private static Stream<Arguments> paginationSchemas() {
        DataFetcher<List<String>> items = environment -> environment.<Map<String, Integer>>getArgument("pagination")
                .entrySet().stream().map(entry -> entry.getKey() + "=" + entry.getValue()).toList();
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring().type("Query", type -> type.dataFetcher("items", items)).build();
        GraphQL sdl = ContractSchema.graphQL(DOCUMENTS.text("pagination-schemas-schema"), wiring);
        GraphQLInputObjectType pagination = GraphQLInputObjectType.newInputObject().name("Pagination")
                .field(field -> field.name("limit").type(Scalars.GraphQLInt))
                .field(field -> field.name("offset").type(Scalars.GraphQLInt)).build();
        GraphQLObjectType query = GraphQLObjectType.newObject().name("Query").field(field -> field.name("items")
                .type(GraphQLList.list(Scalars.GraphQLString))
                .argument(argument -> argument.name("pagination").type(pagination).defaultValueProgrammatic(Map.of()))).build();
        GraphQLCodeRegistry registry = GraphQLCodeRegistry.newCodeRegistry()
                .dataFetcher(FieldCoordinates.coordinates("Query", "items"), items).build();
        GraphQL programmatic = GraphQL.newGraphQL(GraphQLSchema.newSchema().query(query).codeRegistry(registry).build()).build();
        return Stream.of(arguments("SDL", sdl), arguments("programmatic schema", programmatic));
    }

    private static Stream<Arguments> validLiterals() {
        return Stream.of(
                arguments("String!", DOCUMENTS.text("valid-literals-selection"), "string"),
                arguments("String", "f", null),
                arguments("String", DOCUMENTS.text("valid-literals-selection-2"), null),
                arguments("[Boolean]", DOCUMENTS.text("valid-literals-selection-3"), List.of(true)),
                arguments("[String]", DOCUMENTS.text("valid-literals-selection-4"), List.of("hello")),
                arguments("Boolean", DOCUMENTS.text("valid-literals-selection-3"), true),
                arguments("Planet", DOCUMENTS.text("valid-literals-selection-5"), "PLUTO"),
                arguments("Person", DOCUMENTS.text("valid-literals-selection-6"), Map.of("hello", "world")),
                arguments("DefaultPerson", DOCUMENTS.text("valid-literals-selection-7"), Map.of("hello", "default")),
                arguments("PickOne", DOCUMENTS.text("valid-literals-selection-8"), Map.of("f1", "v1")));
    }

    private static Stream<Arguments> invalidLiterals() {
        List<ValidationErrorType> wrongType = List.of(ValidationErrorType.WrongType);
        return Stream.of(
                arguments("String!", "f", List.of(ValidationErrorType.MissingFieldArgument)),
                arguments("String!", DOCUMENTS.text("valid-literals-selection-2"),
                        List.of(ValidationErrorType.NullValueForNonNullArgument, ValidationErrorType.WrongType)),
                arguments("[String]", DOCUMENTS.text("invalid-literals-selection"), wrongType),
                arguments("String", DOCUMENTS.text("valid-literals-selection-3"), wrongType),
                arguments("Planet", DOCUMENTS.text("invalid-literals-selection-2"), wrongType),
                arguments("Planet", DOCUMENTS.text("invalid-literals-selection-3"), wrongType),
                arguments("Person", DOCUMENTS.text("invalid-literals-selection-4"), wrongType),
                arguments("RequiredPerson", DOCUMENTS.text("valid-literals-selection-7"), wrongType),
                arguments("PickOne", DOCUMENTS.text("invalid-literals-selection-5"), wrongType));
    }

    private static Stream<Arguments> coercibleInputValues() {
        Map<String, Object> explicitlyNull = new LinkedHashMap<>();
        explicitlyNull.put("count", 10);
        explicitlyNull.put("label", null);
        return Stream.of(
                arguments("string", "String", "simple", "simple"),
                arguments("single string to list", "[String]", "singleton", List.of("singleton")),
                arguments("Java list", "[String]", List.of("a", "b"), List.of("a", "b")),
                arguments("object array", "[String]", new String[]{"a", "b"}, List.of("a", "b")),
                arguments("primitive array", "[Int]", new int[]{1, 2}, List.of(1, 2)),
                arguments("enum", "Choice", "VALUE", "VALUE"),
                arguments("input object", "Person", Map.of("name", "Ada", "id", 123), Map.of("name", "Ada", "id", 123)),
                arguments("omitted object field", "WithDefault", Map.of("count", 10), Map.of("count", 10, "label", "default")),
                arguments("explicit null object field", "WithDefault", explicitlyNull, explicitlyNull),
                arguments("one-of object", "PickOne", Map.of("a", "x"), Map.of("a", "x")),
                arguments("one-of object promoted to list", "[PickOne]", Map.of("b", "x"), List.of(Map.of("b", "x"))),
                arguments("nested one-of object", "Envelope", Map.of("choice", Map.of("a", "x")), Map.of("choice", Map.of("a", "x"))));
    }

    private static Stream<Arguments> invalidInputValues() {
        return Stream.of(
                arguments("missing required variable", "String!", Map.of(), "NonNull type 'String!'", true),
                arguments("null required variable", "String!", singletonMap("input", null), "NonNull type 'String!'", true),
                arguments("null required list item", "[String!]", Map.of("input", singletonList(null)), "NonNull type 'String!'", true),
                arguments("missing required object field", "Required", Map.of("input", Map.of()), "required", true),
                arguments("null required object field", "Required", Map.of("input", singletonMap("required", null)), "required", true),
                arguments("scalar supplied as object", "Person", Map.of("input", 4), "Map", true),
                arguments("unknown enum value", "Choice", Map.of("input", "invalid"), "invalid", true),
                arguments("empty one-of object", "PickOne", Map.of("input", Map.of()), "Exactly one key", false),
                arguments("two keys in a one-of object", "PickOne", Map.of("input", Map.of("a", "x", "b", "y")), "Exactly one key", false),
                arguments("null one-of field", "PickOne", Map.of("input", singletonMap("a", null)), "must be non-null", false),
                arguments("null nested one-of field", "Envelope", Map.of("input", Map.of("choice", singletonMap("a", null))), "must be non-null", false));
    }

    private static Stream<Arguments> argumentTypes() {
        return Stream.of(
                arguments("String", "String", "value", true),
                arguments("[String]", "[String]", List.of("value"), true),
                arguments("Boolean! = true", "Boolean", true, true),
                arguments("String!", "[String]", "value", false),
                arguments("String", "String!", null, false),
                arguments("String", "String! = \"x\"", null, true),
                arguments("String = \"x\"", "String! = \"y\"", null, true),
                arguments("String = \"x\"", "String!", null, true));
    }

    private static Stream<Arguments> requiredInputPositions() {
        return Stream.of(
                arguments("[String!]!", DOCUMENTS.text("required-input-positions-argument-value"), Map.of(), List.of("x")),
                arguments("[String!]!", DOCUMENTS.text("required-input-positions-argument-value"), Map.of("v", "z"), List.of("z")),
                arguments("[String!]!", DOCUMENTS.text("required-input-positions-argument-value"), singletonMap("v", null), null),
                arguments("RequiredInput", DOCUMENTS.text("input-field-default-applies-to-omitted-variable-query"), Map.of(), Map.of("a", "x")),
                arguments("RequiredInput", DOCUMENTS.text("input-field-default-applies-to-omitted-variable-query"), Map.of("v", "z"), Map.of("a", "z")),
                arguments("RequiredInput", DOCUMENTS.text("input-field-default-applies-to-omitted-variable-query"), singletonMap("v", null), null),
                arguments("ListInput", DOCUMENTS.text("required-input-positions-query"), Map.of(), Map.of("items", List.of("x"))),
                arguments("ListInput", DOCUMENTS.text("required-input-positions-query"), Map.of("v", "z"), Map.of("items", List.of("z"))),
                arguments("ListInput", DOCUMENTS.text("required-input-positions-query"), singletonMap("v", null), null),
                arguments("[[String!]!]!", DOCUMENTS.text("required-input-positions-argument-value-2"), Map.of(), List.of(List.of("x"))),
                arguments("[[String!]!]!", DOCUMENTS.text("required-input-positions-argument-value-2"), Map.of("v", "z"), List.of(List.of("z"))),
                arguments("[[String!]!]!", DOCUMENTS.text("required-input-positions-argument-value-2"), singletonMap("v", null), null));
    }

    private static Stream<Arguments> inputFieldDefaults() {
        return Stream.of(
                arguments("String", Map.of(), Map.of("a", "d")),
                arguments("String", Map.of("v", "z"), Map.of("a", "z")),
                arguments("String", singletonMap("v", null), null),
                arguments("String = \"x\"", Map.of(), Map.of("a", "x")),
                arguments("String = \"x\"", singletonMap("v", null), null),
                arguments("String = null", Map.of(), null));
    }

    private static Stream<Arguments> nullablePositions() {
        return Stream.of(
                arguments("[String]", DOCUMENTS.text("required-input-positions-argument-value"), Map.of(), singletonList(null)),
                arguments("[String]", DOCUMENTS.text("required-input-positions-argument-value"), singletonMap("v", null), singletonList(null)),
                arguments("NullableInput", DOCUMENTS.text("input-field-default-applies-to-omitted-variable-query"), Map.of(), Map.of()),
                arguments("NullableInput", DOCUMENTS.text("input-field-default-applies-to-omitted-variable-query"), singletonMap("v", null), singletonMap("a", null)));
    }

    private static Stream<Arguments> operationResultTypes() {
        return Stream.of(
                arguments("query", "String"),
                arguments("query", "String!"),
                arguments("mutation", "String"),
                arguments("mutation", "String!"));
    }

    private static Stream<Arguments> omissionCases() {
        Map<String, Object> explicitNull = new LinkedHashMap<>();
        explicitNull.put("someKey", "value");
        explicitNull.put("otherKey", null);
        return Stream.of(
                arguments("omitted argument", "Int", "foo", Map.of()),
                arguments("null argument", "Int", DOCUMENTS.text("omission-cases-selection"), singletonMap("bar", null)),
                arguments("omitted input field", "Bar", DOCUMENTS.text("omission-cases-selection-2"), Map.of("bar", Map.of("someKey", "value"))),
                arguments("null input field", "Bar", DOCUMENTS.text("omission-cases-selection-3"), Map.of("bar", explicitNull)),
                arguments("omitted list field", "Bar", DOCUMENTS.text("omission-cases-selection-4"), Map.of("bar", Map.of())),
                arguments("null list field", "Bar", DOCUMENTS.text("omission-cases-selection-5"), Map.of("bar", singletonMap("list", null))),
                arguments("null list element", "Bar", DOCUMENTS.text("omission-cases-selection-6"),
                        Map.of("bar", Map.of("list", singletonList(null)))));
    }

    private static Stream<Arguments> argumentDefaultCases() {
        return Stream.of(
                arguments("argument default", "String = \"amigo\"", "String", "amigo", true),
                arguments("variable default", "String", "String = \"amigo\"", "amigo", true),
                arguments("non-null variable default", "String!", "String! = \"amigo\"", "amigo", true),
                arguments("null variable default", "String", "String = null", null, true),
                arguments("null argument default", "String = null", "String", null, true),
                arguments("no argument", "String", "String", null, false),
                arguments("non-null argument default", "String! = \"amigo\"", "String", "amigo", true));
    }

    private static Stream<Arguments> objectDefaults() {
        Map<String, Object> explicitNull = new LinkedHashMap<>();
        explicitNull.put("foo", "bar");
        explicitNull.put("field1", "F1ValOverride");
        explicitNull.put("field2", "F2V");
        explicitNull.put("field3", null);
        explicitNull.put("field5", "F5Val");
        return Stream.of(
                arguments("empty argument default", DOCUMENTS.text("object-defaults-default"), "", Map.of("foo", "bar")),
                arguments("overridden input field", DOCUMENTS.text("object-defaults-query"), "", Map.of("foo", "brewery")),
                arguments("null input field override", DOCUMENTS.text("object-defaults-query-2"), "", singletonMap("foo", null)),
                arguments("one override and one default", DOCUMENTS.text("object-defaults-query-3"),
                        DOCUMENTS.text("object-defaults-default-2"),
                        Map.of("foo", "bar", "field1", "F1ValOverride", "field2", "F2V")),
                arguments("defaults with explicit null and omitted fields", DOCUMENTS.text("object-defaults-query-4"),
                        DOCUMENTS.text("object-defaults-default-3"),
                        explicitNull));
    }

    private static Stream<Arguments> requiredAttributeDefaults() {
        return Stream.of(
                arguments("omit non-null argument", "name", "Character No. 2 US-en"),
                arguments("supply non-null argument", DOCUMENTS.text("required-attribute-defaults-selection"), "Character No. 3 US-en"),
                arguments("omit non-null input field", DOCUMENTS.text("required-attribute-defaults-selection-2"), "Character No. 2 CA-en"),
                arguments("supply non-null input field", DOCUMENTS.text("required-attribute-defaults-selection-3"), "Character No. 2 CA-fr"));
    }

    private static Stream<Arguments> nullableInputObjectValues() {
        Map<String, Object> withNull = new LinkedHashMap<>();
        withNull.put("a", null);
        withNull.put("b", 1);
        return Stream.of(
                arguments("A", DOCUMENTS.text("nullable-input-object-values-query"), Map.of(), Map.of("a", "abc", "b", 123)),
                arguments("E", DOCUMENTS.text("nullable-input-object-values-query-2"), Map.of(), withNull),
                arguments("F", DOCUMENTS.text("nullable-input-object-values-query-3"), Map.of("var", 123), Map.of("b", 123)),
                arguments("I", DOCUMENTS.text("nullable-input-object-values-query-4"), singletonMap("var", null), withNull),
                arguments("J", DOCUMENTS.text("nullable-input-object-values-query-4"), Map.of(), Map.of("b", 1)),
                arguments("K", DOCUMENTS.text("nullable-input-object-values-query-5"),
                        Map.of("var", Map.of("a", "abc", "b", 123)), Map.of("a", "abc", "b", 123)),
                arguments("L", DOCUMENTS.text("nullable-input-object-values-query-5"),
                        Map.of("var", Map.of("b", 123)), Map.of("b", 123)));
    }

    private static Stream<Arguments> explicitNullArgumentLiterals() {
        return Stream.of(
                arguments("list", "[\"abc\", null, \"xyz\"]", Arrays.asList("abc", null, "xyz")),
                arguments("scalar", "null", null),
                arguments("complex", "null", null));
    }

    private static Stream<Arguments> enumCases() {
        return Stream.of(
                arguments("explicit enum literal", DOCUMENTS.text("enum-cases-selection"), "field", 3),
                arguments("enum argument default", "field", "field", 2),
                arguments("explicit enum list", DOCUMENTS.text("enum-cases-selection-2"), "wrappedArgField", 7),
                arguments("enum list default", "wrappedArgField", "wrappedArgField", 5),
                arguments("explicit enum input field", DOCUMENTS.text("enum-cases-selection-3"), "inputField", 2),
                arguments("enum input field default", "inputField", "inputField", 3));
    }

    private static Stream<Arguments> acceptedLiterals() {
        return Stream.of(
                arguments(named("Boolean / true", "Boolean"), "true", true),
                arguments(named("Boolean / false", "Boolean"), "false", false),
                arguments(named("Float / 42.442", "Float"), "42.442", 42.442),
                arguments(named("Float / maximum double", "Float"), new BigDecimal(Double.MAX_VALUE).toString() + ".0", Double.MAX_VALUE),
                arguments(named("Float / minimum positive double", "Float"), new BigDecimal(Double.MIN_VALUE).toString(), Double.MIN_VALUE),
                arguments(named("Float / 12345678910", "Float"), "12345678910", 12345678910.0),
                arguments(named("ID / \"1234ab\"", "ID"), "\"1234ab\"", "1234ab"),
                arguments(named("ID / 123", "ID"), "123", "123"),
                arguments(named("Int / 42", "Int"), "42", 42),
                arguments(named("Int / 2147483647", "Int"), "2147483647", Integer.MAX_VALUE),
                arguments(named("Int / -2147483648", "Int"), "-2147483648", Integer.MIN_VALUE),
                arguments(named("String / \"1234ab\"", "String"), "\"1234ab\"", "1234ab"));
    }

    private static Stream<Arguments> rejectedLiterals() {
        return Stream.of(
                arguments(named("Boolean / 12345678910", "Boolean"), "12345678910"),
                arguments(named("Boolean / \"-1\"", "Boolean"), "\"-1\""),
                arguments(named("Boolean / 42.3", "Boolean"), "42.3"),
                arguments(named("Float / true", "Float"), "true"),
                arguments(named("Float / \"\"", "Float"), "\"\""),
                arguments(named("Float / 1e400", "Float"), "1e400"),
                arguments(named("Float / -1e400", "Float"), "-1e400"),
                arguments(named("Float / integer with 401 digits", "Float"), "1" + "0".repeat(400)),
                arguments(named("ID / true", "ID"), "true"),
                arguments(named("Int / 12345678910", "Int"), "12345678910"),
                arguments(named("Int / \"-1\"", "Int"), "\"-1\""),
                arguments(named("Int / 42.3", "Int"), "42.3"),
                arguments(named("Int / 2147483648", "Int"), "2147483648"),
                arguments(named("Int / -2147483649", "Int"), "-2147483649"),
                arguments(named("String / true", "String"), "true"));
    }

    private static Stream<Arguments> serializableValues() {
        return Stream.of(
                arguments(named("Boolean / boolean true", "Boolean"), true, true),
                arguments(named("Boolean / string false", "Boolean"), "false", false),
                arguments(named("Boolean / string true", "Boolean"), "true", true),
                arguments(named("Boolean / string True", "Boolean"), "True", true),
                arguments(named("Boolean / integer zero", "Boolean"), 0, false),
                arguments(named("Boolean / integer one", "Boolean"), 1, true),
                arguments(named("Boolean / integer negative one", "Boolean"), -1, true),
                arguments(named("Boolean / long 42345784398534785", "Boolean"), Long.valueOf(42345784398534785L), true),
                arguments(named("Boolean / double 42.3", "Boolean"), Double.valueOf(42.3), true),
                arguments(named("Boolean / float 42.3", "Boolean"), 42.3f, true),
                arguments(named("Boolean / long above integer range", "Boolean"), Integer.MAX_VALUE + 1L, true),
                arguments(named("Boolean / long below integer range", "Boolean"), Integer.MIN_VALUE - 1L, true),
                arguments(named("Float / string 42", "Float"), "42", 42d),
                arguments(named("Float / string 42.123", "Float"), "42.123", 42.123d),
                arguments(named("Float / double 42", "Float"), 42.0000d, 42.0),
                arguments(named("Float / integer 42", "Float"), Integer.valueOf(42), 42.0),
                arguments(named("Float / string -1", "Float"), "-1", -1.0),
                arguments(named("Float / BigInteger 42", "Float"), new BigInteger("42"), 42.0),
                arguments(named("Float / BigDecimal 42", "Float"), new BigDecimal("42"), 42.0),
                arguments(named("Float / BigDecimal 4.2", "Float"), new BigDecimal("4.2"), 4.2d),
                arguments(named("Float / float 42.3", "Float"), 42.3f, 42.3d),
                arguments(named("Float / byte 42", "Float"), Byte.valueOf("42"), 42.0),
                arguments(named("Float / short 42", "Float"), Short.valueOf("42"), 42.0),
                arguments(named("Float / long 1234567", "Float"), 1234567L, 1234567d),
                arguments(named("Float / AtomicInteger 42", "Float"), new AtomicInteger(42), 42.0),
                arguments(named("Float / maximum double", "Float"), Double.MAX_VALUE, Double.MAX_VALUE),
                arguments(named("Float / minimum positive double", "Float"), Double.MIN_VALUE, Double.MIN_VALUE),
                arguments(named("ID / string 123ab", "ID"), "123ab", "123ab"),
                arguments(named("ID / integer 123", "ID"), 123, "123"),
                arguments(named("ID / long 123123123123123123", "ID"), 123123123123123123L, "123123123123123123"),
                arguments(named("ID / BigInteger 123123123123123123", "ID"), new BigInteger("123123123123123123"), "123123123123123123"),
                arguments(named("ID / UUID", "ID"), UUID.fromString("037ebc7a-f9b8-4d76-89f6-31b34a40e10b"), "037ebc7a-f9b8-4d76-89f6-31b34a40e10b"),
                arguments(named("ID / connection cursor", "ID"), new DefaultConnectionCursor("cursor123"), "cursor123"),
                arguments(named("Int / string 42", "Int"), "42", 42),
                arguments(named("Int / string 42.0000", "Int"), "42.0000", 42),
                arguments(named("Int / double 42", "Int"), 42.0000d, 42),
                arguments(named("Int / integer 42", "Int"), Integer.valueOf(42), 42),
                arguments(named("Int / string -1", "Int"), "-1", -1),
                arguments(named("Int / BigInteger 42", "Int"), new BigInteger("42"), 42),
                arguments(named("Int / BigDecimal 42", "Int"), new BigDecimal("42"), 42),
                arguments(named("Int / float 42", "Int"), 42.0f, 42),
                arguments(named("Int / byte 42", "Int"), Byte.valueOf("42"), 42),
                arguments(named("Int / short 42", "Int"), Short.valueOf("42"), 42),
                arguments(named("Int / long 1234567", "Int"), 1234567L, 1234567),
                arguments(named("Int / AtomicInteger 42", "Int"), new AtomicInteger(42), 42),
                arguments(named("Int / maximum integer", "Int"), Integer.MAX_VALUE, Integer.MAX_VALUE),
                arguments(named("Int / minimum integer", "Int"), Integer.MIN_VALUE, Integer.MIN_VALUE),
                arguments(named("String / string 123ab", "String"), "123ab", "123ab"),
                arguments(named("String / integer 123", "String"), 123, "123"),
                arguments(named("String / object converting to foo", "String"), new StringBuilder("foo"), "foo"));
    }

    private static Stream<Arguments> invalidResultValues() {
        return Stream.of(
                arguments(named("Boolean / arbitrary object", "Boolean"), new Object()),
                arguments(named("Boolean / string some value not true", "Boolean"), "some value not true"),
                arguments(named("Boolean / empty string", "Boolean"), ""),
                arguments(named("Boolean / string T", "Boolean"), "T"),
                arguments(named("Boolean / string t", "Boolean"), "t"),
                arguments(named("Boolean / string F", "Boolean"), "F"),
                arguments(named("Boolean / string f", "Boolean"), "f"),
                arguments(named("Float / empty string", "Float"), ""),
                arguments(named("Float / string not a number", "Float"), "not a number "),
                arguments(named("Float / double NaN", "Float"), Double.NaN),
                arguments(named("Float / string NaN", "Float"), Double.toString(Double.NaN)),
                arguments(named("Float / double positive infinity", "Float"), Double.POSITIVE_INFINITY),
                arguments(named("Float / string Infinity", "Float"), Double.toString(Double.POSITIVE_INFINITY)),
                arguments(named("Float / double negative infinity", "Float"), Double.NEGATIVE_INFINITY),
                arguments(named("Float / string -Infinity", "Float"), Double.toString(Double.NEGATIVE_INFINITY)),
                arguments(named("Float / float NaN", "Float"), Float.NaN),
                arguments(named("Float / float positive infinity", "Float"), Float.POSITIVE_INFINITY),
                arguments(named("Float / float negative infinity", "Float"), Float.NEGATIVE_INFINITY),
                arguments(named("Int / empty string", "Int"), ""),
                arguments(named("Int / string not a number", "Int"), "not a number "),
                arguments(named("Int / string 42.3", "Int"), "42.3"),
                arguments(named("Int / long 42345784398534785", "Int"), Long.valueOf(42345784398534785L)),
                arguments(named("Int / double 42.3", "Int"), Double.valueOf(42.3)),
                arguments(named("Int / float 42.3", "Int"), 42.3f),
                arguments(named("Int / long above integer range", "Int"), Integer.MAX_VALUE + 1L),
                arguments(named("Int / long below integer range", "Int"), Integer.MIN_VALUE - 1L),
                arguments(named("Int / arbitrary object", "Int"), new Object()));
    }

    private static Stream<Arguments> coercibleVariables() {
        return Stream.of(
                arguments(named("Boolean / boolean true", "Boolean"), true, true),
                arguments(named("Boolean / boolean false", "Boolean"), false, false),
                arguments(named("Float / double 42", "Float"), 42.0000d, 42.0),
                arguments(named("Float / integer 42", "Float"), Integer.valueOf(42), 42.0),
                arguments(named("Float / BigInteger 42", "Float"), new BigInteger("42"), 42.0),
                arguments(named("Float / BigDecimal 42", "Float"), new BigDecimal("42"), 42.0),
                arguments(named("Float / BigDecimal 4.2", "Float"), new BigDecimal("4.2"), 4.2d),
                arguments(named("Float / float 42.3", "Float"), 42.3f, 42.3d),
                arguments(named("Float / byte 42", "Float"), Byte.valueOf("42"), 42.0),
                arguments(named("Float / short 42", "Float"), Short.valueOf("42"), 42.0),
                arguments(named("Float / long 1234567", "Float"), 1234567L, 1234567d),
                arguments(named("Float / AtomicInteger 42", "Float"), new AtomicInteger(42), 42.0),
                arguments(named("Float / maximum double", "Float"), Double.MAX_VALUE, Double.MAX_VALUE),
                arguments(named("Float / minimum positive double", "Float"), Double.MIN_VALUE, Double.MIN_VALUE),
                arguments(named("ID / string 123ab", "ID"), "123ab", "123ab"),
                arguments(named("ID / integer 123", "ID"), 123, "123"),
                arguments(named("ID / long 123123123123123123", "ID"), 123123123123123123L, "123123123123123123"),
                arguments(named("ID / BigInteger 123123123123123123", "ID"), new BigInteger("123123123123123123"), "123123123123123123"),
                arguments(named("ID / UUID", "ID"), UUID.fromString("037ebc7a-f9b8-4d76-89f6-31b34a40e10b"), "037ebc7a-f9b8-4d76-89f6-31b34a40e10b"),
                arguments(named("ID / connection cursor", "ID"), new DefaultConnectionCursor("cursor123"), "cursor123"),
                arguments(named("Int / integer 42", "Int"), Integer.valueOf(42), 42),
                arguments(named("Int / BigInteger 42", "Int"), new BigInteger("42"), 42),
                arguments(named("Int / byte 42", "Int"), Byte.valueOf("42"), 42),
                arguments(named("Int / short 42", "Int"), Short.valueOf("42"), 42),
                arguments(named("Int / long 1234567", "Int"), 1234567L, 1234567),
                arguments(named("Int / AtomicInteger 42", "Int"), new AtomicInteger(42), 42),
                arguments(named("Int / double 42", "Int"), 42.0000d, 42),
                arguments(named("Int / BigDecimal 42", "Int"), new BigDecimal("42"), 42),
                arguments(named("Int / float 42", "Int"), 42.0f, 42),
                arguments(named("Int / maximum integer", "Int"), Integer.MAX_VALUE, Integer.MAX_VALUE),
                arguments(named("Int / minimum integer", "Int"), Integer.MIN_VALUE, Integer.MIN_VALUE),
                arguments(named("String / string 123ab", "String"), "123ab", "123ab"));
    }

    private static Stream<Arguments> invalidVariables() {
        return Stream.of(
                arguments(named("Boolean / arbitrary object", "Boolean"), new Object()),
                arguments(named("Boolean / string false", "Boolean"), "false"),
                arguments(named("Boolean / string true", "Boolean"), "true"),
                arguments(named("Boolean / string True", "Boolean"), "True"),
                arguments(named("Boolean / integer zero", "Boolean"), 0),
                arguments(named("Boolean / integer one", "Boolean"), 1),
                arguments(named("Boolean / integer negative one", "Boolean"), -1),
                arguments(named("Boolean / long 42345784398534785", "Boolean"), Long.valueOf(42345784398534785L)),
                arguments(named("Boolean / double 42.3", "Boolean"), Double.valueOf(42.3)),
                arguments(named("Boolean / float 42.3", "Boolean"), 42.3f),
                arguments(named("Boolean / long above integer range", "Boolean"), Integer.MAX_VALUE + 1L),
                arguments(named("Boolean / long below integer range", "Boolean"), Integer.MIN_VALUE - 1L),
                arguments(named("Float / empty string", "Float"), ""),
                arguments(named("Float / string not a number", "Float"), "not a number "),
                arguments(named("Float / double NaN", "Float"), Double.NaN),
                arguments(named("Float / string NaN", "Float"), Double.toString(Double.NaN)),
                arguments(named("Float / double positive infinity", "Float"), Double.POSITIVE_INFINITY),
                arguments(named("Float / string Infinity", "Float"), Double.toString(Double.POSITIVE_INFINITY)),
                arguments(named("Float / double negative infinity", "Float"), Double.NEGATIVE_INFINITY),
                arguments(named("Float / string -Infinity", "Float"), Double.toString(Double.NEGATIVE_INFINITY)),
                arguments(named("Float / float NaN", "Float"), Float.NaN),
                arguments(named("Float / float positive infinity", "Float"), Float.POSITIVE_INFINITY),
                arguments(named("Float / float negative infinity", "Float"), Float.NEGATIVE_INFINITY),
                arguments(named("Float / string 42", "Float"), "42"),
                arguments(named("Float / string 42.123", "Float"), "42.123"),
                arguments(named("Float / string -1", "Float"), "-1"),
                arguments(named("Int / empty string", "Int"), ""),
                arguments(named("Int / string not a number", "Int"), "not a number "),
                arguments(named("Int / string 42.3", "Int"), "42.3"),
                arguments(named("Int / long 42345784398534785", "Int"), Long.valueOf(42345784398534785L)),
                arguments(named("Int / double 42.3", "Int"), Double.valueOf(42.3)),
                arguments(named("Int / float 42.3", "Int"), 42.3f),
                arguments(named("Int / long above integer range", "Int"), Integer.MAX_VALUE + 1L),
                arguments(named("Int / long below integer range", "Int"), Integer.MIN_VALUE - 1L),
                arguments(named("Int / arbitrary object", "Int"), new Object()),
                arguments(named("Int / string 42", "Int"), "42"),
                arguments(named("Int / string 42.0000", "Int"), "42.0000"),
                arguments(named("Int / string -1", "Int"), "-1"),
                arguments(named("String / integer 123", "String"), 123),
                arguments(named("String / boolean true", "String"), true),
                arguments(named("String / object converting to foo", "String"), new StringBuilder("foo")),
                arguments(named("String / integer 9001", "String"), 9001));
    }

    private static Stream<Arguments> interceptorExamples() {
        return Stream.of(
                arguments("converts nested and top-level scalar variables",
                        DOCUMENTS.text("interceptor-nested-variables-query"),
                        Map.of("booleanArg", "truthy", "stringArg", "sdrawkcab",
                                "inputArg", Map.of("stringArg", "sdrawkcab osla")),
                        Map.of("booleanArg", false, "stringArg", "backwards",
                                "inputArg", Map.of("stringArg", "also backwards"))),
                arguments("passes through an already-coerced Boolean and converts a string",
                        DOCUMENTS.text("interceptor-top-level-variables-query"),
                        Map.of("booleanArg", false, "stringArg", "sdrawkcab"),
                        Map.of("booleanArg", false, "stringArg", "backwards")));
    }

    private static Stream<Arguments> resolvedArgumentExamples() {
        String person = DOCUMENTS.text("resolved-argument-examples-query");
        String list = DOCUMENTS.text("resolved-argument-examples-query-2");
        String choice = DOCUMENTS.text("resolved-argument-examples-query-3");
        String defaults = DOCUMENTS.text("resolved-argument-examples-query-4");
        String optional = DOCUMENTS.text("resolved-argument-examples-query-5");
        String selection = DOCUMENTS.text("resolved-argument-examples-query-6");
        return Stream.of(
                variableArgument("integer variable", "Int", 100),
                variableArgument("string variable", "String", "someString"),
                variableArgument("boolean variable", "Boolean", true),
                variableArgument("float variable", "Float", 42.43d),
                arguments("object variable with both fields", "Person", person,
                        Map.of("variable", Map.of("name", "a", "id", 123)), Map.of("arg", Map.of("name", "a", "id", 123))),
                arguments("object variable with id only", "Person", person,
                        Map.of("variable", Map.of("id", 123)), Map.of("arg", Map.of("id", 123))),
                arguments("object variable with name only", "Person", person,
                        Map.of("variable", Map.of("name", "x")), Map.of("arg", Map.of("name", "x"))),
                arguments("scalar variable for a list", "[String]", list,
                        Map.of("variable", "world"), Map.of("arg", List.of("world"))),
                arguments("list variable for a list", "[String]", list,
                        Map.of("variable", List.of("hello", "world")), Map.of("arg", List.of("hello", "world"))),
                arguments("array variable for a list", "[String]", list,
                        Map.of("variable", new String[]{"hello", "world"}), Map.of("arg", List.of("hello", "world"))),
                variableArgument("variable reference supplies the argument", "String", "hello"),
                arguments("omitted variable uses the object argument default", DOCUMENTS.text("resolved-argument-examples-argument"),
                        DOCUMENTS.text("resolved-argument-examples-query-7"), Map.of(), Map.of("arg", Map.of("inputField", "hello"))),
                literalArgument("nested object literal", "Shape", DOCUMENTS.text("resolved-argument-examples-query-8"),
                        Map.of("intKey", 1, "stringKey", "world", "subObject", Map.of("subKey", true))),
                literalArgument("object literal without its optional nested field", "Shape", DOCUMENTS.text("resolved-argument-examples-query-9"),
                        Map.of("intKey", 1, "stringKey", "world")),
                literalArgument("object literal with integer only", "Shape", DOCUMENTS.text("resolved-argument-examples-query-10"), Map.of("intKey", 1)),
                literalArgument("object literal overrides both defaults", "LiteralDefaults", DOCUMENTS.text("resolved-argument-examples-query-9"),
                        Map.of("intKey", 1, "stringKey", "world")),
                literalArgument("object literal uses the omitted string default", "LiteralDefaults", DOCUMENTS.text("resolved-argument-examples-query-10"),
                        Map.of("intKey", 1, "stringKey", "defaultString")),
                literalArgument("empty object literal uses both defaults", "LiteralDefaults", DOCUMENTS.text("object-defaults-default"),
                        Map.of("intKey", 3, "stringKey", "defaultString")),
                literalArgument("Boolean list literal", "[Boolean]", DOCUMENTS.text("resolved-argument-examples-argument-2"), List.of(true, false)),
                literalArgument("singleton list literal", "[String]", DOCUMENTS.text("resolved-argument-examples-argument-3"), List.of("world")),
                arguments("pass-through enum variable", "Choice", choice, Map.of("variable", "A_TEST"), Map.of("arg", "A_TEST")),
                arguments("mapped enum variable", "Choice", choice, Map.of("variable", "VALUE_TEST"), Map.of("arg", 1)),
                arguments("omitted variable object field uses its default", "VariableDefaults", defaults,
                        Map.of("variable", Map.of("intKey", 10)), Map.of("arg", Map.of("intKey", 10, "stringKey", "defaultString"))),
                arguments("explicit null variable object field overrides the default", "VariableDefaults", defaults,
                        Map.of("variable", valuesWithNull("intKey", 10, "stringKey")),
                        Map.of("arg", valuesWithNull("intKey", 10, "stringKey"))),
                arguments("input object contains the explicit null variable field", "OptionalInput", optional,
                        valuesWithNull("foo", "added", "bar"), Map.of("arg", valuesWithNull("name", "added", "inputField"))),
                arguments("input object omits the absent variable field", "OptionalInput", optional,
                        Map.of("foo", "added"), Map.of("arg", Map.of("name", "added"))),
                arguments("explicit null overrides a variable default", "OptionalInput",
                        DOCUMENTS.text("resolved-argument-examples-query-11"),
                        valuesWithNull("bar", "barValue", "foo"), Map.of("arg", valuesWithNull("name", "barValue", "inputField"))),
                literalArgument("null literal overrides the object argument default", DOCUMENTS.text("resolved-argument-examples-argument"),
                        "null", null),
                arguments("null variable overrides the object argument default", DOCUMENTS.text("resolved-argument-examples-argument"),
                        DOCUMENTS.text("resolved-argument-examples-query-7"), singletonMap("var", null), singletonMap("arg", null)),
                literalArgument("oneOf integer literal", "Selection", DOCUMENTS.text("resolved-argument-examples-query-12"), Map.of("b", 123)),
                arguments("oneOf integer variable", "Selection", selection,
                        Map.of("var", Map.of("b", 123)), Map.of("arg", Map.of("b", 123))),
                literalArgument("oneOf string literal", "Selection", DOCUMENTS.text("resolved-argument-examples-query-13"), Map.of("a", "abc")),
                arguments("oneOf string variable", "Selection", selection,
                        Map.of("var", Map.of("a", "abc")), Map.of("arg", Map.of("a", "abc"))),
                arguments("oneOf choice from a non-null variable", "Selection",
                        DOCUMENTS.text("resolved-argument-examples-query-14"),
                        Map.of("var", "abc"), Map.of("arg", Map.of("a", "abc"))),
                literalArgument("list of oneOf literals", "[Selection]", DOCUMENTS.text("resolved-argument-examples-argument-4"), List.of(Map.of("a", "abc"))),
                arguments("list of a oneOf literal and a variable", "[Selection]",
                        DOCUMENTS.text("resolved-argument-examples-query-15"),
                        Map.of("var", Map.of("b", 789)), Map.of("arg", List.of(Map.of("a", "abc"), Map.of("b", 789)))));
    }

    private static Stream<Arguments> rejectedArgumentExamples() {
        String requiredField = DOCUMENTS.text("rejected-argument-examples-query");
        String multipleKeys = "Exactly one key must be specified for OneOf type 'Selection'";
        String nullChoice = "OneOf type field 'Selection.a' must be non-null";
        String nested = "Envelope";
        String selection = "Selection";
        String list = "[Selection]";
        String twoChoices = DOCUMENTS.text("rejected-argument-examples-query-2");
        String twoItems = DOCUMENTS.text("rejected-argument-examples-argument");
        Map<String, Object> twoVariableChoices = Map.of("a", "abc", "b", 123);
        return Stream.of(
                arguments("input object variables must be maps", "Person", DOCUMENTS.text("resolved-argument-examples-query"),
                        Map.of("variable", new StringBuilder("person")), "Variables for input objects must be an instance of type 'Map'"),
                arguments("variable object omits a required field", "RequiredField", requiredField,
                        Map.of("variable", Map.of("intKey", 10)), "Field 'requiredField' has coerced Null value"),
                arguments("variable object supplies null for a required field", "RequiredField", requiredField,
                        Map.of("variable", valuesWithNull("intKey", 10, "requiredField")), "Field 'requiredField' has coerced Null value"),
                rejectedVariable("non-null variable is omitted", "String!", "String!", Map.of(),
                        "Variable 'var' has coerced Null value for NonNull type 'String!'"),
                rejectedVariable("non-null variable default cannot replace explicit null", "String!", DOCUMENTS.text("rejected-argument-examples-argument-2"),
                        singletonMap("var", null), "Variable 'var' has coerced Null value for NonNull type 'String!'"),
                rejectedVariable("list variable default cannot replace an explicit null item", "[String!]", DOCUMENTS.text("rejected-argument-examples-argument-3"),
                        Map.of("var", singletonList(null)), "Coerced Null value for NonNull type 'String!'"),
                rejectedLiteral("oneOf with two literal keys", selection, twoChoices, multipleKeys),
                rejectedLiteral("oneOf with null first key and a non-null second key", selection, DOCUMENTS.text("rejected-argument-examples-query-3"), multipleKeys),
                arguments("oneOf with a null variable key and a literal key", selection,
                        DOCUMENTS.text("rejected-argument-examples-query-4"), singletonMap("var", null), multipleKeys),
                arguments("oneOf with an omitted variable key and a literal key", selection,
                        DOCUMENTS.text("rejected-argument-examples-query-4"), Map.of(), multipleKeys),
                rejectedLiteral("oneOf with null second key and a non-null first key", selection, DOCUMENTS.text("rejected-argument-examples-query-5"), multipleKeys),
                rejectedLiteral("oneOf with two null keys", selection, DOCUMENTS.text("rejected-argument-examples-query-6"), multipleKeys),
                arguments("oneOf with one supplied variable key and one omitted", selection,
                        DOCUMENTS.text("rejected-argument-examples-query-7"), Map.of("a", "abc"), multipleKeys),
                rejectedVariable("oneOf variable with extra key", selection, selection, Map.of("var", twoVariableChoices), multipleKeys),
                rejectedVariable("oneOf variable with no keys", selection, selection, Map.of("var", Map.of()), multipleKeys),
                rejectedLiteral("nested oneOf with two literal keys", nested, DOCUMENTS.text("rejected-argument-examples-query-8") + twoChoices + "}", multipleKeys),
                rejectedLiteral("nested oneOf with null first key and a non-null second key", nested,
                        DOCUMENTS.text("rejected-argument-examples-query-9"), multipleKeys),
                arguments("nested oneOf with a null variable key and a literal key", nested,
                        DOCUMENTS.text("rejected-argument-examples-query-10"), singletonMap("var", null), multipleKeys),
                arguments("nested oneOf with an omitted variable key and a literal key", nested,
                        DOCUMENTS.text("rejected-argument-examples-query-10"), Map.of(), multipleKeys),
                rejectedLiteral("nested oneOf with null second key and a non-null first key", nested,
                        DOCUMENTS.text("rejected-argument-examples-query-11"), multipleKeys),
                rejectedLiteral("nested oneOf with two null keys", nested, DOCUMENTS.text("rejected-argument-examples-query-12"), multipleKeys),
                arguments("nested oneOf with one supplied variable key and one omitted", nested,
                        DOCUMENTS.text("rejected-argument-examples-query-13"), Map.of("a", "abc"), multipleKeys),
                rejectedVariable("nested oneOf variable with extra key", nested, nested,
                        Map.of("var", Map.of("oneOfField", twoVariableChoices)), multipleKeys),
                rejectedVariable("nested oneOf variable with no keys", nested, nested,
                        Map.of("var", Map.of("oneOfField", Map.of())), multipleKeys),
                arguments("nested oneOf choice uses an explicitly null variable", nested,
                        DOCUMENTS.text("rejected-argument-examples-query-14"),
                        singletonMap("var", null), "Variable 'var' has coerced Null value"),
                arguments("oneOf choice uses an explicitly null variable", selection,
                        DOCUMENTS.text("resolved-argument-examples-query-14"), singletonMap("var", null),
                        "Variable 'var' has coerced Null value"),
                arguments("oneOf choice uses an omitted variable", selection,
                        DOCUMENTS.text("resolved-argument-examples-query-14"), Map.of(), "Variable 'var' has coerced Null value"),
                rejectedLiteral("oneOf list literal with one invalid item", list, "[" + twoChoices + "]", multipleKeys),
                rejectedLiteral("oneOf list literal with an invalid last item", list, twoItems, multipleKeys),
                arguments("oneOf list literal with an invalid variable item", list,
                        DOCUMENTS.text("resolved-argument-examples-query-15"),
                        Map.of("var", Map.of("a", "xyz", "b", 789)), multipleKeys),
                arguments("oneOf list literal with a null variable choice", list,
                        DOCUMENTS.text("rejected-argument-examples-query-15"),
                        singletonMap("var", null), "Variable 'var' has coerced Null value"),
                rejectedVariable("oneOf list variable with a null choice", list, list,
                        Map.of("var", List.of(singletonMap("a", null))), nullChoice),
                rejectedLiteral("singleton oneOf list literal with two choices", list, twoChoices, multipleKeys),
                rejectedVariable("oneOf list variable with two choices", list, list,
                        Map.of("var", List.of(twoVariableChoices)), multipleKeys),
                rejectedLiteral("required oneOf list with one invalid literal", "[Selection]!", "[" + twoChoices + "]", multipleKeys),
                rejectedLiteral("required oneOf list with an invalid last literal", "[Selection]!", twoItems, multipleKeys),
                arguments("required oneOf list with an invalid variable item", "[Selection]!",
                        DOCUMENTS.text("resolved-argument-examples-query-15"),
                        Map.of("var", Map.of("a", "xyz", "b", 789)), multipleKeys),
                rejectedLiteral("list of required oneOf items with one invalid literal", "[Selection!]", "[" + twoChoices + "]", multipleKeys),
                rejectedLiteral("list of required oneOf items with an invalid last literal", "[Selection!]", twoItems, multipleKeys),
                arguments("list of required oneOf items with an invalid variable item", "[Selection!]",
                        DOCUMENTS.text("rejected-argument-examples-query-16"),
                        Map.of("var", Map.of("a", "xyz", "b", 789)), multipleKeys));
    }

    private static Stream<Arguments> nullArgumentExamples() {
        String nullChoice = "OneOf type field 'Selection.a' must be non-null";
        Map<String, Object> nullVariable = singletonMap("var", null);
        String withDefault = DOCUMENTS.text("null-argument-examples-query");
        return Stream.of(
                arguments("nested oneOf with a null selection", "Envelope",
                        DOCUMENTS.text("null-argument-examples-query-2"), Map.of(), nullChoice),
                arguments("oneOf with a null selection", "Selection",
                        DOCUMENTS.text("null-argument-examples-query-3"), Map.of(), nullChoice),
                arguments("oneOf list literal with a null choice in its last item", "[Selection]",
                        DOCUMENTS.text("null-argument-examples-query-4"), Map.of(), nullChoice),
                arguments("singleton oneOf list literal with a null choice", "[Selection]",
                        DOCUMENTS.text("null-argument-examples-query-3"), Map.of(), nullChoice),
                arguments("null variable at a non-null argument", "String!",
                        withDefault + DOCUMENTS.text("null-argument-examples-argument"), nullVariable, "coerced Null value"),
                arguments("null variable at a non-null list item", "[String!]",
                        withDefault + DOCUMENTS.text("null-argument-examples-argument-2"), nullVariable, "Coerced Null value"),
                arguments("null variable at a non-null input object field", "RequiredName",
                        withDefault + DOCUMENTS.text("null-argument-examples-query-5"), nullVariable, "coerced Null value"));
    }

    private static Arguments variableArgument(String label, String type, Object value) {
        return arguments(label, type, DOCUMENTS.text("variable-argument-query-template").formatted(type),
                Map.of("variable", value), Map.of("arg", value));
    }

    private static Arguments literalArgument(String label, String type, String literal, Object expected) {
        return arguments(label, type, DOCUMENTS.text("literal-argument-query-template").formatted(literal), Map.of(), singletonMap("arg", expected));
    }

    private static Arguments rejectedLiteral(String label, String type, String literal, String errorText) {
        return arguments(label, type, DOCUMENTS.text("literal-argument-query-template").formatted(literal), Map.of(), errorText);
    }

    private static Arguments rejectedVariable(String label, String type, String variableDefinition,
                                              Map<String, Object> variables, String errorText) {
        return arguments(label, type, DOCUMENTS.text("rejected-variable-query-template").formatted(variableDefinition), variables, errorText);
    }

    private static Map<String, Object> valuesWithNull(String key, Object value, String nullKey) {
        Map<String, Object> values = new LinkedHashMap<>();
        values.put(key, value);
        values.put(nullKey, null);
        return values;
    }

    private static Stream<Arguments> scalarValues() {
        return Stream.of(
                legacyValue("Boolean", "true", true, true),
                legacyValue("Boolean", "false", false, true),
                legacyValue("Boolean", "TRUE", true, true),
                legacyValue("Boolean", "FALSE", false, true),
                legacyValue("Boolean", "junk", null, true),
                legacyValue("Boolean", true, true, false),
                legacyValue("Boolean", false, false, false),
                legacyValue("Boolean", List.of("rubbish"), null, false),
                legacyValue("Float", "1.0", 1.0, true),
                legacyValue("Float", "1", 1.0, true),
                legacyValue("Float", "junk", null, true),
                legacyValue("Float", 666.0f, 666.0, false),
                legacyValue("Float", 666, 666.0, false),
                legacyValue("Float", List.of("rubbish"), null, false),
                legacyValue("Int", "1.0", 1, true),
                legacyValue("Int", "1", 1, true),
                legacyValue("Int", "junk", null, true),
                legacyValue("Int", 666.0f, 666, false),
                legacyValue("Int", 666, 666, false),
                legacyValue("Int", List.of("rubbish"), null, false),
                legacyValue("String", 666.0f, "666.0", true),
                legacyValue("String", 666, "666", true),
                legacyValue("String", List.of("rubbish"), "[rubbish]", true),
                legacyValue("String", "xyz", "xyz", false),
                legacyValue("String", "abc", "abc", false),
                legacyValue("String", "junk", "junk", false),
                legacyValue("String", 1, "1", true),
                legacyValue("Float", 1.0f, 1.0, false),
                legacyValue("Int", 1, 1, false),
                legacyValue("String", "x", "x", false));
    }

    private static Arguments legacyValue(String type, Object value, Object migrated, boolean legacy) {
        String valueType = value instanceof List<?> ? "List" : value.getClass().getSimpleName();
        String label = type + " from " + valueType + " " + value;
        return arguments(named(label, type), value, migrated, legacy);
    }

    // Fixtures and assertions

    private static GraphQL transformingInterceptorGraphQL(DataFetcher<String> fetcher) {
        String sdl = DOCUMENTS.text("transforming-interceptor-graph-ql-schema");
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring().type("Query", query -> query.dataFetcher("f", fetcher)).build();
        return ContractSchema.graphQL(sdl, wiring);
    }

    private static InputInterceptor transformingInterceptor() {
        return (value, type, context, locale) -> {
            if (type == Scalars.GraphQLBoolean && "truthy".equals(value)) {
                return false;
            }
            if (type == Scalars.GraphQLString) {
                return new StringBuilder(String.valueOf(value)).reverse().toString();
            }
            return value;
        };
    }

    private static GraphQL resolvedArgumentGraphQL(String argumentType, DataFetcher<String> fetcher) {
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring()
                .type("Query", query -> query.dataFetcher("echo", fetcher))
                .type("Choice", choice -> choice.enumValues(new MapEnumValuesProvider(
                        Map.of("PLUTO", "PLUTO", "MARS", "mars", "A_TEST", "A_TEST", "VALUE_TEST", 1))))
                .build();
        String sdl = DOCUMENTS.text("resolved-argument-graph-ql-schema") + argumentType + DOCUMENTS.text("variable-type-and-defaults-determine-whether-its-position-is-valid-schema-2") + ARGUMENT_COERCION_TYPES;
        return ContractSchema.graphQL(sdl, wiring);
    }

    private static String literalSchema(String inputType) {
        return DOCUMENTS.text("variable-type-and-defaults-determine-whether-its-position-is-valid-schema-template").formatted(inputType) + LITERAL_INPUT_TYPES;
    }

    private static GraphQL variableGraphQL(String type, DataFetcher<String> fetcher) {
        String sdl = DOCUMENTS.text("variable-graph-ql-schema").formatted(type);
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring().type("Query", query -> query.dataFetcher("f", fetcher))
                .build();
        return ContractSchema.graphQL(sdl, wiring);
    }

    private static ExecutionInput variableRequest(String type, Map<String, Object> variables) {
        return ExecutionInput.newExecutionInput(DOCUMENTS.text("variable-request-query").formatted(type))
                .locale(Locale.ENGLISH).variables(variables).build();
    }

    private static ExecutionInput nullabilityRequest(String variableDefinition, String literal, Map<String, Object> variables) {
        return ExecutionInput.newExecutionInput(
                        DOCUMENTS.text("nullability-request-query").formatted(variableDefinition, literal))
                .variables(variables)
                .build();
    }

    private static void assertResolvedArgument(ExecutionResult result, List<Object> argumentsSeen, Object expectedArgument) {
        Map<String, Object> data = result.getData();
        assertThat(data.get("good")).isEqualTo("good");
        assertThat(data).containsKey("f");
        if (expectedArgument == null) {
            assertThat(data.get("f")).isNull();
            assertThat(argumentsSeen).isEmpty();
            assertCoercionError(result, "f");
            return;
        }
        assertThat(data.get("f")).isEqualTo("resolved");
        assertThat(argumentsSeen).containsExactly(expectedArgument);
        assertSuccessfulResult(result);
    }

    private static void assertCoercionError(ExecutionResult result, String field) {
        assertThat(result.getErrors()).singleElement()
                .isInstanceOfSatisfying(ExceptionWhileDataFetching.class, error -> {
                    assertThat(error.getPath()).isEqualTo(List.of(field));
                    assertThat(error.getLocations()).isNotEmpty();
                    assertThat(error.getException()).isInstanceOf(NonNullableValueCoercedAsNullException.class);
                });
    }

    private static GraphQL nullabilityGraphQL(String argumentType, List<Object> argumentsSeen) {
        return nullabilityGraphQL(argumentType, "String", environment -> {
            argumentsSeen.add(environment.getArgument("arg"));
            return "resolved";
        });
    }

    private static GraphQL nullabilityGraphQL(String argumentType, String resultType, DataFetcher<String> fetcher) {
        String sdl = DOCUMENTS.text("nullability-graph-ql-schema").formatted(argumentType, resultType);
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring()
                .type("Query", query -> query.dataFetcher("f", fetcher).dataFetcher("good", environment -> "good"))
                .type("Mutation", mutation -> mutation.dataFetcher("f", fetcher))
                .build();
        return ContractSchema.graphQL(sdl, wiring);
    }

    private static GraphQL scalarGraphQL(String type, DataFetcher<?> fetcher) {
        String sdl = DOCUMENTS.text("scalar-graph-ql-schema").formatted(type);
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring()
                .type("Query", query -> query.dataFetcher("echo", fetcher)
                        .dataFetcher("sibling", environment -> "sibling"))
                .build();
        return ContractSchema.graphQL(sdl, wiring);
    }

    private static ExecutionInput scalarLiteralRequest(String literal) {
        return ExecutionInput.newExecutionInput(DOCUMENTS.text("scalar-literal-request-query") + literal + DOCUMENTS.text("preserves-explicit-null-literal-in-arguments-query-2"))
                .graphQLContext(context -> context.put(ParserOptions.class,
                        ParserOptions.getDefaultOperationParserOptions().transform(
                                options -> options.maxNumericLiteralCharacters(1024))))
                .build();
    }

    private static ExecutionInput scalarVariableRequest(String type, Object rawValue) {
        return ExecutionInput.newExecutionInput(DOCUMENTS.text("scalar-variable-request-query").formatted(type))
                .locale(Locale.ENGLISH)
                .variables(Map.of("value", rawValue))
                .build();
    }

    private static GraphQL interceptorGraphQL(String type) {
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring()
                .type("Query", query -> query.dataFetcher("echo", environment -> environment.getArgument("arg")))
                .build();
        return ContractSchema.graphQL(DOCUMENTS.text("interceptor-graph-ql-schema").formatted(type), wiring);
    }

    private static BiConsumer<Object, GraphQLInputType> observer(Map<String, List<Object>> valuesByType) {
        return (observed, type) -> {
            String name = ((GraphQLNamedType) type).getName();
            valuesByType.computeIfAbsent(name, ignored -> new ArrayList<>()).add(observed);
        };
    }

    private static InputInterceptor recordInterceptorResult(InputInterceptor interceptor, AtomicReference<Object> intercepted) {
        return (value, type, context, locale) -> {
            Object resolved = interceptor.intercept(value, type, context, locale);
            intercepted.set(resolved);
            return resolved;
        };
    }

    private static ExecutionInput interceptedInput(String type, Object value, InputInterceptor interceptor) {
        return ExecutionInput.newExecutionInput(DOCUMENTS.text("intercepted-input-query").formatted(type))
                .variables(Map.of("input", value))
                .graphQLContext(context -> context.put(InputInterceptor.class, interceptor)).build();
    }

    private static void assertInterceptedInputRejected(ExecutionResult result) {
        assertRequestError(result);
        assertThat(result.getErrors()).singleElement()
                .extracting(GraphQLError::getErrorType).isEqualTo(ErrorType.ValidationError);
    }

    private static ExecutionInput depthLimitedRequest(Object value, InputValueLimits limits) {
        return ExecutionInput.newExecutionInput(RECURSIVE_INPUT_QUERY)
                .variables(Map.of("v", value))
                .graphQLContext(context -> context.put(InputValueLimits.KEY, limits)).build();
    }

    @SuppressWarnings("deprecation")
    private static GraphQL graphQLWithRecursiveDefault(String representation) {
        GraphQLInputObjectType recursive = GraphQLInputObjectType.newInputObject().name("Recursive")
                .field(field -> field.name("next").type(GraphQLTypeReference.typeRef("Recursive"))).build();
        GraphQLArgument.Builder argument = GraphQLArgument.newArgument().name("arg").type(recursive);
        switch (representation) {
            case "literal" -> {
                ObjectValue empty = ObjectValue.newObjectValue().build();
                ObjectValue child = ObjectValue.newObjectValue().objectField(new ObjectField("next", empty)).build();
                argument.defaultValueLiteral(ObjectValue.newObjectValue().objectField(new ObjectField("next", child)).build());
            }
            case "external" -> argument.defaultValueProgrammatic(nestedObjects(2));
            case "internal" -> argument.defaultValue(nestedObjects(2));
            default -> throw new IllegalArgumentException(representation);
        }
        GraphQLObjectType query = GraphQLObjectType.newObject().name("Query")
                .field(field -> field.name("echo").type(Scalars.GraphQLBoolean).argument(argument)).build();
        GraphQLCodeRegistry registry = GraphQLCodeRegistry.newCodeRegistry()
                .dataFetcher(FieldCoordinates.coordinates("Query", "echo"),
                        (DataFetcher<Boolean>) environment -> environment.getArgument("arg") != null).build();
        return GraphQL.newGraphQL(GraphQLSchema.newSchema().query(query).codeRegistry(registry).build()).build();
    }

    @SuppressWarnings("deprecation")
    private static GraphQL graphQLWithRecursiveInputFieldDefault(String representation, DataFetcher<Boolean> fetcher) {
        GraphQLInputObjectType recursive = GraphQLInputObjectType.newInputObject().name("Recursive")
                .field(field -> field.name("next").type(GraphQLTypeReference.typeRef("Recursive"))).build();
        GraphQLInputObjectField.Builder defaultedField = GraphQLInputObjectField.newInputObjectField()
                .name("value").type(recursive);
        switch (representation) {
            case "literal" -> {
                ObjectValue empty = ObjectValue.newObjectValue().build();
                ObjectValue child = ObjectValue.newObjectValue().objectField(new ObjectField("next", empty)).build();
                defaultedField.defaultValueLiteral(ObjectValue.newObjectValue().objectField(new ObjectField("next", child)).build());
            }
            case "external" -> defaultedField.defaultValueProgrammatic(nestedObjects(2));
            case "internal" -> defaultedField.defaultValue(nestedObjects(2));
            default -> throw new IllegalArgumentException(representation);
        }
        GraphQLInputObjectType holder = GraphQLInputObjectType.newInputObject().name("Holder").field(defaultedField).build();
        GraphQLObjectType query = GraphQLObjectType.newObject().name("Query").field(field ->
                field.name("echo").type(Scalars.GraphQLBoolean).argument(arg -> arg.name("arg").type(holder))).build();
        GraphQLCodeRegistry registry = GraphQLCodeRegistry.newCodeRegistry()
                .dataFetcher(FieldCoordinates.coordinates("Query", "echo"), fetcher).build();
        return GraphQL.newGraphQL(GraphQLSchema.newSchema().query(query).codeRegistry(registry).build()).build();
    }

    private static GraphQL recursiveInputGraphQL(String nextType) {
        String sdl = DOCUMENTS.text("recursive-input-graph-ql-schema") + nextType + DOCUMENTS.text("recursive-input-graph-ql-schema-2");
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring()
                .type("Query", query -> query.dataFetcher("echo", environment -> true)).build();
        return ContractSchema.graphQL(sdl, wiring);
    }

    private static InputValueLimits limits(int depth) {
        return InputValueLimits.newInputValueLimits().maxDepth(depth).build();
    }

    private static Map<String, Object> nestedObjects(int depth) {
        Map<String, Object> value = Map.of();
        for (int level = 0; level < depth; level++) {
            value = Map.of("next", value);
        }
        return value;
    }

    private static void assertDepthAccepted(ExecutionResult result) {
        assertSuccessfulData(result, Map.of("echo", true));
    }

    private static void assertDepthError(ExecutionResult result, int depth) {
        assertRequestError(result);
        assertThat(result.getErrors()).singleElement().satisfies(error -> {
            assertThat(error.getErrorType()).isEqualTo(ErrorType.ValidationError);
            assertThat(error.getMessage()).contains("maximum depth of " + depth);
        });
    }
}
