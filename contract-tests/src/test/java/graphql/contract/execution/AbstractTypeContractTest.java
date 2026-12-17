package graphql.contract.execution;

import graphql.ExecutionInput;
import graphql.ExecutionResult;
import graphql.GraphQL;
import graphql.GraphQLException;
import graphql.Internal;
import graphql.TypeResolutionEnvironment;
import graphql.UnresolvedTypeError;
import graphql.contract.helper.ContractFixture;
import graphql.contract.helper.ContractSchema;
import graphql.execution.DataFetcherResult;
import graphql.schema.DataFetcher;
import graphql.schema.GraphQLArgument;
import graphql.schema.GraphQLFieldsContainer;
import graphql.schema.GraphQLSchema;
import graphql.schema.TypeResolver;
import graphql.schema.idl.RuntimeWiring;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

import static graphql.contract.helper.ContractAssertions.assertSuccessfulData;
import static java.util.Collections.singletonMap;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@Internal
public class AbstractTypeContractTest {
    private static final ContractFixture DOCUMENTS = ContractFixture.read(
            "/graphql/contract/execution/abstract-type-documents.yaml");

    private static final String INTERFACE_HIERARCHY = DOCUMENTS.text("interface-hierarchy");
    private static final String EVENT_SCHEMA = DOCUMENTS.text("event-schema");
    private static final String CHOOSABLE_SCHEMA = DOCUMENTS.text("choosable-schema");
    private static final String PET_SCHEMA = DOCUMENTS.text("pet-schema");

    @ParameterizedTest(name = "{0}")
    @MethodSource("interfaceArgumentDefaults")
    public void implementingFieldsCanUseDifferentArgumentDefaults(
            String scenario, boolean implementingInterface, String accountDefault, String hostDefault) {
        String hostKind = implementingInterface ? "interface" : "type";
        String concreteType = implementingInterface ? "Service" : "Host";
        String service = implementingInterface
                ? DOCUMENTS.text("implementing-fields-can-use-different-argument-defaults-schema").formatted(hostDefault)
                : "";
        String sdl = DOCUMENTS.text("implementing-fields-can-use-different-argument-defaults-schema-2").formatted(accountDefault, hostKind, hostDefault, service);
        TypeResolver resolver = environment -> environment.getSchema().getObjectType(concreteType);
        AtomicReference<List<Integer>> defaults = new AtomicReference<>();
        RuntimeWiring.Builder wiring = RuntimeWiring.newRuntimeWiring()
                .type("Account", type -> type.typeResolver(resolver))
                .type("Query", type -> type.dataFetcher("account", environment -> Map.of()))
                .type(concreteType, type -> type.dataFetcher("memberOf", environment -> {
                    GraphQLSchema schema = environment.getGraphQLSchema();
                    defaults.set(Arrays.asList(argumentDefault(schema, "Account"), argumentDefault(schema, "Host")));
                    return List.of(environment.<Integer>getArgument("limit"));
                }));
        if (implementingInterface) {
            wiring.type("Host", type -> type.typeResolver(resolver));
        }
        GraphQL graphQL = ContractSchema.graphQL(sdl, wiring.build());
        String selection = hostDefault.isEmpty() ? "memberOf(limit: 7)" : "memberOf";
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("implementing-fields-can-use-different-argument-defaults-query") + selection + DOCUMENTS.text("implementing-fields-can-use-different-argument-defaults-query-2")).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("account", Map.of("memberOf", List.of(hostDefault.isEmpty() ? 7 : 150))));
        assertThat(defaults.get()).containsExactly(accountDefault.isEmpty() ? null : 100, hostDefault.isEmpty() ? null : 150);
    }

    private static Integer argumentDefault(GraphQLSchema schema, String typeName) {
        GraphQLFieldsContainer type = schema.getTypeAs(typeName);
        return GraphQLArgument.getArgumentDefaultValue(type.getFieldDefinition("memberOf").getArgument("limit"));
    }

    private static Stream<Arguments> interfaceArgumentDefaults() {
        return Stream.of(
                arguments("object overrides the interface default", false, "= 100", "= 150"),
                arguments("child interface overrides the parent default", true, "= 100", "= 150"),
                arguments("object has no default", false, "= 100", ""),
                arguments("interface has no default", false, "", "= 150"));
    }

    @Test
    public void resolvesAnAbstractFieldToItsConcreteType() {
        GraphQL graphQL = eventSchema(false, false, environment -> {
            Map<String, Object> event = environment.getObject();
            return environment.getSchema().getObjectType(event.containsKey("topic") ? "Conference" : "Concert");
        });
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("resolves-an-abstract-field-to-its-concrete-type-query")).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("event", Map.of("id", "confOne", "topic", "Front-End technologies")));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("unresolvedTypeCases")
    public void reportsUnresolvedAbstractTypesAndBubblesNulls(
            String scenario, boolean union, boolean required, boolean returnsUnrelatedType) {
        TypeResolver resolver = environment -> returnsUnrelatedType ? environment.getSchema().getObjectType("OtherType") : null;
        GraphQL graphQL = eventSchema(union, required, resolver);
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("reports-unresolved-abstract-types-and-bubbles-nulls-query")).build();

        ExecutionResult result = graphQL.execute(input);

        assertThat(result.isDataPresent()).isTrue();
        assertThat(result.<Object>getData()).isEqualTo(required ? null : singletonMap("event", null));
        assertThat(result.getErrors()).singleElement().isInstanceOfSatisfying(UnresolvedTypeError.class,
                error -> assertThat(error.getPath()).containsExactly("event"));
    }

    @Test
    public void typeResolverCanChooseTypeFromSelectedFields() {
        GraphQL graphQL = choosableTypeSchema(environment -> {
            boolean requestsOldBar = !environment.getSelectionSet().getFields("oldBarOnlyField").isEmpty();
            return environment.getSchema().getObjectType(requestsOldBar ? "OldBar" : "NewBar");
        });
        ExecutionInput bothFragments = ExecutionInput.newExecutionInput(DOCUMENTS.text("type-resolver-can-choose-type-from-selected-fields-query")).build();
        ExecutionInput newFragment = ExecutionInput.newExecutionInput(DOCUMENTS.text("type-resolver-can-choose-type-from-selected-fields-query-2")).build();

        ExecutionResult first = graphQL.execute(bothFragments);
        ExecutionResult second = graphQL.execute(newFragment);

        Map<String, String> oldBar = new LinkedHashMap<>(Map.of("__typename", "OldBar", "name", "NAME"));
        oldBar.put("oldBarOnlyField", null);
        assertSuccessfulData(first, Map.of("foo", oldBar));
        assertSuccessfulData(second, Map.of("foo", Map.of("__typename", "NewBar", "name", "NAME")));
    }

    @Test
    @SuppressWarnings("deprecation")
    public void typeResolverSeesTheInputAndFieldAttributes() {
        AtomicReference<TypeResolutionEnvironment> observed = new AtomicReference<>();
        GraphQL graphQL = choosableTypeSchema(environment -> {
            observed.set(environment);
            return environment.getSchema().getObjectType("NewBar");
        });
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("type-resolver-sees-the-input-and-field-attributes-query"))
                .context("legacy").graphQLContext(Map.of("x", "graphqlContext")).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("foo", Map.of("__typename", "NewBar", "name", "NAME")));
        TypeResolutionEnvironment environment = observed.get();
        assertThat(environment).isNotNull();
        assertThat(environment.<Map<String, Object>>getObject()).isEqualTo(Map.of("name", "NAME"));
        assertThat(environment.getField().getName()).isEqualTo("foo");
        assertThat(environment.getFieldType()).isSameAs(environment.getSchema().getType("BarInterface"));
        assertThat(environment.getArguments()).isEqualTo(Map.of("filter", "argument"));
        assertThat(environment.<String>getContext()).isEqualTo("legacy");
        assertThat(environment.<String>getLocalContext()).isEqualTo("LocalContext");
        assertThat(environment.getGraphQLContext()).isSameAs(input.getGraphQLContext());
        assertThat(environment.getGraphQLContext().<String>get("x")).isEqualTo("graphqlContext");
    }

    @Test
    public void typeResolverCanDistinguishATypeFromAnObjectType() {
        GraphQL graphQL = choosableTypeSchema(environment -> environment.getSchema().getObjectType("BarInterface"));
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("type-resolver-can-distinguish-a-type-from-an-object-type-query")).build();

        Throwable failure = graphQL.executeAsync(input).handle((result, thrown) -> thrown)
                .orTimeout(5, TimeUnit.SECONDS).join();

        assertThat(failure).hasCauseInstanceOf(GraphQLException.class)
                .hasRootCauseMessage("You have asked for named object type 'BarInterface' but it's not an object type but rather a 'graphql.schema.GraphQLInterfaceType'");
    }

    @Test
    @SuppressWarnings("deprecation")
    public void typeResolverCanUseTheLegacyAndGraphQLContextsTogether() {
        GraphQL graphQL = choosableTypeSchema(environment -> {
            String requested = environment.getContext();
            String suffix = environment.getGraphQLContext().get("suffix");
            return environment.getSchema().getObjectType(requested + suffix);
        });
        String operation = DOCUMENTS.text("type-resolver-can-use-the-legacy-and-graph-ql-contexts-together-query");
        ExecutionInput newBar = ExecutionInput.newExecutionInput(operation)
                .context("New").graphQLContext(Map.of("suffix", "Bar")).build();
        ExecutionInput oldBar = ExecutionInput.newExecutionInput(operation)
                .context("Old").graphQLContext(Map.of("suffix", "Bar")).build();

        ExecutionResult first = graphQL.execute(newBar);
        ExecutionResult second = graphQL.execute(oldBar);

        assertSuccessfulData(first, Map.of("foo", Map.of("__typename", "NewBar", "name", "NAME")));
        assertSuccessfulData(second, Map.of("foo", Map.of("__typename", "OldBar", "name", "NAME")));
    }

    @Test
    public void implementsTheArgumentDefaultOfTheResolvedField() {
        GraphQL graphQL = ContractSchema.graphQL(DOCUMENTS.text("implements-the-argument-default-of-the-resolved-field-schema"), RuntimeWiring.newRuntimeWiring()
                .type("Query", query -> query.dataFetcher("account", environment -> Map.of()))
                .type("Account", type -> type.typeResolver(environment -> environment.getSchema().getObjectType("Host")))
                .type("Host", type -> type.dataFetcher("memberOf", environment -> environment.getArgument("limit"))).build());
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("implements-the-argument-default-of-the-resolved-field-query")).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("account", Map.of("memberOf", 150)));
    }

    @Test
    public void nestedFragmentsFollowTransitivelyImplementedInterfaces() {
        GraphQL graphQL = interfaceHierarchy();
        List<Map<String, Object>> source = List.of(
                Map.of("id", "1", "url", "https://image.com/1", "thumbnail", "TN"),
                Map.of("id", "2", "url", "https://file.com/1", "path", "/file/1"));
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("nested-fragments-follow-transitively-implemented-interfaces-query")).root(Map.of("find", source)).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("find", List.of(
                Map.of("id", "1", "url", "https://image.com/1", "thumbnail", "TN", "__typename", "Image"),
                Map.of("id", "2", "url", "https://file.com/1", "path", "/file/1", "__typename", "File"))));
    }

    @Test
    public void introspectionReportsPossibleTypesAndImplementedInterfaces() {
        GraphQL graphQL = interfaceHierarchy();
        ExecutionInput nodeLookup = ExecutionInput.newExecutionInput(DOCUMENTS.text("introspection-reports-possible-types-and-implemented-interfaces-query")).build();
        ExecutionInput resourceLookup = ExecutionInput.newExecutionInput(DOCUMENTS.text("introspection-reports-possible-types-and-implemented-interfaces-query-2")).build();
        ExecutionInput imageLookup = ExecutionInput.newExecutionInput(DOCUMENTS.text("introspection-reports-possible-types-and-implemented-interfaces-query-3")).build();

        ExecutionResult node = graphQL.execute(nodeLookup);
        ExecutionResult resource = graphQL.execute(resourceLookup);
        ExecutionResult image = graphQL.execute(imageLookup);

        List<Map<String, String>> implementations = List.of(Map.of("kind", "OBJECT", "name", "File"),
                Map.of("kind", "OBJECT", "name", "Image"));
        Map<String, String> nodeInterface = Map.of("kind", "INTERFACE", "name", "Node");
        Map<String, String> resourceInterface = Map.of("kind", "INTERFACE", "name", "Resource");
        assertSuccessfulData(node, Map.of("nodeType", Map.of("possibleTypes", implementations)));
        assertSuccessfulData(resource, Map.of("resourceType",
                Map.of("possibleTypes", implementations, "interfaces", List.of(nodeInterface))));
        assertSuccessfulData(image, Map.of("imageType", Map.of("interfaces", List.of(resourceInterface, nodeInterface))));
    }

    @Test
    public void introspectionReturnsAnEmptyInterfacesListWhenAnInterfaceImplementsNone() {
        GraphQL graphQL = interfaceHierarchy();
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("introspection-returns-an-empty-interfaces-list-when-an-interface-implements-none-query")).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("__type", Map.of("interfaces", List.of())));
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"Named", "Pet"})
    public void introspectionDistinguishesInterfacesAndUnions(String type) {
        GraphQL graphQL = petsGraphQL();
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("introspection-distinguishes-interfaces-and-unions-query")).variables(Map.of("type", type)).build();

        ExecutionResult result = graphQL.execute(input);

        boolean union = type.equals("Pet");
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("kind", union ? "UNION" : "INTERFACE");
        metadata.put("name", type);
        metadata.put("fields", union ? null : List.of(Map.of("name", "name")));
        metadata.put("interfaces", union ? null : List.of());
        metadata.put("possibleTypes", union ? List.of(Map.of("name", "Cat"), Map.of("name", "Dog"))
                : List.of(Map.of("name", "Cat"), Map.of("name", "Dog"), Map.of("name", "Person")));
        metadata.put("enumValues", null);
        metadata.put("inputFields", null);
        assertSuccessfulData(result, Map.of("__type", metadata));
    }

    @Test
    public void unionFieldsCanBeSelectedWithInlineFragments() {
        GraphQL graphQL = petsGraphQL();
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("union-fields-can-be-selected-with-inline-fragments-query")).root(john()).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("__typename", "Person", "name", "John", "pets", petSelections()));
    }

    @Test
    public void namedFragmentsCanUseAbstractTypesAsConditions() {
        GraphQL graphQL = petsGraphQL();
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("named-fragments-can-use-abstract-types-as-conditions-query")).root(john()).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("__typename", "Person", "name", "John", "pets", petSelections(),
                "friends", List.of(Map.of("__typename", "Person", "name", "Liz"),
                        Map.of("__typename", "Dog", "name", "Odie", "barks", true))));
    }

    private static Stream<Arguments> unresolvedTypeCases() {
        return Stream.of(
                arguments("nullable interface / unrelated type", false, false, true),
                arguments("non-null interface / unrelated type", false, true, true),
                arguments("nullable interface / null type", false, false, false),
                arguments("non-null interface / null type", false, true, false),
                arguments("nullable union / unrelated type", true, false, true),
                arguments("non-null union / unrelated type", true, true, true),
                arguments("nullable union / null type", true, false, false),
                arguments("non-null union / null type", true, true, false));
    }

    private static GraphQL eventSchema(boolean union, boolean required, TypeResolver resolver) {
        String event = union ? DOCUMENTS.text("event-schema-schema") : DOCUMENTS.text("event-schema-schema-2");
        String implementsEvent = union ? "" : "implements Event";
        String type = required ? "Event!" : "Event";
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring()
                .type("Event", runtime -> runtime.typeResolver(resolver))
                .type("Query", query -> query.dataFetcher("event", environment ->
                        Map.of("id", "confOne", "topic", "Front-End technologies"))).build();
        return ContractSchema.graphQL(EVENT_SCHEMA.formatted(type, event, implementsEvent), wiring);
    }

    private static GraphQL choosableTypeSchema(TypeResolver resolver) {
        DataFetcher<?> foo = environment -> DataFetcherResult.newResult()
                .data(Map.of("name", "NAME")).localContext("LocalContext").build();
        return ContractSchema.graphQL(CHOOSABLE_SCHEMA, RuntimeWiring.newRuntimeWiring()
                .type("BarInterface", runtime -> runtime.typeResolver(resolver))
                .type("Query", query -> query.dataFetcher("foo", foo)).build());
    }

    private static GraphQL interfaceHierarchy() {
        TypeResolver resolver = environment -> {
            Map<String, Object> source = environment.getObject();
            return environment.getSchema().getObjectType(source.containsKey("thumbnail") ? "Image" : "File");
        };
        return ContractSchema.graphQL(INTERFACE_HIERARCHY, RuntimeWiring.newRuntimeWiring()
                .type("Node", type -> type.typeResolver(resolver))
                .type("Resource", type -> type.typeResolver(resolver)).build());
    }

    private static GraphQL petsGraphQL() {
        TypeResolver resolver = environment -> {
            Map<String, String> source = environment.getObject();
            return environment.getSchema().getObjectType(source.get("type"));
        };
        return ContractSchema.graphQL(PET_SCHEMA, RuntimeWiring.newRuntimeWiring()
                .type("Named", type -> type.typeResolver(resolver))
                .type("Pet", type -> type.typeResolver(resolver)).build());
    }

    private static Map<String, Object> john() {
        Map<String, Object> cat = Map.of("type", "Cat", "name", "Garfield", "meows", false);
        Map<String, Object> dog = Map.of("type", "Dog", "name", "Odie", "barks", true);
        Map<String, Object> friend = Map.of("type", "Person", "name", "Liz");
        return Map.of("type", "Person", "name", "John", "pets", List.of(cat, dog), "friends", List.of(friend, dog));
    }

    private static List<Map<String, Object>> petSelections() {
        return List.of(Map.of("__typename", "Cat", "name", "Garfield", "meows", false),
                Map.of("__typename", "Dog", "name", "Odie", "barks", true));
    }
}
