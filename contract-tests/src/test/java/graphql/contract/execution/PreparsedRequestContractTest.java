package graphql.contract.execution;

import graphql.AssertException;
import graphql.ExecutionInput;
import graphql.ExecutionResult;
import graphql.GraphQL;
import graphql.GraphQLError;
import graphql.Internal;
import graphql.InvalidSyntaxError;
import graphql.contract.helper.ContractFixture;
import graphql.contract.helper.ContractSchema;
import graphql.execution.preparsed.PreparsedDocumentEntry;
import graphql.execution.preparsed.persisted.ApolloPersistedQuerySupport;
import graphql.execution.preparsed.persisted.InMemoryPersistedQueryCache;
import graphql.execution.preparsed.persisted.PersistedQuerySupport;
import graphql.language.AstPrinter;
import graphql.language.Document;
import graphql.language.SourceLocation;
import graphql.schema.idl.RuntimeWiring;
import graphql.validation.ValidationError;
import graphql.validation.ValidationErrorType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.stream.Stream;

import static graphql.contract.helper.ContractAssertions.assertRequestError;
import static graphql.contract.helper.ContractAssertions.assertSuccessfulData;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@Internal
public class PreparsedRequestContractTest {
    private static final ContractFixture DOCUMENTS = ContractFixture.read(
            "/graphql/contract/execution/preparsed-request-documents.yaml");
    private static final String QUERY = DOCUMENTS.text("query");
    private static final GraphQLError SYNTAX_ERROR = new InvalidSyntaxError(new SourceLocation(1, 1), "Bad Syntax");
    private static final GraphQLError VALIDATION_ERROR = ValidationError.newValidationError()
            .validationErrorType(ValidationErrorType.FieldUndefined)
            .sourceLocation(new SourceLocation(2, 2)).description("Bad Query").build();

    @ParameterizedTest(name = "{0}")
    @MethodSource("entries")
    public void requestConsumesTheSuppliedDocumentOrErrors(String label,
                                                            Function<Document, PreparsedDocumentEntry> construct,
                                                            boolean hasDocument, List<GraphQLError> errors) {
        AtomicReference<PreparsedDocumentEntry> entry = new AtomicReference<>();
        AtomicReference<Document> source = new AtomicReference<>();
        GraphQL graphQL = graphQL().preparsedDocumentProvider((input, parse) -> {
            source.set(parse.apply(input).getDocument());
            entry.set(construct.apply(source.get()));
            return CompletableFuture.completedFuture(entry.get());
        }).build();

        ExecutionResult result = graphQL.execute(QUERY);

        if (hasDocument) {
            assertThat(source.get()).isNotNull().isSameAs(entry.get().getDocument());
        } else {
            assertThat(entry.get().getDocument()).isNull();
        }
        assertThat(entry.get().getErrors()).isEqualTo(errors);
        verifyResult(result, errors);
    }

    private static Stream<Arguments> entries() {
        return Stream.of(
                entry("Spock 1622", PreparsedDocumentEntry::new, true, List.of()),
                entry("Spock 1624", document -> new PreparsedDocumentEntry(List.of(SYNTAX_ERROR, VALIDATION_ERROR)),
                        false, List.of(SYNTAX_ERROR, VALIDATION_ERROR)),
                entry("Spock 1625", document -> new PreparsedDocumentEntry(SYNTAX_ERROR),
                        false, List.of(SYNTAX_ERROR)),
                entry("Spock 1630", document -> new PreparsedDocumentEntry(document, List.of(SYNTAX_ERROR)),
                        true, List.of(SYNTAX_ERROR)));
    }

    private static Arguments entry(String label, Function<Document, PreparsedDocumentEntry> construct,
                                   boolean hasDocument, List<GraphQLError> errors) {
        return arguments(label, construct, hasDocument, errors);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("malformedEntries")
    public void preparsedProviderRejectsInvalidEntries(String label, Function<Document, PreparsedDocumentEntry> construct) {
        AtomicReference<Throwable> failure = new AtomicReference<>();
        GraphQL graphQL = graphQL().preparsedDocumentProvider((input, parse) -> {
            try {
                return CompletableFuture.completedFuture(construct.apply(parse.apply(input).getDocument()));
            } catch (AssertException rejected) {
                failure.set(rejected);
                return CompletableFuture.completedFuture(new PreparsedDocumentEntry(SYNTAX_ERROR));
            }
        }).build();

        ExecutionResult result = graphQL.execute(QUERY);

        assertThat(failure.get()).isInstanceOf(AssertException.class);
        verifyResult(result, List.of(SYNTAX_ERROR));
    }

    private static Stream<Arguments> malformedEntries() {
        return Stream.of(
                invalidEntry("Spock 1623", document -> new PreparsedDocumentEntry((Document) null)),
                invalidEntry("Spock 1626", document -> new PreparsedDocumentEntry((GraphQLError) null)),
                invalidEntry("Spock 1627", document -> new PreparsedDocumentEntry((List<GraphQLError>) null)),
                invalidEntry("Spock 1628", document -> new PreparsedDocumentEntry(document, null)),
                invalidEntry("Spock 1629", document -> new PreparsedDocumentEntry(null, List.of(SYNTAX_ERROR))));
    }

    private static Arguments invalidEntry(String label, Function<Document, PreparsedDocumentEntry> construct) {
        return arguments(label, construct);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("serializedEntries")
    public void aSerializedCacheEntryPreservesTheFieldsAndErrorsUsedByExecution(String label, boolean includeDocument,
                                                                               List<GraphQLError> errors, String object) {
        AtomicReference<PreparsedDocumentEntry> restored = new AtomicReference<>();
        AtomicReference<Document> original = new AtomicReference<>();
        GraphQL graphQL = graphQL().preparsedDocumentProvider((input, parse) -> {
            original.set(parse.apply(input).getDocument());
            PreparsedDocumentEntry entry = switch (object) {
                case "document" -> new PreparsedDocumentEntry(roundTrip(original.get(), Document.class));
                case "error" -> new PreparsedDocumentEntry(roundTrip(SYNTAX_ERROR, GraphQLError.class));
                default -> roundTrip(serializableEntry(original.get(), includeDocument, errors), PreparsedDocumentEntry.class);
            };
            restored.set(entry);
            return CompletableFuture.completedFuture(entry);
        }).build();

        ExecutionResult result = graphQL.execute(QUERY);

        if (includeDocument) {
            assertThat(restored.get().getDocument()).isNotSameAs(original.get());
            assertThat(AstPrinter.printAst(restored.get().getDocument())).isEqualTo(AstPrinter.printAst(original.get()));
        } else {
            assertThat(restored.get().getDocument()).isNull();
        }
        assertThat(restored.get().getErrors())
                .extracting(GraphQLError::getMessage).containsExactlyElementsOf(errors.stream().map(GraphQLError::getMessage).toList());
        assertThat(restored.get().getErrors())
                .extracting(GraphQLError::getLocations).containsExactlyElementsOf(errors.stream().map(GraphQLError::getLocations).toList());
        verifyResult(result, restored.get().getErrors());
    }

    private static Stream<Arguments> serializedEntries() {
        List<GraphQLError> errors = List.of(SYNTAX_ERROR, VALIDATION_ERROR);
        return Stream.of(
                arguments("Spock 2211", true, List.of(), "document"),
                arguments("Spock 2212", false, List.of(SYNTAX_ERROR), "error"),
                arguments("Spock 2213", true, List.of(), "entry"),
                arguments("Spock 2214", false, errors, "entry"),
                arguments("Spock 2215", false, List.of(SYNTAX_ERROR), "entry"),
                arguments("Spock 2216", true, errors, "entry"));
    }

    private static PreparsedDocumentEntry serializableEntry(Document document, boolean includeDocument, List<GraphQLError> errors) {
        if (includeDocument) {
            return new PreparsedDocumentEntry(document, errors);
        }
        if (errors.size() == 1) {
            return new PreparsedDocumentEntry(errors.get(0));
        }
        return new PreparsedDocumentEntry(errors);
    }

    private static <T> T roundTrip(T original, Class<T> type) {
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (ObjectOutputStream output = new ObjectOutputStream(bytes)) {
                output.writeObject(original);
            }
            try (ObjectInputStream input = new ObjectInputStream(new ByteArrayInputStream(bytes.toByteArray()))) {
                return type.cast(input.readObject());
            }
        } catch (IOException | ClassNotFoundException failure) {
            throw new IllegalStateException("Could not deserialize the preparsed value", failure);
        }
    }

    @Test
    public void presetPersistedQueriesCanBeLookedUpByTheirHashes() throws Exception {
        String first = DOCUMENTS.text("preset-persisted-queries-can-be-looked-up-by-their-hashes-query");
        String second = DOCUMENTS.text("preset-persisted-queries-can-be-looked-up-by-their-hashes-query-2");
        MessageDigest sha256 = MessageDigest.getInstance("SHA-256");
        String firstHash = HexFormat.of().formatHex(sha256.digest(first.getBytes(UTF_8)));
        String secondHash = HexFormat.of().formatHex(sha256.digest(second.getBytes(UTF_8)));
        InMemoryPersistedQueryCache cache = InMemoryPersistedQueryCache.newInMemoryPersistedQueryCache()
                .addQuery(firstHash, first).addQuery(secondHash, second).build();
        GraphQL graphQL = graphQL().preparsedDocumentProvider(new ApolloPersistedQuerySupport(cache)).build();

        ExecutionResult firstResult = graphQL.execute(persistedRequest(firstHash));
        ExecutionResult secondResult = graphQL.execute(persistedRequest(secondHash));

        assertThat(cache.getKnownQueries()).containsExactlyInAnyOrderEntriesOf(Map.of(firstHash, first, secondHash, second));
        assertSuccessfulData(firstResult, Map.of("hello", "world"));
        assertSuccessfulData(secondResult, Map.of("reply", "world"));
    }

    private static void verifyResult(ExecutionResult result, List<? extends GraphQLError> errors) {
        if (errors.isEmpty()) {
            assertSuccessfulData(result, Map.of("hello", "world"));
            return;
        }
        assertRequestError(result);
        assertThat(result.getErrors()).containsExactlyElementsOf(errors);
    }

    private static ExecutionInput persistedRequest(String hash) {
        return ExecutionInput.newExecutionInput(PersistedQuerySupport.PERSISTED_QUERY_MARKER)
                .extensions(Map.of("persistedQuery", Map.of("sha256Hash", hash, "version", 1))).build();
    }

    private static GraphQL.Builder graphQL() {
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring()
                .type("Query", query -> query.dataFetcher("hello", environment -> "world")).build();
        return ContractSchema.graphQLBuilder(DOCUMENTS.text("graph-ql-schema"), wiring);
    }
}
