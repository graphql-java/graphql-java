package graphql.contract.schema;

import graphql.AssertException;
import graphql.Internal;
import graphql.contract.helper.ContractFixture;
import graphql.contract.helper.ValidationFixtureWiring;
import graphql.language.TypeKind;
import graphql.schema.GraphQLSchema;
import graphql.schema.diff.DiffCategory;
import graphql.schema.diff.DiffEvent;
import graphql.schema.diff.DiffLevel;
import graphql.schema.diff.SchemaDiff;
import graphql.schema.diff.SchemaDiffSet;
import graphql.schema.diff.reporting.CapturingReporter;
import graphql.schema.idl.RuntimeWiring;
import graphql.schema.idl.SchemaGenerator;
import graphql.schema.idl.SchemaParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

@Internal
public class SchemaDiffContractTest {
    private static final ContractFixture DOCUMENTS = ContractFixture.read(
            "/graphql/contract/schema/schema-diff-documents.yaml");
    private static final RuntimeWiring WIRING = RuntimeWiring.newRuntimeWiring()
            .wiringFactory(new ValidationFixtureWiring()).build();
    private static final String CHANGE_INPUT = DOCUMENTS.text("change-input");
    private static final String CHANGE_OUTPUT = DOCUMENTS.text("change-output");
    private static final String BEFORE_DIRECTIVE_REMOVAL = DOCUMENTS.text("before-directive-removal");
    private static final String AFTER_DIRECTIVE_REMOVAL = DOCUMENTS.text("after-directive-removal");
    private static final SchemaDiff.Options ENFORCE_DIRECTIVES = SchemaDiff.Options.defaultOptions().enforceDirectives();

    @ParameterizedTest(name = "{0}")
    @MethodSource("schemaDiffs")
    public void detectsSchemaDifferences(String label, ContractFixture fixture) throws Exception {
        GraphQLSchema oldSchema = loadSchema(fixture, "old");
        GraphQLSchema newSchema = loadSchema(fixture, "new");

        CapturingReporter byIntrospection = report(new SchemaDiff(), SchemaDiffSet.diffSetFromIntrospection(oldSchema, newSchema));
        CapturingReporter bySdl = report(new SchemaDiff(), SchemaDiffSet.diffSetFromSdl(oldSchema, newSchema));

        assertThat(bySdl.getBreakages()).usingRecursiveComparison().isEqualTo(byIntrospection.getBreakages());
        assertThat(bySdl.getDangers()).usingRecursiveComparison().isEqualTo(byIntrospection.getDangers());
        checkCount(fixture, "breakageCount", byIntrospection.getBreakageCount());
        checkCount(fixture, "dangerCount", byIntrospection.getDangerCount());
        fixture.rows("events").forEach(event -> checkEventExpectation(byIntrospection, event));
        fixture.rows("allEvents").forEach(event -> checkAllEvents(byIntrospection, event));
        fixture.rows("fieldAdditions").forEach(event -> checkFieldAddition(byIntrospection, event));
        fixture.rows("typeAdditions").forEach(event -> checkTypeAddition(byIntrospection, event));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("typeChanges")
    public void checksInputOrOutputTypeChanges(
            String label, String template, String from, String to, List<DiffCategory> forward, List<DiffCategory> reverse) {
        String before = template.formatted(from);
        String after = template.formatted(to);
        SchemaDiff diff = new SchemaDiff();

        assertThat(report(diff, SchemaDiffSet.diffSetFromSdl(before, before)).getBreakages()).isEmpty();
        assertThat(report(diff, SchemaDiffSet.diffSetFromSdl(before, after)).getBreakages())
                .extracting(DiffEvent::getCategory).containsExactlyElementsOf(forward);
        assertThat(report(diff, SchemaDiffSet.diffSetFromSdl(after, before)).getBreakages())
                .extracting(DiffEvent::getCategory).containsExactlyElementsOf(reverse);
    }

    @Test
    public void canDisableDirectiveDiffs() {
        SchemaDiffSet schemas = SchemaDiffSet.diffSetFromSdl(
                DOCUMENTS.text("can-disable-directive-diffs-schema"),
                DOCUMENTS.text("can-disable-directive-diffs-schema-2"));

        assertThat(report(new SchemaDiff(), schemas).getBreakages()).isEmpty();
        assertThat(report(new SchemaDiff(ENFORCE_DIRECTIVES), schemas).getBreakages())
                .extracting(DiffEvent::getCategory).containsExactly(DiffCategory.MISSING);
    }

    @Test
    public void directiveDiffsReportMissingAndChangedArguments() {
        SchemaDiff diff = new SchemaDiff(ENFORCE_DIRECTIVES);
        String before = DOCUMENTS.text("directive-diffs-report-missing-and-changed-arguments-schema");
        String missingDirective = DOCUMENTS.text("directive-diffs-report-missing-and-changed-arguments-schema-2");
        String missingArgument = DOCUMENTS.text("directive-diffs-report-missing-and-changed-arguments-schema-3");
        String changedArgument = DOCUMENTS.text("directive-diffs-report-missing-and-changed-arguments-schema-4");

        assertThat(report(diff, SchemaDiffSet.diffSetFromSdl(before, missingDirective)).getBreakages())
                .extracting(DiffEvent::getCategory).containsExactly(DiffCategory.MISSING);
        assertThat(report(diff, SchemaDiffSet.diffSetFromSdl(before, missingArgument)).getBreakages())
                .extracting(DiffEvent::getCategory).containsExactly(DiffCategory.MISSING);
        assertThat(report(diff, SchemaDiffSet.diffSetFromSdl(before, changedArgument)).getBreakages())
                .extracting(DiffEvent::getCategory).containsExactly(DiffCategory.INVALID);
    }

    @Test
    public void returnValueCountsBreakingChanges() {
        GraphQLSchema first = schema(DOCUMENTS.text("directive-diffs-report-missing-and-changed-arguments-schema-2"));
        GraphQLSchema second = schema(DOCUMENTS.text("return-value-counts-breaking-changes-schema"));

        assertThat(report(new SchemaDiff(), SchemaDiffSet.diffSetFromIntrospection(first, first)).getBreakageCount()).isZero();
        assertThat(report(new SchemaDiff(), SchemaDiffSet.diffSetFromIntrospection(first, second)).getBreakageCount()).isEqualTo(1);
    }

    @Test
    public void directivesAreBreakingWhenEnforced() {
        SchemaDiffSet schemas = SchemaDiffSet.diffSetFromSdl(schema(BEFORE_DIRECTIVE_REMOVAL), schema(AFTER_DIRECTIVE_REMOVAL));

        CapturingReporter actual = report(new SchemaDiff(ENFORCE_DIRECTIVES), schemas);

        assertThat(actual.getDangers()).isEmpty();
        assertThat(actual.getBreakages()).extracting(DiffEvent::getCategory).containsExactly(DiffCategory.MISSING);
    }

    @Test
    public void directiveEnforcementRequiresSdl() {
        SchemaDiffSet schemas = SchemaDiffSet.diffSetFromIntrospection(schema(BEFORE_DIRECTIVE_REMOVAL), schema(AFTER_DIRECTIVE_REMOVAL));

        Throwable failure = catchThrowable(() -> report(new SchemaDiff(ENFORCE_DIRECTIVES), schemas));

        assertThat(failure).isInstanceOf(AssertException.class);
    }

    public static Stream<Arguments> schemaDiffs() throws Exception {
        return ContractFixture.read("/graphql/contract/schema/schema-diff-cases.yaml").rows("cases")
                .map(test -> Arguments.of("Spock " + test.text("id"), test));
    }

    public static Stream<Arguments> typeChanges() {
        return Stream.of(
                Arguments.of("Spock 3469", CHANGE_INPUT, "[String]", "[String]!", List.of(DiffCategory.STRICTER), List.of()),
                Arguments.of("Spock 3470", CHANGE_OUTPUT, "[String]", "[String]!", List.of(), List.of(DiffCategory.STRICTER)),
                Arguments.of("Spock 3471", CHANGE_INPUT, "String!", "[String]!", List.of(DiffCategory.INVALID), List.of(DiffCategory.INVALID)),
                Arguments.of("Spock 3472", CHANGE_OUTPUT, "String!", "[String]!", List.of(DiffCategory.INVALID), List.of(DiffCategory.INVALID)));
    }

    private static GraphQLSchema loadSchema(ContractFixture fixture, String prefix) {
        return schema(fixture.text(prefix + "Schema"));
    }

    private static GraphQLSchema schema(String sdl) {
        return new SchemaGenerator().makeExecutableSchema(new SchemaParser().parse(sdl), WIRING);
    }

    private static CapturingReporter report(SchemaDiff diff, SchemaDiffSet schemas) {
        CapturingReporter reporter = new CapturingReporter();
        int breaking = diff.diffSchema(schemas, reporter);
        assertThat(breaking).isEqualTo(reporter.getBreakageCount());
        return reporter;
    }

    private static void checkCount(ContractFixture fixture, String key, int actual) {
        if (fixture.has(key)) {
            assertThat(actual).as(key).isEqualTo(fixture.integer(key));
        }
    }

    private static List<DiffEvent> events(CapturingReporter report, ContractFixture fixture) {
        return fixture.text("kind").equals("dangers") ? report.getDangers() : report.getBreakages();
    }

    private static void checkEventExpectation(CapturingReporter report, ContractFixture fixture) {
        DiffEvent event = events(report, fixture).get(fixture.integer("index"));
        checkAttribute(fixture, "category", event.getCategory().name());
        checkAttribute(fixture, "typeKind", event.getTypeKind().name());
        checkAttribute(fixture, "typeName", event.getTypeName());
        checkAttribute(fixture, "fieldName", event.getFieldName());
        if (fixture.has("component")) {
            assertThat(event.getComponents()).contains(fixture.text("component"));
        }
    }

    private static void checkAttribute(ContractFixture fixture, String name, String actual) {
        if (fixture.has(name)) {
            assertThat(actual).as(name).isEqualTo(fixture.text(name));
        }
    }

    private static void checkAllEvents(CapturingReporter report, ContractFixture fixture) {
        List<DiffEvent> selected = events(report, fixture);
        assertThat(selected).isNotEmpty().extracting(DiffEvent::getCategory)
                .containsOnly(DiffCategory.valueOf(fixture.text("category")));
    }

    private static void checkFieldAddition(CapturingReporter report, ContractFixture fixture) {
        List<DiffEvent> additions = report.getInfos().stream()
                .filter(event -> fixture.text("typeName").equals(event.getTypeName()))
                .filter(event -> fixture.text("fieldName").equals(event.getFieldName()))
                .toList();
        assertThat(additions).extracting(DiffEvent::getLevel).containsExactly(DiffLevel.INFO, DiffLevel.INFO);
        assertThat(additions.get(1).getCategory()).isEqualTo(DiffCategory.ADDITION);
    }

    private static void checkTypeAddition(CapturingReporter report, ContractFixture fixture) {
        assertThat(report.getInfos()).anySatisfy(event -> {
            assertThat(event.getCategory()).isEqualTo(DiffCategory.ADDITION);
            assertThat(event.getTypeKind()).isEqualTo(TypeKind.valueOf(fixture.text("kind")));
            assertThat(event.getTypeName()).isEqualTo(fixture.text("typeName"));
            assertThat(event.getLevel()).isEqualTo(DiffLevel.INFO);
        });
    }
}
