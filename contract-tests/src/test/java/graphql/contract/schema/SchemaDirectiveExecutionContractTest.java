package graphql.contract.schema;

import graphql.ExecutionInput;
import graphql.ExecutionResult;
import graphql.GraphQL;
import graphql.Internal;
import graphql.contract.helper.ContractFixture;
import graphql.contract.helper.ContractSchema;
import graphql.contract.helper.SchemaDirectiveCallbackFactory;
import graphql.contract.helper.SchemaDirectiveCallbacks;
import graphql.schema.DataFetcher;
import graphql.schema.DataFetcherFactories;
import graphql.schema.GraphQLArgument;
import graphql.schema.GraphQLFieldDefinition;
import graphql.schema.GraphQLObjectType;
import graphql.schema.idl.RuntimeWiring;
import graphql.schema.idl.SchemaDirectiveWiring;
import graphql.schema.idl.SchemaDirectiveWiringEnvironment;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.function.UnaryOperator;

import static graphql.Scalars.GraphQLString;
import static graphql.contract.helper.ContractAssertions.assertSuccessfulData;
import static graphql.schema.FieldCoordinates.coordinates;
import static org.assertj.core.api.Assertions.assertThat;

@Internal
public class SchemaDirectiveExecutionContractTest {
    private static final ContractFixture DOCUMENTS = ContractFixture.read(
            "/graphql/contract/schema/schema-directive-execution-documents.yaml");
    @Test
    public void fieldDirectivesComposeTheirFetcherReplacementsInDefinitionOrder() {
        SchemaDirectiveWiring echoField = SchemaDirectiveCallbacks.withField(environment ->
                environment.setFieldDataFetcher(fetching -> environment.getElement().getName()));
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring()
                .directive("uppercase", registryTransform(value -> value.toUpperCase(Locale.ROOT)))
                .directive("lowercase", registryTransform(value -> value.toLowerCase(Locale.ROOT)))
                .directive("mixedcase", registryTransform(SchemaDirectiveExecutionContractTest::mixedCase))
                .directive("reverse", registryTransform(value -> new StringBuilder(value).reverse().toString()))
                .directive("echoFieldName", echoField).build();
        GraphQL graphQL = ContractSchema.graphQL(DOCUMENTS.text("field-directives-compose-their-fetcher-replacements-in-definition-order-schema"), wiring);
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("field-directives-compose-their-fetcher-replacements-in-definition-order-query")).root(Map.of("lowerCaseValue", "lowercasevalue", "upperCaseValue", "UPPERCASEVALUE")).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("lowerCaseValue", "LOWERCASEVALUE", "upperCaseValue", "uppercasevalue",
                "echoField1", "echoField1", "echoField2", "echofield2", "echoField3", "EcHoFiElD3", "echoField4", "4DlEiFoHcE"));
    }

    @Test
    public void dateFormattingDirectiveAddsAnArgumentAndFormatsEachAliasedValue() {
        SchemaDirectiveWiring dateFormat = SchemaDirectiveCallbacks.withField(environment -> {
            DataFetcher<?> original = environment.getFieldDataFetcher();
            environment.setFieldDataFetcher(DataFetcherFactories.wrapDataFetcher(original, (fetching, value) -> {
                String format = fetching.getArgument("format");
                return DateTimeFormatter.ofPattern(format, Locale.ENGLISH).format((LocalDateTime) value);
            }));
            return environment.getElement().transform(field -> field.argument(GraphQLArgument.newArgument()
                    .name("format").type(GraphQLString).defaultValueProgrammatic("dd-MM-YYYY")));
        });
        GraphQL graphQL = ContractSchema.graphQL(DOCUMENTS.text("date-formatting-directive-adds-an-argument-and-formats-each-aliased-value-schema"), RuntimeWiring.newRuntimeWiring().directive("dateFormat", dateFormat).build());
        LocalDateTime day = LocalDateTime.of(1969, 10, 8, 0, 0);
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("date-formatting-directive-adds-an-argument-and-formats-each-aliased-value-query")).root(Map.of("dateField", day)).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("default", "08-10-1969", "usa", "10-08-1969", "yearFirst", "1969, Oct 08"));
    }

    @Test
    public void directiveCallbacksShareBuildStateAndWrapEachFieldOnlyOnce() {
        SchemaDirectiveWiring secret = new SchemaDirectiveCallbacks(environment -> {
            wrapSecretField(environment, environment.getFieldsContainer().getName(), environment.getElement());
            return environment.getElement();
        }, environment -> {
            GraphQLObjectType type = environment.getElement();
            type.getFieldDefinitions().forEach(field -> wrapSecretField(environment, type.getName(), field));
            return type;
        }, SchemaDirectiveWiringEnvironment::getElement);
        GraphQL graphQL = ContractSchema.graphQL(DOCUMENTS.text("directive-callbacks-share-build-state-and-wrap-each-field-only-once-schema"), RuntimeWiring.newRuntimeWiring().directive("secret", secret).build());
        Map<String, Object> values = Map.of("age", 42, "identity", "BruceWayne");
        Map<String, Object> suppressed = new LinkedHashMap<>();
        suppressed.put("age", null);
        suppressed.put("identity", null);
        ExecutionInput privateRequest = ExecutionInput.newExecutionInput(DOCUMENTS.text("directive-callbacks-share-build-state-and-wrap-each-field-only-once-query"))
                .root(Map.of("secret", values, "nonSecret", values)).graphQLContext(Map.of("protectSecrets", true)).build();
        ExecutionInput publicRequest = ExecutionInput.newExecutionInput(privateRequest.getQuery())
                .root(privateRequest.getRoot()).graphQLContext(Map.of("protectSecrets", false)).build();

        ExecutionResult privateResult = graphQL.execute(privateRequest);
        ExecutionResult publicResult = graphQL.execute(publicRequest);

        assertSuccessfulData(privateResult, Map.of("secret", suppressed, "nonSecret", values));
        assertSuccessfulData(publicResult, Map.of("secret", values, "nonSecret", values));
    }

    @Test
    public void namedDirectiveWiringRunsBeforeGeneralAndFactoryWiring() {
        SchemaDirectiveWiring named = SchemaDirectiveCallbacks.withField(environment -> {
            assertDirectiveCallbackSeesAllApplications(environment);
            assertThat(environment.getAppliedDirective("factoryDirective")).isNotNull();
            assertThat(environment.containsDirective("factoryDirective")).isTrue();
            return append(environment, "," + environment.getAppliedDirective().getName());
        });
        SchemaDirectiveWiring general = SchemaDirectiveCallbacks.withField(environment -> {
            assertDirectiveCallbackSeesAllApplications(environment);
            return append(environment, ",general");
        });
        SchemaDirectiveWiring factory = SchemaDirectiveCallbacks.withField(environment -> {
            assertDirectiveCallbackSeesAllApplications(environment);
            return append(environment, ",factory");
        });
        GraphQL graphQL = ContractSchema.graphQL(DOCUMENTS.text("named-directive-wiring-runs-before-general-and-factory-wiring-schema"), RuntimeWiring.newRuntimeWiring().wiringFactory(new SchemaDirectiveCallbackFactory(factory))
                .directive("namedDirective1", named).directive("namedDirective2", named).directiveWiring(general).build());
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("named-directive-wiring-runs-before-general-and-factory-wiring-query")).root(Map.of("field", "start")).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("field", "start,namedDirective1,namedDirective2,general,factory"));
    }

    @Test
    public void argumentAndObjectDirectiveCallbacksCanReplaceFieldFetchers() {
        SchemaDirectiveWiring wrapping = new SchemaDirectiveCallbacks(SchemaDirectiveWiringEnvironment::getElement,
                environment -> {
                    GraphQLObjectType type = environment.getElement();
                    type.getFieldDefinitions().forEach(field -> {
                        DataFetcher<?> old = environment.getCodeRegistry().getDataFetcher(type, field);
                        environment.getCodeRegistry().dataFetcher(type, field,
                                fetching -> old.get(fetching) + "+" + field.getName());
                    });
                    return type;
                }, environment -> {
                    GraphQLArgument argument = environment.getElement();
                    append(environment, "+" + argument.getName());
                    return argument;
                });
        GraphQL graphQL = ContractSchema.graphQL(DOCUMENTS.text("argument-and-object-directive-callbacks-can-replace-field-fetchers-schema"), RuntimeWiring.newRuntimeWiring().directiveWiring(wrapping).build());
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("argument-and-object-directive-callbacks-can-replace-field-fetchers-query")).root(Map.of("field1", "data", "field2", "data")).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("field1", "data+arg1+arg2+field1", "field2", "data+field2"));
    }

    private static void assertDirectiveCallbackSeesAllApplications(SchemaDirectiveWiringEnvironment<?> environment) {
        assertThat(environment.getAppliedDirectives()).containsOnlyKeys("factoryDirective", "generalDirective",
                "namedDirective1", "namedDirective2");
    }

    private static GraphQLFieldDefinition append(SchemaDirectiveWiringEnvironment<?> environment, String suffix) {
        DataFetcher<?> old = environment.getFieldDataFetcher();
        return environment.setFieldDataFetcher(fetching -> old.get(fetching) + suffix);
    }

    private static SchemaDirectiveWiring registryTransform(UnaryOperator<String> transform) {
        return SchemaDirectiveCallbacks.withField(environment -> {
            GraphQLFieldDefinition field = environment.getElement();
            GraphQLObjectType type = (GraphQLObjectType) environment.getFieldsContainer();
            DataFetcher<?> old = environment.getCodeRegistry().getDataFetcher(type, field);
            environment.getCodeRegistry().dataFetcher(coordinates(type, field),
                    DataFetcherFactories.wrapDataFetcher(old, (fetching, value) -> transform.apply(String.valueOf(value))));
            return field;
        });
    }

    private static String mixedCase(String text) {
        StringBuilder result = new StringBuilder(text.length());
        for (int index = 0; index < text.length(); index++) {
            char value = text.charAt(index);
            result.append(index % 2 == 0 ? Character.toUpperCase(value) : Character.toLowerCase(value));
        }
        return result.toString();
    }

    private static void wrapSecretField(SchemaDirectiveWiringEnvironment<?> environment, String type, GraphQLFieldDefinition field) {
        if (environment.getBuildContext().putIfAbsent(type + "." + field.getName(), true) != null) {
            return;
        }
        DataFetcher<?> old = environment.getCodeRegistry().getDataFetcher(coordinates(type, field.getName()), field);
        environment.getCodeRegistry().dataFetcher(coordinates(type, field.getName()),
                (DataFetcher<?>) fetching -> fetching.getGraphQlContext().getBoolean("protectSecrets") ? null : old.get(fetching));
    }
}
