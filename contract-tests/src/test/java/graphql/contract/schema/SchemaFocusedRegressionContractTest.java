package graphql.contract.schema;

import graphql.Internal;
import graphql.contract.helper.ContractFixture;
import graphql.contract.helper.PreserveAppliedSchemaDirective;
import graphql.contract.helper.SchemaBackReferenceRecorder;
import graphql.contract.helper.SchemaTraversalRecorder;
import graphql.contract.helper.SdlExtensionChanges;
import graphql.contract.helper.StarWarsContractFixture;
import graphql.contract.helper.ValidationFixtureWiring;
import graphql.language.AstPrinter;
import graphql.language.AstTransformer;
import graphql.language.Document;
import graphql.language.EnumTypeExtensionDefinition;
import graphql.language.InputObjectTypeExtensionDefinition;
import graphql.language.InterfaceTypeExtensionDefinition;
import graphql.language.ObjectTypeExtensionDefinition;
import graphql.language.ScalarTypeExtensionDefinition;
import graphql.language.SchemaExtensionDefinition;
import graphql.language.UnionTypeExtensionDefinition;
import graphql.parser.Parser;
import graphql.schema.GraphQLArgument;
import graphql.schema.GraphQLSchema;
import graphql.schema.GraphQLSchemaElement;
import graphql.schema.GraphQLTypeVisitorStub;
import graphql.schema.GraphQLUnionType;
import graphql.schema.SchemaTransformer;
import graphql.schema.SchemaTraverser;
import graphql.schema.idl.RuntimeWiring;
import graphql.schema.idl.SchemaGenerator;
import graphql.schema.idl.SchemaParser;
import graphql.schema.idl.SchemaPrinter;
import graphql.schema.idl.UnExecutableSchemaGenerator;
import graphql.schema.usage.SchemaUsageSupport;
import graphql.schema.visibility.BlockedFields;
import graphql.schema.visibility.GraphqlFieldVisibility;
import graphql.util.DefaultTraverserContext;
import graphql.util.TraversalControl;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static graphql.schema.GraphQLObjectType.newObject;
import static graphql.schema.GraphQLTypeReference.typeRef;
import static graphql.schema.visibility.DefaultGraphqlFieldVisibility.DEFAULT_FIELD_VISIBILITY;
import static org.assertj.core.api.Assertions.assertThat;

@Internal
public class SchemaFocusedRegressionContractTest {
    private static final ContractFixture DOCUMENTS = ContractFixture.read(
            "/graphql/contract/schema/schema-focused-regression-documents.yaml");
    private static final String CIRCULAR_INPUT = DOCUMENTS.text("circular-input");
    private static final String INPUT_VISIBILITY = DOCUMENTS.text("input-visibility");

    @Test
    public void printsACircularInputTypeWithoutRecursing() {
        assertThat(schema(CIRCULAR_INPUT).getType("TypeWithCircularReference").toString())
                .contains("[GraphQLInputObjectType]");
    }

    @Test
    public void printsScalarInformationForNonCircularInputTypes() {
        assertThat(schema(CIRCULAR_INPUT).getType("Type").toString())
                .doesNotContain("[GraphQLInputObjectType]").contains("GraphQLScalarType");
    }

    @Test
    public void omitsParenthesesForDirectivesWithoutArguments() throws Exception {
        var definition = new SchemaParser().parse(DOCUMENTS.text("omits-parentheses-for-directives-without-arguments-schema"));
        var graphqlSchema = UnExecutableSchemaGenerator.makeUnExecutableSchema(definition);

        assertThat(new SchemaPrinter().print(graphqlSchema)).isEqualTo(fixture(322).strings("expected").get(0));
    }

    @Test
    public void printsUnionMembersThatAreTypeReferences() {
        var type = GraphQLUnionType.newUnionType().name("Shape").possibleTypes(typeRef("Circle"), typeRef("Square")).build();

        assertThat(new SchemaPrinter().print(type).trim()).isEqualTo(DOCUMENTS.text("prints-union-members-that-are-type-references-schema"));
    }

    @Test
    public void usesTheDefaultTypeVisitorForATypeReference() {
        var reference = typeRef("Something");
        var control = new GraphQLTypeVisitorStub().visitGraphQLTypeReference(reference, DefaultTraverserContext.simple(reference));

        assertThat(control).isEqualTo(TraversalControl.CONTINUE);
    }

    @Test
    public void visitsATypeReferenceWithoutResolvingIt() {
        var visitor = new SchemaTraversalRecorder();

        new SchemaTraverser().depthFirst(visitor, typeRef("something"));

        assertThat(visitor.getVisits()).containsExactly("reference: something", "fallback: something");
    }

    @Test
    public void visitsObjectAndReferenceMembersOfAUnion() {
        var visitor = new SchemaTraversalRecorder();
        var type = GraphQLUnionType.newUnionType().name("foo")
                .possibleType(newObject().name("dummy").build()).possibleType(typeRef("dummyRef")).build();

        new SchemaTraverser().depthFirst(visitor, type);

        assertThat(visitor.getVisits()).containsExactly("union: foo", "fallback: foo",
                "object: dummy", "fallback: dummy", "reference: dummyRef", "fallback: dummyRef");
    }

    @Test
    public void reportsABackReferenceForARepeatedTypeReference() {
        var visitor = new SchemaBackReferenceRecorder();
        var reference = typeRef("String");
        List<GraphQLSchemaElement> roots = List.of(
                GraphQLArgument.newArgument().name("Test1").type(reference).build(),
                GraphQLArgument.newArgument().name("Test2").type(reference).build());

        new SchemaTraverser().depthFirst(visitor, roots);

        assertThat(visitor.visits()).containsExactly("argument: Test1", "fallback: Test1", "reference: String", "fallback: String",
                "argument: Test2", "fallback: Test2", "backRef: String");
    }

    @Test
    public void findsTypesAndDirectivesReachableFromTheSchemaRoots() throws Exception {
        var schema = usageSchema();
        var usage = SchemaUsageSupport.getSchemaUsage(schema);
        var referenced = List.of("Ref1", "Ref2", "IRef1", "IRef2", "Floating1", "Floating2", "Floating3",
                "RefUnion1", "RefUnion2", "RefByUnionOnly1", "RefByUnionOnly2", "RefInput1", "RefInput2",
                "RefInput3", "RefInput4", "ID", "String", "Int", "__Type", "__Schema", "RefDirectiveObjectType",
                "RefDirectiveInputType", "RefInputTypeDirective", "RefFieldDirective", "RefArgDirective", "RefInputFieldDirective");

        assertThat(referenced).allSatisfy(name -> assertThat(usage.isStronglyReferenced(schema, name)).as(name).isTrue());
        assertThat(usage.getUnReferencedElements(schema)).extracting(element -> element.getName()).containsExactlyInAnyOrder(
                "UnIRef1", "UnRef1", "UnRefDirectiveInputType", "UnRefEnum1", "UnRefHangingInputType", "UnRefHangingInputType2",
                "UnRefHangingInputType3", "UnRefHangingType", "UnRefHangingType2", "UnRefInput1",
                "UnRefFieldDirective", "UnRefInputTypeDirective", "UnRefHangingArgDirective");
    }

    @Test
    public void countsReferencesBySchemaElementKind() throws Exception {
        var usage = SchemaUsageSupport.getSchemaUsage(usageSchema());

        assertThat(usage.getOutputFieldReferenceCounts()).containsEntry("Ref1", 1);
        assertThat(usage.getFieldReferenceCounts()).containsEntry("Ref1", 1).containsEntry("RefInput1", 3)
                .doesNotContainKeys("UnRef1", "UnRefInput1");
        assertThat(usage.getUnionReferenceCounts()).containsEntry("Ref1", 2);
        assertThat(usage.getInputFieldReferenceCounts()).containsEntry("RefInput1", 3).doesNotContainKey("Ref1");
        assertThat(usage.getArgumentReferenceCounts()).containsEntry("RefInput1", 1);
        assertThat(usage.getDirectiveReferenceCounts()).doesNotContainKey("UnRefFieldDirective");
    }

    @Test
    public void countsHangingReferencesWithoutMarkingThemAsStrong() throws Exception {
        var schema = usageSchema();
        var usage = SchemaUsageSupport.getSchemaUsage(schema);
        var hanging = List.of("UnRefHangingType", "UnRefHangingType2", "UnRefHangingType3", "UnRefHangingInputType",
                "UnRefHangingInputType2", "UnRefHangingInputType3", "UnRefHangingArgDirective");

        assertThat(hanging).allSatisfy(name -> assertThat(usage.isStronglyReferenced(schema, name)).as(name).isFalse());
        assertThat(usage.getDirectiveReferenceCounts()).containsEntry("UnRefHangingArgDirective", 2);
        assertThat(usage.getArgumentReferenceCounts()).containsEntry("UnRefHangingInputType", 1).containsEntry("UnRefHangingInputType3", 3);
        assertThat(usage.getFieldReferenceCounts()).containsEntry("UnRefHangingType2", 2);
    }

    @Test
    public void countsAppliedDirectivesWhenLegacyDirectivesWereCleared() throws Exception {
        var updated = new SchemaTransformer().transform(usageSchema(), new PreserveAppliedSchemaDirective().toTypeVisitor());

        assertThat(SchemaUsageSupport.getSchemaUsage(updated).isStronglyReferenced(updated, "RefFieldDirective")).isTrue();
    }

    @Test
    public void appliesOutputFieldVisibilityWhenPrintingTheSchema() throws Exception {
        var starWars = StarWarsContractFixture.graphQL().getGraphQLSchema();
        var queryOnly = GraphQLSchema.newSchema().query(starWars.getQueryType()).codeRegistry(starWars.getCodeRegistry()).build();
        var blocked = BlockedFields.newBlock().addPatterns(List.of("Droid\\.id", "Character\\.name", "QueryType\\.hero")).build();

        assertPrintVisibility(queryOnly, blocked, 4171);
    }

    @Test
    public void appliesInputFieldVisibilityWhenPrintingTheSchema() throws Exception {
        var blocked = BlockedFields.newBlock().addPattern("InputType\\.closedField").build();

        assertPrintVisibility(schema(INPUT_VISIBILITY), blocked, 4176);
    }

    @Test
    public void preservesSdlExtensionNodesWhenModifyingTheirProperties() {
        var extension = Parser.parse(DOCUMENTS.text("preserves-sdl-extension-nodes-when-modifying-their-properties-schema"));

        var updated = (Document) new AstTransformer().transform(extension, new SdlExtensionChanges());

        assertThat(updated.getDefinitions()).extracting(Object::getClass).containsExactly(SchemaExtensionDefinition.class,
                ObjectTypeExtensionDefinition.class, InputObjectTypeExtensionDefinition.class, InterfaceTypeExtensionDefinition.class,
                EnumTypeExtensionDefinition.class, ScalarTypeExtensionDefinition.class, UnionTypeExtensionDefinition.class);
        assertThat(AstPrinter.printAst(updated).trim()).isEqualTo(DOCUMENTS.text("preserves-sdl-extension-nodes-when-modifying-their-properties-schema-2").trim());
    }

    private static void assertPrintVisibility(GraphQLSchema schema, GraphqlFieldVisibility blocked, int id) throws Exception {
        var printer = new SchemaPrinter(SchemaPrinter.Options.defaultOptions().includeDirectives(false));
        var expected = fixture(id).strings("expected");

        assertThat(printer.print(withVisibility(schema, DEFAULT_FIELD_VISIBILITY))).isEqualTo(expected.get(0));
        assertThat(printer.print(withVisibility(schema, blocked))).isEqualTo(expected.get(1));
    }

    private static GraphQLSchema withVisibility(GraphQLSchema schema, GraphqlFieldVisibility visibility) {
        var withVisibility = schema.getCodeRegistry().transform(builder -> builder.fieldVisibility(visibility));
        return schema.transform(builder -> builder.codeRegistry(withVisibility));
    }

    private static GraphQLSchema schema(String source) {
        var wiring = RuntimeWiring.newRuntimeWiring().wiringFactory(new ValidationFixtureWiring(Map.of())).build();
        return new SchemaGenerator().makeExecutableSchema(new SchemaParser().parse(source), wiring);
    }

    private static GraphQLSchema usageSchema() throws Exception {
        return schema(fixture(4077).text("source"));
    }

    private static ContractFixture fixture(int id) throws Exception {
        return ContractFixture.read("/graphql/contract/schema/schema-focused-regressions.yaml").rows("cases")
                .filter(row -> row.text("id").equals(Integer.toString(id))).findFirst().orElseThrow();
    }
}
