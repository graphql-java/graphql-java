package graphql.contract.schema;

import graphql.ExecutionResult;
import graphql.GraphQL;
import graphql.Internal;
import graphql.contract.helper.ContractFixture;
import graphql.contract.helper.SchemaTransformationCapture;
import graphql.introspection.IntrospectionWithDirectivesSupport;
import graphql.schema.GraphQLAppliedDirective;
import graphql.schema.GraphQLCodeRegistry;
import graphql.schema.GraphQLDirectiveContainer;
import graphql.schema.GraphQLFieldDefinition;
import graphql.schema.GraphQLFieldsContainer;
import graphql.schema.GraphQLImplementingType;
import graphql.schema.GraphQLInputObjectType;
import graphql.schema.GraphQLInterfaceType;
import graphql.schema.GraphQLNamedType;
import graphql.schema.GraphQLObjectType;
import graphql.schema.GraphQLSchema;
import graphql.schema.idl.RuntimeWiring;
import graphql.schema.idl.SchemaGenerator;
import graphql.schema.idl.SchemaParser;
import graphql.schema.idl.SchemaPrinter;
import graphql.schema.transform.FieldVisibilitySchemaTransformation;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static graphql.Scalars.GraphQLString;
import static graphql.contract.helper.ContractAssertions.assertSuccessfulData;
import static graphql.schema.GraphQLFieldDefinition.newFieldDefinition;
import static graphql.schema.GraphQLInterfaceType.newInterface;
import static graphql.schema.GraphQLObjectType.newObject;
import static graphql.schema.GraphQLTypeReference.typeRef;
import static org.assertj.core.api.Assertions.assertThat;

@Internal
public class SchemaVisibilityContractTest {
    private static final ContractFixture DOCUMENTS = ContractFixture.read(
            "/graphql/contract/schema/schema-visibility-documents.yaml");
    @ParameterizedTest(name = "{0}")
    @MethodSource("visibilityCases")
    public void requestsUseTheTransformedSchema(String id, ContractFixture fixture) {
        GraphQLSchema schema = originalSchema(id, fixture);
        List<String> callbacks = new ArrayList<>();
        FieldVisibilitySchemaTransformation transformation = new FieldVisibilitySchemaTransformation(
                environment -> flag(fixture, "allowPrivate") || ((GraphQLDirectiveContainer) environment.getSchemaElement())
                        .getAppliedDirective("private") == null,
                environment -> !flag(fixture, "denyRelationship")
                        || !matches(fixture.text("relationshipOwner"), environment.getImplementingType().getName())
                        || !matches(fixture.text("relationshipTarget"), environment.getInterfaceType().getName()),
                () -> callbacks.add("before"), () -> callbacks.add("after"));
        SchemaTransformationCapture capture = new SchemaTransformationCapture(transformation::apply);
        GraphQL graphQL = GraphQL.newGraphQL(schema).instrumentation(capture).build();

        ExecutionResult result = graphQL.execute(DOCUMENTS.text("requests-use-the-transformed-schema-query"));

        assertSuccessfulData(result, Map.of("__typename", schema.getQueryType().getName()));
        GraphQLSchema transformed = capture.getTransformed();
        assertThat(transformed).isNotNull();
        verifyTypesAndFields(transformed, fixture);
        verifyInterfaceRelationships(transformed, fixture);
        if (flag(fixture, "callbacks")) {
            assertThat(callbacks).containsExactly("before", "after");
        }
        if (flag(fixture, "roundTrip")) {
            SchemaPrinter.Options options = SchemaPrinter.Options.defaultOptions().includeDirectives(true).includeScalarTypes(true);
            assertThat(schema(new SchemaPrinter(options).print(transformed))).isNotNull();
        }
    }

    private static boolean flag(ContractFixture fixture, String name) {
        return fixture.flag(name);
    }

    private static boolean matches(String expected, String name) {
        return expected.isEmpty() || expected.equals(name);
    }

    private static void verifyTypesAndFields(GraphQLSchema schema, ContractFixture fixture) {
        fixture.rows("types").forEach(expectation -> assertThat(schema.containsType(expectation.text("name")))
                .as("type %s", expectation.text("name")).isEqualTo(flag(expectation, "present")));
        fixture.rows("fields").forEach(expectation -> {
            String typeName = expectation.text("type");
            String fieldName = expectation.text("name");
            assertThat(field(schema, typeName, fieldName) != null).as("field %s.%s", typeName, fieldName)
                    .isEqualTo(flag(expectation, "present"));
        });
    }

    private static Object field(GraphQLSchema schema, String typeName, String fieldName) {
        if (schema.getType(typeName) instanceof GraphQLInputObjectType input) {
            return input.getFieldDefinition(fieldName);
        }
        return ((GraphQLFieldsContainer) schema.getType(typeName)).getFieldDefinition(fieldName);
    }

    private static void verifyInterfaceRelationships(GraphQLSchema schema, ContractFixture fixture) {
        fixture.rows("missingTypes").forEach(test -> assertThat(schema.getType(test.text("type"))).isNull());
        fixture.rows("interfaces").forEach(test ->
                assertThat(((GraphQLImplementingType) schema.getType(test.text("type"))).getInterfaces())
                        .extracting(GraphQLNamedType::getName).containsExactlyInAnyOrderElementsOf(names(test)));
        fixture.rows("implementations").forEach(test ->
                assertThat(schema.getImplementations((GraphQLInterfaceType) schema.getType(test.text("type"))))
                        .extracting(GraphQLObjectType::getName).containsExactlyElementsOf(names(test)));
        fixture.rows("fieldsByType").forEach(test ->
                assertThat(schema.getObjectType(test.text("type")).getFieldDefinitions())
                        .extracting(GraphQLFieldDefinition::getName).containsExactlyInAnyOrderElementsOf(names(test)));
    }

    private static List<String> names(ContractFixture fixture) {
        String names = fixture.text("names");
        return names.isEmpty() ? List.of() : List.of(names.split(","));
    }

    private static GraphQLSchema originalSchema(String id, ContractFixture fixture) {
        if (fixture.text("sdl").isEmpty()) {
            return programmaticSchema(id);
        }
        GraphQLSchema original = schema(fixture.text("sdl"));
        if (flag(fixture, "introspectionDirectives")) {
            return new IntrospectionWithDirectivesSupport().apply(original);
        }
        if (flag(fixture, "addTypes")) {
            return original.transform(builder -> original.getTypeMap().values().stream()
                    .filter(type -> type != original.getQueryType() && type != original.getMutationType()
                            && type != original.getSubscriptionType())
                    .forEach(builder::additionalType));
        }
        return original;
    }

    private static GraphQLSchema schema(String sdl) {
        return new SchemaGenerator().makeExecutableSchema(new SchemaParser().parse(sdl), RuntimeWiring.MOCKED_WIRING);
    }

    private static GraphQLSchema programmaticSchema(String id) {
        var query = newObject().name("Query").field(newFieldDefinition().name("account").type(typeRef("Account"))).build();
        String statusType = id.equals("4050") ? "SuperSecretCustomerData" : "BillingStatus";
        var privateDirective = GraphQLAppliedDirective.newDirective().name("private").build();
        var account = newObject().name("Account").field(newFieldDefinition().name("name").type(GraphQLString))
                .field(newFieldDefinition().name("billingStatus").type(typeRef(statusType)).withAppliedDirective(privateDirective))
                .build();
        var status = newObject().name("BillingStatus").field(newFieldDefinition().name("id").type(GraphQLString));
        var schema = GraphQLSchema.newSchema().query(query).additionalType(account);
        if (!id.equals("4052")) {
            var secret = newInterface().name("SuperSecretCustomerData")
                    .field(newFieldDefinition().name("id").type(GraphQLString)).build();
            status.withInterface(typeRef("SuperSecretCustomerData"));
            schema.additionalType(secret).codeRegistry(GraphQLCodeRegistry.newCodeRegistry()
                    .typeResolver(secret, environment -> environment.getSchema().getObjectType("BillingStatus")).build());
        }
        return schema.additionalType(status.build()).build();
    }

    private static Stream<Arguments> visibilityCases() throws Exception {
        return ContractFixture.read("/graphql/contract/schema/field-visibility.yaml").rows("cases")
                .map(test -> Arguments.of(test.text("id"), test));
    }
}
