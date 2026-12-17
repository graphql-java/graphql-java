package graphql.contract.schema;

import graphql.ExecutionResult;
import graphql.GraphQL;
import graphql.Internal;
import graphql.contract.helper.ChangeAppliedDirectiveArgument;
import graphql.contract.helper.ContractFixture;
import graphql.contract.helper.SchemaTransformationCapture;
import graphql.language.SourceLocation;
import graphql.parser.MultiSourceReader;
import graphql.schema.GraphQLAppliedDirective;
import graphql.schema.GraphQLAppliedDirectiveArgument;
import graphql.schema.GraphQLArgument;
import graphql.schema.GraphQLDirective;
import graphql.schema.GraphQLDirectiveContainer;
import graphql.schema.GraphQLEnumType;
import graphql.schema.GraphQLEnumValueDefinition;
import graphql.schema.GraphQLFieldDefinition;
import graphql.schema.GraphQLInputObjectField;
import graphql.schema.GraphQLInputObjectType;
import graphql.schema.GraphQLInterfaceType;
import graphql.schema.GraphQLNamedSchemaElement;
import graphql.schema.GraphQLObjectType;
import graphql.schema.GraphQLScalarType;
import graphql.schema.GraphQLSchema;
import graphql.schema.GraphQLTypeVisitorStub;
import graphql.schema.GraphQLUnionType;
import graphql.schema.SchemaTransformer;
import graphql.schema.idl.RuntimeWiring;
import graphql.schema.idl.SchemaGenerator;
import graphql.schema.idl.SchemaParser;
import graphql.schema.idl.UnExecutableSchemaGenerator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;

import static graphql.contract.helper.ContractAssertions.assertSuccessfulData;
import static graphql.schema.FieldCoordinates.coordinates;
import static org.assertj.core.api.Assertions.assertThat;

@Internal
public class SchemaAstPreservationContractTest {
    private static final ContractFixture DOCUMENTS = ContractFixture.read(
            "/graphql/contract/schema/schema-ast-preservation-documents.yaml");
    private static final String SDL = DOCUMENTS.text("sdl");

    @ParameterizedTest(name = "{0}")
    @MethodSource("copies")
    public void elementCopiesKeepSourceDefinitions(String element, GraphQLNamedSchemaElement original,
                                                     List<GraphQLNamedSchemaElement> copies) {
        copies.forEach(copy -> assertAstPreserved(original, copy));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("clearedDefinitions")
    public void elementCopiesCanClearSourceDefinitions(String element, GraphQLNamedSchemaElement original,
                                                        GraphQLNamedSchemaElement cleared) {
        assertThat(cleared.getDefinition()).isNull();
        assertThat(((GraphQLNamedSchemaElement) cleared.copy()).getDefinition()).isNull();
        assertThat(original.getDefinition()).isNotNull();
    }

    @Test
    public void renamingAnObjectKeepsTheOriginalDefinition() {
        GraphQLObjectType original = schema().getQueryType();

        GraphQLObjectType renamed = original.transform(builder -> builder.name("RenamedQuery"));

        assertThat(renamed.getName()).isEqualTo("RenamedQuery");
        assertThat(renamed.getDefinition().getName()).isEqualTo("Query");
        assertAstPreserved(original, renamed);
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"transform", "copy builder", "transformWithoutTypes"})
    public void schemaCopiesKeepTheirDefinitionAndExtensions(String operation) {
        GraphQLSchema original = schema();

        GraphQLSchema copied = switch (operation) {
            case "transform" -> original.transform(builder -> {});
            case "copy builder" -> GraphQLSchema.newSchema(original).build();
            case "transformWithoutTypes" -> original.transformWithoutTypes(builder -> {});
            default -> throw new IllegalArgumentException(operation);
        };

        assertThat(copied).isNotSameAs(original);
        assertThat(original.getDefinition()).isNotNull();
        assertThat(copied.getDefinition()).isSameAs(original.getDefinition());
        assertThat(original.getExtensionDefinitions()).hasSize(1);
        assertThat(copied.getExtensionDefinitions()).singleElement().isSameAs(original.getExtensionDefinitions().get(0));
    }

    @Test
    public void schemaCopiesCanClearSourceMetadata() {
        GraphQLSchema original = schema();

        GraphQLSchema cleared = original.transform(builder -> builder.definition(null).extensionDefinitions(List.of()));

        assertThat(cleared.getDefinition()).isNull();
        assertThat(cleared.getExtensionDefinitions()).isEmpty();
        assertThat(original.getDefinition()).isNotNull();
        assertThat(original.getExtensionDefinitions()).hasSize(1);
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(booleans = {false, true})
    public void requestsRetainSchemaMetadataAfterRebuildingAncestors(boolean withDeletes) {
        GraphQLSchema original = schema();
        SchemaTransformationCapture capture = new SchemaTransformationCapture(schema ->
                transform(schema, new ChangeAppliedDirectiveArgument(), withDeletes));
        GraphQL graphQL = GraphQL.newGraphQL(original).instrumentation(capture).build();

        ExecutionResult result = graphQL.execute(DOCUMENTS.text("requests-retain-schema-metadata-after-rebuilding-ancestors-query"));

        assertSuccessfulData(result, Map.of("__typename", "Query"));
        GraphQLSchema transformed = capture.getTransformed();
        assertThat(transformed).isNotSameAs(original);
        assertThat(transformed.getDefinition()).isSameAs(original.getDefinition());
        assertThat(transformed.getExtensionDefinitions().get(0)).isSameAs(original.getExtensionDefinitions().get(0));
        assertAstPreserved(original.getQueryType(), transformed.getQueryType());
        GraphQLEnumType originalEnum = original.getTypeAs("Color");
        GraphQLEnumType transformedEnum = transformed.getTypeAs("Color");
        assertAstPreserved(originalEnum, transformedEnum);
        assertAstPreserved(originalEnum.getValue("RED"), transformedEnum.getValue("RED"));
        assertAppliedAstPreserved(original.getQueryType(), transformed.getQueryType());
        assertAppliedAstPreserved(originalEnum.getValue("RED"), transformedEnum.getValue("RED"));
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(booleans = {false, true})
    public void requestsReuseTheOriginalSchemaWhenNothingChanges(boolean withDeletes) {
        GraphQLSchema original = schema();
        SchemaTransformationCapture capture = new SchemaTransformationCapture(schema ->
                transform(schema, new GraphQLTypeVisitorStub(), withDeletes));
        GraphQL graphQL = GraphQL.newGraphQL(original).instrumentation(capture).build();

        ExecutionResult result = graphQL.execute(DOCUMENTS.text("requests-retain-schema-metadata-after-rebuilding-ancestors-query"));

        assertSuccessfulData(result, Map.of("__typename", "Query"));
        assertThat(capture.getTransformed()).isSameAs(original);
    }

    @Test
    public void schemaCoordinatesKeepNamedSourceLocations() {
        String sdl = DOCUMENTS.text("schema-coordinates-keep-named-source-locations-schema");
        var reader = MultiSourceReader.newMultiSourceReader().string(sdl, "sourceName").build();
        var registry = new SchemaParser().parse(reader);

        GraphQLSchema schema = new SchemaGenerator().makeExecutableSchema(registry, RuntimeWiring.MOCKED_WIRING);

        assertThat(SourceLocation.getLocation(schema.getType("Query"))).isEqualTo(new SourceLocation(2, 13, "sourceName"));
        GraphQLFieldDefinition field = schema.getFieldDefinition(coordinates("Query", "a"));
        assertThat(SourceLocation.getLocation(field)).isEqualTo(new SourceLocation(3, 17, "sourceName"));
        assertThat(SourceLocation.getLocation(field.getType())).isEqualTo(new SourceLocation(6, 13, "sourceName"));
        assertThat(SourceLocation.getLocation(schema.getType("A"))).isEqualTo(new SourceLocation(6, 13, "sourceName"));
    }

    private static GraphQLSchema transform(GraphQLSchema schema, GraphQLTypeVisitorStub visitor, boolean withDeletes) {
        return withDeletes ? SchemaTransformer.transformSchemaWithDeletes(schema, visitor)
                : SchemaTransformer.transformSchema(schema, visitor);
    }

    private static void assertAstPreserved(GraphQLNamedSchemaElement original, GraphQLNamedSchemaElement copy) {
        assertThat(copy).isNotSameAs(original);
        assertThat(original.getDefinition()).isNotNull();
        assertThat(copy.getDefinition()).isSameAs(original.getDefinition());
        List<?> originalExtensions = extensions(original);
        if (!originalExtensions.isEmpty()) {
            assertThat(originalExtensions).hasSize(1);
            assertThat(extensions(copy)).singleElement().isSameAs(originalExtensions.get(0));
        }
    }

    private static List<?> extensions(GraphQLNamedSchemaElement element) {
        if (element instanceof GraphQLObjectType type) {
            return type.getExtensionDefinitions();
        }
        if (element instanceof GraphQLInterfaceType type) {
            return type.getExtensionDefinitions();
        }
        if (element instanceof GraphQLUnionType type) {
            return type.getExtensionDefinitions();
        }
        if (element instanceof GraphQLEnumType type) {
            return type.getExtensionDefinitions();
        }
        if (element instanceof GraphQLScalarType type) {
            return type.getExtensionDefinitions();
        }
        if (element instanceof GraphQLInputObjectType type) {
            return type.getExtensionDefinitions();
        }
        if (element instanceof GraphQLDirective directive) {
            return directive.getExtensionDefinitions();
        }
        return List.of();
    }

    private static void assertAppliedAstPreserved(GraphQLDirectiveContainer original, GraphQLDirectiveContainer copied) {
        GraphQLAppliedDirective applied = original.getAppliedDirective("tag");
        GraphQLAppliedDirective copiedApplied = copied.getAppliedDirective("tag");
        assertAstPreserved(applied, copiedApplied);
        assertAstPreserved(applied.getArgument("arg"), copiedApplied.getArgument("arg"));
        assertThat(copiedApplied.getArgument("arg").<String>getValue()).isEqualTo("changed");
    }

    private static GraphQLSchema schema() {
        return UnExecutableSchemaGenerator.makeUnExecutableSchema(new SchemaParser().parse(SDL));
    }

    private static <T extends GraphQLNamedSchemaElement> Arguments elementCopies(T element, UnaryOperator<T> transform,
                                                                                 UnaryOperator<T> copyBuilder) {
        List<GraphQLNamedSchemaElement> copies = List.of(transform.apply(element), (GraphQLNamedSchemaElement) element.copy(),
                copyBuilder.apply(element), (GraphQLNamedSchemaElement) element.withNewChildren(element.getChildrenWithTypeReferences()));
        return Arguments.of(element.getClass().getSimpleName(), element, copies);
    }

    private static Arguments cleared(GraphQLNamedSchemaElement original, GraphQLNamedSchemaElement copy) {
        return Arguments.of(original.getClass().getSimpleName(), original, copy);
    }

    private static Stream<Arguments> copies() {
        GraphQLSchema schema = schema();
        GraphQLObjectType query = schema.getQueryType();
        GraphQLInterfaceType node = schema.getTypeAs("Node");
        GraphQLUnionType choice = schema.getTypeAs("Choice");
        GraphQLEnumType color = schema.getTypeAs("Color");
        GraphQLScalarType scalar = schema.getTypeAs("Custom");
        GraphQLInputObjectType filter = schema.getTypeAs("Filter");
        GraphQLDirective directive = schema.getDirective("tag");
        GraphQLFieldDefinition field = query.getFieldDefinition("field");
        GraphQLArgument arg = field.getArgument("arg");
        GraphQLInputObjectField filterField = filter.getField("value");
        GraphQLEnumValueDefinition red = color.getValue("RED");
        GraphQLAppliedDirective applied = query.getAppliedDirective("tag");
        GraphQLAppliedDirectiveArgument appliedArgument = applied.getArgument("arg");
        return Stream.of(
                elementCopies(query, element -> element.transform(builder -> {}), element -> GraphQLObjectType.newObject(element).build()),
                elementCopies(node, element -> element.transform(builder -> {}), element -> GraphQLInterfaceType.newInterface(element).build()),
                elementCopies(choice, element -> element.transform(builder -> {}), element -> GraphQLUnionType.newUnionType(element).build()),
                elementCopies(color, element -> element.transform(builder -> {}), element -> GraphQLEnumType.newEnum(element).build()),
                elementCopies(scalar, element -> element.transform(builder -> {}), element -> GraphQLScalarType.newScalar(element).build()),
                elementCopies(filter, element -> element.transform(builder -> {}), element -> GraphQLInputObjectType.newInputObject(element).build()),
                elementCopies(directive, element -> element.transform(builder -> {}), element -> GraphQLDirective.newDirective(element).build()),
                elementCopies(field, element -> element.transform(builder -> {}), element -> GraphQLFieldDefinition.newFieldDefinition(element).build()),
                elementCopies(arg, element -> element.transform(builder -> {}), element -> GraphQLArgument.newArgument(element).build()),
                elementCopies(filterField, element -> element.transform(builder -> {}), element -> GraphQLInputObjectField.newInputObjectField(element).build()),
                elementCopies(red, element -> element.transform(builder -> {}), element -> GraphQLEnumValueDefinition.newEnumValueDefinition(element).build()),
                elementCopies(applied, element -> element.transform(builder -> {}), element -> GraphQLAppliedDirective.newDirective(element).build()),
                elementCopies(appliedArgument, element -> element.transform(builder -> {}), element -> GraphQLAppliedDirectiveArgument.newArgument(element).build()));
    }

    private static Stream<Arguments> clearedDefinitions() {
        GraphQLSchema schema = schema();
        GraphQLObjectType query = schema.getQueryType();
        GraphQLInterfaceType node = schema.getTypeAs("Node");
        GraphQLUnionType choice = schema.getTypeAs("Choice");
        GraphQLEnumType color = schema.getTypeAs("Color");
        GraphQLScalarType scalar = schema.getTypeAs("Custom");
        GraphQLInputObjectType filter = schema.getTypeAs("Filter");
        GraphQLDirective directive = schema.getDirective("tag");
        GraphQLFieldDefinition field = query.getFieldDefinition("field");
        GraphQLArgument arg = field.getArgument("arg");
        GraphQLInputObjectField filterField = filter.getField("value");
        GraphQLEnumValueDefinition red = color.getValue("RED");
        GraphQLAppliedDirective applied = query.getAppliedDirective("tag");
        GraphQLAppliedDirectiveArgument appliedArgument = applied.getArgument("arg");
        return Stream.of(
                cleared(query, query.transform(builder -> builder.definition(null))),
                cleared(node, node.transform(builder -> builder.definition(null))),
                cleared(choice, choice.transform(builder -> builder.definition(null))),
                cleared(color, color.transform(builder -> builder.definition(null))),
                cleared(scalar, scalar.transform(builder -> builder.definition(null))),
                cleared(filter, filter.transform(builder -> builder.definition(null))),
                cleared(directive, directive.transform(builder -> builder.definition(null))),
                cleared(field, field.transform(builder -> builder.definition(null))),
                cleared(arg, arg.transform(builder -> builder.definition(null))),
                cleared(filterField, filterField.transform(builder -> builder.definition(null))),
                cleared(red, red.transform(builder -> builder.definition(null))),
                cleared(applied, applied.transform(builder -> builder.definition(null))),
                cleared(appliedArgument, appliedArgument.transform(builder -> builder.definition(null))));
    }
}
