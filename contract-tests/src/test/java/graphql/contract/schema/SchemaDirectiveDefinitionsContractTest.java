package graphql.contract.schema;

import graphql.Directives;
import graphql.Internal;
import graphql.contract.helper.ContractFixture;
import graphql.introspection.Introspection;
import graphql.introspection.IntrospectionQuery;
import graphql.introspection.IntrospectionQueryBuilder;
import graphql.language.Directive;
import graphql.language.DirectiveExtensionDefinition;
import graphql.language.StringValue;
import graphql.schema.GraphQLAppliedDirective;
import graphql.schema.GraphQLDirective;
import graphql.schema.GraphQLEnumType;
import graphql.schema.GraphQLNamedInputType;
import graphql.schema.GraphQLScalarType;
import graphql.schema.GraphQLSchema;
import graphql.schema.idl.RuntimeWiring;
import graphql.schema.idl.SchemaGenerator;
import graphql.schema.idl.SchemaParser;
import graphql.schema.idl.SchemaPrinter;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

@Internal
public class SchemaDirectiveDefinitionsContractTest {
    private static final ContractFixture DOCUMENTS = ContractFixture.read(
            "/graphql/contract/schema/schema-directive-definitions-documents.yaml");
    @Test
    @DisplayName("issues 2055 for directive on SCALAR")
    public void case317() {
        var dsl = DOCUMENTS.text("case317-schema");
        var schema = schema(dsl);

        assertThat(schema.getType("Date")).isNotNull();
        assertThat(schema.getType("Date")).isInstanceOf(GraphQLScalarType.class);
        assertThat(GraphQLScalarType.class.cast(schema.getType("Date")).getDirective("DummyDirective")).isNotNull();
        assertThat(schema.getDirective("DummyDirective")).isNotNull();
        assertThat(schema.getDirective("DummyDirective").validLocations().size()).isEqualTo(1);
        assertThat(schema.getDirective("DummyDirective").validLocations().stream().toList()).isEqualTo(List.of(Introspection.DirectiveLocation.SCALAR));
        assertThat(schema.getDirective("testDirective")).isNotNull();
        assertThat(schema.getDirective("testDirective").validLocations().size()).isEqualTo(2);
        assertThat(schema.getDirective("testDirective").validLocations().stream().toList()).isEqualTo(List.of(Introspection.DirectiveLocation.SCALAR, Introspection.DirectiveLocation.OBJECT));
        assertThat(GraphQLNamedInputType.class.cast(schema.getDirective("testDirective").getArgument("aDate").getType()).getName()).isEqualTo("Date");
    }

    @Test
    @DisplayName("issues 2055 for directive on ENUM")
    public void case318() {
        var dsl = DOCUMENTS.text("case318-schema");
        var schema = schema(dsl);

        assertThat(schema.getType("Episode")).isNotNull();
        assertThat(schema.getType("Episode")).isInstanceOf(GraphQLEnumType.class);
        assertThat(GraphQLEnumType.class.cast(schema.getType("Episode")).getValues().size()).isEqualTo(2);
        assertThat(GraphQLEnumType.class.cast(schema.getType("Episode")).getDirective("DummyDirective").getName()).isEqualTo("DummyDirective");
        assertThat(schema.getDirective("DummyDirective")).isNotNull();
        assertThat(schema.getDirective("DummyDirective").validLocations().size()).isEqualTo(1);
        assertThat(schema.getDirective("DummyDirective").validLocations().stream().toList()).isEqualTo(List.of(Introspection.DirectiveLocation.ENUM));
        assertThat(schema.getDirective("testDirective")).isNotNull();
        assertThat(schema.getDirective("testDirective").validLocations().size()).isEqualTo(2);
        assertThat(schema.getDirective("testDirective").validLocations().stream().toList()).isEqualTo(List.of(Introspection.DirectiveLocation.OBJECT, Introspection.DirectiveLocation.ENUM));
        assertThat(GraphQLNamedInputType.class.cast(schema.getDirective("testDirective").getArgument("anEnum").getType()).getName()).isEqualTo("Episode");
    }

    @Test
    @DisplayName("issues 2055 for directive on ENUM_VALUE")
    public void case319() {
        var dsl = DOCUMENTS.text("case319-schema");
        var schema = schema(dsl);

        assertThat(schema.getType("Episode")).isNotNull();
        assertThat(schema.getType("Episode")).isInstanceOf(GraphQLEnumType.class);
        assertThat(GraphQLEnumType.class.cast(schema.getType("Episode")).getValues().size()).isEqualTo(2);
        assertThat(GraphQLEnumType.class.cast(schema.getType("Episode")).getValue("JEDI").getDirective("DummyDirective").getName()).isEqualTo("DummyDirective");
        assertThat(schema.getDirective("DummyDirective")).isNotNull();
        assertThat(schema.getDirective("DummyDirective").validLocations().size()).isEqualTo(1);
        assertThat(schema.getDirective("DummyDirective").validLocations().stream().toList()).isEqualTo(List.of(Introspection.DirectiveLocation.ENUM_VALUE));
        assertThat(schema.getDirective("testDirective")).isNotNull();
        assertThat(schema.getDirective("testDirective").validLocations().size()).isEqualTo(2);
        assertThat(schema.getDirective("testDirective").validLocations().stream().toList()).isEqualTo(List.of(Introspection.DirectiveLocation.OBJECT, Introspection.DirectiveLocation.ENUM_VALUE));
        assertThat(GraphQLNamedInputType.class.cast(schema.getDirective("testDirective").getArgument("anEnum").getType()).getName()).isEqualTo("Episode");
    }

    @Test
    @DisplayName("allow use of repeatable directives on extensions")
    public void case321() {
        var spec = DOCUMENTS.text("case321-schema");
        var registry = new SchemaParser().parse(spec);
        var graphQLSchema = new SchemaGenerator().makeExecutableSchema(registry, RuntimeWiring.newRuntimeWiring().build());

        assertThat(graphQLSchema).isNotNull();
    }

    @Test
    @DisplayName("extend type without text following works - schema build")
    public void case323() {
        var spec = DOCUMENTS.text("case323-schema");
        var schema = schema(spec);

        assertThat(schema.getObjectType("Blob").getInterfaces().get(0).getName()).isEqualTo("Thing");
    }

    @Test
    @DisplayName("extend type with text following works - schema build")
    public void case324() {
        var spec = DOCUMENTS.text("case324-schema");
        var schema = schema(spec);

        assertThat(schema.getObjectType("Blob").getInterfaces().get(0).getName()).isEqualTo("Thing");
    }

    @Test
    @DisplayName("the standard introspection query requests deprecated directives")
    public void case1792() {

        assertThat(IntrospectionQuery.INTROSPECTION_QUERY).contains("directives(includeDeprecated: true)");
        assertThat(IntrospectionQuery.INTROSPECTION_QUERY).contains("isDeprecated");
        assertThat(IntrospectionQuery.INTROSPECTION_QUERY).contains("deprecationReason");
        assertThat(IntrospectionQueryBuilder.build(
                IntrospectionQueryBuilder.Options.defaultOptions().directiveDeprecation(false)
        ).contains("directives(includeDeprecated: true)")).isFalse();
    }

    @Test
    @DisplayName("schema generation combines definition and extension directives in order")
    public void case3509() {
        var schema = schema(DOCUMENTS.text("case3509-schema"));
        var target = schema.getDirective("target");

        assertThat(target.getAppliedDirectives().stream().map(GraphQLAppliedDirective::getName).toList()).isEqualTo(List.of("meta", "meta", "meta"));
        assertThat(target.getAppliedDirectives("meta").stream().map(directive -> ((StringValue) directive.getArgument("value").getArgumentValue().getValue()).getValue()).toList()).isEqualTo(List.of("definition", "first extension", "second extension"));
        assertThat(target.getDefinition().getDirectives().stream().map(Directive::getName).toList()).isEqualTo(List.of("meta"));
        assertThat(target.getExtensionDefinitions().size()).isEqualTo(2);
        assertThat(new SchemaPrinter().print(target)).isEqualTo(DOCUMENTS.text("case3509-schema-2"));
    }

    @Test
    @DisplayName("programmatic directive definitions are applied-directive containers and can be deprecated")
    public void case3510() {
        var applied = GraphQLAppliedDirective.newDirective().name("meta").build();
        var extension = DirectiveExtensionDefinition.newDirectiveExtensionDefinition().name("target").build();
        var legacy = GraphQLDirective.newDirective()
                .name("legacy")
                .validLocation(Introspection.DirectiveLocation.FIELD_DEFINITION)
                .build();
        var legacyBuilder = GraphQLDirective.newDirective()
                .name("legacyBuilder")
                .validLocation(Introspection.DirectiveLocation.FIELD_DEFINITION);
        var appliedBuilder = GraphQLAppliedDirective.newDirective().name("metaBuilder");
        var directive = GraphQLDirective.newDirective()
                .name("target")
                .validLocation(Introspection.DirectiveLocation.FIELD_DEFINITION)
                .withDirectives(legacy)
                .withDirective(legacyBuilder)
                .withAppliedDirectives(applied)
                .withAppliedDirective(appliedBuilder)
                .extensionDefinitions(List.of(extension))
                .deprecate("Use @replacement")
                .build();

        assertThat(directive.hasAppliedDirective("meta")).isTrue();
        assertThat(directive.getAppliedDirective("metaBuilder")).isNotNull();
        assertThat(directive.getDirectivesByName().keySet()).isEqualTo(Set.copyOf(List.of("legacy", "legacyBuilder")));
        assertThat(directive.getDirective("legacyBuilder")).isNotNull();
        assertThat(directive.isDeprecated()).isTrue();
        assertThat(directive.getDeprecationReason()).isEqualTo("Use @replacement");
        assertThat(directive.getExtensionDefinitions()).isEqualTo(List.of(extension));
        assertThat(GraphQLDirective.class.cast(directive.copy()).getAppliedDirectives().stream().map(GraphQLAppliedDirective::getName).toList()).isEqualTo(List.of("meta", "metaBuilder"));
        assertThat(new SchemaPrinter().print(directive)).contains("@deprecated(reason : \"Use @replacement\")");
        assertThat(directive.transform(builder -> builder.clearDirectives()).getAppliedDirectives()).isEmpty();
    }

    @Test
    @DisplayName("deprecated is valid on directive definitions and uses the default reason")
    public void case3511() {
        var schema = schema(DOCUMENTS.text("case3511-schema"));

        assertThat(schema.getDirective("old").isDeprecated()).isTrue();
        assertThat(schema.getDirective("old").getDeprecationReason()).isEqualTo("No longer supported");
        assertThat(graphql.Directives.DeprecatedDirective.validLocations()
                .contains(Introspection.DirectiveLocation.DIRECTIVE_DEFINITION)).isTrue();
    }

    @Test
    @DisplayName("repeatable directives may be applied across a definition and extensions")
    public void case3512() {

        var generated = schema(DOCUMENTS.text("case3512-schema"));
        assertThat(generated.getDirective("target").getAppliedDirectives("meta").size()).isEqualTo(3);
    }

    private static GraphQLSchema schema(String sdl) {
        return new SchemaGenerator().makeExecutableSchema(new SchemaParser().parse(sdl), RuntimeWiring.MOCKED_WIRING);
    }
}
