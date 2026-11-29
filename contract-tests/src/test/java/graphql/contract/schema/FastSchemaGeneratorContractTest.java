package graphql.contract.schema;

import graphql.Internal;
import graphql.contract.helper.ContractFixture;
import graphql.schema.GraphQLDirective;
import graphql.schema.GraphQLNamedSchemaElement;
import graphql.schema.GraphQLNamedType;
import graphql.schema.idl.FastSchemaGenerator;
import graphql.schema.idl.RuntimeWiring;
import graphql.schema.idl.SchemaGenerator;
import graphql.schema.idl.SchemaParser;
import graphql.schema.idl.SchemaPrinter;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

@Internal
public class FastSchemaGeneratorContractTest {
    private static final ContractFixture DOCUMENTS = ContractFixture.read(
            "/graphql/contract/schema/fast-schema-generator-documents.yaml");
    @Test
    @DisplayName("can create simple schema using FastSchemaGenerator")
    public void case3527() {
        var sdl = DOCUMENTS.text("case3527-schema");
        var schema = new FastSchemaGenerator().makeExecutableSchema(
                new SchemaParser().parse(sdl),
                RuntimeWiring.MOCKED_WIRING
        );

        assertThat(schema).isNotNull();
        assertThat(schema.getQueryType().getName()).isEqualTo("Query");
        assertThat(schema.getQueryType().getFieldDefinition("hello")).isNotNull();
    }

    @Test
    @DisplayName("produces same result as standard SchemaGenerator")
    public void case3528() {
        var sdl = DOCUMENTS.text("case3528-schema");
        var registry = new SchemaParser().parse(sdl);
        var standardSchema = new SchemaGenerator().makeExecutableSchema(registry, RuntimeWiring.MOCKED_WIRING);
        var fastSchema = new FastSchemaGenerator().makeExecutableSchema(registry, RuntimeWiring.MOCKED_WIRING);

        assertThat(standardSchema.getQueryType().getName()).isEqualTo(fastSchema.getQueryType().getName());
        assertThat(standardSchema.getQueryType().getFieldDefinitions().size()).isEqualTo(fastSchema.getQueryType().getFieldDefinitions().size());
        assertThat(standardSchema.getMutationType().getName()).isEqualTo(fastSchema.getMutationType().getName());
        assertThat(standardSchema.getMutationType().getFieldDefinitions().size()).isEqualTo(fastSchema.getMutationType().getFieldDefinitions().size());
        var standardUser = standardSchema.getObjectType("User");
        var fastUser = fastSchema.getObjectType("User");
        assertThat(standardUser).isNotNull();
        assertThat(fastUser).isNotNull();
        assertThat(standardUser.getFieldDefinitions().size()).isEqualTo(fastUser.getFieldDefinitions().size());
    }

    @Test
    @DisplayName("typeMap order matches standard SchemaGenerator")
    public void case3529() {
        var sdl = DOCUMENTS.text("case3529-schema");
        var registry = new SchemaParser().parse(sdl);
        var standardSchema = new SchemaGenerator().makeExecutableSchema(registry, RuntimeWiring.MOCKED_WIRING);
        var fastSchema = new FastSchemaGenerator().makeExecutableSchema(registry, RuntimeWiring.MOCKED_WIRING);

        assertThat(List.copyOf(fastSchema.getTypeMap().keySet())).isEqualTo(List.copyOf(standardSchema.getTypeMap().keySet()));
    }

    @Test
    @DisplayName("directive order matches standard SchemaGenerator")
    public void case3530() {
        var sdl = DOCUMENTS.text("case3530-schema");
        var registry = new SchemaParser().parse(sdl);
        var standardSchema = new SchemaGenerator().makeExecutableSchema(registry, RuntimeWiring.MOCKED_WIRING);
        var fastSchema = new FastSchemaGenerator().makeExecutableSchema(registry, RuntimeWiring.MOCKED_WIRING);

        assertThat(fastSchema.getDirectives().stream().map(GraphQLDirective::getName).toList()).isEqualTo(standardSchema.getDirectives().stream().map(GraphQLDirective::getName).toList());
    }

    @Test
    @DisplayName("handles schema with interfaces")
    public void case3531() {
        var sdl = DOCUMENTS.text("case3531-schema");
        var schema = new FastSchemaGenerator().makeExecutableSchema(
                new SchemaParser().parse(sdl),
                RuntimeWiring.MOCKED_WIRING
        );

        assertThat(schema).isNotNull();
        assertThat(schema.getType("Node")).isNotNull();
        assertThat(schema.getType("User")).isNotNull();
        assertThat(schema.getType("Post")).isNotNull();
    }

    @Test
    @DisplayName("handles schema with unions")
    public void case3532() {
        var sdl = DOCUMENTS.text("case3532-schema");
        var schema = new FastSchemaGenerator().makeExecutableSchema(
                new SchemaParser().parse(sdl),
                RuntimeWiring.MOCKED_WIRING
        );

        assertThat(schema).isNotNull();
        assertThat(schema.getType("SearchResult")).isNotNull();
        assertThat(schema.getType("User")).isNotNull();
        assertThat(schema.getType("Post")).isNotNull();
    }

    @Test
    @DisplayName("should include introspection types in getAllTypesAsList")
    public void case3536() {
        var sdl = DOCUMENTS.text("case3527-schema");
        var schema = new FastSchemaGenerator().makeExecutableSchema(
                new SchemaParser().parse(sdl),
                RuntimeWiring.MOCKED_WIRING
        );
        var allTypeNames = schema.getAllTypesAsList().stream().map(GraphQLNamedType::getName).collect(Collectors.toSet());

        assertThat(allTypeNames).contains("__Schema");
        assertThat(allTypeNames).contains("__Type");
        assertThat(allTypeNames).contains("__Field");
        assertThat(allTypeNames).contains("__InputValue");
        assertThat(allTypeNames).contains("__EnumValue");
        assertThat(allTypeNames).contains("__Directive");
        assertThat(allTypeNames).contains("__TypeKind");
        assertThat(allTypeNames).contains("__DirectiveLocation");
    }

    @Test
    @DisplayName("should include String and Boolean scalars in getAllTypesAsList")
    public void case3537() {
        var sdl = DOCUMENTS.text("case3537-schema");
        var schema = new FastSchemaGenerator().makeExecutableSchema(
                new SchemaParser().parse(sdl),
                RuntimeWiring.MOCKED_WIRING
        );
        var allTypeNames = schema.getAllTypesAsList().stream().map(GraphQLNamedType::getName).collect(Collectors.toSet());

        assertThat(allTypeNames).contains("String");
        assertThat(allTypeNames).contains("Boolean");
    }

    @Test
    @DisplayName("introspection types should match standard SchemaGenerator")
    public void case3538() {
        var sdl = DOCUMENTS.text("case3527-schema");
        var registry = new SchemaParser().parse(sdl);
        var standardSchema = new SchemaGenerator().makeExecutableSchema(registry, RuntimeWiring.MOCKED_WIRING);
        var fastSchema = new FastSchemaGenerator().makeExecutableSchema(registry, RuntimeWiring.MOCKED_WIRING);
        var standardTypeNames = standardSchema.getAllTypesAsList().stream().map(GraphQLNamedType::getName).collect(Collectors.toSet());
        var fastTypeNames = fastSchema.getAllTypesAsList().stream().map(GraphQLNamedType::getName).collect(Collectors.toSet());

        assertThat(fastTypeNames.stream().filter(it -> it.startsWith("__")).collect(Collectors.toSet())).isEqualTo(standardTypeNames.stream().filter(it -> it.startsWith("__")).collect(Collectors.toSet()));
    }

    @Test
    @DisplayName("3-arg makeExecutableSchema with withValidation=false allows non-null self-referencing input type")
    public void case3540() {
        var sdl = DOCUMENTS.text("case3540-schema");
        var schema = new FastSchemaGenerator().makeExecutableSchema(
                SchemaGenerator.Options.defaultOptions().withValidation(false),
                new SchemaParser().parse(sdl),
                RuntimeWiring.MOCKED_WIRING
        );

        assertThat(schema).isNotNull();
    }

    @Test
    @DisplayName("schema directives from schema definition and schema extensions match standard SchemaGenerator")
    public void case3541() {
        var sdl = DOCUMENTS.text("case3541-schema");
        var registry = new SchemaParser().parse(sdl);
        var standardSchema = new SchemaGenerator().makeExecutableSchema(registry, RuntimeWiring.MOCKED_WIRING);
        var fastSchema = new FastSchemaGenerator().makeExecutableSchema(registry, RuntimeWiring.MOCKED_WIRING);

        assertThat(fastSchema.getSchemaAppliedDirectives().stream().map(GraphQLNamedSchemaElement::getName).toList()).isEqualTo(List.of("link", "owner", "link"));
        assertThat(fastSchema.getSchemaAppliedDirectives().stream().map(GraphQLNamedSchemaElement::getName).toList()).isEqualTo(standardSchema.getSchemaAppliedDirectives().stream().map(GraphQLNamedSchemaElement::getName).toList());
        assertThat(fastSchema.getSchemaAppliedDirectives("link").stream().map(directive -> directive.getArgument("url").<String>getValue()).toList()).isEqualTo(List.of("https://a.dev", "https://b.dev"));
        assertThat(fastSchema.getSchemaAppliedDirective("owner").getArgument("team").<String>getValue()).isEqualTo("graph");
        assertThat(fastSchema.getSchemaDirectives().stream().map(GraphQLNamedSchemaElement::getName).toList()).isEqualTo(standardSchema.getSchemaDirectives().stream().map(GraphQLNamedSchemaElement::getName).toList());
        var options = SchemaPrinter.Options.defaultOptions().includeSchemaDefinition(true);
        assertThat(new SchemaPrinter(options).print(fastSchema)).isEqualTo(new SchemaPrinter(options).print(standardSchema));
    }

    @Test
    @DisplayName("schema extension definitions are captured like standard SchemaGenerator")
    public void case3542() {
        var sdl = DOCUMENTS.text("case3542-schema");
        var registry = new SchemaParser().parse(sdl);
        var standardSchema = new SchemaGenerator().makeExecutableSchema(registry, RuntimeWiring.MOCKED_WIRING);
        var fastSchema = new FastSchemaGenerator().makeExecutableSchema(registry, RuntimeWiring.MOCKED_WIRING);

        assertThat(fastSchema.getMutationType().getName()).isEqualTo("Mutation");
        assertThat(fastSchema.getDefinition()).isNotNull();
        assertThat(fastSchema.getExtensionDefinitions().size()).isEqualTo(2);
        assertThat(fastSchema.getExtensionDefinitions()).isEqualTo(standardSchema.getExtensionDefinitions());
    }

    @Test
    @DisplayName("schema AST definitions are not captured when captureAstDefinitions is false")
    public void case3543() {
        var sdl = DOCUMENTS.text("case3543-schema");
        var options = SchemaGenerator.Options.defaultOptions().captureAstDefinitions(false);
        var fastSchema = new FastSchemaGenerator().makeExecutableSchema(options, new SchemaParser().parse(sdl), RuntimeWiring.MOCKED_WIRING);

        assertThat(fastSchema.getDefinition()).isNull();
        assertThat(fastSchema.getExtensionDefinitions()).isEmpty();
        assertThat(fastSchema.getSchemaAppliedDirective("owner")).isNotNull();
    }
}
