package graphql.contract.execution;

import graphql.ExecutionInput;
import graphql.ExecutionResult;
import graphql.GraphQL;
import graphql.Internal;
import graphql.contract.helper.ContractFixture;
import graphql.contract.helper.ContractSchema;
import graphql.schema.DataFetcher;
import graphql.schema.DataFetchingFieldSelectionSet;
import graphql.schema.GraphQLTypeUtil;
import graphql.schema.SelectedField;
import graphql.schema.idl.RuntimeWiring;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.stream.Stream;

import static graphql.contract.helper.ContractAssertions.assertSuccessfulResult;
import static org.assertj.core.api.Assertions.assertThat;

@Internal
public class SelectionSetContractTest {
    private static final ContractFixture DOCUMENTS = ContractFixture.read(
            "/graphql/contract/execution/selection-set-documents.yaml");

    private static final String RELAY_SCHEMA = DOCUMENTS.text("relay-schema");
    private static final String RELAY_QUERY = DOCUMENTS.text("relay-query");
    private static final List<String> RELAY_FIELDS = List.of(
            "nodes", "nodes/key", "nodes/summary", "nodes/status", "nodes/status/name", "nodes/stuff",
            "nodes/stuff/name", "edges", "edges/cursor", "edges/node", "edges/node/description",
            "edges/node/status", "edges/node/status/name", "totalCount");
    private static final List<String> QUALIFIED_RELAY_FIELDS = List.of(
            "ThingConnection.nodes", "ThingConnection.nodes/Thing.key", "ThingConnection.nodes/Thing.summary",
            "ThingConnection.nodes/Thing.status", "ThingConnection.nodes/Thing.status/Status.name",
            "ThingConnection.nodes/Thing.stuff", "ThingConnection.nodes/Thing.stuff/Stuff.name",
            "ThingConnection.edges", "ThingConnection.edges/ThingEdge.cursor", "ThingConnection.edges/ThingEdge.node",
            "ThingConnection.edges/ThingEdge.node/Thing.description", "ThingConnection.edges/ThingEdge.node/Thing.status",
            "ThingConnection.edges/ThingEdge.node/Thing.status/Status.name", "ThingConnection.totalCount");
    private static final String PET_SCHEMA = DOCUMENTS.text("pet-schema");
    private static final String ALL_PETS = "[Bird, Cat, Dog].";

    @Test
    public void globPatternsMatchSingleAndNestedSelectionPaths() {
        AtomicReference<DataFetchingFieldSelectionSet> observed = new AtomicReference<>();
        GraphQL graphQL = ContractSchema.graphQL(DOCUMENTS.text("glob-patterns-match-single-and-nested-selection-paths-schema"), RuntimeWiring.newRuntimeWiring().type("Query", query -> query
                .dataFetcher("human", environment -> {
                    observed.set(environment.getSelectionSet());
                    return Map.of("name", "Luke", "appearsIn", List.of("JEDI"));
                })).build());
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("glob-patterns-match-single-and-nested-selection-paths-query")).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulResult(result);
        DataFetchingFieldSelectionSet fields = observed.get();
        assertThat(List.of("appearsIn", "appearsIn*", "appearsI?", "appear?In", "app*In", "friends/*",
                "friends/name", "friends/name*", "friends/nam*", "friends/nam?", "friends/friends/name",
                "friends/friends/name*", "friends/friends/*", "friends/friends/**", "**/friends/name",
                "**/name", "*/name")).allMatch(fields::contains);
        assertThat(List.of("", "rubbish", "rubbish*", "rubbish?", "?/name", "friends/friends/rubbish"))
                .noneMatch(fields::contains);
        assertThat(fields.contains(null)).isFalse();
        assertThat(fields.containsAllOf("name")).isTrue();
        assertThat(fields.containsAllOf("name", "appearsIn", "friends")).isTrue();
        assertThat(fields.containsAllOf("name", "appearsIn", "friends", "missing")).isFalse();
        assertThat(fields.containsAnyOf("name")).isTrue();
        assertThat(fields.containsAnyOf("name", "appearsIn", "friends", "missing")).isTrue();
        assertThat(fields.containsAnyOf("missing")).isFalse();
        assertThat(fields.containsAnyOf("missing", "alsoMissing")).isFalse();
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("relaySelectionScenarios")
    public void relaySelectionsAreAvailableInsideTheConnectionFetcher(
            String scenario, Consumer<DataFetchingFieldSelectionSet> verify) {
        AtomicReference<DataFetchingFieldSelectionSet> observed = new AtomicReference<>();
        GraphQL graphQL = ContractSchema.graphQL(RELAY_SCHEMA, RuntimeWiring.newRuntimeWiring().type("Query", query -> query
                .dataFetcher("things", environment -> {
                    observed.set(environment.getSelectionSet());
                    return Map.of("totalCount", 0);
                })).build());
        ExecutionInput input = ExecutionInput.newExecutionInput(RELAY_QUERY).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulResult(result);
        verify.accept(observed.get());
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("petSelectionScenarios")
    public void normalizedSelectionsAreAvailableAtTheMatchingFetcher(String scenario, String query, String field,
            Consumer<DataFetchingFieldSelectionSet> verify) {
        AtomicReference<DataFetchingFieldSelectionSet> observed = new AtomicReference<>();
        GraphQL graphQL = petGraphQL(field, observed);
        ExecutionInput input = ExecutionInput.newExecutionInput(query).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulResult(result);
        verify.accept(observed.get());
    }

    @Test
    public void mutationFetcherSeesAllImmediateSelectionsInRequestOrder() {
        GraphQL graphQL = ContractSchema.graphQL(DOCUMENTS.text("mutation-fetcher-sees-all-immediate-selections-in-request-order-schema"), RuntimeWiring.newRuntimeWiring().type("Mutation", mutation -> mutation.dataFetcher("mutate",
                environment -> Map.of("selectedFieldNames", environment.getSelectionSet().getImmediateFields()
                        .stream().map(SelectedField::getName).toList()))).build());
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("mutation-fetcher-sees-all-immediate-selections-in-request-order-query")).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulResult(result);
        assertThat(result.<Map<String, Map<String, Object>>>getData().get("mutate"))
                .containsEntry("selectedFieldNames", List.of("selectedFieldNames", "b", "c"));
    }

    @Test
    public void covariantFieldsExposeSelectionsWithBothConcreteReturnTypes() {
        AtomicReference<DataFetchingFieldSelectionSet> observed = new AtomicReference<>();
        GraphQL graphQL = ContractSchema.graphQL(DOCUMENTS.text("covariant-fields-expose-selections-with-both-concrete-return-types-schema"), RuntimeWiring.newRuntimeWiring().type("Query", query -> query.dataFetcher("animal", environment -> {
                    observed.set(environment.getSelectionSet());
                    return Map.of("parent", Map.of("name", "Lassie"));
                })).type("Animal", type -> type.typeResolver(environment -> environment.getSchema().getObjectType("Dog"))).build());
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("covariant-fields-expose-selections-with-both-concrete-return-types-query")).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulResult(result);
        assertThat(observed.get().containsAllOf("parent", "parent/name", "*Cat*.parent/*Cat*.name",
                "*Dog*.parent/*Dog*.name")).isTrue();
    }

    private static Stream<Arguments> relaySelectionScenarios() {
        return Stream.of(
                relay("paths and type information", fields -> {
                    SelectedField nodes = singleField(fields, "nodes");
                    assertThat(nodes.getName()).isEqualTo("nodes");
                    assertThat(GraphQLTypeUtil.simplePrint(nodes.getType())).isEqualTo("[Thing]");
                    DataFetchingFieldSelectionSet nested = nodes.getSelectionSet();
                    assertThat(nested.containsAllOf("key", "summary", "status", "status/name", "status*", "status/*")).isTrue();
                    assertThat(nested.containsAnyOf("createdDate", "lastUpdatedDate")).isFalse();
                    assertThat(GraphQLTypeUtil.simplePrint(singleField(nested, "key").getType())).isEqualTo("String");
                    SelectedField status = singleField(nested, "status");
                    assertThat(GraphQLTypeUtil.simplePrint(status.getType())).isEqualTo("Status");
                    assertThat(status.getSelectionSet().contains("name")).isTrue();
                    assertThat(GraphQLTypeUtil.simplePrint(singleField(nested, "status/name").getType())).isEqualTo("String");
                }),
                relay("glob child fields and their types", fields -> {
                    List<SelectedField> children = fields.getFields("nodes/*").stream()
                            .sorted(Comparator.comparing(SelectedField::getName)).toList();
                    assertThat(children).extracting(SelectedField::getName).containsExactly("key", "status", "stuff", "summary");
                    assertThat(children).extracting(field -> GraphQLTypeUtil.simplePrint(field.getType()))
                            .containsExactly("String", "Status", "Stuff", "String");
                    SelectedField name = singleField(children.get(1).getSelectionSet(), "name");
                    assertThat(GraphQLTypeUtil.simplePrint(name.getType())).isEqualTo("String");
                    assertThat(name.getSelectionSet().getFields()).isEmpty();
                }),
                relay("recursive glob lists all qualified names", fields -> {
                    assertThat(fields.getFields()).extracting(SelectedField::getFullyQualifiedName)
                            .containsExactlyInAnyOrderElementsOf(QUALIFIED_RELAY_FIELDS);
                    assertThat(fields.getFields("**")).extracting(SelectedField::getFullyQualifiedName)
                            .containsExactlyInAnyOrderElementsOf(QUALIFIED_RELAY_FIELDS);
                    assertThat(fields.getFields()).extracting(SelectedField::getQualifiedName)
                            .containsExactlyInAnyOrderElementsOf(RELAY_FIELDS);
                    assertThat(fields.getFields("**")).extracting(SelectedField::getQualifiedName)
                            .containsExactlyInAnyOrderElementsOf(RELAY_FIELDS);
                }),
                relay("preorder list", SelectionSetContractTest::assertPreorder),
                relay("immediate fields then preorder list", fields -> {
                    assertThat(fields.getImmediateFields()).extracting(SelectedField::getQualifiedName)
                            .containsExactly("nodes", "edges", "totalCount");
                    assertPreorder(fields);
                }));
    }

    private static Stream<Arguments> petSelectionScenarios() {
        return Stream.of(
                pet("normalized interface selections", DOCUMENTS.text("pet-selection-scenarios-query"), "pet", fields -> {
                    assertThat(fields.containsAllOf("name", "lead", "*Dog*.name", "*Cat*.name", "*Bird*.name",
                            "*Bird*.*", "*name", "lead/material")).isTrue();
                    assertThat(fields.contains("notPresent")).isFalse();
                    assertThat(fields.containsAnyOf("name", "lead", "notPresent")).isTrue();
                    assertThat(fields.containsAllOf("name", "lead", "notPresent")).isFalse();
                    assertNames(fields.getFields("name"), ALL_PETS + "name", "n1:Cat.name", "n2:Cat.name");
                    assertNames(fields.getFields("*Dog*.name"), ALL_PETS + "name");
                    assertThat(fields.getFieldsGroupedByResultKey("name")).containsOnlyKeys("name", "n1", "n2");
                    SelectedField lead = singleField(fields, "*lead*");
                    assertNames(List.of(lead), ALL_PETS + "lead");
                    assertThat(lead.getSelectionSet().contains("material")).isTrue();
                    assertThat(lead.getSelectionSet().contains("rubbish")).isFalse();
                    SelectedField material = singleField(fields, "lead/material");
                    assertNames(List.of(material), "Lead.material");
                    assertThat(material.getParentField().getFullyQualifiedName()).isEqualTo(ALL_PETS + "lead");
                    assertThat(material.getParentField().getSelectionSet().contains("material")).isTrue();
                    assertThat(material.getParentField().getSelectionSet().contains("rubbish")).isFalse();
                    assertThat(fields.getFields("name", "lead**")).hasSize(5);
                }),
                pet("alias grouped by response key", DOCUMENTS.text("pet-selection-scenarios-query-2"), "pet", fields -> {
                    assertNames(fields.getFields("name"), ALL_PETS + "name", "aliasedName:Dog.name");
                    assertNames(fields.getFields(), ALL_PETS + "name", "aliasedName:Dog.name");
                    assertThat(fields.getFieldsGroupedByResultKey()).containsOnlyKeys("name", "aliasedName");
                }),
                pet("normalized union selections", DOCUMENTS.text("pet-selection-scenarios-query-3"), "petUnion", fields -> {
                    assertThat(fields.containsAllOf("name", "meow", "pet", "pet/name", "pet/woof", "pet/meow",
                            "pet/lead", "pet/lead/material")).isTrue();
                    assertNames(fields.getFields("name"), "[Cat, Dog].name");
                }),
                pet("normalized concrete selections", DOCUMENTS.text("pet-selection-scenarios-query-4"), "leads", fields -> {
                    assertThat(fields.containsAllOf("material", "material*", "material**")).isTrue();
                    assertNames(fields.getFields("material*"), "Lead.material");
                    assertThat(fields.getFieldsGroupedByResultKey("material")).containsOnlyKeys("material");
                }),
                pet("arguments by response key", DOCUMENTS.text("pet-selection-scenarios-query-5"), "pet", fields -> {
                    assertNames(fields.getFields("name"), ALL_PETS + "name", "n1:Cat.name", "n2:Cat.name");
                    Map<String, List<SelectedField>> grouped = fields.getFieldsGroupedByResultKey("name");
                    assertThat(grouped).containsOnlyKeys("name", "n1", "n2");
                    assertThat(grouped.get("name").get(0).getArguments()).containsEntry("nameArg", "OnPet");
                    assertThat(grouped.get("n1").get(0).getArguments()).containsEntry("nameArg", "OnCatN1");
                    assertThat(grouped.get("n2").get(0).getArguments()).containsEntry("nameArg", "OnCatN2");
                }),
                pet("possible object types", DOCUMENTS.text("pet-selection-scenarios-query-6"), "pet", fields -> {
                    SelectedField name = singleField(fields, "name");
                    assertThat(name.getObjectTypeNames()).containsExactly("Bird", "Cat", "Dog");
                    assertThat(name.getName()).isEqualTo("name");
                }),
                pet("overlapping inline and named fragments", DOCUMENTS.text("pet-selection-scenarios-query-7"), "pet", fields -> assertNames(fields.getFields("name"), ALL_PETS + "name")),
                pet("immediate selections at each level", DOCUMENTS.text("pet-selection-scenarios-query-8"), "pet", fields -> {
                    assertNames(fields.getImmediateFields(), "Cat.meow", "Dog.woof", ALL_PETS + "lead", ALL_PETS + "name");
                    assertNames(singleField(fields, "lead").getSelectionSet().getImmediateFields(), "Lead.material");
                }),
                pet("scalar field has no selections", DOCUMENTS.text("pet-selection-scenarios-query-6"), "name", fields ->
                        assertThat(fields.getFields()).isEmpty()),
                pet("nested concrete return type", DOCUMENTS.text("pet-selection-scenarios-query-9"), "lead", fields -> {
                    assertNames(fields.getFields(), "Lead.material");
                    assertNames(fields.getFields("material"), "Lead.material");
                }));
    }

    private static Arguments relay(String scenario, Consumer<DataFetchingFieldSelectionSet> verify) {
        return Arguments.of(scenario, verify);
    }

    private static Arguments pet(String scenario, String query, String field, Consumer<DataFetchingFieldSelectionSet> verify) {
        return Arguments.of(scenario, query, field, verify);
    }

    private static void assertPreorder(DataFetchingFieldSelectionSet fields) {
        assertThat(fields.getFields()).extracting(SelectedField::getQualifiedName).containsExactlyElementsOf(RELAY_FIELDS);
        assertThat(fields.getFields("**")).extracting(SelectedField::getQualifiedName).containsExactlyElementsOf(RELAY_FIELDS);
    }

    private static SelectedField singleField(DataFetchingFieldSelectionSet fields, String pattern) {
        List<SelectedField> selected = fields.getFields(pattern);
        assertThat(selected).hasSize(1);
        return selected.get(0);
    }

    private static void assertNames(List<SelectedField> fields, String... names) {
        assertThat(fields).extracting(SelectionSetContractTest::qualifiedResponseKey).containsExactlyInAnyOrder(names);
    }

    private static String qualifiedResponseKey(SelectedField field) {
        String alias = field.getAlias() == null ? "" : field.getAlias() + ":";
        List<String> typeNames = field.getObjectTypeNames();
        String types = typeNames.size() == 1 ? typeNames.get(0) : typeNames.toString();
        return alias + types + "." + field.getName();
    }

    private static GraphQL petGraphQL(String field, AtomicReference<DataFetchingFieldSelectionSet> observed) {
        Map<String, Object> lead = Map.of("material", "leather");
        Map<String, Object> nested = Map.of("name", "Lassie", "lead", lead);
        Map<String, Object> pet = Map.of("name", "Fido", "lead", lead, "pet", nested);
        return ContractSchema.graphQL(PET_SCHEMA, RuntimeWiring.newRuntimeWiring()
                .type("Query", query -> query.dataFetcher("pet", capture(field, observed, pet))
                        .dataFetcher("petUnion", capture(field, observed, pet))
                        .dataFetcher("leads", capture(field, observed, List.of(lead))))
                .type("Dog", dog -> dog.dataFetcher("name", environment ->
                                capture(field, observed, environment.<Map<String, Object>>getSource().get("name")).get(environment))
                        .dataFetcher("lead", capture(field, observed, lead)))
                .type("Pet", type -> type.typeResolver(environment -> environment.getSchema().getObjectType("Dog")))
                .type("PetUnion", type -> type.typeResolver(environment -> environment.getSchema().getObjectType("Dog")))
                .build());
    }

    private static DataFetcher<Object> capture(String field, AtomicReference<DataFetchingFieldSelectionSet> observed, Object value) {
        return environment -> {
            if (environment.getFieldDefinition().getName().equals(field)) {
                observed.set(environment.getSelectionSet());
            }
            return value;
        };
    }
}
