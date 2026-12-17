package graphql.contract.execution;

import graphql.ExecutionInput;
import graphql.GraphQL;
import graphql.Internal;
import graphql.contract.helper.AmbiguousLambdaPropertySource;
import graphql.contract.helper.ContractFixture;
import graphql.contract.helper.ContractSchema;
import graphql.contract.helper.LambdaPropertySource;
import graphql.contract.helper.PublicLambdaLookup;
import graphql.schema.idl.RuntimeWiring;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;

import java.io.IOException;
import java.io.StringReader;
import java.lang.reflect.Modifier;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.PropertyResourceBundle;

import static graphql.contract.helper.ContractAssertions.assertSuccessfulData;
import static java.util.Collections.singletonMap;
import static org.assertj.core.api.Assertions.assertThat;

@Internal
@Isolated
public class LambdaPropertyExecutionContractTest {
    private static final ContractFixture DOCUMENTS = ContractFixture.read(
            "/graphql/contract/execution/lambda-property-execution-documents.yaml");
    private static final LambdaPropertySource SOURCE = new LambdaPropertySource("Brad", 42);

    @Test
    public void discoversBeanGettersByPropertyName() {
        var graphQL = graphQL(DOCUMENTS.text("links-public-reference-and-primitive-getters-for-data-fetching-schema"));
        var input = input(DOCUMENTS.text("links-public-reference-and-primitive-getters-for-data-fetching-query"), SOURCE);
        try (var lookup = new PublicLambdaLookup()) {
            var result = graphQL.execute(input);

            assertSuccessfulData(result, Map.of("name", "Brad", "age", 42));
        }
    }

    @Test
    public void discoversRecordStyleGettersBeforeBeanGetters() {
        var regularGraphQL = graphQL(DOCUMENTS.text("discovers-record-style-getters-before-bean-getters-schema"));
        var ambiguousGraphQL = graphQL(DOCUMENTS.text("discovers-record-style-getters-before-bean-getters-schema-2"));
        var regularInput = input(DOCUMENTS.text("discovers-record-style-getters-before-bean-getters-query"), SOURCE);
        var ambiguousInput = input(DOCUMENTS.text("discovers-record-style-getters-before-bean-getters-query-2"), new AmbiguousLambdaPropertySource());
        try (var lookup = new PublicLambdaLookup()) {
            var regular = regularGraphQL.execute(regularInput);
            var ambiguous = ambiguousGraphQL.execute(ambiguousInput);

            assertSuccessfulData(regular, Map.of("recordLike", "recordLike"));
            assertSuccessfulData(ambiguous, Map.of("recordLike", "recordLike", "gettingConfused", "gettingConfused",
                    "tingConfused", "getTingConfused", "issues", true, "sues", false));
        }
    }

    @Test
    public void returnsNullForMissingProperties() {
        var graphQL = graphQL(DOCUMENTS.text("returns-null-for-missing-properties-schema"));
        var input = input(DOCUMENTS.text("returns-null-for-missing-properties-query"), SOURCE);
        try (var lookup = new PublicLambdaLookup()) {
            var result = graphQL.execute(input);

            assertSuccessfulData(result, singletonMap("nameX", null));
        }
    }

    @Test
    public void resolvesMethodsNamedGetAndIs() {
        var graphQL = graphQL(DOCUMENTS.text("resolves-methods-named-get-and-is-schema"));
        var input = input(DOCUMENTS.text("resolves-methods-named-get-and-is-query"), SOURCE);
        try (var lookup = new PublicLambdaLookup()) {
            var result = graphQL.execute(input);

            assertSuccessfulData(result, Map.of("get", "get", "is", "is"));
        }
    }

    @Test
    public void prefersBooleanIsGetterAndAllowsNullBoxedBoolean() {
        var graphQL = graphQL(DOCUMENTS.text("prefers-boolean-is-getter-and-allows-null-boxed-boolean-schema"));
        var input = input(DOCUMENTS.text("prefers-boolean-is-getter-and-allows-null-boxed-boolean-query"), SOURCE);
        var expected = new LinkedHashMap<>(Map.<String, Object>of("interesting", true, "alone", true));
        expected.put("booleanAndNullish", null);
        try (var lookup = new PublicLambdaLookup()) {
            var result = graphQL.execute(input);

            assertSuccessfulData(result, expected);
        }
    }

    @Test
    public void derivesGetterNameIndependentlyOfTheDefaultLocale() {
        var originalLocale = Locale.getDefault();
        var graphQL = graphQL(DOCUMENTS.text("derives-getter-name-independently-of-the-default-locale-schema"));
        var input = input(DOCUMENTS.text("derives-getter-name-independently-of-the-default-locale-query"), SOURCE);
        try (var lookup = new PublicLambdaLookup()) {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"));
            var result = graphQL.execute(input);

            assertSuccessfulData(result, Map.of("interesting", true));
        } finally {
            Locale.setDefault(originalLocale);
        }
    }

    @Test
    public void publicGetterLookupIgnoresPrivateProtectedAndPackageMethods() throws ReflectiveOperationException, IOException {
        var bundle = new PropertyResourceBundle(new StringReader("name=Brad"));
        assertThat(Modifier.isPrivate(LambdaPropertySource.class.getDeclaredMethod("privateLevelMethod").getModifiers())).isTrue();
        assertThat(Modifier.isProtected(PropertyResourceBundle.class.getDeclaredMethod("handleKeySet").getModifiers())).isTrue();
        assertThat(String.class.getDeclaredMethod("coder").getModifiers()
                & (Modifier.PUBLIC | Modifier.PROTECTED | Modifier.PRIVATE)).isZero();

        var privateGraphQL = graphQL(DOCUMENTS.text("public-getter-lookup-ignores-private-protected-and-package-methods-schema"));
        var protectedGraphQL = graphQL(DOCUMENTS.text("public-getter-lookup-ignores-private-protected-and-package-methods-schema-2"));
        var packageGraphQL = graphQL(DOCUMENTS.text("public-getter-lookup-ignores-private-protected-and-package-methods-schema-3"));
        try (var lookup = new PublicLambdaLookup()) {
            var privateMethod = privateGraphQL.execute(input(DOCUMENTS.text("public-getter-lookup-ignores-private-protected-and-package-methods-query"), SOURCE));
            var protectedMethod = protectedGraphQL.execute(input(DOCUMENTS.text("public-getter-lookup-ignores-private-protected-and-package-methods-query-2"), bundle));
            var packageMethod = packageGraphQL.execute(input(DOCUMENTS.text("public-getter-lookup-ignores-private-protected-and-package-methods-query-3"), "Brad"));

            assertSuccessfulData(privateMethod, singletonMap("privateLevelMethod", null));
            assertSuccessfulData(protectedMethod, singletonMap("handleKeySet", null));
            assertSuccessfulData(packageMethod, singletonMap("coder", null));
        }
    }

    private static GraphQL graphQL(String sdl) {
        return ContractSchema.graphQL(sdl, RuntimeWiring.newRuntimeWiring().build());
    }

    private static ExecutionInput input(String query, Object source) {
        return ExecutionInput.newExecutionInput(query).root(source).build();
    }
}
