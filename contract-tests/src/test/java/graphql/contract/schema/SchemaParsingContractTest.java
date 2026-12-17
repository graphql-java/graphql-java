package graphql.contract.schema;

import graphql.Internal;
import graphql.contract.helper.ContractFixture;
import graphql.language.AstPrinter;
import graphql.language.Description;
import graphql.language.DescribedNode;
import graphql.language.IgnoredChar;
import graphql.language.IgnoredChars;
import graphql.language.Node;
import graphql.language.ObjectTypeDefinition;
import graphql.language.ObjectTypeExtensionDefinition;
import graphql.language.SourceLocation;
import graphql.language.TypeName;
import graphql.parser.InvalidSyntaxException;
import graphql.parser.MultiSourceReader;
import graphql.parser.Parser;
import graphql.parser.ParserEnvironment;
import graphql.parser.ParserOptions;
import graphql.schema.idl.SchemaParser;
import graphql.schema.idl.errors.SchemaProblem;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.StringReader;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

@Internal
public class SchemaParsingContractTest {
    private static final ContractFixture DOCUMENTS = ContractFixture.read(
            "/graphql/contract/schema/schema-parsing-documents.yaml");
    @ParameterizedTest(name = "{0}")
    @MethodSource("sdlWithIgnoredCharacters")
    public void capturesSurroundingSdlCharactersWhenEnabled(String nodeType, String template) {
        String left = " \t\r\n,";
        String right = ",\r\t\n ";
        String sdl = template.replace("<", left).replace(">", right);

        Node<?> captured = findNode(parse(sdl, true), nodeType);
        Node<?> uncaptured = findNode(parse(sdl, false), nodeType);

        assertThat(captured).isNotNull();
        assertThat(join(captured.getIgnoredChars().getLeft())).isEqualTo(left);
        assertThat(join(captured.getIgnoredChars().getRight())).isEqualTo(right);
        assertThat(uncaptured).isNotNull();
        assertThat(uncaptured.getIgnoredChars()).isSameAs(IgnoredChars.EMPTY);
    }

    private static Stream<Arguments> sdlWithIgnoredCharacters() {
        return DOCUMENTS.rows("ignored-character-templates").map(row -> Arguments.of(row.text("node"), row.text("schema")));
    }

    @Test
    public void reportsTheSourceNameAndLocationOfInvalidSdl() {
        String sdl = DOCUMENTS.text("reports-the-source-name-and-location-of-invalid-sdl-schema");
        var source = MultiSourceReader.newMultiSourceReader().string(sdl, "namedSource").build();

        var failure = syntaxFailure(source);

        assertThat(failure).isNotNull();
        assertThat(failure.getLocation()).isEqualTo(new SourceLocation(2, 13, "namedSource"));
    }

    @Test
    public void attachesBlockDescriptionsToSdlDefinitionsAndMembers() {
        String sdl = DOCUMENTS.text("attaches-block-descriptions-to-sdl-definitions-and-members-schema");

        var definitions = Parser.parse(sdl).getDefinitions();

        assertThat(definitions).hasSize(7);
        assertThat(definitions).flatExtracting(SchemaParsingContractTest::descriptions)
                .extracting(Description::getContent)
                .containsExactly("object type", "object field", DOCUMENTS.text("attaches-block-descriptions-to-sdl-definitions-and-members-schema-2"), DOCUMENTS.text("attaches-block-descriptions-to-sdl-definitions-and-members-schema-3"),
                        "union type", "scalar type", DOCUMENTS.text("attaches-block-descriptions-to-sdl-definitions-and-members-schema-4"), DOCUMENTS.text("attaches-block-descriptions-to-sdl-definitions-and-members-schema-5"), DOCUMENTS.text("attaches-block-descriptions-to-sdl-definitions-and-members-schema-6"), DOCUMENTS.text("attaches-block-descriptions-to-sdl-definitions-and-members-schema-7"), "directive def");
        assertThat(definitions).flatExtracting(SchemaParsingContractTest::descriptions)
                .allSatisfy(description -> assertThat(description.isMultiLine()).isTrue());
    }

    @Test
    public void exposesPreviewAndLocationForSdlSyntaxErrors() {
        String sdl = DOCUMENTS.text("exposes-preview-and-location-for-sdl-syntax-errors-schema");

        var failure = syntaxFailure(new StringReader(sdl));

        assertThat(failure).hasMessageContaining("Invalid syntax");
        assertThat(failure.getSourcePreview()).isEqualTo(sdl + "\n");
        assertThat(failure.getLocation()).isEqualTo(new SourceLocation(3, 20));
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"foo: Foo", "foo(a:String): Foo", "foo(a:String!,b:Int!): Foo",
            "foo(a:String! =\"defaultValue\",b:Int!): Foo", "foo(a:String!,b:Int!): Foo @directive(someValue:String)"})
    public void roundTripsStandaloneFieldDefinitions(String sdl) {
        var definition = Parser.parseFieldDefinition(sdl);

        assertThat(AstPrinter.printAstCompact(definition)).isEqualTo(sdl);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("escapedDescriptions")
    public void roundTripsEscapedScalarDescriptions(String label, String content) {
        String sdl = "\"" + content + "\" scalar A";
        String printed = AstPrinter.printAst(parse(sdl, true));

        var reparsed = Parser.parse(printed);

        assertThat(AstPrinter.printAst(reparsed)).isEqualTo(printed);
    }

    private static Stream<Arguments> escapedDescriptions() {
        return Stream.of(Arguments.of("quote", "\\\""), Arguments.of("form feed", "\f"),
                Arguments.of("backspace", "\b"), Arguments.of("tab", "\t"));
    }

    @Test
    public void preservesAnAstralCharacterAcrossTheSdlReadBuffer() {
        String padding = "a".repeat(4096 - 3);
        String sdl = "\"\"\"" + padding + DOCUMENTS.text("preserves-an-astral-character-across-the-sdl-read-buffer-schema");

        var registry = new SchemaParser().parse(sdl);

        var query = registry.getTypeOrNull("Query", ObjectTypeDefinition.class);
        assertThat(query).isNotNull();
        assertThat(query.getDescription().getContent()).isEqualTo(padding + "😀");
    }

    @Test
    public void parsesAllInterfacesOnAnObjectTypeExtension() {
        var document = Parser.parse(DOCUMENTS.text("parses-all-interfaces-on-an-object-type-extension-document"));

        assertThat(document.getDefinitions()).singleElement().isInstanceOfSatisfying(ObjectTypeExtensionDefinition.class, extension -> {
            assertThat(extension.getName()).isEqualTo("Blob");
            assertThat(extension.getImplements()).extracting(type -> ((TypeName) type).getName())
                    .containsExactly("Thing1", "Thing2", "Thing3");
        });
    }

    @Test
    public void acceptsLargeSdlByDefaultAndHonorsExplicitLimits() {
        String sdl = IntStream.range(0, 30_000).mapToObj(i -> " f" + i + " : ID\n" + " ".repeat(10))
                .collect(Collectors.joining("", DOCUMENTS.text("accepts-large-sdl-by-default-and-honors-explicit-limits-schema"), DOCUMENTS.text("accepts-large-sdl-by-default-and-honors-explicit-limits-schema-2")));
        var restricted = ParserOptions.getDefaultParserOptions().transform(options -> options.maxTokens(100));

        var registry = new SchemaParser().parse(sdl);
        var failure = schemaProblem(sdl, restricted);

        var query = registry.getTypeOrNull("Query", ObjectTypeDefinition.class);
        assertThat(query.getFieldDefinitions()).hasSize(30_000);
        assertThat(failure).isNotNull();
        assertThat(failure.getErrors().get(0).getMessage()).contains("parsing has been cancelled");
    }

    private static @Nullable SchemaProblem schemaProblem(String sdl, ParserOptions options) {
        try {
            new SchemaParser().parse(new StringReader(sdl), options);
            return null;
        } catch (SchemaProblem failure) {
            return failure;
        }
    }

    private static @Nullable InvalidSyntaxException syntaxFailure(java.io.Reader source) {
        try {
            new Parser().parseDocument(source);
            return null;
        } catch (InvalidSyntaxException failure) {
            return failure;
        }
    }

    private static List<Description> descriptions(Node<?> node) {
        Stream<Description> own = node instanceof DescribedNode<?> described
                ? Stream.ofNullable(described.getDescription()) : Stream.empty();
        return Stream.concat(own, node.getChildren().stream().flatMap(child -> descriptions(child).stream())).toList();
    }

    private static Node<?> parse(String sdl, boolean captureIgnored) {
        var options = ParserOptions.newParserOptions().captureIgnoredChars(captureIgnored).build();
        return Parser.parse(ParserEnvironment.newParserEnvironment().document(sdl).parserOptions(options).build());
    }

    private static @Nullable Node<?> findNode(Node<?> node, String name) {
        if (node.getClass().getSimpleName().equals(name)) {
            return node;
        }
        return node.getChildren().stream().flatMap(child -> Stream.ofNullable(findNode(child, name))).findFirst().orElse(null);
    }

    private static String join(List<IgnoredChar> chars) {
        return chars.stream().map(IgnoredChar::getValue).collect(Collectors.joining());
    }
}
