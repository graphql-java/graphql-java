package graphql.contract.schema;

import graphql.Internal;
import graphql.Scalars;
import graphql.contract.helper.ContractFixture;
import graphql.contract.helper.ContractSchema;
import graphql.contract.helper.ContractJson;
import graphql.contract.helper.ValidationFixtureWiring;
import graphql.introspection.IntrospectionResultToSchema;
import graphql.language.AstPrinter;
import graphql.language.DirectiveDefinition;
import graphql.language.NamedNode;
import graphql.schema.GraphQLScalarType;
import graphql.schema.idl.RuntimeWiring;
import graphql.schema.idl.SchemaGenerator;
import graphql.schema.idl.SchemaParser;
import graphql.schema.idl.SchemaPrinter;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

@Internal
public class IntrospectionSchemaRegressionContractTest {
    private static final ContractFixture DOCUMENTS = ContractFixture.read(
            "/graphql/contract/schema/introspection-schema-regression-documents.yaml");
    @Test
    public void recreatesDeprecationMetadataOnIntrospectedDirectiveDefinitions() {
        var graphQL = ContractSchema.graphQL(DOCUMENTS.text("recreates-deprecation-metadata-on-introspected-directive-definitions-schema"), RuntimeWiring.newRuntimeWiring().build());
        var response = graphQL.execute(DOCUMENTS.text("standard-introspection-query"));
        assertThat(response.getErrors()).isEmpty();

        var document = new IntrospectionResultToSchema().createSchemaDefinition(response);
        var old = document.getDefinitionsOfType(DirectiveDefinition.class).stream()
                .filter(directive -> directive.getName().equals("old")).findFirst().orElseThrow();

        assertThat(old.getDirectives()).extracting(NamedNode::getName).containsExactly("deprecated");
        assertThat(AstPrinter.printAstCompact(old)).contains("@deprecated(reason:\"Use something else\")");
    }

    @ParameterizedTest(name = "Spock {0}")
    @CsvSource({"1910, 1509-first-bug-data.json", "1911, 1509-second-bug-data.json"})
    public void regeneratesSchemaFromReportedIntrospectionResponses(int spockId, String fixture) throws IOException {
        var rawResponse = ContractJson.read("/graphql/contract/schema/introspection/" + fixture);
        @SuppressWarnings("unchecked")
        var data = (Map<String, Object>) rawResponse.get("data");
        var document = new IntrospectionResultToSchema().createSchemaDefinition(data);
        var options = SchemaPrinter.Options.defaultOptions().includeScalarTypes(true);

        var sdl = new SchemaPrinter(options).print(document);
        var types = new SchemaParser().parse(sdl);
        var schema = new SchemaGenerator().makeExecutableSchema(types, regressionWiring());

        assertThat(sdl).isNotBlank();
        assertThat(schema.getQueryType()).isNotNull();
    }

    private static RuntimeWiring regressionWiring() {
        var names = List.of("DateTime", "Date", "Blob", "BigInt", "HTML", "URI",
                "GitObjectID", "GitTimestamp", "X509Certificate", "GitSSHRemote");
        Map<String, GraphQLScalarType> scalars = names.stream().collect(Collectors.toMap(name -> name, name ->
                GraphQLScalarType.newScalar().name(name).coercing(Scalars.GraphQLString.getCoercing()).build()));
        return RuntimeWiring.newRuntimeWiring().wiringFactory(new ValidationFixtureWiring(scalars)).build();
    }
}
