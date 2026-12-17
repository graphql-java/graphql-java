package graphql.contract.execution;

import graphql.ExceptionWhileDataFetching;
import graphql.ExecutionInput;
import graphql.ExecutionResult;
import graphql.GraphQL;
import graphql.GraphQLException;
import graphql.Internal;
import graphql.contract.helper.BothTraitPropertySource;
import graphql.contract.helper.ContractFixture;
import graphql.contract.helper.ContractSchema;
import graphql.contract.helper.DeepPropertyLookupFixture;
import graphql.contract.helper.FirstTraitPropertySource;
import graphql.contract.helper.InheritedPropertyLookupFixture;
import graphql.contract.helper.LinkagePropertySource;
import graphql.contract.helper.ProductPropertySource;
import graphql.contract.helper.PropertyLookupFixture;
import graphql.contract.helper.SecondTraitPropertySource;
import graphql.schema.DataFetcher;
import graphql.schema.PropertyDataFetcher;
import graphql.schema.PropertyDataFetcherHelper;
import graphql.schema.SingletonPropertyDataFetcher;
import graphql.schema.idl.RuntimeWiring;
import graphql.schema.idl.TypeRuntimeWiring;
import graphql.schema.somepackage.InterfaceInheritanceHolder;
import graphql.schema.somepackage.TestClass;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static java.util.Collections.singletonMap;
import static graphql.contract.helper.ContractAssertions.assertSuccessfulData;
import static org.assertj.core.api.Assertions.assertThat;

@Internal
public class PropertyFetchingContractTest {
    private static final ContractFixture DOCUMENTS = ContractFixture.read(
            "/graphql/contract/execution/property-fetching-documents.yaml");
    private static final PropertyLookupFixture FIXTURE = new PropertyLookupFixture();

    @ParameterizedTest(name = "{0}")
    @MethodSource("propertyLookups")
    public void resolvesPropertiesOnTheOperationRoot(String scenario, String property, String output, Object source,
                                                     Object expected, boolean singleton, boolean useAccessible,
                                                     boolean useLambda) {
        DataFetcher<?> fetcher = singleton ? SingletonPropertyDataFetcher.singleton() : PropertyDataFetcher.fetching(property);
        GraphQL graphQL = fetcherGraphQL(property, output, fetcher);
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("resolves-properties-on-the-operation-root-query") + property + DOCUMENTS.text("resolves-properties-on-the-operation-root-query-2")).root(source).build();
        boolean previousAccessible = PropertyDataFetcher.setUseSetAccessible(useAccessible);
        boolean previousLambda = PropertyDataFetcherHelper.setUseLambdaFactory(useLambda);
        PropertyDataFetcher.clearReflectionCache();
        try {
            ExecutionResult result = graphQL.execute(input);

            assertSuccessfulData(result, singletonMap("alias", expected));
        } finally {
            PropertyDataFetcher.setUseSetAccessible(previousAccessible);
            PropertyDataFetcherHelper.setUseLambdaFactory(previousLambda);
            PropertyDataFetcher.clearReflectionCache();
        }
    }

    @ParameterizedTest(name = "root supplied={0}")
    @ValueSource(booleans = {true, false})
    public void functionBasedFetcherReturnsNullWhenTheRootIsNull(boolean supplyRoot) {
        PropertyDataFetcher<String> fetcher = PropertyDataFetcher.fetching((Map<String, String> source) -> source.get("value"));
        GraphQL graphQL = fetcherGraphQL("alias", "String", fetcher);
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("function-based-fetcher-returns-null-when-the-root-is-null-query"))
                .root(supplyRoot ? Map.of("value", "aValue") : null).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, singletonMap("alias", supplyRoot ? "aValue" : null));
    }

    @Test
    public void recordLikeMethodsRequireZeroParametersAndPreserveObjectMethods() {
        GraphQL graphQL = ContractSchema.graphQL(DOCUMENTS.text("record-like-methods-require-zero-parameters-and-preserve-object-methods-schema"), RuntimeWiring.newRuntimeWiring().type("Query", query -> query
                .dataFetcher("recordProperty", PropertyDataFetcher.fetching("recordProperty"))
                .dataFetcher("recordArgumentMethod", PropertyDataFetcher.fetching("recordArgumentMethod"))
                .dataFetcher("equals", PropertyDataFetcher.fetching("equals"))
                .dataFetcher("hashCode", PropertyDataFetcher.fetching("hashCode"))
                .dataFetcher("toString", PropertyDataFetcher.fetching("toString"))).build());
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("record-like-methods-require-zero-parameters-and-preserve-object-methods-query")).root(FIXTURE).build();
        Map<String, Object> expected = new LinkedHashMap<>(Map.of("recordProperty", "recordProperty",
                "repeat", "recordProperty", "hashCode", 666, "toString", "toString"));
        expected.put("equals", null);
        expected.put("recordArgumentMethod", null);

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, expected);
    }

    @Test
    public void reflectiveRecordLikeMethodsAreInheritedWithLambdaLookupDisabled() {
        GraphQL graphQL = fetcherGraphQL("recordProperty", "String", PropertyDataFetcher.fetching("recordProperty"));
        ExecutionInput direct = ExecutionInput.newExecutionInput(DOCUMENTS.text("reflective-record-like-methods-are-inherited-with-lambda-lookup-disabled-query")).root(FIXTURE).build();
        ExecutionInput inherited = direct.transform(input -> input.root(new DeepPropertyLookupFixture()));
        boolean previous = PropertyDataFetcherHelper.setUseLambdaFactory(false);
        PropertyDataFetcher.clearReflectionCache();
        try {
            ExecutionResult first = graphQL.execute(direct);
            ExecutionResult second = graphQL.execute(inherited);

            assertSuccessfulData(first, Map.of("recordProperty", "recordProperty"));
            assertSuccessfulData(second, Map.of("recordProperty", "recordProperty"));
        } finally {
            PropertyDataFetcherHelper.setUseLambdaFactory(previous);
            PropertyDataFetcher.clearReflectionCache();
        }
    }

    @Test
    public void cacheAndReflectionResetPreservePresentAndMissingPropertyResults() {
        List<String> fields = List.of("publicProperty", "privateProperty", "publicField", "unknownProperty");
        GraphQL graphQL = propertyGraphQL(fields);
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("cache-and-reflection-reset-preserve-present-and-missing-property-results-query") + String.join(" ", fields) + DOCUMENTS.text("resolves-properties-on-the-operation-root-query-2")).root(FIXTURE).build();
        Map<String, Object> expected = new LinkedHashMap<>(Map.of(
                "publicProperty", "publicValue", "privateProperty", "privateValue", "publicField", "publicFieldValue"));
        expected.put("unknownProperty", null);

        ExecutionResult first = graphQL.execute(input);
        ExecutionResult cached = graphQL.execute(input);
        PropertyDataFetcher.clearReflectionCache();
        ExecutionResult fresh = graphQL.execute(input);

        assertSuccessfulData(first, expected);
        assertSuccessfulData(cached, expected);
        assertSuccessfulData(fresh, expected);
    }

    @Test
    public void missingPropertyReturnsNullWithOrWithoutNegativeCaching() {
        GraphQL graphQL = fetcherGraphQL("doesNotExist", "String", PropertyDataFetcher.fetching("doesNotExist"));
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("missing-property-returns-null-with-or-without-negative-caching-query")).root(FIXTURE).build();
        boolean previous = PropertyDataFetcher.setUseNegativeCache(true);
        try {
            ExecutionResult first = graphQL.execute(input);
            ExecutionResult cached = graphQL.execute(input);
            PropertyDataFetcher.setUseNegativeCache(false);
            PropertyDataFetcher.clearReflectionCache();
            ExecutionResult uncached = graphQL.execute(input);
            PropertyDataFetcher.setUseNegativeCache(true);
            PropertyDataFetcher.clearReflectionCache();
            ExecutionResult reenabled = graphQL.execute(input);

            Map<String, Object> expected = singletonMap("doesNotExist", null);
            assertSuccessfulData(first, expected);
            assertSuccessfulData(cached, expected);
            assertSuccessfulData(uncached, expected);
            assertSuccessfulData(reenabled, expected);
        } finally {
            PropertyDataFetcher.setUseNegativeCache(previous);
            PropertyDataFetcher.clearReflectionCache();
        }
    }

    @Test
    public void propertyLookupUsesOnlySupportedGetterSignatures() {
        List<String> accessible = List.of("methodWithDFE", "methodWithoutDFE", "defaultMethodWithDFE", "defaultMethodWithoutDFE");
        List<String> unavailable = List.of("methodWithTooManyArgs", "defaultMethodWithTooManyArgs",
                "methodWithOneArgButNotDataFetchingEnvironment", "defaultMethodWithOneArgButNotDataFetchingEnvironment");
        List<String> fields = Stream.concat(accessible.stream(), unavailable.stream()).toList();
        GraphQL graphQL = propertyGraphQL(fields);
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("cache-and-reflection-reset-preserve-present-and-missing-property-results-query") + String.join(" ", fields) + DOCUMENTS.text("resolves-properties-on-the-operation-root-query-2")).root(FIXTURE).build();
        Map<String, Object> expected = new LinkedHashMap<>();
        accessible.forEach(field -> expected.put(field, field));
        unavailable.forEach(field -> expected.put(field, null));

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, expected);
    }

    @Test
    public void gettersCanReadTheOperationsCoercedArguments() {
        String direct = "methodUsesDataFetchingEnvironment";
        String withReflection = "defaultMethodUsesDataFetchingEnvironment";
        GraphQL graphQL = ContractSchema.graphQL(DOCUMENTS.text("getters-can-read-the-operations-coerced-arguments-schema"), RuntimeWiring.newRuntimeWiring().type("Query", query -> query
                .dataFetcher(direct, PropertyDataFetcher.fetching(direct))
                .dataFetcher(withReflection, PropertyDataFetcher.fetching(withReflection))).build());
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("getters-can-read-the-operations-coerced-arguments-query")).root(FIXTURE).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of(direct, "value1", withReflection, "value2"));
    }

    @Test
    public void defaultFetcherPassesArgumentsToTheRootPropertyMethod() {
        GraphQL graphQL = ContractSchema.graphQL(DOCUMENTS.text("default-fetcher-passes-arguments-to-the-root-property-method-schema"), RuntimeWiring.newRuntimeWiring().build());
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("default-fetcher-passes-arguments-to-the-root-property-method-query"))
                .root(new ProductPropertySource()).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("products",
                List.of(Map.of("name", "odarP", "model", "GLX"), Map.of("name", "yrmaC", "model", "Momento"))));
    }

    @Test
    public void inheritedStaticBeanGettersResolveAsProperties() {
        GraphQL graphQL = propertyGraphQL(List.of("foo", "bar"));
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("inherited-static-bean-getters-resolve-as-properties-query"))
                .root(new InheritedPropertyLookupFixture()).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, Map.of("foo", "foo", "bar", "bar", "repeatFoo", "foo", "repeatBar", "bar"));
    }

    @ParameterizedTest(name = "singleton={0}")
    @ValueSource(booleans = {false, true})
    public void propertyNamesAreResolvedIndependentlyOfTheJvmLocale(boolean singleton) {
        DataFetcher<?> fetcher = singleton ? SingletonPropertyDataFetcher.singleton() : PropertyDataFetcher.fetching("id");
        GraphQL graphQL = fetcherGraphQL("id", "String", fetcher);
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("property-names-are-resolved-independently-of-the-jvm-locale-query")).root(new DeepPropertyLookupFixture()).build();
        Locale previous = Locale.getDefault();
        Locale.setDefault(Locale.forLanguageTag("tr-TR"));
        PropertyDataFetcher.clearReflectionCache();
        try {
            ExecutionResult result = graphQL.execute(input);

            assertSuccessfulData(result, Map.of("id", "aValue"));
        } finally {
            Locale.setDefault(previous);
            PropertyDataFetcher.clearReflectionCache();
        }
    }

    @Test
    public void linkageFailureInAPropertyGetterDoesNotStopSiblingFields() {
        GraphQL graphQL = propertyGraphQL(List.of("okThings", "brokenThings"));
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("linkage-failure-in-a-property-getter-does-not-stop-sibling-fields-query"))
                .root(new LinkagePropertySource()).build();

        ExecutionResult first = graphQL.execute(input);
        ExecutionResult cached = graphQL.execute(input);

        assertLinkageFailure(first);
        assertLinkageFailure(cached);
    }

    @Test
    public void interfaceGettersAndDefaultsCanBothResolveFields() {
        List<String> fields = List.of("methodYouMustImplement", "methodThatIsADefault",
                "methodYouMustAlsoImplement", "methodThatIsAlsoADefault");
        GraphQL graphQL = propertyGraphQL(fields);
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("cache-and-reflection-reset-preserve-present-and-missing-property-results-query") + String.join(" ", fields) + DOCUMENTS.text("resolves-properties-on-the-operation-root-query-2"))
                .root(new BothTraitPropertySource()).build();

        ExecutionResult result = graphQL.execute(input);

        assertSuccessfulData(result, fields.stream().collect(Collectors.toMap(Function.identity(), Function.identity())));
    }

    @Test
    public void inheritedInterfaceGettersStillResolveOnDerivedSources() {
        List<String> firstFields = List.of("methodYouMustImplement", "methodThatIsADefault");
        List<String> secondFields = List.of("methodYouMustImplement", "methodThatIsADefault",
                "methodYouMustAlsoImplement", "methodThatIsAlsoADefault");
        GraphQL graphQL = propertyGraphQL(secondFields);
        ExecutionInput base = ExecutionInput.newExecutionInput(DOCUMENTS.text("cache-and-reflection-reset-preserve-present-and-missing-property-results-query") + String.join(" ", firstFields) + DOCUMENTS.text("resolves-properties-on-the-operation-root-query-2"))
                .root(new FirstTraitPropertySource()).build();
        ExecutionInput derived = ExecutionInput.newExecutionInput(DOCUMENTS.text("cache-and-reflection-reset-preserve-present-and-missing-property-results-query") + String.join(" ", secondFields) + DOCUMENTS.text("resolves-properties-on-the-operation-root-query-2"))
                .root(new SecondTraitPropertySource()).build();

        ExecutionResult baseResult = graphQL.execute(base);
        ExecutionResult derivedResult = graphQL.execute(derived);

        assertSuccessfulData(baseResult, firstFields.stream().collect(Collectors.toMap(Function.identity(), Function.identity())));
        assertSuccessfulData(derivedResult,
                secondFields.stream().collect(Collectors.toMap(Function.identity(), Function.identity())));
    }

    @ParameterizedTest(name = "singleton={0}")
    @ValueSource(booleans = {false, true})
    public void inheritedGetterOnANonPublicAncestorRemainsAvailableAfterCaching(boolean singleton) throws NoSuchMethodException {
        List<String> source = Collections.unmodifiableList(List.of());
        Method getter = source.getClass().getMethod("isEmpty");
        DataFetcher<?> fetcher = singleton ? SingletonPropertyDataFetcher.singleton() : PropertyDataFetcher.fetching("empty");
        GraphQL graphQL = fetcherGraphQL("empty", "Boolean", fetcher);
        ExecutionInput input = ExecutionInput.newExecutionInput(DOCUMENTS.text("inherited-getter-on-a-non-public-ancestor-remains-available-after-caching-query")).root(source).build();
        PropertyDataFetcher.clearReflectionCache();

        ExecutionResult first = graphQL.execute(input);
        ExecutionResult cached = graphQL.execute(input);

        assertThat(Modifier.isPublic(source.getClass().getModifiers())).isFalse();
        assertThat(Modifier.isPublic(getter.getDeclaringClass().getModifiers())).isFalse();
        assertThat(getter.getDeclaringClass()).isNotSameAs(source.getClass());
        assertSuccessfulData(first, Map.of("empty", true));
        assertSuccessfulData(cached, Map.of("empty", true));
    }

    private static void assertLinkageFailure(ExecutionResult result) {
        assertThat(result.<Map<String, Object>>getData()).containsEntry("okThings", "ok").containsEntry("brokenThings", null);
        assertThat(result.getErrors()).singleElement().isInstanceOfSatisfying(ExceptionWhileDataFetching.class, error -> {
            assertThat(error.getException()).isInstanceOf(GraphQLException.class);
            assertThat(error.getPath()).containsExactly("brokenThings");
        });
    }

    private static Stream<Arguments> propertyLookups() {
        TreeMap<String, String> tree = new TreeMap<>(Map.of("testKey", "testValue"));
        Object entry = tree.entrySet().iterator().next();
        TestClass nonPublicImplementation = TestClass.createPackageProtectedImpl("aValue");
        return Stream.of(
                both("null source", "someProperty", "String", null, null, true, true),
                both("map lookup", "mapProperty", "String", Map.of("mapProperty", "aValue"), "aValue", true, true),
                both("public getter on non-public subclass", "packageProtectedProperty", "String", nonPublicImplementation,
                        "aValue", true, true),
                both("getter only on non-public subclass", "propertyOnlyDefinedOnPackageProtectedImpl", "String",
                        nonPublicImplementation, "valueOnlyDefinedOnPackageProtectedIpl", true, true),
                both("missing accessor", "valueNotPresent", "String", FIXTURE, null, true, true),
                both("private getter", "privateProperty", "String", FIXTURE, "privateValue", true, true),
                both("private getter with accessible disabled", "privateProperty", "String", FIXTURE, null, false, true),
                both("inherited record-like method", "recordProperty", "String", new DeepPropertyLookupFixture(),
                        "recordProperty", true, true),
                both("record-like method wins without lambda", "recordLike", "String", FIXTURE, "recordLike", true, false),
                both("public getter", "publicProperty", "String", FIXTURE, "publicValue", true, true),
                both("public field", "publicField", "String", FIXTURE, "publicFieldValue", true, true),
                both("private field", "privateField", "String", FIXTURE, "privateFieldValue", true, true),
                both("private field with accessible disabled", "privateField", "String", FIXTURE, null, false, true),
                both("instance getter wins over static method", "success", "Boolean", FIXTURE, true, true, true),
                both("static record-like method ignored", "message", "String", FIXTURE, null, true, true),
                both("public interface value", "value", "String", entry, "testValue", true, false),
                both("public interface key", "key", "String", entry, "testKey", true, false),
                Stream.of(Arguments.of("direct record-like singleton", "recordProperty", "String", FIXTURE,
                        "recordProperty", true, true, true),
                        Arguments.of("public getter inherited two levels", "publicProperty", "String", new DeepPropertyLookupFixture(),
                                "publicValue", false, true, true),
                        reflectiveInterface("non-public interface chain", "baseValue",
                                InterfaceInheritanceHolder.createChainImpl(), "baseValue"),
                        reflectiveInterface("non-public interface diamond", "baseValue",
                                InterfaceInheritanceHolder.createDiamondImpl(), "diamondBaseValue"),
                        reflectiveInterface("environment argument on public interface", "dfeValue",
                                InterfaceInheritanceHolder.createDfeImpl(), "dfeValue"),
                        reflectiveInterface("skip interface without property", "baseValue",
                                InterfaceInheritanceHolder.createMultiInterfaceImpl(), "foundViaSecondInterface")))
                .flatMap(rows -> rows);
    }

    private static Arguments reflectiveInterface(String scenario, String property, Object source, String expected) {
        return Arguments.of(scenario, property, "String", source, expected, false, true, false);
    }

    private static Stream<Arguments> both(String scenario, String field, String type, Object source, Object expected,
                                         boolean accessible, boolean lambda) {
        return Stream.of(
                Arguments.of(scenario + " / explicit", field, type, source, expected, false, accessible, lambda),
                Arguments.of(scenario + " / singleton", field, type, source, expected, true, accessible, lambda));
    }

    private static GraphQL fetcherGraphQL(String field, String type, DataFetcher<?> fetcher) {
        return ContractSchema.graphQL(DOCUMENTS.text("fetcher-graph-ql-schema") + field + DOCUMENTS.text("fetcher-graph-ql-schema-2") + type + DOCUMENTS.text("resolves-properties-on-the-operation-root-query-2"),
                RuntimeWiring.newRuntimeWiring().type("Query", query -> query.dataFetcher(field, fetcher)).build());
    }

    private static GraphQL propertyGraphQL(List<String> fields) {
        TypeRuntimeWiring.Builder query = TypeRuntimeWiring.newTypeWiring("Query");
        fields.forEach(field -> query.dataFetcher(field, PropertyDataFetcher.fetching(field)));
        String fieldTemplate = DOCUMENTS.text("string-field-template");
        String declarations = fields.stream().map(fieldTemplate::formatted).collect(Collectors.joining(" "));
        String sdl = DOCUMENTS.text("property-schema-template").formatted(declarations);
        return ContractSchema.graphQL(sdl, RuntimeWiring.newRuntimeWiring().type(query).build());
    }
}
