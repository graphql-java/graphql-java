package graphql.contract.schema;

import graphql.GraphQLError;
import graphql.Internal;
import graphql.contract.helper.ContractFixture;
import graphql.contract.helper.SchemaFixtureCoercing;
import graphql.contract.helper.SchemaFixtureWiring;
import graphql.language.AstPrinter;
import graphql.language.Document;
import graphql.language.Node;
import graphql.language.OperationTypeDefinition;
import graphql.parser.InvalidSyntaxException;
import graphql.parser.MultiSourceReader;
import graphql.parser.Parser;
import graphql.schema.GraphQLNamedType;
import graphql.schema.GraphQLObjectType;
import graphql.schema.GraphQLScalarType;
import graphql.schema.idl.RuntimeWiring;
import graphql.schema.idl.SchemaGenerator;
import graphql.schema.idl.SchemaParser;
import graphql.schema.idl.SchemaPrinter;
import graphql.schema.idl.SchemaTypeChecker;
import graphql.schema.idl.TypeDefinitionRegistry;
import graphql.schema.idl.errors.SchemaProblem;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

@Internal
public class SchemaDefinitionContractTest {
    private static final String FIXTURES = "/graphql/contract/schema/definition/";

    @ParameterizedTest(name = "{0}")
    @MethodSource("typeCheckerCases")
    public void checksRegistryTypes(String label, ContractFixture fixture) {
        TypeDefinitionRegistry registry = new SchemaParser().parse(fixture.text("sdl"));

        List<GraphQLError> errors = new SchemaTypeChecker().checkTypeRegistry(registry.readOnly(), typeCheckerWiring(fixture));

        assertErrors(errors, fixture);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("parserCases")
    public void parsesSchemaDefinitions(String label, ContractFixture fixture) {
        String sdl = fixture.text("sdl");
        List<ContractFixture> errors = fixture.rows("errors").toList();

        if (!errors.isEmpty()) {
            RuntimeException failure = schemaParseFailure(sdl);
            assertThat(failure).isInstanceOfSatisfying(SchemaProblem.class, problem -> assertErrors(problem.getErrors(), fixture));
            return;
        }
        TypeDefinitionRegistry registry = new SchemaParser().parse(sdl);

        assertThat(typeNames(registry.types())).containsExactlyElementsOf(fixture.strings("types"));
        assertThat(typeNames(registry.scalars())).containsExactlyElementsOf(fixture.strings("scalars"));
        assertThat(registry.getParseOrder().getInOrder().values().stream().flatMap(Collection::stream)
                .map(AstPrinter::printAst).toList()).containsExactlyElementsOf(fixture.strings("definitions"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("syntaxTreeCases")
    public void parsesSchemaSyntaxTrees(String label, ContractFixture fixture) {
        fixture.rows("parses").forEach(SchemaDefinitionContractTest::assertSyntaxTree);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("schemaBuildCases")
    public void validatesSchemaDefinitions(String label, ContractFixture fixture) {
        fixture.rows("builds").forEach(SchemaDefinitionContractTest::assertSchemaBuild);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("rootSchemaCases")
    public void honorsExplicitAndInferredOperationRoots(String label, ContractFixture fixture) {
        String sdl = fixture.text("sdl");
        var schema = new SchemaGenerator().makeExecutableSchema(new SchemaParser().parse(sdl), RuntimeWiring.MOCKED_WIRING);

        assertThat(typeName(schema.getQueryType())).isEqualTo(fixture.text("query"));
        assertThat(typeName(schema.getMutationType())).isEqualTo(fixture.text("mutation"));
        assertThat(typeName(schema.getSubscriptionType())).isEqualTo(fixture.text("subscription"));
        var options = SchemaPrinter.Options.defaultOptions().includeIntrospectionTypes(false)
                .includeScalarTypes(false).includeDirectiveDefinitions(false);
        if (fixture.has("explicit")) {
            assertThat(schema.getDefinition()).isNotNull();
            assertThat(schema.getDefinition().getOperationTypeDefinitions()).extracting(OperationTypeDefinition::getName)
                    .containsExactlyElementsOf(fixture.strings("roots"));
            options = options.includeSchemaDefinition(true);
        } else {
            assertThat(schema.getDefinition()).isNull();
        }
        assertThat(new SchemaPrinter(options).print(schema)).isEqualTo(sdl);
    }

    private static RuntimeWiring typeCheckerWiring(ContractFixture fixture) {
        var wiring = RuntimeWiring.newRuntimeWiring()
                .wiringFactory(new SchemaFixtureWiring())
                .scalar(GraphQLScalarType.newScalar().name("Scales").coercing(new SchemaFixtureCoercing(false)).build())
                .scalar(GraphQLScalarType.newScalar().name("ACustomDate").coercing(new SchemaFixtureCoercing(true)).build());
        Stream.concat(Stream.of("InterfaceType1", "InterfaceType2", "FooBar"), fixture.strings("resolvers").stream())
                .distinct()
                .forEach(name -> wiring.type(name, builder -> builder.typeResolver(SchemaFixtureWiring::unusedTypeResolver)));
        return wiring.build();
    }

    private static List<String> typeNames(Map<String, ?> types) {
        return types.entrySet().stream().map(entry -> entry.getKey() + ": " + entry.getValue().getClass().getSimpleName()).toList();
    }

    private static String typeName(@Nullable GraphQLObjectType type) {
        return type == null ? "" : type.getName();
    }

    private static void assertErrors(List<GraphQLError> errors, ContractFixture fixture) {
        assertThat(errors).map(error -> error.getClass().getSimpleName() + ": " + error.getMessage())
                .containsExactlyElementsOf(fixture.rows("errors").map(SchemaDefinitionContractTest::errorText).toList());
    }

    private static String errorText(ContractFixture error) {
        return error.text("type") + ": " + error.text("message");
    }

    private static void assertSyntaxTree(ContractFixture fixture) {
        if (fixture.has("problem")) {
            assertThat(syntaxFailure(fixture)).isInstanceOfSatisfying(InvalidSyntaxException.class,
                    failure -> assertSyntaxProblem(failure, fixture));
            return;
        }
        Document document = parseDocument(fixture);
        assertThat(AstPrinter.printAst(document)).isEqualTo(fixture.text("printed"));
        List<String> nodes = new ArrayList<>();
        collectNodes(document, nodes);
        assertThat(nodes).containsExactlyElementsOf(fixture.strings("nodes"));
    }

    private static void assertSyntaxProblem(InvalidSyntaxException failure, ContractFixture fixture) {
        assertThat(failure).hasMessage(fixture.text("message"));
        if (failure.getLocation() != null) {
            assertThat(failure.getLocation().toString()).isEqualTo(fixture.text("location"));
        }
        assertThat(failure.getSourcePreview()).isEqualTo(fixture.text("preview"));
        if (failure.getOffendingToken() != null) {
            assertThat(failure.getOffendingToken()).isEqualTo(fixture.text("offending"));
        }
    }

    private static void collectNodes(Node<?> node, List<String> nodes) {
        var comments = node.getComments().stream().map(comment -> comment.getContent() + " " + comment.getSourceLocation()).toList();
        nodes.add(node.getClass().getSimpleName() + " " + node.getSourceLocation() + " " + comments);
        for (Node<?> child : node.getChildren()) {
            collectNodes(child, nodes);
        }
    }

    private static Document parseDocument(ContractFixture fixture) {
        String sdl = fixture.text("sdl");
        if (fixture.has("sourceName")) {
            var source = MultiSourceReader.newMultiSourceReader().string(sdl, fixture.text("sourceName")).build();
            return new Parser().parseDocument(source);
        }
        return fixture.has("static") ? Parser.parse(sdl) : new Parser().parseDocument(sdl);
    }

    private static @Nullable RuntimeException syntaxFailure(ContractFixture fixture) {
        try {
            parseDocument(fixture);
            return null;
        } catch (RuntimeException failure) {
            return failure;
        }
    }

    private static @Nullable RuntimeException schemaParseFailure(String sdl) {
        try {
            new SchemaParser().parse(sdl);
            return null;
        } catch (RuntimeException failure) {
            return failure;
        }
    }

    private static void assertSchemaBuild(ContractFixture fixture) {
        String sdl = fixture.text("sdl");
        if (!fixture.has("problem")) {
            var schema = new SchemaGenerator().makeExecutableSchema(new SchemaParser().parse(sdl), RuntimeWiring.MOCKED_WIRING);
            assertThat(schema.getAllTypesAsList()).extracting(GraphQLNamedType::getName)
                    .containsExactlyElementsOf(fixture.strings("types"));
            assertThat(new SchemaPrinter().print(schema)).isEqualTo(fixture.text("printed"));
            return;
        }
        RuntimeException failure = schemaBuildFailure(sdl);
        assertThat(failure).isNotNull();
        assertThat(failure.getClass().getSimpleName()).isEqualTo(fixture.text("problem"));
        if (fixture.has("unorderedDiagnostics") && failure instanceof SchemaProblem problem) {
            assertThat(problem.getErrors()).extracting(GraphQLError::getMessage)
                    .containsExactlyInAnyOrderElementsOf(fixture.strings("diagnostics"));
            return;
        }
        assertThat(failure).hasMessage(fixture.text("message"));
        if (failure instanceof SchemaProblem problem) {
            assertThat(problem.getErrors()).extracting(GraphQLError::getMessage)
                    .containsExactlyElementsOf(fixture.strings("diagnostics"));
        }
    }

    private static @Nullable RuntimeException schemaBuildFailure(String sdl) {
        try {
            new SchemaGenerator().makeExecutableSchema(new SchemaParser().parse(sdl), RuntimeWiring.MOCKED_WIRING);
            return null;
        } catch (RuntimeException failure) {
            return failure;
        }
    }

    private static Stream<Arguments> typeCheckerCases() throws Exception {
        return cases("registry-types.yaml");
    }

    private static Stream<Arguments> parserCases() throws Exception {
        return cases("parse-definitions.yaml");
    }

    private static Stream<Arguments> syntaxTreeCases() throws Exception {
        return cases("syntax-trees.yaml");
    }

    private static Stream<Arguments> schemaBuildCases() throws Exception {
        return cases("schema-build.yaml");
    }

    private static Stream<Arguments> rootSchemaCases() throws Exception {
        return cases("operation-roots.yaml");
    }

    private static Stream<Arguments> cases(String resource) {
        return ContractFixture.read(FIXTURES + resource).rows("cases")
                .map(element -> Arguments.of("Spock " + element.text("id"), element));
    }
}
