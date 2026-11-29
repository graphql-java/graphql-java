package graphql.contract.execution;

import graphql.ExecutionInput;
import graphql.GraphQL;
import graphql.Internal;
import graphql.contract.helper.CollectingSubscriber;
import graphql.contract.helper.ContractFixture;
import graphql.contract.helper.ContractSchema;
import graphql.execution.MergedField;
import graphql.execution.incremental.DeferredExecution;
import graphql.incremental.IncrementalExecutionResult;
import graphql.language.Field;
import graphql.language.IntValue;
import graphql.schema.idl.RuntimeWiring;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

@Internal
public class MergedFieldContractTest {
    private static final ContractFixture DOCUMENTS = ContractFixture.read(
            "/graphql/contract/execution/merged-field-documents.yaml");
    private static final String SCHEMA = DOCUMENTS.text("schema");
    private static final Map<String, Object> ROOT = Map.of("s1", Map.of("fa", "leaf"));
    private static final String REPEATED = DOCUMENTS.text("repeated");

    @ParameterizedTest(name = "{0}")
    @MethodSource("singletonSelections")
    public void collectASingleFieldWithItsResultKeyAndSubSelection(String scenario, String query, String fieldName,
                                                                  String resultKey, boolean hasSubSelection, Object data) {
        var captured = new AtomicReference<MergedField>();
        var graphQL = graphQL(fieldName, captured);

        var result = graphQL.execute(ExecutionInput.newExecutionInput(query).root(ROOT).build());

        assertThat(result.getErrors()).isEmpty();
        assertThat(result.<Map<String, Object>>getData()).containsExactlyEntriesOf(Map.of(resultKey, data));
        var merged = captured.get();
        var field = merged.getSingleField();
        checkShape(merged, fieldName, resultKey, field, hasSubSelection);
        assertThat(merged.getFields()).containsExactly(field);
        checkShape(merged, fieldName, resultKey, field, hasSubSelection);
    }

    private static Stream<Arguments> singletonSelections() {
        return Stream.of(
                Arguments.of("unaliased leaf", DOCUMENTS.text("singleton-selections-query"), "fa", "fa", false, "value"),
                Arguments.of("aliased leaf", DOCUMENTS.text("singleton-selections-query-2"), "a1", "alias1", false, "value"),
                Arguments.of("object selection", DOCUMENTS.text("singleton-selections-query-3"), "s1", "s1", true, Map.of("fa", "leaf")));
    }

    private static void checkShape(MergedField merged, String name, String resultKey, Field first, boolean hasSubSelection) {
        assertThat(merged.getName()).isEqualTo(name);
        assertThat(merged.getResultKey()).isEqualTo(resultKey);
        assertThat(merged.getSingleField()).isSameAs(first);
        assertThat(merged.isSingleField()).isTrue();
        assertThat(merged.hasSubSelection()).isEqualTo(hasSubSelection);
    }

    @Test
    public void collectsRepeatedFieldsWithARepresentativeAndNoSubSelection() {
        var captured = new AtomicReference<MergedField>();
        var graphQL = graphQL("fa", captured);

        var result = graphQL.execute(DOCUMENTS.text("collects-repeated-fields-with-a-representative-and-no-sub-selection-query"));

        assertThat(result.getErrors()).isEmpty();
        assertThat(result.<Map<String, Object>>getData()).containsExactlyEntriesOf(Map.of("fa", "value"));
        var merged = captured.get();
        assertThat(merged.getName()).isEqualTo("fa");
        assertThat(merged.getResultKey()).isEqualTo("fa");
        assertThat(merged.isSingleField()).isFalse();
        assertThat(merged.hasSubSelection()).isFalse();
        assertThat(merged.getFields()).hasSize(2);
        assertThat(merged.getSingleField()).isSameAs(merged.getFields().get(0));
        assertThat(merged.getFields().get(1)).isNotSameAs(merged.getFields().get(0));
        assertThat(merged.getArguments()).singleElement().satisfies(arg ->
                assertThat(((IntValue) arg.getValue()).getValue()).isOne());
    }

    @Test
    public void buildsASingletonMergedFieldFromAnExecutingObjectField() {
        var captured = new AtomicReference<MergedField>();
        var graphQL = graphQL("s1", captured);

        var result = graphQL.execute(ExecutionInput.newExecutionInput(DOCUMENTS.text("singleton-selections-query-3")).root(ROOT).build());

        assertThat(result.getErrors()).isEmpty();
        var field = captured.get().getSingleField();
        var rebuilt = MergedField.newMergedField().addField(field).build();
        checkShape(rebuilt, "s1", "s1", field, true);
        assertThat(rebuilt.getFields()).containsExactly(field);
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"add twice", "add first then add a list", "add a list"})
    public void buildsAMergedFieldFromActualFieldOccurrences(String creation) {
        var captured = new AtomicReference<MergedField>();
        var graphQL = graphQL("fa", captured);

        var result = graphQL.execute(REPEATED);

        assertThat(result.getErrors()).isEmpty();
        var fields = captured.get().getFields();
        var saw = rebuild(fields, creation);
        var expected = creation.equals("add twice") ? fields.subList(0, 2) : fields;
        assertThat(saw.getName()).isEqualTo("fa");
        assertThat(saw.getResultKey()).isEqualTo("fa");
        assertThat(saw.getSingleField()).isSameAs(fields.get(0));
        assertThat(saw.isSingleField()).isFalse();
        assertThat(saw.getFields()).containsExactlyElementsOf(expected);
    }

    private static MergedField rebuild(List<Field> fields, String creation) {
        var builder = MergedField.newMergedField();
        return switch (creation) {
            case "add twice" -> builder.addField(fields.get(0)).addField(fields.get(1)).build();
            case "add first then add a list" -> builder.addField(fields.get(0)).fields(fields.subList(1, 3)).build();
            case "add a list" -> builder.fields(fields).build();
            default -> throw new IllegalArgumentException(creation);
        };
    }

    @Test
    public void addingAFieldToAnExistingMergedFieldCreatesANewInstance() {
        var captured = new AtomicReference<MergedField>();
        var graphQL = graphQL("fa", captured);

        var result = graphQL.execute(DOCUMENTS.text("adding-a-field-to-an-existing-merged-field-creates-a-new-instance-query"));

        assertThat(result.getErrors()).isEmpty();
        var occurrences = captured.get().getFields();
        var existing = MergedField.newMergedField(occurrences.get(0)).build();
        var extended = existing.transform(builder -> builder.addField(occurrences.get(1)));
        assertThat(existing.getName()).isEqualTo("fa");
        assertThat(existing.getFields()).containsExactly(occurrences.get(0));
        assertThat(existing.getDeferredExecutions()).isEmpty();
        assertThat(extended).isNotSameAs(existing);
        assertThat(extended.getName()).isEqualTo("fa");
        assertThat(extended.getSingleField()).isSameAs(occurrences.get(0));
        assertThat(extended.getFields()).containsExactlyElementsOf(occurrences);
        assertThat(extended.getDeferredExecutions()).isEmpty();
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("deferredFieldBuilders")
    public void rebuildsCollectedFieldsWithTheirDeferredExecutionMetadata(String scenario, String query, List<String> labels) {
        var captured = new AtomicReference<MergedField>();
        var graphQL = graphQL("fa", captured);
        var input = ExecutionInput.newExecutionInput(query);
        GraphQL.unusualConfiguration(input).incrementalSupport().enableIncrementalSupport(true);

        var result = graphQL.execute(input.build());

        assertThat(result.getErrors()).isEmpty();
        if (result instanceof IncrementalExecutionResult incremental) {
            assertThat(CollectingSubscriber.collect(incremental.getIncrementalItemPublisher())).isNotEmpty();
        }
        var field = captured.get();
        assertThat(field.getDeferredExecutions()).extracting(DeferredExecution::getLabel).containsExactlyElementsOf(labels);
        var builder = MergedField.newMergedField().addField(field.getSingleField());
        if (scenario.equals("empty list") || scenario.equals("both in a list")) {
            builder.addDeferredExecutions(field.getDeferredExecutions());
        } else {
            field.getDeferredExecutions().forEach(builder::addDeferredExecution);
        }
        var rebuilt = builder.build();
        assertThat(rebuilt.getName()).isEqualTo("fa");
        assertThat(rebuilt.getSingleField()).isSameAs(field.getSingleField());
        assertThat(rebuilt.getDeferredExecutions()).containsExactlyElementsOf(field.getDeferredExecutions());
    }

    private static Stream<Arguments> deferredFieldBuilders() {
        String two = DOCUMENTS.text("deferred-field-builders-query");
        return Stream.of(
                Arguments.of("empty list", DOCUMENTS.text("singleton-selections-query"), List.of()),
                Arguments.of("both in a list", two, List.of("defer1", "defer2")),
                Arguments.of("one deferred execution", DOCUMENTS.text("deferred-field-builders-query-2"), List.of("defer1")),
                Arguments.of("two separate additions", two, List.of("defer1", "defer2")));
    }

    private static GraphQL graphQL(String field, AtomicReference<MergedField> captured) {
        var wiring = RuntimeWiring.newRuntimeWiring().type("Query", type -> type.dataFetcher(field, env -> {
            captured.set(env.getMergedField());
            return field.equals("s1") ? ROOT.get("s1") : "value";
        })).build();
        return ContractSchema.graphQL(SCHEMA, wiring);
    }
}
