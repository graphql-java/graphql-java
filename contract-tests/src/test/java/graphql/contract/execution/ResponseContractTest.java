package graphql.contract.execution;

import graphql.AssertException;
import graphql.Directives;
import graphql.ErrorType;
import graphql.ExceptionWhileDataFetching;
import graphql.ExecutionInput;
import graphql.ExecutionResult;
import graphql.GraphQL;
import graphql.GraphQLContext;
import graphql.GraphQLError;
import graphql.GraphqlErrorBuilder;
import graphql.Internal;
import graphql.InvalidSyntaxError;
import graphql.ParseAndValidate;
import graphql.SerializationError;
import graphql.TypeMismatchError;
import graphql.contract.helper.AbortExecutionWithErrorList;
import graphql.contract.helper.ContractFixture;
import graphql.contract.helper.ContractSchema;
import graphql.contract.helper.FetchedValueInstrumentation;
import graphql.contract.helper.FetcherGraphQLException;
import graphql.contract.helper.FieldCompletionFailure;
import graphql.contract.helper.GraphQLErrorException;
import graphql.contract.helper.NullReturningOutputCoercing;
import graphql.contract.helper.RootResultPathCapture;
import graphql.contract.helper.StructuredErrorClassification;
import graphql.contract.helper.TransformOperationResult;
import graphql.execution.AbortExecutionException;
import graphql.execution.AsyncExecutionStrategy;
import graphql.execution.AsyncSerialExecutionStrategy;
import graphql.execution.DataFetcherExceptionHandler;
import graphql.execution.DataFetcherExceptionHandlerParameters;
import graphql.execution.DataFetcherExceptionHandlerResult;
import graphql.execution.DataFetcherResult;
import graphql.execution.MissingRootTypeException;
import graphql.execution.NonNullableFieldWasNullError;
import graphql.execution.ResponseMapFactory;
import graphql.execution.ResultPath;
import graphql.execution.ResultNodesInfo;
import graphql.execution.SimpleDataFetcherExceptionHandler;
import graphql.extensions.ExtensionsBuilder;
import graphql.language.SourceLocation;
import graphql.schema.DataFetcher;
import graphql.schema.GraphQLScalarType;
import graphql.schema.GraphQLTypeUtil;
import graphql.schema.idl.RuntimeWiring;
import graphql.validation.OperationValidationRule;
import graphql.validation.ValidationError;
import graphql.validation.ValidationErrorType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.OptionalInt;
import java.util.OptionalLong;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static graphql.contract.helper.ContractAssertions.assertRequestError;
import static graphql.contract.helper.ContractAssertions.assertSuccessfulData;
import static graphql.contract.helper.ContractAssertions.assertSuccessfulResult;
import static java.util.Collections.singletonList;
import static java.util.Collections.singletonMap;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.InstanceOfAssertFactories.LIST;
import static org.assertj.core.api.InstanceOfAssertFactories.MAP;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@Internal
public class ResponseContractTest {
    private static final ContractFixture DOCUMENTS = ContractFixture.read(
            "/graphql/contract/execution/response-documents.yaml");

    private static final String ERROR_HANDLING_SCHEMA = DOCUMENTS.text("error-handling-schema");
    private static final String FIELD_ERROR_QUERY = DOCUMENTS.text("field-error-query");

    // Output completion

    @ParameterizedTest(name = "{0}")
    @MethodSource("javaValues")
    public void completesJavaValues(String type, Supplier<?> rawValue, Object expected) {
        GraphQL graphQL = outputGraphQL(type, rawValue);
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("completes-java-values-query")).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, singletonMap("field", expected));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("emptyOptionals")
    public void emptyOptionalForNonNullFieldBubblesToRoot(String type, Supplier<?> rawValue) {
        GraphQL graphQL = outputGraphQL(type, rawValue);
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("field-error-query")).build();

        ExecutionResult result = graphQL.execute(input);

        assertThat(result.isDataPresent()).isTrue();
        assertThat(result.toSpecification()).containsKey("data");
        assertThat(result.<Object>getData()).isNull();
        assertNonNullError(result, List.of("alias"));
    }

    @ParameterizedTest(name = "[{index}] type={0}, invalid item={2}")
    @MethodSource("listsWithNullEntries")
    public void listCompletionPropagatesNullAccordingToTheWrappers(String type, Object expected, boolean invalidItem) {
        GraphQL graphQL = outputGraphQL(type, () -> Arrays.asList(1, null, 3));
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("list-completion-propagates-null-according-to-the-wrappers-query")).build();

        ExecutionResult result = graphQL.execute(input);

        if (invalidItem) {
            assertThat(result.<Object>getData()).isEqualTo(expected);
            assertNonNullError(result, List.of("field", 1));
            return;
        }
        assertSuccessfulData(result, expected);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("nestedNonNullExamples")
    public void nonNullOutputBubblesToTheNearestNullableAncestor(String scenario, String middleType,
                                                                 Object root, Object expected, List<Object> expectedPath) {
        String sdl = DOCUMENTS.text("non-null-output-bubbles-to-the-nearest-nullable-ancestor-schema").formatted(middleType);
        GraphQL graphQL = ContractSchema.graphQL(sdl, RuntimeWiring.newRuntimeWiring().build());
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("non-null-output-bubbles-to-the-nearest-nullable-ancestor-query"))
                .root(root).build();

        ExecutionResult result = graphQL.execute(input);

        assertThat(result.isDataPresent()).isTrue();
        assertThat(result.<Object>getData()).isEqualTo(expected);
        assertNonNullError(result, expectedPath);
    }

    @Test
    public void nullableOutputCanBeNullWithoutCreatingAnError() {
        GraphQL graphQL = outputGraphQL("String", () -> null);
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("list-completion-propagates-null-according-to-the-wrappers-query")).build();

        ExecutionResult result = graphQL.execute(input);

        Map<String, Object> expected = new LinkedHashMap<>();
        expected.put("field", null);
        expected.put("sibling", "kept");
        assertSuccessfulData(result, expected);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("errorPropagationExamples")
    public void nullPropagationRespectsOperationDirectiveAndGlobalSetting(String scenario, boolean enabled,
                                                                          String directive, Object expected) {
        GraphQL graphQL = ContractSchema.graphQL(DOCUMENTS.text("null-propagation-respects-operation-directive-and-global-setting-schema"), RuntimeWiring.newRuntimeWiring().build());
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("null-propagation-respects-operation-directive-and-global-setting-query") + directive + DOCUMENTS.text("null-propagation-respects-operation-directive-and-global-setting-query-2"))
                .root(singletonMap("foo", null)).locale(Locale.ENGLISH).build();
        boolean saved = Directives.isExperimentalDisableErrorPropagationDirectiveEnabled();
        Directives.setExperimentalDisableErrorPropagationEnabled(enabled);
        try {
            ExecutionResult result = graphQL.execute(input);

            assertThat(result.isDataPresent()).isTrue();
            assertThat(result.<Object>getData()).isEqualTo(expected);
            assertNonNullError(result, List.of("foo"));
            assertThat(result.getErrors()).singleElement().extracting(GraphQLError::getMessage)
                    .asString().contains("The field at path '/foo' was declared as a non null type")
                    .endsWith("The non-nullable type is 'Int' within parent type 'Query'");
            assertThat(graphQL.getGraphQLSchema().getDirective(Directives.ExperimentalDisableErrorPropagationDirective.getName()))
                    .isSameAs(Directives.ExperimentalDisableErrorPropagationDirective);
        } finally {
            Directives.setExperimentalDisableErrorPropagationEnabled(saved);
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("nullableOutputCoercionExamples")
    public void nonNullScalarResultIsValidatedAfterSerialization(String scenario, Object raw, Double expected) {
        GraphQLScalarType custom = GraphQLScalarType.newScalar().name("Custom").coercing(new NullReturningOutputCoercing()).build();
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring().scalar(custom)
                .type("Query", type -> type.dataFetcher("value", environment -> raw)).build();
        GraphQL graphQL = ContractSchema.graphQL(DOCUMENTS.text("non-null-scalar-result-is-validated-after-serialization-schema"), wiring);
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("non-null-scalar-result-is-validated-after-serialization-query")).build();

        ExecutionResult result = graphQL.execute(input);

        if (expected == null) {
            assertThat(result.isDataPresent()).isTrue();
            assertThat(result.<Object>getData()).isNull();
            assertNonNullError(result, List.of("value"));
            return;
        }
        assertSuccessfulData(result, Map.of("value", expected));
    }

    // GraphQL errors

    @ParameterizedTest(name = "[{index}] async={0}")
    @ValueSource(booleans = {true, false})
    public void customExceptionHandlerReceivesAliasAndSourceLocation(boolean async) {
        AtomicReference<DataFetcherExceptionHandlerParameters> observed = new AtomicReference<>();
        DataFetcherExceptionHandler handler = parameters -> {
            observed.set(parameters);
            GraphQLError error = GraphqlErrorBuilder.newError()
                    .errorType(ErrorType.DataFetchingException)
                    .message("The thing went " + parameters.getException().getMessage())
                    .path(parameters.getPath())
                    .location(parameters.getSourceLocation())
                    .build();
            DataFetcherExceptionHandlerResult result = DataFetcherExceptionHandlerResult.newResult().error(error).build();
            return async ? CompletableFuture.supplyAsync(() -> result) : CompletableFuture.completedFuture(result);
        };
        GraphQL graphQL = failingField(handler);
        ExecutionInput input = ExecutionInput.newExecutionInput(FIELD_ERROR_QUERY).build();

        ExecutionResult result = graphQL.executeAsync(input).orTimeout(5, TimeUnit.SECONDS).join();

        assertThat(observed.get()).isNotNull().satisfies(parameters -> {
            assertThat(parameters.getPath().toList()).containsExactly("alias");
            assertThat(parameters.getSourceLocation()).isEqualTo(new SourceLocation(1, 3));
        });
        assertSiblingData(result);
        assertThat(result.getErrors()).singleElement().satisfies(error -> {
            assertThat(error.getErrorType()).isEqualTo(ErrorType.DataFetchingException);
            assertThat(error.getMessage()).isEqualTo("The thing went BANG");
            assertThat(error.getPath()).containsExactly("alias");
            assertThat(error.getLocations()).containsExactly(new SourceLocation(1, 3));
        });
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"synchronous execution", "asynchronous execution"})
    public void failureOfCustomExceptionHandlerIsReportedAtTheOriginalField(String mode) {
        GraphQL graphQL = failingField(parameters -> {
            throw new IllegalStateException("handler failed");
        });
        ExecutionInput input = ExecutionInput.newExecutionInput(FIELD_ERROR_QUERY).build();

        ExecutionResult result = "asynchronous execution".equals(mode)
                ? graphQL.executeAsync(input).orTimeout(5, TimeUnit.SECONDS).join()
                : graphQL.execute(input);

        assertSiblingData(result);
        assertThat(result.getErrors()).singleElement()
                .isInstanceOfSatisfying(ExceptionWhileDataFetching.class, error -> {
                    assertThat(error.getException().getMessage()).isEqualTo("handler failed");
                    assertThat(error.getPath()).containsExactly("alias");
                });
    }

    @Test
    public void handlerCanReturnMultipleErrorsForASingleField() {
        GraphQL graphQL = failingField(parameters -> {
            List<GraphQLError> errors = IntStream.range(0, 5).mapToObj(index -> GraphqlErrorBuilder.newError()
                    .errorType(ErrorType.DataFetchingException)
                    .path(parameters.getPath())
                    .message(index + ": " + parameters.getException().getMessage())
                    .build()).toList();
            return CompletableFuture.supplyAsync(() -> DataFetcherExceptionHandlerResult.newResult().errors(errors).build());
        });
        ExecutionInput input = ExecutionInput.newExecutionInput(FIELD_ERROR_QUERY).build();

        ExecutionResult result = graphQL.execute(input);

        assertSiblingData(result);
        assertThat(result.getErrors()).extracting(GraphQLError::getMessage)
                .containsExactly("0: BANG", "1: BANG", "2: BANG", "3: BANG", "4: BANG");
        assertThat(result.getErrors()).allSatisfy(error -> assertThat(error.getPath()).containsExactly("alias"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("wrappedExceptions")
    public void defaultHandlerUnwrapsCompletionExceptionsButKeepsOrdinaryExceptions(
            String scenario, RuntimeException thrown, Throwable exposed, boolean asynchronousFetcher) {
        DataFetcher<?> fetcher = environment -> {
            if (asynchronousFetcher) {
                return CompletableFuture.failedFuture(thrown);
            }
            throw thrown;
        };
        GraphQL graphQL = ContractSchema.graphQL(ERROR_HANDLING_SCHEMA, errorHandlingWiring(fetcher));
        ExecutionInput input = ExecutionInput.newExecutionInput(FIELD_ERROR_QUERY).build();

        ExecutionResult result = graphQL.execute(input);

        assertSiblingData(result);
        assertThat(result.getErrors()).singleElement()
                .isInstanceOfSatisfying(ExceptionWhileDataFetching.class, error -> {
                    assertThat(error.getException()).isSameAs(exposed);
                    assertThat(error.getPath()).containsExactly("alias");
                    assertThat(error.getMessage()).endsWith(exposed.getMessage());
                });
    }

    @Test
    public void fetcherCanReturnDataErrorsAndExtensionsTogether() {
        GraphQL graphQL = ContractSchema.graphQL(ERROR_HANDLING_SCHEMA, errorHandlingWiring(environment -> DataFetcherResult.newResult()
                .data("partial")
                .error(GraphqlErrorBuilder.newError(environment).message("first warning").build())
                .error(GraphqlErrorBuilder.newError(environment).message("second warning").build())
                .extensions(Map.of("metadata", "kept"))
                .build()));
        ExecutionInput input = ExecutionInput.newExecutionInput(FIELD_ERROR_QUERY).build();

        ExecutionResult result = graphQL.execute(input);

        assertThat(result.<Object>getData()).isEqualTo(Map.of("alias", "partial", "sibling", "kept"));
        assertThat(result.getErrors()).extracting(GraphQLError::getMessage)
                .containsExactly("first warning", "second warning");
        assertThat(result.getErrors()).allSatisfy(error -> {
            assertThat(error.getPath()).containsExactly("alias");
            assertThat(error.getLocations()).containsExactly(new SourceLocation(1, 3));
        });
        assertThat(result.toSpecification().get("extensions")).isEqualTo(Map.of("metadata", "kept"));
    }

    @ParameterizedTest(name = "incremental={0}")
    @ValueSource(booleans = {false, true})
    public void asyncQueryKeepsCompletedSiblingsWhenAnotherFetcherThrows(boolean incremental) {
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring().type("Query", type -> type
                .dataFetcher("first", environment -> CompletableFuture.completedFuture("world"))
                .dataFetcher("second", environment -> {
                    throw new NullPointerException("second failed");
                })).build();
        GraphQL graphQL = ContractSchema.graphQL(DOCUMENTS.text("async-query-keeps-completed-siblings-when-another-fetcher-throws-schema"), wiring);
        ExecutionInput.Builder builder = ExecutionInput.newExecutionInput(DOCUMENTS.text("async-query-keeps-completed-siblings-when-another-fetcher-throws-query"));
        GraphQL.unusualConfiguration(builder).incrementalSupport().enableIncrementalSupport(incremental);
        ExecutionInput input = builder.build();

        CompletableFuture<ExecutionResult> pending = graphQL.executeAsync(input);

        assertThat(pending).isDone();
        ExecutionResult result = pending.orTimeout(5, TimeUnit.SECONDS).join();
        Map<String, Object> expected = new LinkedHashMap<>();
        expected.put("first", "world");
        expected.put("second", null);
        assertThat(result.<Object>getData()).isEqualTo(expected);
        assertThat(result.getErrors()).singleElement().satisfies(error -> {
            assertThat(error.getErrorType()).isEqualTo(ErrorType.DataFetchingException);
            assertThat(error.getPath()).containsExactly("second");
        });
    }

    @Test
    public void exceptionErrorsKeepExtensionsAndUseActualFieldCoordinates() {
        GraphQLErrorException thrown = new GraphQLErrorException("viaThrow-");
        GraphQLErrorException rejected = new GraphQLErrorException("viaCF-");
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring().type("Query", type -> type
                .dataFetcher("bang", environment -> {
                    throw thrown;
                })
                .dataFetcher("bangCF", environment -> CompletableFuture.failedFuture(rejected))).build();
        GraphQL graphQL = ContractSchema.graphQL(DOCUMENTS.text("exception-errors-keep-extensions-and-use-actual-field-coordinates-schema"), wiring);
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("exception-errors-keep-extensions-and-use-actual-field-coordinates-query")).build();

        ExecutionResult result = graphQL.execute(input);

        Map<String, Object> data = result.getData();
        assertThat(data).containsOnlyKeys("bang", "bangCF").containsEntry("bang", null).containsEntry("bangCF", null);
        assertThat(result.getErrors()).satisfiesExactly(
                error -> assertTransferredError(error, "bang", 3, thrown),
                error -> assertTransferredError(error, "bangCF", 8, rejected));
    }

    @Test
    public void customExceptionHandlerReceivesActualFieldDefinitionAndFailure() {
        UnsupportedOperationException failure = new UnsupportedOperationException("This is the exception you are looking for");
        AtomicReference<DataFetcherExceptionHandlerParameters> captured = new AtomicReference<>();
        SimpleDataFetcherExceptionHandler standard = new SimpleDataFetcherExceptionHandler();
        DataFetcherExceptionHandler handler = parameters -> {
            captured.set(parameters);
            return standard.handleException(parameters);
        };
        GraphQL graphQL = ContractSchema.graphQLBuilder(ERROR_HANDLING_SCHEMA, errorHandlingWiring(environment -> {
            throw failure;
        })).queryExecutionStrategy(new AsyncExecutionStrategy(handler)).build();
        ExecutionInput input = ExecutionInput.newExecutionInput(FIELD_ERROR_QUERY).build();

        ExecutionResult result = graphQL.execute(input);

        assertThat(captured.get()).satisfies(parameters -> {
            assertThat(parameters.getException()).isSameAs(failure);
            assertThat(parameters.getFieldDefinition()).isSameAs(graphQL.getGraphQLSchema().getQueryType().getFieldDefinition("field"));
            assertThat(parameters.getField().getName()).isEqualTo("field");
            assertThat(parameters.getPath().toList()).containsExactly("alias");
        });
        assertSiblingData(result);
        assertThat(result.getErrors()).singleElement().satisfies(error -> {
            assertThat(error.getLocations()).containsExactly(new SourceLocation(1, 3));
            assertThat(error.getMessage()).contains(failure.getMessage());
        });
    }

    @Test
    public void fieldCompletionInstrumentationSeesFetcherErrorsFromTheExecution() {
        UnsupportedOperationException failure = new UnsupportedOperationException("This is the exception you are looking for");
        FetchedValueInstrumentation instrumentation = new FetchedValueInstrumentation();
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring().type("Query", type -> type.dataFetcher("field", environment -> {
            throw failure;
        })).build();
        GraphQL graphQL = ContractSchema.graphQLBuilder(DOCUMENTS.text("field-completion-instrumentation-sees-fetcher-errors-from-the-execution-schema"), wiring).instrumentation(instrumentation).build();
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("field-completion-instrumentation-sees-fetcher-errors-from-the-execution-query")).build();

        ExecutionResult result = graphQL.execute(input);

        assertThat(result.<Object>getData()).isEqualTo(singletonMap("alias", null));
        assertThat(instrumentation.getFetched().getErrors()).singleElement()
                .isInstanceOfSatisfying(ExceptionWhileDataFetching.class, error ->
                        assertThat(error.getException()).isSameAs(failure));
        assertThat(result.getErrors()).containsExactlyElementsOf(instrumentation.getFetched().getErrors());
    }

    @Test
    public void errorsKeepAliasAndListIndexPathsFromDifferentCompletionStages() {
        String sdl = DOCUMENTS.text("errors-keep-alias-and-list-index-paths-from-different-completion-stages-schema");
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring()
                .type("Query", type -> type.dataFetcher("f1", environment -> { throw new IllegalStateException("error"); })
                        .dataFetcher("f2", environment -> List.of(false, true, false))
                        .dataFetcher("f3", environment -> "This is not a float")
                        .dataFetcher("f4", environment -> "Some Value"))
                .type("Test", type -> type.dataFetcher("sub1", environment -> "staticValue")
                        .dataFetcher("sub2", environment -> {
                            if (environment.<Boolean>getSource()) {
                                throw new IllegalStateException("error");
                            }
                            return "no error";
                        }))
                .type("NonNullType", type -> type.dataFetcher("nonNullField", environment -> null)).build();
        GraphQL graphQL = ContractSchema.graphQL(sdl, wiring);
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("errors-keep-alias-and-list-index-paths-from-different-completion-stages-query")).build();

        ExecutionResult result = graphQL.execute(input);

        assertThat(result.getErrors()).satisfiesExactly(
                error -> assertClassAndPath(error, ExceptionWhileDataFetching.class, List.of("f1")),
                error -> assertClassAndPath(error, ExceptionWhileDataFetching.class, List.of("f2", 1, "sub2")),
                error -> assertClassAndPath(error, SerializationError.class, List.of("aliasedF3")),
                error -> assertClassAndPath(error, NonNullableFieldWasNullError.class, List.of("f4", "nonNullField")));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("responsePathCases")
    public void responsePathsPreserveFieldNamesAndListIndices(
            String scenario, String operation, List<Object> segments, String formatted, int level) {
        GraphQL graphQL = responsePathGraphQL(new RootResultPathCapture());
        ExecutionInput input = responsePathInput(operation);

        ExecutionResult result = graphQL.execute(input);

        assertThat(result.isDataPresent()).isTrue();
        ResultPath path = singleErrorPath(result, segments);
        assertThat(path.toList()).containsExactlyElementsOf(segments);
        assertThat(path.toString()).isEqualTo(formatted);
        assertThat(path.getLevel()).isEqualTo(level);
        assertThat(ResultPath.parse(formatted).toList()).containsExactlyElementsOf(segments);
    }

    private static Stream<Arguments> responsePathCases() {
        return Stream.of(
                arguments("root field", DOCUMENTS.text("response-path-cases-query"), List.of("A"), "/A", 1),
                arguments("nested field", DOCUMENTS.text("response-path-cases-query-2"), List.of("A", "B"), "/A/B", 2),
                arguments("object in list", DOCUMENTS.text("response-path-cases-query-3"), List.of("A", 1, "B"), "/A[1]/B", 2),
                arguments("list element", DOCUMENTS.text("response-path-cases-query-4"), List.of("A", "B", 1), "/A/B[1]", 2),
                arguments("nested list element", DOCUMENTS.text("response-path-cases-query-5"),
                        List.of("a", "b", 0, "c", 1), "/a/b[0]/c[1]", 3));
    }

    @Test
    public void executionStartsFromAnEmptyRootPath() {
        RootResultPathCapture capture = new RootResultPathCapture();
        GraphQL graphQL = responsePathGraphQL(capture);
        ExecutionInput input = responsePathInput(DOCUMENTS.text("execution-starts-from-an-empty-root-path-query"));

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("node", Map.of("__typename", "PathNode")));
        ResultPath root = capture.getPath();
        assertThat(root).isNotNull();
        assertThat(root.isRootPath()).isTrue();
        assertThat(root.toList()).isEmpty();
        assertThat(root.toString()).isEmpty();
        assertThat(root.getLevel()).isZero();
        assertThat(ResultPath.parse(root.toString()).toList()).isEmpty();
        assertThat(ResultPath.fromList(root.toList())).isEqualTo(root);
        assertThat(replacementFailure(() -> root.replaceSegment(1))).isInstanceOf(AssertException.class);
        assertThat(replacementFailure(() -> root.replaceSegment("x"))).isInstanceOf(AssertException.class);
    }

    private static Throwable replacementFailure(Supplier<ResultPath> replace) {
        try {
            replace.get();
            return null;
        } catch (AssertException failure) {
            return failure;
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("siblingPaths")
    public void actualResponsePathsCanSelectASibling(
            String scenario, String operation, List<Object> errorPath, String name, List<Object> expected) {
        GraphQL graphQL = responsePathGraphQL(new RootResultPathCapture());
        ExecutionInput input = responsePathInput(operation);

        ExecutionResult result = graphQL.execute(input);

        ResultPath actual = singleErrorPath(result, errorPath);
        assertThat(actual.sibling(name).toList()).containsExactlyElementsOf(expected);
    }

    private static Stream<Arguments> siblingPaths() {
        return Stream.of(
                arguments("root field sibling", DOCUMENTS.text("response-path-cases-query"), List.of("A"), "B", List.of("B")),
                arguments("indexed object field sibling", DOCUMENTS.text("response-path-cases-query-3"),
                        List.of("A", 1, "B"), "C", List.of("A", 1, "C")));
    }

    @Test
    public void indexedResponsePathsCanBeTrimmedReplacedAndAppended() {
        RootResultPathCapture capture = new RootResultPathCapture();
        GraphQL graphQL = responsePathGraphQL(capture);
        ExecutionInput input = responsePathInput(DOCUMENTS.text("indexed-response-paths-can-be-trimmed-replaced-and-appended-query"));

        ExecutionResult result = graphQL.execute(input);

        assertThat(result.getErrors()).extracting(GraphQLError::getPath)
                .containsExactly(List.of("A", 1, "B"), List.of("a", "b", 1));
        ResultPath field = ResultPath.fromList(result.getErrors().get(0).getPath());
        ResultPath indexed = ResultPath.fromList(result.getErrors().get(1).getPath());
        ResultPath root = capture.getPath();
        ResultPath trimmed = indexed.getPathWithoutListEnd();
        assertThat(trimmed.toList()).containsExactly("a", "b");
        assertThat(trimmed.getPathWithoutListEnd()).isEqualTo(trimmed);
        assertThat(indexed.replaceSegment(0).toList()).containsExactly("a", "b", 0);
        assertThat(indexed.replaceSegment("x").toList()).containsExactly("a", "b", "x");
        assertThat(indexed.replaceSegment(99).toList()).containsExactly("a", "b", 99);
        assertThat(ResultPath.parse(indexed.toString()).replaceSegment("x").toList()).containsExactly("a", "b", "x");
        assertThat(field.append(indexed).toList()).containsExactly("A", 1, "B", "a", "b", 1);
        assertThat(root.append(indexed)).isEqualTo(indexed);
        assertThat(indexed.append(root)).isEqualTo(indexed);
        assertThat(root.append(root)).isEqualTo(root);
    }

    private static ResultPath singleErrorPath(ExecutionResult result, List<Object> segments) {
        assertThat(result.getErrors()).singleElement().extracting(GraphQLError::getPath).isEqualTo(segments);
        return ResultPath.fromList(result.getErrors().get(0).getPath());
    }

    private static GraphQL responsePathGraphQL(RootResultPathCapture capture) {
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring()
                .type("Query", query -> query.dataFetcher("failure", environment -> { throw new IllegalStateException("unavailable"); }))
                .type("PathNode", node -> node.dataFetcher("failure", environment -> {
                    if (environment.<Map<String, Object>>getSource().containsKey("ok")) {
                        return "kept";
                    }
                    throw new IllegalStateException("unavailable");
                })).build();
        String sdl = DOCUMENTS.text("response-path-graph-ql-schema");
        return ContractSchema.graphQLBuilder(sdl, wiring).instrumentation(capture).build();
    }

    private static ExecutionInput responsePathInput(String operation) {
        List<String> leaves = Arrays.asList("kept", null);
        Map<String, Object> node = Map.of("leaves", leaves, "nodes", List.of(Map.of("leaves", leaves)));
        return ExecutionInput.newExecutionInput(operation)
                .root(Map.of("node", node, "nodes", List.of(Map.of("ok", true), Map.of()))).build();
    }

    @Test
    public void failingNonNullFetcherProducesOnlyItsOriginalError() {
        RuntimeWiring wiring = errorHandlingWiring(environment -> {
            throw new IllegalStateException("bang");
        });
        GraphQL graphQL = ContractSchema.graphQL(DOCUMENTS.text("failing-non-null-fetcher-produces-only-its-original-error-schema"), wiring);
        ExecutionInput input = ExecutionInput.newExecutionInput(FIELD_ERROR_QUERY).build();

        ExecutionResult result = graphQL.execute(input);

        assertThat(result.isDataPresent()).isTrue();
        assertThat(result.<Object>getData()).isNull();
        assertThat(result.getErrors()).singleElement()
                .isInstanceOfSatisfying(ExceptionWhileDataFetching.class, error -> {
                    assertThat(error.getMessage()).endsWith("bang");
                    assertThat(error.getPath()).containsExactly("alias");
                });
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("returnedErrorExamples")
    public void dataFetcherResultKeepsCallerSuppliedErrorMetadata(String scenario, List<Object> path) {
        GraphqlErrorBuilder<?> error = GraphqlErrorBuilder.newError().message("bad foo").path(path);
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring().type("Query", query ->
                query.dataFetcher("parent", environment -> DataFetcherResult.newResult()
                        .data(Map.of("child", Map.of("foo", "present"))).error(error.build()).build())).build();
        GraphQL graphQL = ContractSchema.graphQL(DOCUMENTS.text("data-fetcher-result-keeps-caller-supplied-error-metadata-schema"), wiring);
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("data-fetcher-result-keeps-caller-supplied-error-metadata-query")).build();

        ExecutionResult result = graphQL.execute(input);

        assertThat(result.<Object>getData()).isEqualTo(Map.of("parent", Map.of("child", Map.of("foo", "present"))));
        assertThat(result.getErrors()).singleElement().satisfies(returned -> {
            assertThat(returned.getMessage()).isEqualTo("bad foo");
            assertThat(returned.getLocations()).isEmpty();
            assertThat(returned.getPath()).isEqualTo(path);
        });
    }

    @ParameterizedTest(name = "[{index}] type={0}, error={2}")
    @MethodSource("invalidOutputs")
    public void outputCompletionErrorsUseTheResponseAlias(String outputType, Object value,
                                                           Class<? extends GraphQLError> expectedError) {
        GraphQL graphQL = ContractSchema.graphQL(
                DOCUMENTS.text("output-completion-errors-use-the-response-alias-schema") + outputType + DOCUMENTS.text("output-completion-errors-use-the-response-alias-schema-2"),
                errorHandlingWiring(environment -> value));
        ExecutionInput input = ExecutionInput.newExecutionInput(FIELD_ERROR_QUERY).build();

        ExecutionResult result = graphQL.execute(input);

        assertSiblingData(result);
        assertThat(result.getErrors()).singleElement()
                .isInstanceOfSatisfying(expectedError, error -> assertThat(error.getPath()).containsExactly("alias"));
    }

    @ParameterizedTest(name = "[{index}] error={1}, operation={0}")
    @MethodSource("requestErrors")
    public void requestErrorOmitsDataAndPreventsFetching(String operation, ErrorType classification) {
        AtomicInteger fetches = new AtomicInteger();
        GraphQL graphQL = ContractSchema.graphQL(ERROR_HANDLING_SCHEMA, errorHandlingWiring(environment -> fetches.incrementAndGet()));
        ExecutionInput input = ExecutionInput.newExecutionInput(operation).build();

        ExecutionResult result = graphQL.execute(input);

        assertThat(fetches).hasValue(0);
        assertRequestError(result);
        assertThat(result.toSpecification()).doesNotContainKey("data");
        assertThat(result.toSpecification()).containsKey("errors");
        assertThat(result.getErrors()).singleElement().extracting(GraphQLError::getErrorType).isEqualTo(classification);
    }

    @Test
    public void executionCollectsErrorsFromCoercionFetchingAndListCompletion() {
        String sdl = DOCUMENTS.text("execution-collects-errors-from-coercion-fetching-and-list-completion-schema");
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring()
                .type("Query", type -> type.dataFetcher("notAList", environment -> "noAList")
                        .dataFetcher("notAFloat", environment -> "noAFloat"))
                .type("ImproperObject", type -> type.dataFetcher("diceyListCall", environment -> Arrays.asList("x", null)))
                .type("DiceyCall", type -> type.dataFetcher("bang", environment -> {
                    throw new IllegalStateException("dicey call");
                }).dataFetcher("abort", environment -> {
                    throw new AbortExecutionException("abort abort");
                }).dataFetcher("nonNull", environment -> null)).build();
        GraphQL graphQL = ContractSchema.graphQLBuilder(sdl, wiring)
                .instrumentation(new FieldCompletionFailure("diceyListCallAbort", new AbortExecutionException("No lists for you"))).build();
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("execution-collects-errors-from-coercion-fetching-and-list-completion-query")).root(Map.of("notAnProperObject", Map.of("name", "value", "diceyListCallAbort", List.of(Map.of())))).build();

        ExecutionResult result = graphQL.execute(input);

        assertThat(result.getErrors()).satisfiesExactly(
                error -> assertClassAndPath(error, TypeMismatchError.class, List.of("notAList")),
                error -> assertClassAndPath(error, SerializationError.class, List.of("notAFloat")),
                error -> assertNestedFetchFailure(error, "bang", "dicey call"),
                error -> assertNestedFetchFailure(error, "abort", "abort abort"),
                error -> assertClassAndPath(error, NonNullableFieldWasNullError.class, List.of("notAnProperObject", "diceyListCall", 0, "nonNull")),
                error -> assertClassAndPath(error, NonNullableFieldWasNullError.class, List.of("notAnProperObject", "diceyListCall", 1)),
                error -> assertThat(error).isInstanceOf(AbortExecutionException.class));
    }

    // Response extensions

    @ParameterizedTest(name = "{0}")
    @MethodSource("changes")
    public void mergesExtensionsContributedByDataFetchers(String scenario, Map<Object, Object> left, Map<Object, Object> right,
                                                          Map<Object, Object> expected) {
        GraphQL graphQL = extensionsGraphQL(left, right);
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("merges-extensions-contributed-by-data-fetchers-query")).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("left", "left", "right", "right"));
        assertThat(result.getExtensions()).isEqualTo(expected);
        assertThat(result.toSpecification().get("extensions")).isEqualTo(expected);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("extensionBuilderChanges")
    public void executionMergesRepeatedExtensionBuilderChanges(String label, List<Map<Object, Object>> changes,
                                                              Map<Object, Object> expected) {
        ExtensionsBuilder extensions = ExtensionsBuilder.newExtensionsBuilder();
        changes.forEach(extensions::addValues);
        GraphQL graphQL = extensionsGraphQL(Map.of(), Map.of());
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("merges-extensions-contributed-by-data-fetchers-query"))
                .graphQLContext(context -> context.put(ExtensionsBuilder.class, extensions)).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("left", "left", "right", "right"));
        assertThat(result.getExtensions()).isEqualTo(expected);
    }

    @Test
    public void requestCanSupplyAnExtensionsBuilderAndItsMergePolicy() {
        ExtensionsBuilder extensions = ExtensionsBuilder.newExtensionsBuilder((left, right) -> left);
        extensions.addValue("origin", "request");
        GraphQL graphQL = extensionsGraphQL(Map.of("origin", "left"), Map.of("origin", "right"));
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("merges-extensions-contributed-by-data-fetchers-query"))
                .graphQLContext(context -> context.put(ExtensionsBuilder.class, extensions))
                .build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("left", "left", "right", "right"));
        assertThat(result.getExtensions()).isEqualTo(Map.of("origin", "request"));
    }

    @Test
    public void omitsExtensionsWhenFetchersAddNone() {
        GraphQL graphQL = extensionsGraphQL(Map.of(), Map.of());
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("merges-extensions-contributed-by-data-fetchers-query")).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("left", "left", "right", "right"));
        assertThat(result.toSpecification()).doesNotContainKey("extensions");
        assertThat(result.getExtensions()).isNull();
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(booleans = {true, false})
    public void fetchersCanAddExtensionsThroughTheRequestContext(boolean supplyBuilder) {
        DataFetcher<String> fetcher = environment -> {
            ExtensionsBuilder extensions = environment.getGraphQlContext().get(ExtensionsBuilder.class);
            Map<Object, Object> entry = Map.of(environment.getFieldDefinition().getName(),
                    GraphQLTypeUtil.simplePrint(environment.getFieldType()));
            extensions.addValues(Map.of("common", entry)).addValues(entry);
            return "value";
        };
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring().type("Query", query ->
                query.dataFetcher("name", fetcher).dataFetcher("street", fetcher).dataFetcher("id", fetcher)).build();
        GraphQL graphQL = ContractSchema.graphQL(DOCUMENTS.text("fetchers-can-add-extensions-through-the-request-context-schema"), wiring);
        GraphQLContext requestContext = GraphQLContext.newContext().build();
        if (supplyBuilder) {
            requestContext.put(ExtensionsBuilder.class, ExtensionsBuilder.newExtensionsBuilder().addValue("added", "explicitly"));
        }
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("fetchers-can-add-extensions-through-the-request-context-query")).graphQLContext(context -> context.of(requestContext)).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("name", "value", "street", "value", "id", "value"));
        Map<Object, Object> fields = Map.of("name", "String!", "street", "String", "id", "ID!");
        Map<Object, Object> expected = new LinkedHashMap<>(fields);
        expected.put("common", fields);
        if (supplyBuilder) {
            expected.put("added", "explicitly");
        }
        assertThat(result.getExtensions()).isEqualTo(expected);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("specificationShapes")
    public void executionResultSerializesPresentAndAbsentResponseMembers(String scenario, String outputType,
            String operation, DataFetcher<?> fetcher, Map<String, Object> expected, ErrorType errorType) {
        GraphQL graphQL = ContractSchema.graphQL(DOCUMENTS.text("output-completion-errors-use-the-response-alias-schema") + outputType + DOCUMENTS.text("execution-result-serializes-present-and-absent-response-members-schema"),
                RuntimeWiring.newRuntimeWiring().type("Query", query -> query.dataFetcher("field", fetcher)).build());
        ExecutionInput input = ExecutionInput.newExecutionInput(operation).build();

        ExecutionResult result = graphQL.execute(input);

        Map<String, Object> expectedResponse = new LinkedHashMap<>(expected);
        if (errorType != null) {
            assertThat(result.getErrors()).singleElement().satisfies(error -> {
                assertThat(error.getErrorType()).isEqualTo(errorType);
                assertThat(error.toSpecification().get("extensions")).isEqualTo(Map.of("classification", errorType.name()));
            });
            expectedResponse.put("errors", result.getErrors().stream().map(GraphQLError::toSpecification).toList());
        } else {
            assertThat(result.getErrors()).isEmpty();
        }
        assertThat(result.isDataPresent()).isEqualTo(expected.containsKey("data"));
        assertThat(result.<Object>getData()).isEqualTo(expected.get("data"));
        assertThat(result.getExtensions()).isEqualTo(expected.get("extensions"));
        assertThat(result.toSpecification()).isEqualTo(expectedResponse);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("errorExtensions")
    public void transfersExtensionsFromAnExceptionThrownByTheFetcher(
            String scenario, RuntimeException exception, Map<String, Object> expected) {
        GraphQL graphQL = ContractSchema.graphQL(ERROR_HANDLING_SCHEMA, errorHandlingWiring(environment -> {
            throw exception;
        }));
        ExecutionInput input = ExecutionInput.newExecutionInput(FIELD_ERROR_QUERY).build();

        ExecutionResult result = graphQL.execute(input);

        assertThat(result.getErrors()).singleElement().isInstanceOfSatisfying(ExceptionWhileDataFetching.class, error -> {
            assertThat(error.getException()).isSameAs(exception);
            assertThat(error.getExtensions()).isEqualTo(expected);
        });
        assertSiblingData(result);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("serializedErrors")
    public void serializesGraphQLErrorContributionsFromDataFetchers(
            String scenario, GraphQLError contribution, Map<String, Object> expected) {
        GraphQL graphQL = ContractSchema.graphQL(ERROR_HANDLING_SCHEMA,
                errorHandlingWiring(environment -> DataFetcherResult.newResult().error(contribution).build()));
        ExecutionInput input = ExecutionInput.newExecutionInput(FIELD_ERROR_QUERY).build();

        ExecutionResult result = graphQL.execute(input);

        assertSiblingData(result);
        assertThat(result.getErrors()).containsExactly(contribution);
        assertThat(result.toSpecification().get("errors")).isEqualTo(List.of(expected));
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"fetcher environment", "no fetcher environment"})
    public void buildsAndReturnsAnErrorFromADataFetcher(String scenario) {
        boolean withEnvironment = scenario.equals("fetcher environment");
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring()
                .type("Query", query -> query.dataFetcher("field", environment -> {
                    GraphqlErrorBuilder<?> error = withEnvironment
                            ? GraphqlErrorBuilder.newError(environment) : GraphqlErrorBuilder.newError();
                    return error.message("Things are having %s", environment.<String>getArgument("arg")).toResult();
                })).build();
        GraphQL graphQL = ContractSchema.graphQL(DOCUMENTS.text("builds-and-returns-an-error-from-a-data-fetcher-schema"), wiring);
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("builds-and-returns-an-error-from-a-data-fetcher-query")).build();

        ExecutionResult result = graphQL.execute(input);

        assertThat(result.<Object>getData()).isEqualTo(singletonMap("field", null));
        assertThat(result.getErrors()).singleElement().satisfies(error -> {
            assertThat(error.getMessage()).isEqualTo("Things are having problems");
            assertThat(error.getExtensions()).isNull();
            assertThat(error.getErrorType()).isEqualTo(ErrorType.DataFetchingException);
            assertThat(error.getPath()).isEqualTo(withEnvironment ? List.of("field") : null);
            if (withEnvironment) {
                assertThat(error.getLocations()).containsExactly(new SourceLocation(1, 3));
            }
        });
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("engineErrorCases")
    public void repeatedRequestsProduceEqualErrorsWithStableHashes(
            String scenario, String operation, String differentOperation, Class<? extends GraphQLError> errorClass) {
        GraphQL graphQL = ContractSchema.graphQL(ERROR_HANDLING_SCHEMA, errorHandlingWiring(environment -> {
            throw new IllegalStateException("unavailable");
        }));
        ExecutionInput input = ExecutionInput.newExecutionInput(operation).locale(Locale.ENGLISH).build();
        ExecutionInput differentInput = ExecutionInput.newExecutionInput(differentOperation).locale(Locale.ENGLISH).build();

        ExecutionResult first = graphQL.execute(input);
        ExecutionResult repeated = graphQL.execute(input);
        ExecutionResult different = graphQL.execute(differentInput);

        assertThat(first.getErrors()).singleElement().isInstanceOf(errorClass);
        assertThat(repeated.getErrors()).singleElement().isInstanceOf(errorClass);
        assertThat(different.getErrors()).singleElement().isInstanceOf(errorClass);
        GraphQLError error = first.getErrors().get(0);
        GraphQLError sameError = repeated.getErrors().get(0);
        GraphQLError otherError = different.getErrors().get(0);
        assertThat(error).isNotSameAs(sameError).isEqualTo(sameError).hasSameHashCodeAs(sameError);
        assertThat(sameError).isEqualTo(error);
        assertThat(otherError).isNotEqualTo(error);
        assertThat(otherError.hashCode()).isNotEqualTo(error.hashCode());
    }

    private static Stream<Arguments> engineErrorCases() {
        return Stream.of(
                arguments("syntax", DOCUMENTS.text("engine-error-cases-query"), DOCUMENTS.text("engine-error-cases-query-2"), InvalidSyntaxError.class),
                arguments("validation", DOCUMENTS.text("engine-error-cases-query-3"), DOCUMENTS.text("engine-error-cases-query-4"), ValidationError.class),
                arguments("fetching", FIELD_ERROR_QUERY, DOCUMENTS.text("engine-error-cases-query-5"), ExceptionWhileDataFetching.class));
    }

    @Test
    public void builderExposesTheMessageAndCoordinatesOfAnErrorFromAField() {
        AtomicReference<GraphqlErrorBuilder<?>> observed = new AtomicReference<>();
        GraphQL graphQL = ContractSchema.graphQL(ERROR_HANDLING_SCHEMA, errorHandlingWiring(environment -> {
            GraphqlErrorBuilder<?> builder = GraphqlErrorBuilder.newError(environment).message("Could not find %s", "record");
            observed.set(builder);
            return DataFetcherResult.newResult().error(builder.build()).build();
        }));
        ExecutionInput input = ExecutionInput.newExecutionInput(FIELD_ERROR_QUERY).build();

        ExecutionResult result = graphQL.execute(input);

        assertSiblingData(result);
        GraphqlErrorBuilder<?> builder = observed.get();
        assertThat(builder.getMessage()).isEqualTo("Could not find record");
        assertThat(builder.getErrorType()).isEqualTo(ErrorType.DataFetchingException);
        assertThat(builder.getPath()).containsExactly("alias");
        assertThat(builder.getLocations()).containsExactly(new SourceLocation(1, 3));
        assertThat(result.getErrors()).singleElement().satisfies(error -> {
            assertThat(error.getMessage()).isEqualTo(builder.getMessage());
            assertThat(error.getErrorType()).isEqualTo(builder.getErrorType());
            assertThat(error.getPath()).isEqualTo(builder.getPath());
            assertThat(error.getLocations()).isEqualTo(builder.getLocations());
        });
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("errorFormattingCases")
    public void fetcherErrorFormattingPreservesTheMessageWithoutSubstitutions(
            String scenario, Object[] arguments, String expectedMessage) {
        GraphQL graphQL = ContractSchema.graphQL(ERROR_HANDLING_SCHEMA, errorHandlingWiring(environment ->
                GraphqlErrorBuilder.newError(environment).message("This has %s in it", arguments).toResult()));
        ExecutionInput input = ExecutionInput.newExecutionInput(FIELD_ERROR_QUERY).build();

        ExecutionResult result = graphQL.execute(input);

        assertSiblingData(result);
        assertThat(result.getErrors()).singleElement().satisfies(error -> {
            assertThat(error.getMessage()).isEqualTo(expectedMessage);
            assertThat(error.getErrorType()).isEqualTo(ErrorType.DataFetchingException);
        });
    }

    private static Stream<Arguments> errorFormattingCases() {
        return Stream.of(
                arguments("no substitution arguments", new Object[0], "This has %s in it"),
                arguments("null substitution arguments", null, "This has %s in it"),
                arguments("explicit substitution argument", new Object[]{"data"}, "This has data in it"));
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(booleans = {false, true})
    public void nullErrorMessagesFailTheFieldAndKeepTheSibling(boolean supplyFormatArguments) {
        Object[] arguments = supplyFormatArguments ? new Object[]{"a", "b"} : new Object[0];
        GraphQL graphQL = ContractSchema.graphQL(ERROR_HANDLING_SCHEMA, errorHandlingWiring(environment ->
                GraphqlErrorBuilder.newError(environment).message(null, arguments).toResult()));
        ExecutionInput input = ExecutionInput.newExecutionInput(FIELD_ERROR_QUERY).build();

        ExecutionResult result = graphQL.execute(input);

        assertSiblingData(result);
        assertThat(result.getErrors()).singleElement().isInstanceOfSatisfying(ExceptionWhileDataFetching.class, error -> {
            assertThat(error.getPath()).containsExactly("alias");
            assertThat(error.getException()).isInstanceOf(AssertException.class);
        });
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(booleans = {false, true})
    public void contributedErrorsCanOmitPathLocationsAndExtensions(boolean includeExtensions) {
        Map<String, Object> extensions = includeExtensions ? Map.of("x", "y") : null;
        GraphQL graphQL = ContractSchema.graphQL(ERROR_HANDLING_SCHEMA, errorHandlingWiring(environment ->
                DataFetcherResult.newResult().error(GraphQLError.newError().message("msg").locations(null)
                        .extensions(extensions).path((List<Object>) null).build()).build()));
        ExecutionInput input = ExecutionInput.newExecutionInput(FIELD_ERROR_QUERY).build();

        ExecutionResult result = graphQL.execute(input);

        assertSiblingData(result);
        assertThat(result.getErrors()).singleElement().satisfies(error -> {
            assertThat(error.getMessage()).isEqualTo("msg");
            assertThat(error.getPath()).isNull();
            assertThat(error.getLocations()).isNull();
            assertThat(error.getExtensions()).isEqualTo(extensions);
        });
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("contributedErrorPairs")
    public void contributedErrorEqualityAccountsForAllResponseMetadata(
            String scenario, Consumer<GraphQLError.Builder<?>> first, Consumer<GraphQLError.Builder<?>> second, boolean equal) {
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring()
                .type("Query", query -> query.dataFetcher("one", environment -> errorContribution(first))
                        .dataFetcher("two", environment -> errorContribution(second))).build();
        GraphQL graphQL = ContractSchema.graphQL(DOCUMENTS.text("contributed-error-equality-accounts-for-all-response-metadata-schema"), wiring);
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("contributed-error-equality-accounts-for-all-response-metadata-query")).build();

        ExecutionResult result = graphQL.execute(input);

        assertThat(result.<Map<String, Object>>getData()).containsOnlyKeys("one", "two")
                .containsEntry("one", null).containsEntry("two", null);
        assertThat(result.getErrors()).hasSize(2);
        GraphQLError left = result.getErrors().get(0);
        GraphQLError right = result.getErrors().get(1);
        assertThat(left).isNotSameAs(right);
        assertThat(left.equals(right)).isEqualTo(equal);
        assertThat(right.equals(left)).isEqualTo(equal);
        assertThat(left.hashCode() == right.hashCode()).isEqualTo(equal);
    }

    private static DataFetcherResult<Object> errorContribution(Consumer<GraphQLError.Builder<?>> customize) {
        GraphQLError.Builder<?> builder = GraphQLError.newError().message("msg");
        customize.accept(builder);
        return DataFetcherResult.newResult().error(builder.build()).build();
    }

    private static Stream<Arguments> contributedErrorPairs() {
        Consumer<GraphQLError.Builder<?>> basic = builder -> { };
        Consumer<GraphQLError.Builder<?>> location = builder -> builder.location(new SourceLocation(1, 2));
        Consumer<GraphQLError.Builder<?>> type = builder -> builder.errorType(ErrorType.InvalidSyntax);
        Consumer<GraphQLError.Builder<?>> path = builder -> builder.path(List.of("items", 1, "item"));
        Consumer<GraphQLError.Builder<?>> extensions = builder -> builder.extensions(Map.of("aBoolean", true, "aString", "foo"));
        return Stream.of(
                arguments("matching message", basic, basic, true),
                arguments("matching locations", location, location, true),
                arguments("matching classification", type, type, true),
                arguments("matching path", path, path, true),
                arguments("matching extensions", extensions, extensions, true),
                arguments("different messages", basic, (Consumer<GraphQLError.Builder<?>>) b -> b.message("different msg"), false),
                arguments("different locations", location, (Consumer<GraphQLError.Builder<?>>) b -> b.location(new SourceLocation(3, 4)), false),
                arguments("different classifications", type, basic, false),
                arguments("different paths", path, (Consumer<GraphQLError.Builder<?>>) b -> b.path(List.of("items")), false),
                arguments("different extensions", extensions, (Consumer<GraphQLError.Builder<?>>) b -> b.extensions(Map.of("aString", "foo")), false));
    }

    @Test
    public void executionResponseRoundTripsErrorsDataAndExtensions() {
        GraphQL graphQL = ContractSchema.graphQL(ERROR_HANDLING_SCHEMA, errorHandlingWiring(environment -> {
            GraphQLError error = GraphqlErrorBuilder.newError(environment).message("field unavailable")
                    .extensions(Map.of("attr1", "a1", "attr2", "a2", "classification", "CLASSIFICATION-X")).build();
            return DataFetcherResult.newResult().error(error).error(fetcherError("field warning"))
                    .extensions(Map.of("trace", "set")).build();
        }));
        ExecutionInput input = ExecutionInput.newExecutionInput(FIELD_ERROR_QUERY).build();

        ExecutionResult response = graphQL.execute(input);

        assertSiblingData(response);
        Map<String, Object> specification = response.toSpecification();
        assertThat(specification.get("errors")).asInstanceOf(LIST).hasSize(2).first().asInstanceOf(MAP)
                .extractingByKey("locations", LIST).singleElement().asInstanceOf(MAP)
                .satisfies(location -> assertThat(location.keySet()).containsExactly("line", "column"));
        ExecutionResult roundTrip = ExecutionResult.fromSpecification(specification);
        assertSiblingData(roundTrip);
        assertThat(roundTrip.getExtensions()).containsExactlyEntriesOf(Map.of("trace", "set"));
        assertThat(roundTrip.getErrors()).extracting(GraphQLError::getMessage).containsExactly("field unavailable", "field warning");
        assertThat(roundTrip.getErrors()).first().satisfies(error -> {
            assertThat(error.getLocations()).containsExactly(new SourceLocation(1, 3));
            assertThat(error.getPath()).containsExactly("alias");
            assertThat(error.getErrorType().toString()).isEqualTo("CLASSIFICATION-X");
            assertThat(error.getExtensions()).containsExactlyInAnyOrderEntriesOf(
                    Map.of("attr1", "a1", "attr2", "a2", "classification", "CLASSIFICATION-X"));
        });
        String message = roundTrip.getErrors().get(0).getMessage();
        GraphQLError sparseError = GraphQLError.fromSpecification(Map.of("message", message));
        assertThat(sparseError.getMessage()).isEqualTo("field unavailable");
        assertThat(sparseError.getErrorType()).isEqualTo(ErrorType.DataFetchingException);
        assertThat(sparseError.getLocations()).isEmpty();
        assertThat(sparseError.getPath()).isNull();
        assertThat(sparseError.getExtensions()).isNull();
        List<Map<String, String>> sparseErrors = roundTrip.getErrors().stream()
                .map(error -> Map.of("message", error.getMessage())).toList();
        ExecutionResult sparse = ExecutionResult.fromSpecification(Map.of("errors", sparseErrors));
        assertRequestError(sparse);
        assertThat(sparse.getErrors()).extracting(GraphQLError::getMessage).containsExactly("field unavailable", "field warning");
        assertThat(sparse.getErrors().get(0)).isEqualTo(sparseError);
        assertThat(sparse.getErrors()).allSatisfy(error -> {
            assertThat(error.getErrorType()).isEqualTo(ErrorType.DataFetchingException);
            assertThat(error.getLocations()).isEmpty();
            assertThat(error.getPath()).isNull();
            assertThat(error.getExtensions()).isNull();
        });
    }

    @Test
    public void responseRoundTripPreservesDataWithOrWithoutExtensions() {
        GraphQL graphQL = responseWithExtensions();
        ExecutionInput dataInput = ExecutionInput.newExecutionInput(DOCUMENTS.text("response-round-trip-preserves-data-with-or-without-extensions-query")).build();
        ExecutionInput extensionInput = ExecutionInput.newExecutionInput(FIELD_ERROR_QUERY).build();

        ExecutionResult dataResponse = graphQL.execute(dataInput);
        ExecutionResult extendedResponse = graphQL.execute(extensionInput);

        ExecutionResult dataOnly = ExecutionResult.fromSpecification(dataResponse.toSpecification());
        ExecutionResult extended = ExecutionResult.fromSpecification(extendedResponse.toSpecification());
        assertSuccessfulData(dataOnly, Map.of("sibling", "kept"));
        assertThat(dataOnly.getExtensions()).isNull();
        assertSuccessfulData(extended, Map.of("alias", "data", "sibling", "kept"));
        assertThat(extended.getExtensions()).containsExactlyEntriesOf(Map.of("x", "old"));
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(booleans = {false, true})
    public void instrumentationCanReplaceOrAppendErrorsOnARequestFailure(boolean append) {
        GraphQLError added = new InvalidSyntaxError(new SourceLocation(2, 3), "added error");
        TransformOperationResult instrumentation = new TransformOperationResult(original -> {
            ExecutionResult.Builder<?> builder = ExecutionResult.newExecutionResult().from(original);
            return append ? builder.addErrors(List.of(added)).build() : builder.errors(original.getErrors()).build();
        });
        GraphQL graphQL = ContractSchema.graphQLBuilder(ERROR_HANDLING_SCHEMA, errorHandlingWiring(environment -> "unused"))
                .instrumentation(instrumentation).build();
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("engine-error-cases-query")).build();

        ExecutionResult result = graphQL.execute(input);

        assertRequestError(result);
        ExecutionResult original = instrumentation.getOriginal();
        assertThat(original.getErrors()).singleElement().isInstanceOf(InvalidSyntaxError.class);
        GraphQLError first = original.getErrors().get(0);
        assertThat(result.getErrors()).containsExactlyElementsOf(append ? List.of(first, added) : List.of(first));
        assertThat(result.toSpecification()).containsOnlyKeys("errors");
        assertThat(result.toSpecification().get("errors")).isEqualTo(result.getErrors().stream().map(GraphQLError::toSpecification).toList());
    }

    @Test
    public void instrumentationCanAddDataAndKeepTheActualRequestError() {
        Map<String, Object> data = Map.of("field", "fallback");
        TransformOperationResult instrumentation = new TransformOperationResult(original ->
                ExecutionResult.newExecutionResult().from(original).data(data).build());
        GraphQL graphQL = ContractSchema.graphQLBuilder(ERROR_HANDLING_SCHEMA, errorHandlingWiring(environment -> "unused"))
                .instrumentation(instrumentation).build();
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("engine-error-cases-query")).build();

        ExecutionResult result = graphQL.execute(input);

        assertThat(result.isDataPresent()).isTrue();
        assertThat(result.<Object>getData()).isEqualTo(data);
        assertThat(result.getErrors()).containsExactlyElementsOf(instrumentation.getOriginal().getErrors()).hasSize(1);
        assertThat(result.toSpecification()).containsKeys("data", "errors");
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(booleans = {false, true})
    public void instrumentationCanSetOrAppendResponseExtensions(boolean append) {
        Map<Object, Object> newExtensions = Map.of("trace", "new");
        TransformOperationResult instrumentation = new TransformOperationResult(original -> {
            ExecutionResult.Builder<?> builder = ExecutionResult.newExecutionResult().from(original);
            return append
                    ? builder.extensions(new LinkedHashMap<>(original.getExtensions())).addExtension("trace", "new").build()
                    : builder.extensions(newExtensions).build();
        });
        GraphQL graphQL = responseWithExtensions().transform(builder -> builder.instrumentation(instrumentation));
        ExecutionInput input = ExecutionInput.newExecutionInput(FIELD_ERROR_QUERY).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("alias", "data", "sibling", "kept"));
        assertThat(instrumentation.getOriginal().getExtensions()).containsExactlyEntriesOf(Map.of("x", "old"));
        assertThat(result.getExtensions()).containsExactlyInAnyOrderEntriesOf(
                append ? Map.of("x", "old", "trace", "new") : newExtensions);
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(booleans = {false, true})
    public void instrumentationCanRebuildAndTransformAResponse(boolean transform) {
        GraphQLError added = new InvalidSyntaxError(new SourceLocation(2, 3), "added error");
        TransformOperationResult instrumentation = new TransformOperationResult(original -> {
            ExecutionResult rebuilt = ExecutionResult.newExecutionResult().data(original.getData())
                    .addError(added).addExtension("x", "y").build();
            return transform ? rebuilt.transform(builder -> builder.addExtension("foo", "bar")) : rebuilt;
        });
        GraphQL graphQL = responseWithExtensions().transform(builder -> builder.instrumentation(instrumentation));
        ExecutionInput input = ExecutionInput.newExecutionInput(FIELD_ERROR_QUERY).build();

        ExecutionResult result = graphQL.execute(input);

        assertThat(result.<Object>getData()).isEqualTo(Map.of("alias", "data", "sibling", "kept"));
        assertThat(result.getErrors()).containsExactly(added);
        assertThat(result.getExtensions()).containsExactlyInAnyOrderEntriesOf(
                transform ? Map.of("x", "y", "foo", "bar") : Map.of("x", "y"));
    }

    @Test
    public void extensionsBuilderCanReplaceExtensionsOnTheLiveResponse() {
        TransformOperationResult instrumentation = new TransformOperationResult(original ->
                ExtensionsBuilder.newExtensionsBuilder().addValue("x", "24")
                        .addValues(Map.of("y", "25", "z", "26")).addValue("x", "overwrite").setExtensions(original));
        GraphQL graphQL = responseWithExtensions().transform(builder -> builder.instrumentation(instrumentation));
        ExecutionInput input = ExecutionInput.newExecutionInput(FIELD_ERROR_QUERY).build();
        ExecutionInput noExtensions = ExecutionInput.newExecutionInput(DOCUMENTS.text("response-round-trip-preserves-data-with-or-without-extensions-query")).build();

        ExecutionResult replaced = graphQL.execute(input);
        ExecutionResult added = graphQL.execute(noExtensions);

        assertSuccessfulData(replaced, Map.of("alias", "data", "sibling", "kept"));
        assertSuccessfulData(added, Map.of("sibling", "kept"));
        assertThat(replaced.getExtensions()).containsExactlyInAnyOrderEntriesOf(Map.of("x", "overwrite", "y", "25", "z", "26"));
        assertThat(added.getExtensions()).isEqualTo(replaced.getExtensions());
    }

    private static GraphQL responseWithExtensions() {
        return ContractSchema.graphQL(ERROR_HANDLING_SCHEMA, errorHandlingWiring(environment ->
                DataFetcherResult.newResult("data").extensions(Map.of("x", "old")).build()));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("fetcherResultBuilders")
    public void fetcherResultBuildersDeliverDataErrorsAndLocalContext(
            String scenario, Supplier<DataFetcherResult<Object>> supplied) {
        GraphQL graphQL = fetcherResultGraphQL(environment -> supplied.get());
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("fetcher-result-builders-deliver-data-errors-and-local-context-query")).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulPayload(result, "hello", "world");
        assertThat(result.getErrors()).extracting(GraphQLError::getMessage).containsExactly("first", "second");
    }

    private static Stream<Arguments> fetcherResultBuilders() {
        return Stream.of(
                arguments("untyped builder", (Supplier<?>) () -> DataFetcherResult.newResult().data("hello")
                        .error(fetcherError("first")).errors(List.of(fetcherError("second"))).localContext("world").build()),
                arguments("typed builder", (Supplier<?>) () -> DataFetcherResult.<Object>newResult("hello")
                        .error(fetcherError("first")).errors(List.of(fetcherError("second"))).localContext("world").build()),
                arguments("overridden data", (Supplier<?>) () -> DataFetcherResult.<Object>newResult("old").data("hello")
                        .error(fetcherError("first")).errors(List.of(fetcherError("second"))).localContext("world").build()));
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(booleans = {false, true})
    public void fetcherCanInspectAndClearErrorsBeforeReturningItsResult(boolean clear) {
        List<Boolean> observed = new ArrayList<>();
        GraphQL graphQL = fetcherResultGraphQL(environment -> {
            DataFetcherResult.Builder<Object> builder = DataFetcherResult.newResult("hello");
            observed.add(builder.hasErrors());
            builder.errors(List.of(fetcherError("first"), fetcherError("second")));
            observed.add(builder.hasErrors());
            if (clear) {
                builder.clearErrors();
            }
            observed.add(builder.hasErrors());
            DataFetcherResult<Object> result = builder.build();
            observed.add(result.hasErrors());
            return result;
        });
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("fetcher-result-builders-deliver-data-errors-and-local-context-query")).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulPayload(result, "hello", null);
        assertThat(observed).containsExactly(false, true, !clear, !clear);
        assertThat(result.getErrors()).extracting(GraphQLError::getMessage)
                .containsExactlyElementsOf(clear ? List.of() : List.of("first", "second"));
    }

    @Test
    public void mappingFetcherDataPreservesErrorsContextAndExtensions() {
        GraphQL graphQL = fetcherResultGraphQL(environment -> initialFetcherResult().map(String::length));
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("fetcher-result-builders-deliver-data-errors-and-local-context-query")).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulPayload(result, 5, "world");
        assertThat(result.getErrors()).extracting(GraphQLError::getMessage).containsExactly("first");
        assertThat(result.getExtensions()).containsExactlyEntriesOf(Map.of("x", "y"));
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(booleans = {false, true})
    public void transformingAFetcherResultCanAddErrorsAndReplaceExtensions(boolean replaceExtensions) {
        GraphQL graphQL = fetcherResultGraphQL(environment -> {
            DataFetcherResult<String> withError = initialFetcherResult().transform(builder -> builder.error(fetcherError("second")));
            return replaceExtensions ? withError.transform(builder -> builder.extensions(Map.of("a", "b"))) : withError;
        });
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("fetcher-result-builders-deliver-data-errors-and-local-context-query")).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulPayload(result, "hello", "world");
        assertThat(result.getErrors()).extracting(GraphQLError::getMessage).containsExactly("first", "second");
        assertThat(result.getExtensions()).containsExactlyEntriesOf(replaceExtensions ? Map.of("a", "b") : Map.of("x", "y"));
    }

    private static DataFetcherResult<String> initialFetcherResult() {
        return DataFetcherResult.newResult("hello").error(fetcherError("first"))
                .localContext("world").extensions(Map.of("x", "y")).build();
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("fetcherResultPairs")
    public void returnedFetcherResultsUseDataErrorsContextAndExtensionsForEquality(
            String scenario, DataFetcherResult<Object> first, DataFetcherResult<Object> second, boolean equal) {
        GraphQL graphQL = fetcherResultGraphQL(environment -> environment.<DataFetcherResult<Object>>getRoot());
        ExecutionInput leftInput = ExecutionInput.newExecutionInput(DOCUMENTS.text("fetcher-result-builders-deliver-data-errors-and-local-context-query")).root(first).build();
        ExecutionInput rightInput = ExecutionInput.newExecutionInput(DOCUMENTS.text("fetcher-result-builders-deliver-data-errors-and-local-context-query")).root(second).build();

        ExecutionResult left = graphQL.execute(leftInput);
        ExecutionResult right = graphQL.execute(rightInput);

        assertReturnedFetcherResult(left, first);
        assertReturnedFetcherResult(right, second);
        assertThat(first).isNotSameAs(second);
        assertThat(first.equals(second)).isEqualTo(equal);
        assertThat(second.equals(first)).isEqualTo(equal);
        assertThat(first.hashCode() == second.hashCode()).isEqualTo(equal);
    }

    private static void assertReturnedFetcherResult(ExecutionResult result, DataFetcherResult<Object> value) {
        assertSuccessfulPayload(result, value.getData(), value.getLocalContext());
        assertThat(result.getErrors()).containsExactlyElementsOf(value.getErrors());
        assertThat(result.getExtensions()).isEqualTo(value.getExtensions());
    }

    private static void assertSuccessfulPayload(ExecutionResult result, Object data, Object localContext) {
        assertThat(result.isDataPresent()).isTrue();
        if (data == null) {
            assertThat(result.<Object>getData()).isEqualTo(singletonMap("value", null));
            return;
        }
        Map<String, Object> projected = new LinkedHashMap<>();
        projected.put("data", data.toString());
        projected.put("context", localContext == null ? null : localContext.toString());
        assertThat(result.<Object>getData()).isEqualTo(Map.of("value", projected));
    }

    private static GraphQL fetcherResultGraphQL(DataFetcher<?> fetcher) {
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring()
                .type("Query", query -> query.dataFetcher("value", fetcher))
                .type("Payload", payload -> payload.dataFetcher("data", environment -> environment.getSource().toString())
                        .dataFetcher("context", environment -> {
                            Object context = environment.getLocalContext();
                            return context == null ? null : context.toString();
                        })).build();
        return ContractSchema.graphQL(DOCUMENTS.text("fetcher-result-graph-ql-schema"), wiring);
    }

    private static Stream<Arguments> fetcherResultPairs() {
        return Stream.concat(matchingFetcherResults(), differentFetcherResults());
    }

    private static Stream<Arguments> matchingFetcherResults() {
        return Stream.of(
                matchingResults("matching string data", "A string", null, null, null),
                matchingResults("matching number data", 5, null, null, null),
                matchingResults("matching list data", List.of("a", "b"), null, null, null),
                matchingResults("matching errors", null, "An error", null, null),
                matchingResults("matching data and errors", "A value", "An error", null, null),
                matchingResults("matching local context", "A value", null, 5, null),
                matchingResults("matching data errors and context", "A value", "An error", 5, null),
                matchingResults("matching extensions", "A value", null, null, "value"),
                matchingResults("matching data errors context and extensions", "A value", "An error", 5, "value"));
    }

    private static Arguments matchingResults(String scenario, Object data, String error, Integer context, String extension) {
        return arguments(scenario, fetcherResult(data, error, context, extension), fetcherResult(data, error, context, extension), true);
    }

    private static Stream<Arguments> differentFetcherResults() {
        return Stream.of(
                arguments("different string data", fetcherResult("A string", null, null, null),
                        fetcherResult("A different string", null, null, null), false),
                arguments("different number and string data", fetcherResult(5, null, null, null),
                        fetcherResult("not 5", null, null, null), false),
                arguments("different list data", fetcherResult(List.of("a", "b"), null, null, null),
                        fetcherResult(List.of("a", "c"), null, null, null), false),
                arguments("different errors", fetcherResult(null, "An error", null, null),
                        fetcherResult(null, "A different error", null, null), false),
                arguments("different errors with matching data", fetcherResult("A value", "An error", null, null),
                        fetcherResult("A value", "A different value", null, null), false),
                arguments("different local context", fetcherResult("A value", null, 5, null),
                        fetcherResult("A value", null, 1, null), false),
                arguments("different errors with matching context", fetcherResult("A value", "An error", 5, null),
                        fetcherResult("A value", "A different error", 5, null), false),
                arguments("different extensions", fetcherResult("A value", null, null, "value"),
                        fetcherResult("A value", null, null, "different value"), false),
                arguments("different extensions with matching errors and context", fetcherResult("A value", "An error", 5, "value"),
                        fetcherResult("A value", "An error", 5, "different value"), false));
    }

    private static DataFetcherResult<Object> fetcherResult(Object data, String message, Integer context, String extension) {
        DataFetcherResult.Builder<Object> builder = DataFetcherResult.newResult(data).localContext(context)
                .extensions(extension == null ? null : Map.of("key", extension));
        if (message != null) {
            builder.error(fetcherError(message));
        }
        return builder.build();
    }

    private static GraphQLError fetcherError(String message) {
        return GraphQLError.newError().message(message).build();
    }

    @Test
    public void exceptionHandlerPreservesTheOrderOfAllBuilderErrorContributions() {
        GraphQL graphQL = failingField(parameters -> CompletableFuture.completedFuture(
                DataFetcherExceptionHandlerResult.newResult(fetcherError("first"))
                        .error(fetcherError("second")).errors(List.of(fetcherError("third"), fetcherError("fourth"))).build()));
        ExecutionInput input = ExecutionInput.newExecutionInput(FIELD_ERROR_QUERY).build();

        ExecutionResult result = graphQL.execute(input);

        assertSiblingData(result);
        assertThat(result.getErrors()).extracting(GraphQLError::getMessage)
                .containsExactly("first", "second", "third", "fourth");
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("responseMapCases")
    public void defaultResponseMapsUseSelectionOrder(String scenario, String selection, Map<String, Object> expected) {
        GraphQL graphQL = ContractSchema.graphQL(DOCUMENTS.text("default-response-maps-use-selection-order-schema"), RuntimeWiring.newRuntimeWiring().build());
        ExecutionInput input = ExecutionInput.newExecutionInput(selection).root(Map.of("name", "Mario", "age", 18)).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, expected);
        Map<String, Object> data = result.getData();
        assertThat(data).isInstanceOf(LinkedHashMap.class);
        assertThat(data.keySet()).containsExactlyElementsOf(expected.keySet());
    }

    private static Stream<Arguments> responseMapCases() {
        Map<String, Object> twoFields = new LinkedHashMap<>();
        twoFields.put("name", "Mario");
        twoFields.put("age", 18);
        return Stream.of(
                arguments("empty response", DOCUMENTS.text("response-map-cases-query"), Map.of()),
                arguments("one field", DOCUMENTS.text("response-map-cases-query-2"), Map.of("name", "Mario")),
                arguments("two fields", DOCUMENTS.text("response-map-cases-query-3"), twoFields));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("nullPropagationPaths")
    public void bubblesNullToTheClosestNullableAncestor(String scenario, boolean serial, String sdl, String operation,
            Map<String, Object> source, Object expected, List<?> path) {
        GraphQL graphQL = responseWithStrategy(sdl, RuntimeWiring.newRuntimeWiring().build(), serial);
        ExecutionInput input = ExecutionInput.newExecutionInput(operation).root(source).build();

        ExecutionResult result = graphQL.execute(input);

        assertThat(result.isDataPresent()).isTrue();
        assertThat(result.<Object>getData()).isEqualTo(expected);
        assertThat(result.getErrors()).singleElement().isInstanceOfSatisfying(NonNullableFieldWasNullError.class,
                error -> assertThat(error.getPath()).isEqualTo(path));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("nestedErrorCases")
    public void nestedDataFetcherResultPreservesDataAndErrors(String scenario, boolean serial, boolean multipleErrors) {
        DataFetcher<?> failure = environment -> {
            SourceLocation location = environment.getField().getSourceLocation();
            DataFetcherResult.Builder<Object> result = DataFetcherResult.newResult();
            if (multipleErrors) {
                return result.data(Map.of()).error(nestedError("goodField", location))
                        .error(nestedError("badField", location)).build();
            }
            return result.data(Map.of("child", Map.of("goodField", "good")))
                    .error(nestedError("badField", location)).build();
        };
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring()
                .type("Root", type -> type.dataFetcher("parent", multipleErrors ? environment -> Map.of() : failure))
                .type("Parent", type -> type.dataFetcher("child", multipleErrors ? failure : environment ->
                        environment.<Map<String, Object>>getSource().get("child"))).build();
        GraphQL graphQL = responseWithStrategy(DOCUMENTS.text("nested-data-fetcher-result-preserves-data-and-errors-schema"), wiring, serial);
        String operation = DOCUMENTS.text("nested-data-fetcher-result-preserves-data-and-errors-query");
        ExecutionInput input = ExecutionInput.newExecutionInput(operation).root(Map.of("root", Map.of())).build();

        ExecutionResult result = graphQL.execute(input);

        Map<String, Object> child = new LinkedHashMap<>();
        child.put("goodField", multipleErrors ? null : "good");
        child.put("badField", null);
        assertThat(result.<Object>getData()).isEqualTo(Map.of("root", Map.of("parent", Map.of("child", child))));
        SourceLocation expectedLocation = multipleErrors ? new SourceLocation(4, 7) : new SourceLocation(3, 5);
        List<GraphQLError> expected = multipleErrors
                ? List.of(nestedError("goodField", expectedLocation), nestedError("badField", expectedLocation))
                : List.of(nestedError("badField", expectedLocation));
        assertThat(result.getErrors()).containsExactlyElementsOf(expected);
    }

    @Test
    public void customResponseMapFactoryAppliesToNestedAndTopLevelResults() {
        GraphQL graphQL = ContractSchema.graphQL(DOCUMENTS.text("custom-response-map-factory-applies-to-nested-and-top-level-results-schema"),
                RuntimeWiring.newRuntimeWiring().build());
        List<Map<String, Object>> people = List.of(Map.of("name", "Mario", "age", 18), Map.of("name", "Luigi", "age", 21));
        String operation = DOCUMENTS.text("custom-response-map-factory-applies-to-nested-and-top-level-results-query");
        Map<String, Object> root = Map.of("people", people);
        ResponseMapFactory factory = (keys, values) ->
                Collections.unmodifiableMap(ResponseMapFactory.DEFAULT.createInsertionOrdered(keys, values));
        ExecutionInput.Builder builder = ExecutionInput.newExecutionInput(operation).root(root);
        GraphQL.unusualConfiguration(builder).responseMapFactory().setFactory(factory);
        ExecutionInput built = builder.build();
        ExecutionInput configured = ExecutionInput.newExecutionInput(operation).root(root).build();
        GraphQL.unusualConfiguration(configured.getGraphQLContext()).responseMapFactory().setFactory(factory);
        ExecutionInput defaults = ExecutionInput.newExecutionInput(operation).root(root).build();

        ExecutionResult suppliedBeforeBuild = graphQL.execute(built);
        ExecutionResult suppliedAfterBuild = graphQL.execute(configured);
        ExecutionResult defaulted = graphQL.execute(defaults);

        Class<?> unmodifiableMap = Collections.unmodifiableMap(Map.of()).getClass();
        assertResponseMapKinds(suppliedBeforeBuild, people, unmodifiableMap);
        assertResponseMapKinds(suppliedAfterBuild, people, unmodifiableMap);
        assertResponseMapKinds(defaulted, people, LinkedHashMap.class);
    }

    private static void assertResponseMapKinds(ExecutionResult result, List<Map<String, Object>> people, Class<?> mapKind) {
        assertSuccessfulData(result, Map.of("people", people));
        Map<String, List<Map<String, Object>>> data = result.getData();
        assertThat(data).isInstanceOf(mapKind);
        assertThat(data.get("people")).allSatisfy(person -> assertThat(person).isInstanceOf(mapKind));
    }

    @Test
    public void executionUnwrapsDataFetcherResultFromACompletedFuture() {
        GraphQL graphQL = ContractSchema.graphQL(ERROR_HANDLING_SCHEMA,
                errorHandlingWiring(environment -> CompletableFuture.completedFuture(
                        DataFetcherResult.newResult().data("hi").build())));
        ExecutionInput input = ExecutionInput.newExecutionInput(FIELD_ERROR_QUERY).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("alias", "hi", "sibling", "kept"));
    }

    @Test
    public void defaultExceptionHandlerMayHandleAFetcherFailureWithoutAddingAnError() {
        AtomicReference<Throwable> failure = new AtomicReference<>();
        GraphQL graphQL = failingField(parameters -> {
            failure.set(parameters.getException());
            return CompletableFuture.completedFuture(DataFetcherExceptionHandlerResult.newResult().build());
        });
        ExecutionInput input = ExecutionInput.newExecutionInput(FIELD_ERROR_QUERY).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulResult(result);
        assertSiblingData(result);
        assertThat(failure.get()).isInstanceOf(RuntimeException.class).hasMessage("BANG");
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("resultNodeLimits")
    public void responseNodeLimitCountsFieldsAndListElements(String scenario, String type, Object value,
            String selection, int limit, int visited, Object expected) {
        GraphQL graphQL = ContractSchema.graphQL(DOCUMENTS.text("response-node-limit-counts-fields-and-list-elements-schema") + type + DOCUMENTS.text("execution-result-serializes-present-and-absent-response-members-schema"),
                RuntimeWiring.newRuntimeWiring().build());
        ExecutionInput input = ExecutionInput.newExecutionInput(selection).root(Map.of("hello", value))
                .graphQLContext(context -> context.put(ResultNodesInfo.MAX_RESULT_NODES, limit)).build();

        ExecutionResult result = graphQL.execute(input);

        ResultNodesInfo nodes = input.getGraphQLContext().get(ResultNodesInfo.RESULT_NODES_INFO);
        assertThat(nodes.getResultNodesCount()).isEqualTo(visited);
        assertThat(nodes.isMaxResultNodesExceeded()).isEqualTo(visited > limit);
        assertThat(result.<Object>getData()).isEqualTo(expected);
    }

    @Test
    public void operationAbortReportsItsMessageOrUnderlyingErrors() {
        GraphQL withoutUnderlyingErrors = ContractSchema.graphQLBuilder(ERROR_HANDLING_SCHEMA, errorHandlingWiring(env -> "value"))
                .instrumentation(new AbortExecutionWithErrorList(new AbortExecutionException("No underlying errors"))).build();
        GraphQL withUnderlyingErrors = ContractSchema.graphQLBuilder(ERROR_HANDLING_SCHEMA, errorHandlingWiring(env -> "value"))
                .instrumentation(new AbortExecutionWithErrorList(new AbortExecutionException(List.of(
                        GraphqlErrorBuilder.newError().message("UnderlyingA").build(),
                        GraphqlErrorBuilder.newError().message("UnderlyingB").build())))).build();
        ExecutionInput input = ExecutionInput.newExecutionInput(FIELD_ERROR_QUERY).build();

        ExecutionResult original = withoutUnderlyingErrors.execute(input);
        ExecutionResult underlying = withUnderlyingErrors.execute(input);

        assertRequestError(original);
        assertRequestError(underlying);
        assertThat(original.getErrors()).extracting(GraphQLError::getMessage).containsExactly("No underlying errors");
        assertThat(underlying.getErrors()).extracting(GraphQLError::getMessage).containsExactly("UnderlyingA", "UnderlyingB");
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("executionErrorSpecifications")
    public void exposesExecutionErrorsInTheSpecificationFormat(String scenario, String outputType, String operation,
            DataFetcher<?> fetcher, Class<? extends GraphQLError> errorClass, ErrorType errorType,
            String message, Map<String, Object> extra) {
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring()
                .type("Query", query -> query.dataFetcher("field", fetcher)).build();
        GraphQL graphQL = ContractSchema.graphQL(DOCUMENTS.text("output-completion-errors-use-the-response-alias-schema") + outputType + DOCUMENTS.text("execution-result-serializes-present-and-absent-response-members-schema"), wiring);
        Predicate<OperationValidationRule> rules = rule -> rule != OperationValidationRule.KNOWN_OPERATION_TYPES;
        ExecutionInput input = ExecutionInput.newExecutionInput(operation).locale(Locale.ENGLISH)
                .graphQLContext(context -> context.put(ParseAndValidate.INTERNAL_VALIDATION_PREDICATE_HINT, rules)).build();

        ExecutionResult result = graphQL.execute(input);

        assertThat(result.getErrors()).singleElement().isInstanceOf(errorClass);
        List<Map<String, Object>> errors = errorsInSpecification(result);
        Map<String, Object> expected = new LinkedHashMap<>(extra);
        expected.put("extensions", Map.of("classification", errorType.name()));
        assertThat(errors).singleElement().satisfies(error -> {
            assertThat(error).containsAllEntriesOf(expected);
            assertThat(error.keySet()).containsExactlyInAnyOrderElementsOf(specFields(expected));
            assertThat(error.get("message")).isInstanceOfSatisfying(String.class, text -> assertThat(text).contains(message));
        });
    }

    @Test
    public void requestSyntaxVariableAndOperationSelectionFailuresReturnErrors() {
        GraphQL graphQL = ContractSchema.graphQL(DOCUMENTS.text("request-syntax-variable-and-operation-selection-failures-return-errors-schema"), RuntimeWiring.newRuntimeWiring().build());
        ExecutionInput invalidQuery = ExecutionInput.newExecutionInput(DOCUMENTS.text("request-syntax-variable-and-operation-selection-failures-return-errors-query")).locale(Locale.ENGLISH).build();
        ExecutionInput invalidVariable = ExecutionInput.newExecutionInput(DOCUMENTS.text("request-syntax-variable-and-operation-selection-failures-return-errors-query-2"))
                .locale(Locale.ENGLISH).variables(Map.of("varX", "bad")).build();
        ExecutionInput invalidOperation = ExecutionInput.newExecutionInput(DOCUMENTS.text("request-syntax-variable-and-operation-selection-failures-return-errors-query-3"))
                .locale(Locale.ENGLISH).operationName("X").build();

        ExecutionResult syntax = graphQL.execute(invalidQuery);
        ExecutionResult variable = graphQL.execute(invalidVariable);
        ExecutionResult operation = graphQL.execute(invalidOperation);

        assertRequestFailure(syntax, "Invalid syntax with offending token");
        assertRequestFailure(variable, "Variable 'varX' has an invalid value");
        assertRequestFailure(operation, "Unknown operation named 'X'");
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> errorsInSpecification(ExecutionResult result) {
        return (List<Map<String, Object>>) result.toSpecification().get("errors");
    }

    private static List<String> specFields(Map<String, Object> extra) {
        List<String> fields = new ArrayList<>(extra.keySet());
        fields.add("message");
        return fields;
    }

    private static void assertRequestFailure(ExecutionResult result, String message) {
        assertRequestError(result);
        assertThat(result.getErrors()).singleElement().satisfies(error -> assertThat(error.getMessage()).contains(message));
    }

    private static Stream<Arguments> executionErrorSpecifications() {
        DataFetcher<String> greet = environment -> "hello";
        DataFetcher<String> nullValue = environment -> null;
        DataFetcher<String> invalidNumber = environment -> "bad number";
        DataFetcher<String> throwing = environment -> {
            throw new IllegalStateException("Bang");
        };
        Map<String, Object> location = Map.of("locations", List.of(Map.of("line", 1, "column", 3)));
        Map<String, Object> fieldPath = Map.of("path", List.of("field"));
        return Stream.of(
                arguments("validation failure", "String", DOCUMENTS.text("execution-error-specifications-query"), greet, ValidationError.class,
                        ErrorType.ValidationError, "Field 'unknown' in type 'Query' is undefined", location),
                arguments("missing operation root", "String", DOCUMENTS.text("execution-error-specifications-query-2"), greet, MissingRootTypeException.class,
                        ErrorType.OperationNotSupported, "Schema is not configured for mutations.",
                        Map.of("locations", List.of(Map.of("line", 1, "column", 1)))),
                arguments("syntax failure", "String", DOCUMENTS.text("execution-error-specifications-query-3"), greet, InvalidSyntaxError.class, ErrorType.InvalidSyntax,
                        "Invalid syntax", Map.of("locations", List.of(Map.of("line", 1, "column", 8)))),
                arguments("non-null completion failure", "String!", DOCUMENTS.text("completes-java-values-query"), nullValue, NonNullableFieldWasNullError.class,
                        ErrorType.NullValueInNonNullableField, "The field at path '/field' was declared as a non null type", fieldPath),
                arguments("serialization failure", "Int", DOCUMENTS.text("completes-java-values-query"), invalidNumber, SerializationError.class,
                        ErrorType.DataFetchingException, "Can't serialize value (/field)", fieldPath),
                arguments("fetching failure", "String", DOCUMENTS.text("completes-java-values-query"), throwing, ExceptionWhileDataFetching.class,
                        ErrorType.DataFetchingException, "Exception while fetching data (/field) : Bang",
                        Map.of("path", List.of("field"), "locations", location.get("locations"))));
    }

    // Parameter sources

    private static Stream<Arguments> specificationShapes() {
        DataFetcher<String> greeting = environment -> "hello world";
        DataFetcher<?> partial = environment -> DataFetcherResult.newResult().data("hello world")
                .error(GraphqlErrorBuilder.newError(environment).message("bad value").build()).build();
        DataFetcher<?> failed = environment -> DataFetcherResult.newResult()
                .error(GraphqlErrorBuilder.newError(environment).message("bad value").build()).build();
        Map<Object, Object> extensions = Map.of("list", List.of("a", "b"));
        DataFetcher<?> extended = environment -> DataFetcherResult.newResult().data("hello world")
                .error(GraphqlErrorBuilder.newError(environment).message("bad value").build())
                .extensions(extensions).build();
        Map<String, Object> goodData = Map.of("data", Map.of("field", "hello world"));
        return Stream.of(
                arguments("data only", "String", DOCUMENTS.text("completes-java-values-query"), greeting, goodData, null),
                arguments("data and errors", "String", DOCUMENTS.text("completes-java-values-query"), partial, goodData, ErrorType.DataFetchingException),
                arguments("errors and omitted data", "String", DOCUMENTS.text("specification-shapes-invalid-query"), greeting, Map.of(), ErrorType.InvalidSyntax),
                // A reported fetch failure on a non-null field keeps the original error.
                arguments("errors and present null data", "String!", DOCUMENTS.text("completes-java-values-query"), failed, singletonMap("data", null),
                        ErrorType.DataFetchingException),
                arguments("data, errors and extensions", "String", DOCUMENTS.text("completes-java-values-query"), extended,
                        Map.of("data", Map.of("field", "hello world"), "extensions", extensions),
                        ErrorType.DataFetchingException));
    }

    private static Stream<Arguments> errorExtensions() {
        Map<String, Object> extensions = Map.of("key1", "val1", "key2", "val2");
        return Stream.of(
                arguments("has map", new FetcherGraphQLException(extensions), extensions),
                arguments("empty map", new FetcherGraphQLException(Map.of()), Map.of()),
                arguments("null map", new FetcherGraphQLException(null), null),
                arguments("ordinary exception", new RuntimeException("No extensions"), null));
    }

    private static Stream<Arguments> serializedErrors() {
        SourceLocation valid = new SourceLocation(333, 1);
        Map<String, Object> validationSpec = Map.of("locations", List.of(Map.of("line", 333, "column", 1)),
                "message", "invalid", "extensions", Map.of("classification", "ValidationError"));
        return Stream.of(
                arguments("non-positive location", validationContribution(List.of(new SourceLocation(-1, -1), valid)),
                        validationSpec),
                arguments("null location", validationContribution(Arrays.asList(null, valid)), validationSpec),
                arguments("validation classification", validationContribution(List.of(valid)), validationSpec),
                arguments("custom classification and extensions", GraphqlErrorBuilder.newError().message("test")
                                .location(new SourceLocation(6, 9)).errorType(new StructuredErrorClassification())
                                .extensions(Map.of("extra", "extensionData")).build(),
                        Map.of("message", "test", "locations", List.of(Map.of("line", 6, "column", 9)),
                                "extensions", Map.of("extra", "extensionData",
                                        "classification", Map.of("statusCode", 200, "reason", "Bad juj ju")))),
                arguments("explicit classification in extensions", GraphqlErrorBuilder.newError().message("has extensions").locations(null)
                                .extensions(Map.of("classification", "help")).build(),
                        Map.of("message", "has extensions", "extensions", Map.of("classification", "help"))));
    }

    private static Stream<Arguments> nullPropagationPaths() {
        String direct = DOCUMENTS.text("null-propagation-paths-schema");
        String nested = DOCUMENTS.text("null-propagation-paths-schema-2");
        String list = DOCUMENTS.text("null-propagation-paths-schema-3");
        Map<String, Object> directSource = Map.of("parent", Map.of());
        Map<String, Object> nestedSource = Map.of("grandParent", Map.of("parent", Map.of()));
        Map<String, Object> listSource = Map.of("top", Map.of("parent", Map.of("items", Arrays.asList("one", null))));
        return Stream.of(
                nullPath("nullable parent / async", false, direct.formatted(""), DOCUMENTS.text("null-propagation-paths-query"),
                        directSource, singletonMap("parent", null), List.of("parent", "value")),
                nullPath("nullable parent / serial", true, direct.formatted(""), DOCUMENTS.text("null-propagation-paths-query"),
                        directSource, singletonMap("parent", null), List.of("parent", "value")),
                nullPath("non-null parent / serial", true, direct.formatted("!"), DOCUMENTS.text("null-propagation-paths-query"),
                        directSource, null, List.of("parent", "value")),
                nullPath("nullable grandparent / async", false, nested.formatted(""), DOCUMENTS.text("null-propagation-paths-query-2"),
                        nestedSource, singletonMap("grandParent", null), List.of("grandParent", "parent", "value")),
                nullPath("nullable grandparent / serial", true, nested.formatted(""), DOCUMENTS.text("null-propagation-paths-query-2"),
                        nestedSource, singletonMap("grandParent", null), List.of("grandParent", "parent", "value")),
                nullPath("non-null grandparent / async", false, nested.formatted("!"), DOCUMENTS.text("null-propagation-paths-query-2"),
                        nestedSource, null, List.of("grandParent", "parent", "value")),
                nullPath("non-null grandparent / serial", true, nested.formatted("!"), DOCUMENTS.text("null-propagation-paths-query-2"),
                        nestedSource, null, List.of("grandParent", "parent", "value")),
                nullPath("non-null list / serial", true, list.formatted("!"), DOCUMENTS.text("null-propagation-paths-query-3"),
                        listSource, null, List.of("top", "parent", "items", 1)),
                nullPath("nullable list / async", false, list.formatted(""), DOCUMENTS.text("null-propagation-paths-query-3"),
                        listSource, Map.of("top", Map.of("parent", singletonMap("items", null))),
                        List.of("top", "parent", "items", 1)),
                nullPath("nullable list / serial", true, list.formatted(""), DOCUMENTS.text("null-propagation-paths-query-3"),
                        listSource, Map.of("top", Map.of("parent", singletonMap("items", null))),
                        List.of("top", "parent", "items", 1)));
    }

    private static Stream<Arguments> nestedErrorCases() {
        return Stream.of(
                arguments("one error / async", false, false),
                arguments("one error / serial", true, false),
                arguments("two errors / async", false, true),
                arguments("two errors / serial", true, true));
    }

    private static Stream<Arguments> resultNodeLimits() {
        String aliases = DOCUMENTS.text("result-node-limits-query");
        String nested = DOCUMENTS.text("result-node-limits-query-2");
        List<Map<String, Object>> entries = List.of(Map.of("name", "w1"), Map.of("name", "w2"), Map.of("name", "w3"));
        Map<String, Object> partial = new LinkedHashMap<>(Map.of("hello", "world", "h1", "world", "h2", "world"));
        partial.put("h3", null);
        List<Map<String, Object>> partialList = List.of(entries.get(0), entries.get(1), singletonMap("name", null));
        return Stream.of(
                arguments("scalar boundary", "String", "world", aliases, 4, 4,
                        Map.of("hello", "world", "h1", "world", "h2", "world", "h3", "world")),
                arguments("scalar exceeded", "String", "world", aliases, 3, 4, partial),
                arguments("list exceeded", "[String]", List.of("w1", "w2", "w3"), DOCUMENTS.text("result-node-limits-query-3"), 3, 4,
                        singletonMap("hello", null)),
                arguments("nested list exceeded", "[Entry]", entries, nested, 6, 7, Map.of("hello", partialList)),
                arguments("nested list boundary", "[Entry]", entries, nested, 7, 7, Map.of("hello", entries)));
    }

    private static Arguments nullPath(String scenario, boolean serial, String sdl, String operation,
            Map<String, Object> source, Object expected, List<?> path) {
        return arguments(scenario, serial, sdl, operation, source, expected, path);
    }

    private static GraphQLError validationContribution(List<SourceLocation> locations) {
        return ValidationError.newValidationError().validationErrorType(ValidationErrorType.UnknownType)
                .sourceLocations(locations).description("invalid").build();
    }

    private static GraphQLError nestedError(String field, SourceLocation location) {
        return GraphqlErrorBuilder.newError().message(field + " is bad")
                .path(List.of("root", "parent", "child", field)).location(location).build();
    }

    private static GraphQL responseWithStrategy(String sdl, RuntimeWiring wiring, boolean serial) {
        return ContractSchema.graphQLBuilder(sdl, wiring)
                .queryExecutionStrategy(serial ? new AsyncSerialExecutionStrategy() : new AsyncExecutionStrategy()).build();
    }

    private static Stream<Arguments> javaValues() {
        return Stream.of(
                value("integer-list", "[Int]", () -> List.of(1, 2), List.of(1, 2)),
                value("primitive-int-array", "[Int]", () -> new int[]{1, 2}, List.of(1, 2)),
                value("boxed-integer-array", "[Int]", () -> new Integer[]{1, 2}, List.of(1, 2)),
                value("integer-stream", "[Int]", () -> Stream.of(1, 2), List.of(1, 2)),
                value("integer-iterator", "[Int]", () -> List.of(1, 2).iterator(), List.of(1, 2)),
                value("integer-iterable", "[Int]", () -> (Iterable<Integer>) () -> List.of(1, 2).iterator(), List.of(1, 2)),
                value("present-optional-string", "String", () -> Optional.of("value"), "value"),
                value("empty-optional-string", "String", Optional::empty, null),
                value("present-optional-int", "Int", () -> OptionalInt.of(5), 5),
                value("empty-optional-int", "Int", OptionalInt::empty, null),
                value("present-optional-double", "Float", () -> OptionalDouble.of(0.5), 0.5),
                value("empty-optional-double", "Float", OptionalDouble::empty, null),
                value("present-optional-long", "Int", () -> OptionalLong.of(7), 7),
                value("empty-optional-long", "Int", OptionalLong::empty, null),
                value("nested-optional-int", "Int", () -> Optional.of(OptionalInt.of(6)), 6));
    }

    private static Stream<Arguments> emptyOptionals() {
        return Stream.of(
                value("empty-optional-string", "String!", Optional::empty),
                value("empty-optional-int", "Int!", OptionalInt::empty),
                value("empty-optional-double", "Float!", OptionalDouble::empty),
                value("empty-optional-long", "Int!", OptionalLong::empty));
    }

    private static Stream<Arguments> listsWithNullEntries() {
        Map<String, Object> present = Map.of("field", Arrays.asList(1, null, 3), "sibling", "kept");
        Map<String, Object> nullList = new LinkedHashMap<>(singletonMap("field", null));
        nullList.put("sibling", "kept");
        return Stream.of(
                arguments("[Int]", present, false),
                arguments("[Int]!", present, false),
                arguments("[Int!]", nullList, true),
                arguments("[Int!]!", null, true));
    }

    private static Stream<Arguments> nullableOutputCoercionExamples() {
        return Stream.of(
                arguments("nonnull value serializes", 1.0d, (double) 0xCAFEBABEL),
                arguments("scalar serialization returns null", (double) 0xCAFED00DL, null),
                arguments("fetcher returns null before serialization", null, null));
    }

    private static Stream<Arguments> nestedNonNullExamples() {
        List<Object> childPath = List.of("topLevelField", "middleLevelField", "bottomLevelField");
        List<Object> rootPath = List.of("topLevelField");
        Map<String, Object> childIsNull = Map.of("topLevelField", Map.of("middleLevelField", singletonMap("bottomLevelField", null)));
        return Stream.of(
                arguments("all ancestors are non-null", "Type2!", childIsNull, null, childPath),
                arguments("nearest nullable ancestor is preserved as null", "Type2", childIsNull,
                        Map.of("topLevelField", singletonMap("middleLevelField", null)), childPath),
                arguments("explicit null at the root field", "Type2", singletonMap("topLevelField", null), null, rootPath),
                arguments("no root value", "Type2", null, null, rootPath));
    }

    private static Stream<Arguments> errorPropagationExamples() {
        String directive = DOCUMENTS.text("error-propagation-examples-directive");
        return Stream.of(
                arguments("directive disables null propagation", true, directive, singletonMap("foo", null)),
                arguments("without a directive null propagates", true, "", null),
                arguments("global setting disables the directive", false, directive, null));
    }

    private static Stream<Arguments> returnedErrorExamples() {
        return Stream.of(
                arguments("relative path remains unchanged", List.of("child", "foo")),
                arguments("message only keeps the path absent", null));
    }

    private static Stream<Arguments> wrappedExceptions() {
        RuntimeException cause = new RuntimeException("cause");
        RuntimeException ordinary = new RuntimeException("ordinary", cause);
        CompletionException completion = new CompletionException(cause);
        return Stream.of(
                arguments("ordinary exception without a cause", cause, cause, false),
                arguments("synchronously thrown completion exception", completion, cause, false),
                arguments("asynchronously completed exception", completion, cause, true),
                arguments("ordinary exception with a cause", ordinary, ordinary, false),
                arguments("asynchronously completed ordinary exception with a cause", ordinary, ordinary, true));
    }

    private static Stream<Arguments> invalidOutputs() {
        return Stream.of(
                arguments("[String]", "not a list", TypeMismatchError.class),
                arguments("Float", "not a number", SerializationError.class),
                arguments("Direction", "UNKNOWN", SerializationError.class));
    }

    private static Stream<Arguments> requestErrors() {
        return Stream.of(
                arguments(DOCUMENTS.text("request-errors-query"), ErrorType.InvalidSyntax),
                arguments(DOCUMENTS.text("execution-error-specifications-query"), ErrorType.ValidationError));
    }

    private static Stream<Arguments> extensionBuilderChanges() {
        List<Map<Object, Object>> basic = List.of(Map.of("x", "24"), Map.of("y", "25", "z", "26"), Map.of("x", "overwrite"));
        List<Map<Object, Object>> repeated = new ArrayList<>(basic);
        repeated.addAll(List.of(Map.of("x", "overwrite2"), Map.of("x", "overwrite2"), Map.of("x", "overwrite3"),
                Map.of("z", "overwriteZ"), Map.of("a", "1")));
        return Stream.of(
                arguments("earlier values are replaced", basic, Map.of("x", "overwrite", "y", "25", "z", "26")),
                arguments("later duplicate changes still use the last value", repeated,
                        Map.of("x", "overwrite3", "y", "25", "z", "overwriteZ", "a", "1")));
    }

    private static Stream<Arguments> changes() {
        return Stream.of(
                arguments("two empty mutable extensions maps", new LinkedHashMap<>(), new LinkedHashMap<>(), null),
                arguments("two empty immutable extensions maps", Map.of(), Map.of(), null),
                arguments("one nonempty extensions map", Map.of(), Map.of("x", "24", "y", "25"), Map.of("x", "24", "y", "25")),
                arguments("disjoint nested extension maps", Map.of("x", Map.of("first", "Brad")), Map.of("y", Map.of("last", "Baker")),
                        Map.of("x", Map.of("first", "Brad"), "y", Map.of("last", "Baker"))),
                arguments("disjoint flat extension maps", Map.of("x", "24", "y", "25", "z", "26"), Map.of("a", "1", "b", "2", "c", "3"),
                        Map.of("x", "24", "y", "25", "z", "26", "a", "1", "b", "2", "c", "3")),
                arguments("same extension key merges nested maps", Map.of("x", Map.of("first", "Brad")), Map.of("x", Map.of("last", "Baker")),
                        Map.of("x", Map.of("first", "Brad", "last", "Baker"))),
                arguments("nested merge keeps additional right key",
                        Map.of("key1", Map.of("firstName", "Brad", "middleName", "Leon")),
                        Map.of("key1", Map.of("lastName", "Baker"), "key2", Map.of("hobby", "graphql-java")),
                        Map.of("key1", Map.of("firstName", "Brad", "middleName", "Leon", "lastName", "Baker"),
                                "key2", Map.of("hobby", "graphql-java"))),
                arguments("extension maps preserve nested nulls", Map.of("x", Map.of("first", "Brad")),
                        Map.of("x", singletonMap("last", null)), Map.of("x", nestedWithNull())),
                arguments("right nested scalar replaces left scalar", Map.of("x", Map.of("first", "Brad")), Map.of("x", Map.of("first", "Donna")),
                        Map.of("x", Map.of("first", "Donna"))),
                arguments("right nested map has a replacement and an extra key", Map.of("x", Map.of("first", "Brad")),
                        Map.of("x", Map.of("first", "Donna", "seenStarWars", true)),
                        Map.of("x", Map.of("first", "Donna", "seenStarWars", true))),
                arguments("nested conflict preserves disjoint keys on both sides", Map.of("x", Map.of("first", "Brad", "hates", "Python")),
                        Map.of("x", Map.of("first", "Donna", "seenStarWars", true)),
                        Map.of("x", Map.of("first", "Donna", "hates", "Python", "seenStarWars", true))),
                arguments("right nested map replaces incompatible scalar", Map.of("x", Map.of("first", "Brad")),
                        Map.of("x", Map.of("first", Map.of("salutation", "Queen", "name", "Donna"))),
                        Map.of("x", Map.of("first", Map.of("salutation", "Queen", "name", "Donna")))),
                arguments("two extension lists concatenate", Map.of("x", List.of(1, 2, 3, 4)), Map.of("x", List.of(5, 6, 7, 8)),
                        Map.of("x", List.of(1, 2, 3, 4, 5, 6, 7, 8))),
                arguments("duplicate extension list members are kept", Map.of("x", List.of(1, 2, 3)), Map.of("x", List.of(1, 2, 3)),
                        Map.of("x", List.of(1, 2, 3, 1, 2, 3))),
                arguments("empty extension list concatenates with populated list", Map.of("x", List.of()), Map.of("x", List.of(1, 2, 3)),
                        Map.of("x", List.of(1, 2, 3))),
                arguments("extension list keeps null members", Map.of("x", singletonList(null)), Map.of("x", List.of(1, 2, 3)),
                        Map.of("x", Arrays.asList(null, 1, 2, 3))),
                arguments("right extension list replaces null", singletonMap("x", null), Map.of("x", List.of(1, 2, 3)),
                        Map.of("x", List.of(1, 2, 3))));
    }

    // Fixtures and assertions

    private static GraphQL outputGraphQL(String type, Supplier<?> value) {
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring()
                .type("Query", query -> query.dataFetcher("field", environment -> value.get())
                        .dataFetcher("sibling", environment -> "kept"))
                .build();
        return ContractSchema.graphQL(DOCUMENTS.text("output-completion-errors-use-the-response-alias-schema") + type + DOCUMENTS.text("output-graph-ql-schema"), wiring);
    }

    private static Arguments value(String caseKey, String type, Supplier<?> value, Object expected) {
        return arguments(named(caseKey, type), value, expected);
    }

    private static Arguments value(String caseKey, String type, Supplier<?> value) {
        return arguments(named(caseKey, type), value);
    }

    private static void assertNonNullError(ExecutionResult result, List<Object> path) {
        assertThat(result.getErrors()).singleElement()
                .isInstanceOfSatisfying(NonNullableFieldWasNullError.class, error ->
                        assertThat(error.getPath()).isEqualTo(path));
    }

    private static GraphQL failingField(DataFetcherExceptionHandler handler) {
        RuntimeWiring wiring = errorHandlingWiring(environment -> {
            throw new RuntimeException("BANG");
        });
        return ContractSchema.graphQLBuilder(ERROR_HANDLING_SCHEMA, wiring)
                .defaultDataFetcherExceptionHandler(handler)
                .build();
    }

    private static RuntimeWiring errorHandlingWiring(DataFetcher<?> fetcher) {
        return RuntimeWiring.newRuntimeWiring()
                .type("Query", query -> query.dataFetcher("field", fetcher)
                        .dataFetcher("sibling", environment -> "kept"))
                .build();
    }

    private static void assertSiblingData(ExecutionResult result) {
        Map<String, Object> data = result.getData();
        assertThat(data).containsEntry("alias", null).containsEntry("sibling", "kept");
    }

    private static void assertTransferredError(GraphQLError error, String field, int column, GraphQLErrorException source) {
        assertThat(error).isInstanceOf(ExceptionWhileDataFetching.class);
        assertThat(error.getMessage()).isEqualTo("Exception while fetching data (/" + field + ") : " + source.getMessage());
        assertThat(error.getPath()).containsExactly(field);
        assertThat(error.getLocations()).containsExactly(new SourceLocation(1, column));
        assertThat(error.getExtensions()).isEqualTo(source.getExtensions());
    }

    private static void assertNestedFetchFailure(GraphQLError error, String field, String message) {
        assertClassAndPath(error, ExceptionWhileDataFetching.class, List.of("notAnProperObject", "diceyListCall", 0, field));
        assertThat(((ExceptionWhileDataFetching) error).getException()).hasMessage(message);
    }

    private static void assertClassAndPath(GraphQLError error, Class<? extends GraphQLError> type, List<Object> path) {
        assertThat(error).isInstanceOf(type);
        assertThat(error.getPath()).isEqualTo(path);
    }

    private static Map<String, Object> nestedWithNull() {
        Map<String, Object> expected = new LinkedHashMap<>();
        expected.put("first", "Brad");
        expected.put("last", null);
        return expected;
    }

    private static GraphQL extensionsGraphQL(Map<Object, Object> left, Map<Object, Object> right) {
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring()
                .type("Query", query -> query
                        .dataFetcher("left", environment -> DataFetcherResult.newResult().data("left")
                                .extensions(left).build())
                        .dataFetcher("right", environment -> DataFetcherResult.newResult().data("right")
                                .extensions(right).build()))
                .build();
        return ContractSchema.graphQL(DOCUMENTS.text("extensions-graph-ql-schema"), wiring);
    }
}
