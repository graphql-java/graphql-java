package graphql.contract.execution;

import graphql.ExecutionInput;
import graphql.ExecutionResult;
import graphql.GraphQL;
import graphql.Internal;
import graphql.InvalidSyntaxError;
import graphql.contract.helper.AdditionalDataParser;
import graphql.contract.helper.ContractFixture;
import graphql.contract.helper.ContractSchema;
import graphql.contract.helper.ExecutionContextCapture;
import graphql.execution.preparsed.PreparsedDocumentEntry;
import graphql.language.Document;
import graphql.language.Field;
import graphql.language.FragmentDefinition;
import graphql.language.OperationDefinition;
import graphql.language.SourceLocation;
import graphql.parser.InvalidSyntaxException;
import graphql.parser.MultiSourceReader;
import graphql.parser.Parser;
import graphql.parser.ParserEnvironment;
import graphql.parser.ParserOptions;
import graphql.schema.idl.RuntimeWiring;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Stream;

import static graphql.contract.helper.ContractAssertions.assertRequestError;
import static graphql.contract.helper.ContractAssertions.assertSuccessfulData;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@Internal
public class NamedParserSourceContractTest {
    private static final ContractFixture DOCUMENTS = ContractFixture.read(
            "/graphql/contract/execution/named-parser-source-documents.yaml");
    @Test
    public void aPreparedOperationRetainsCoordinatesInBothSources() {
        String operationSource = DOCUMENTS.text("a-prepared-operation-retains-coordinates-in-both-sources-query");
        String fragmentSource = DOCUMENTS.text("a-prepared-operation-retains-coordinates-in-both-sources-query-2");
        MultiSourceReader source = MultiSourceReader.newMultiSourceReader()
                .string(operationSource, "bit1").string(fragmentSource, "bit2").build();
        GraphQL graphQL = graphQL().preparsedDocumentProvider((input, fallback) ->
                CompletableFuture.completedFuture(new PreparsedDocumentEntry(new Parser().parseDocument(source)))).build();
        ExecutionContextCapture capture = new ExecutionContextCapture();
        graphQL = graphQL.transform(builder -> builder.instrumentation(capture));

        ExecutionResult result = graphQL.execute(ExecutionInput.newExecutionInput(operationSource + fragmentSource)
                .root(Map.of("first", "1", "second", "2", "third", "3", "fourth", "4")).build());

        assertSuccessfulData(result, Map.of("first", "1", "second", "2", "third", "3", "fourth", "4"));
        Document document = capture.getContext().getDocument();
        OperationDefinition operation = document.getDefinitionsOfType(OperationDefinition.class).get(0);
        FragmentDefinition fragment = document.getDefinitionsOfType(FragmentDefinition.class).get(0);
        assertThat(document.getSourceLocation()).isEqualTo(new SourceLocation(1, 1, "bit1"));
        assertThat(operation.getSourceLocation()).isEqualTo(new SourceLocation(1, 1, "bit1"));
        assertThat(fragment.getSourceLocation()).isEqualTo(new SourceLocation(1, 2, "bit2"));
        assertThat(operation.getSelectionSet().getSelectionsOfType(Field.class)).extracting(Field::getSourceLocation)
                .containsExactly(new SourceLocation(2, 4, "bit1"), new SourceLocation(3, 5, "bit1"));
        assertThat(fragment.getSelectionSet().getSelectionsOfType(Field.class)).extracting(Field::getSourceLocation)
                .containsExactly(new SourceLocation(2, 4, "bit2"), new SourceLocation(3, 5, "bit2"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("lineTerminators")
    public void preparedSyntaxErrorsRetainNamedSourceCoordinates(String label, String terminator) {
        MultiSourceReader source = MultiSourceReader.newMultiSourceReader()
                .string(DOCUMENTS.text("prepared-syntax-errors-retain-named-source-coordinates-query") + terminator, "first")
                .string(DOCUMENTS.text("invalid-second-source-template").formatted(terminator), "second")
                .build();
        GraphQL graphQL = graphQL().preparsedDocumentProvider((input, fallback) ->
                CompletableFuture.completedFuture(parseOrReport(ParserEnvironment.newParserEnvironment().document(source).build()))).build();

        ExecutionResult result = graphQL.execute(DOCUMENTS.text("prepared-syntax-errors-retain-named-source-coordinates-query"));

        assertRequestError(result);
        assertThat(result.getErrors()).singleElement().isInstanceOfSatisfying(InvalidSyntaxError.class,
                error -> assertThat(error.getLocations()).containsExactly(new SourceLocation(2, 3, "second")));
    }

    private static Stream<Arguments> lineTerminators() {
        return Stream.of(arguments("Spock 2693", "\n"), arguments("Spock 2694", "\r"), arguments("Spock 2695", "\r\n"));
    }

    @Test
    public void preparedSyntaxErrorRetainsThePreviewFromTheSecondSource() {
        String operation = DOCUMENTS.text("prepared-syntax-error-retains-the-preview-from-the-second-source-query");
        String brokenFragment = DOCUMENTS.text("prepared-syntax-error-retains-the-preview-from-the-second-source-query-2");
        MultiSourceReader source = MultiSourceReader.newMultiSourceReader()
                .string(operation, "part1").string("\n" + brokenFragment, "part2").build();
        GraphQL graphQL = graphQL().preparsedDocumentProvider((input, fallback) ->
                CompletableFuture.completedFuture(parseOrReport(ParserEnvironment.newParserEnvironment().document(source).build()))).build();

        ExecutionResult result = graphQL.execute(operation + brokenFragment);

        assertRequestError(result);
        assertThat(result.getErrors()).singleElement().isInstanceOfSatisfying(InvalidSyntaxError.class, error -> {
            assertThat(error.getLocations()).containsExactly(new SourceLocation(6, 5, "part2"));
            assertThat(error.getSourcePreview()).isEqualTo(brokenFragment.stripLeading());
        });
    }

    @Test
    public void preparsedProviderCanUseACustomAstConverter() {
        ExecutionContextCapture capture = new ExecutionContextCapture();
        GraphQL graphQL = graphQL()
                .instrumentation(capture)
                .preparsedDocumentProvider((input, fallback) ->
                        CompletableFuture.completedFuture(new PreparsedDocumentEntry(new AdditionalDataParser().parseDocument(input.getQuery()))))
                .build();

        ExecutionResult result = graphQL.execute(input -> input.query(DOCUMENTS.text("prepared-syntax-errors-retain-named-source-coordinates-query")).root(Map.of("first", "one")));

        assertSuccessfulData(result, Map.of("first", "one"));
        assertThat(capture.getContext().getDocument().getAdditionalData()).containsEntry("key", "value");
        assertThat(capture.getContext().getOperationDefinition().getAdditionalData()).containsEntry("key", "value");
    }

    @Test
    public void unsupportedValidationLocalesUseTheEnglishDiagnostic() {
        GraphQL graphQL = graphQL().build();
        String query = DOCUMENTS.text("unsupported-validation-locales-use-the-english-diagnostic-query");

        for (Locale locale : List.of(Locale.ENGLISH, Locale.CHINESE, Locale.forLanguageTag("en-IN"),
                Locale.forLanguageTag("en-FJ"), Locale.ROOT)) {
            ExecutionResult result = graphQL.execute(input -> input.query(query).locale(locale));

            assertRequestError(result);
            assertThat(result.getErrors()).singleElement().satisfies(error -> assertThat(error.getMessage())
                    .isEqualTo("Validation error (NonExecutableDefinition) : Type 'Cow' definition is not executable"));
        }
    }

    @Test
    public void germanValidationLocaleUsesTheTranslatedDiagnostic() {
        GraphQL graphQL = graphQL().build();

        ExecutionResult result = graphQL.execute(input -> input.query(DOCUMENTS.text("unsupported-validation-locales-use-the-english-diagnostic-query"))
                .locale(Locale.GERMAN));

        assertRequestError(result);
        assertThat(result.getErrors()).singleElement().satisfies(error -> assertThat(error.getMessage())
                .isEqualTo("Validierungsfehler (NonExecutableDefinition) : Type definition 'Cow' ist nicht ausführbar"));
    }

    private static PreparsedDocumentEntry parseOrReport(ParserEnvironment environment) {
        try {
            return new PreparsedDocumentEntry(Parser.parse(environment));
        } catch (InvalidSyntaxException error) {
            return new PreparsedDocumentEntry(error.toInvalidSyntaxError());
        }
    }

    private static GraphQL.Builder graphQL() {
        return ContractSchema.graphQLBuilder(DOCUMENTS.text("graph-ql-schema"),
                RuntimeWiring.newRuntimeWiring().build());
    }
}
