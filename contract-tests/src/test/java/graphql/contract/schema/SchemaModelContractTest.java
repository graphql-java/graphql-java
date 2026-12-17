package graphql.contract.schema;

import graphql.AssertException;
import graphql.Directives;
import graphql.Internal;
import graphql.Scalars;
import graphql.contract.helper.AddStringArgumentToFields;
import graphql.contract.helper.ContractFixture;
import graphql.introspection.Introspection;
import graphql.introspection.Introspection.DirectiveLocation;
import graphql.language.FloatValue;
import graphql.language.Node;
import graphql.schema.DataFetcher;
import graphql.schema.FieldCoordinates;
import graphql.schema.GraphQLArgument;
import graphql.schema.GraphQLCodeRegistry;
import graphql.schema.GraphQLDirective;
import graphql.schema.GraphQLDirectiveContainer;
import graphql.schema.GraphQLEnumType;
import graphql.schema.GraphQLFieldDefinition;
import graphql.schema.GraphQLInputObjectField;
import graphql.schema.GraphQLInputObjectType;
import graphql.schema.GraphQLInterfaceType;
import graphql.schema.GraphQLList;
import graphql.schema.GraphQLNamedSchemaElement;
import graphql.schema.GraphQLNonNull;
import graphql.schema.GraphQLObjectType;
import graphql.schema.GraphQLScalarType;
import graphql.schema.GraphQLSchema;
import graphql.schema.GraphQLSchemaElement;
import graphql.schema.GraphQLType;
import graphql.schema.GraphQLTypeReference;
import graphql.schema.GraphQLUnionType;
import graphql.schema.SchemaTransformer;
import graphql.schema.idl.RuntimeWiring;
import graphql.schema.idl.SchemaGenerator;
import graphql.schema.idl.SchemaParser;
import graphql.schema.idl.SchemaPrinter;
import graphql.schema.visibility.BlockedFields;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.Comparator;
import java.util.List;
import java.util.Set;

import static graphql.Scalars.GraphQLBoolean;
import static graphql.Scalars.GraphQLFloat;
import static graphql.Scalars.GraphQLInt;
import static graphql.Scalars.GraphQLString;
import static graphql.introspection.Introspection.DirectiveLocation.ARGUMENT_DEFINITION;
import static graphql.introspection.Introspection.DirectiveLocation.FIELD_DEFINITION;
import static graphql.introspection.Introspection.DirectiveLocation.INTERFACE;
import static graphql.introspection.Introspection.DirectiveLocation.OBJECT;
import static graphql.introspection.Introspection.DirectiveLocation.UNION;
import static graphql.language.AstPrinter.printAst;
import static graphql.schema.DefaultGraphqlTypeComparatorRegistry.newComparators;
import static graphql.schema.GraphQLArgument.newArgument;
import static graphql.schema.GraphQLCodeRegistry.newCodeRegistry;
import static graphql.schema.GraphQLEnumType.newEnum;
import static graphql.schema.GraphQLEnumValueDefinition.newEnumValueDefinition;
import static graphql.schema.GraphQLFieldDefinition.newFieldDefinition;
import static graphql.schema.GraphQLInputObjectField.newInputObjectField;
import static graphql.schema.GraphQLInputObjectType.newInputObject;
import static graphql.schema.GraphQLInterfaceType.newInterface;
import static graphql.schema.GraphQLObjectType.newObject;
import static graphql.schema.GraphQLSchema.newSchema;
import static graphql.schema.GraphQLTypeReference.typeRef;
import static graphql.schema.GraphQLUnionType.newUnionType;
import static graphql.schema.idl.SchemaPrinter.Options.defaultOptions;
import static org.assertj.core.api.Assertions.assertThat;

@Internal
public class SchemaModelContractTest {
    private static final ContractFixture DOCUMENTS = ContractFixture.read(
            "/graphql/contract/schema/schema-model-documents.yaml");
    @Test
    @DisplayName("object can be transformed")
    public void case3209() {
        var startingArgument = GraphQLArgument.newArgument().name("A1")
                .description("A1_description")
                .type(GraphQLInt)
                .deprecate("custom reason")
                .withDirective(mkDirective("directive1", ARGUMENT_DEFINITION))
                .build();
        var transformedArgument = startingArgument.transform(builder -> builder
                    .name("A2")
                    .description("A2_description")
                    .type(GraphQLString)
                    .withDirective(mkDirective("directive3", ARGUMENT_DEFINITION))
                    .value("VALUE")
                    .deprecate(null)
                    .defaultValue("DEFAULT"));

        assertThat(startingArgument.getName()).isEqualTo("A1");
        assertThat(startingArgument.getDescription()).isEqualTo("A1_description");
        assertThat(startingArgument.getType()).isEqualTo(GraphQLInt);
        assertThat(startingArgument.getArgumentDefaultValue().getValue()).isNull();
        assertThat(startingArgument.getDeprecationReason()).isEqualTo("custom reason");
        assertThat(startingArgument.isDeprecated()).isTrue();
        assertThat(startingArgument.getDirectives().size()).isEqualTo(1);
        assertThat(startingArgument.getDirective("directive1")).isNotNull();
        assertThat(transformedArgument.getName()).isEqualTo("A2");
        assertThat(transformedArgument.getDescription()).isEqualTo("A2_description");
        assertThat(transformedArgument.getType()).isEqualTo(GraphQLString);
        assertThat(transformedArgument.getArgumentValue().getValue()).isEqualTo("VALUE");
        assertThat(transformedArgument.getArgumentDefaultValue().getValue()).isEqualTo("DEFAULT");
        assertThat(transformedArgument.getDeprecationReason()).isNull();
        assertThat(transformedArgument.isDeprecated()).isFalse();
        assertThat(transformedArgument.getDirectives().size()).isEqualTo(2);
        assertThat(transformedArgument.getDirective("directive1")).isNotNull();
        assertThat(transformedArgument.getDirective("directive3")).isNotNull();
    }

    @Test
    @DisplayName("object can be transformed without setting the default value")
    public void case3210() {
        var startingArgument = GraphQLArgument.newArgument().name("A1")
                .type(GraphQLInt)
                .build();
        var transformedArgument = startingArgument.transform(builder -> builder.name("A2"));

        assertThat(transformedArgument.getName()).isEqualTo("A2");
        assertThat(transformedArgument.hasSetDefaultValue()).isFalse();
    }

    @Test
    @DisplayName("directive support on arguments via builder")
    public void case3211() {
        GraphQLArgument argument;
        var builder = newArgument().name("A1")
                .type(GraphQLInt)
                .withDirective(mkDirective("directive1", ARGUMENT_DEFINITION));
        argument = builder.build();

        assertThat(argument.getDirectives().size()).isEqualTo(1);
        assertThat(argument.getDirective("directive1")).isNotNull();
        assertThat(argument.getDirective("directive2")).isNull();
        assertThat(argument.getDirective("directive3")).isNull();
        argument = builder
                .clearDirectives()
                .withDirective(mkDirective("directive2", ARGUMENT_DEFINITION))
                .withDirective(mkDirective("directive3", ARGUMENT_DEFINITION))
                .build();

        assertThat(argument.getDirectives().size()).isEqualTo(2);
        assertThat(argument.getDirective("directive1")).isNull();
        assertThat(argument.getDirective("directive2")).isNotNull();
        assertThat(argument.getDirective("directive3")).isNotNull();
        argument = builder
                .replaceDirectives(List.of(
                        mkDirective("directive1", ARGUMENT_DEFINITION),
                        mkDirective("directive2", ARGUMENT_DEFINITION),
                        mkDirective("directive3", ARGUMENT_DEFINITION)))
                .build();

        assertThat(argument.getDirectives().size()).isEqualTo(3);
        assertThat(argument.getDirective("directive1")).isNotNull();
        assertThat(argument.getDirective("directive2")).isNotNull();
        assertThat(argument.getDirective("directive3")).isNotNull();
    }

    @Test
    @DisplayName("can get values statically")
    public void case3212() {
        GraphQLArgument startingArg = GraphQLArgument.newArgument()
                .name("F1")
                .type(GraphQLFloat)
                .description("F1_description")
                .valueProgrammatic(4.56d)
                .defaultValueProgrammatic(1.23d)
                .build();
        var inputValue = startingArg.getArgumentValue();
        var resolvedValue = GraphQLArgument.getArgumentValue(startingArg);
        var inputDefaultValue = startingArg.getArgumentDefaultValue();
        var resolvedDefaultValue = GraphQLArgument.getArgumentDefaultValue(startingArg);

        assertThat(inputValue.isExternal()).isTrue();
        assertThat(inputValue.getValue()).isEqualTo(4.56d);
        assertThat(resolvedValue).isEqualTo(4.56d);
        assertThat(inputDefaultValue.isExternal()).isTrue();
        assertThat(inputDefaultValue.getValue()).isEqualTo(1.23d);
        assertThat(resolvedDefaultValue).isEqualTo(1.23d);
        startingArg = GraphQLArgument.newArgument()
                .name("F1")
                .type(GraphQLFloat)
                .description("F1_description")
                .valueLiteral(FloatValue.newFloatValue().value(BigDecimal.valueOf(4.56)).build())
                .defaultValueLiteral(FloatValue.newFloatValue().value(BigDecimal.valueOf(1.23)).build())
                .build();
        inputValue = startingArg.getArgumentValue();
        resolvedValue = GraphQLArgument.getArgumentValue(startingArg);
        inputDefaultValue = startingArg.getArgumentDefaultValue();
        resolvedDefaultValue = GraphQLArgument.getArgumentDefaultValue(startingArg);

        assertThat(inputValue.isLiteral()).isTrue();
        assertThat(FloatValue.class.cast(inputValue.getValue()).getValue().doubleValue()).isEqualTo(4.56d);
        assertThat(resolvedValue).isEqualTo(4.56d);
        assertThat(inputDefaultValue.isLiteral()).isTrue();
        assertThat(FloatValue.class.cast(inputDefaultValue.getValue()).getValue().doubleValue()).isEqualTo(1.23d);
        assertThat(resolvedDefaultValue).isEqualTo(1.23d);
        startingArg = GraphQLArgument.newArgument()
                .name("F1")
                .type(GraphQLFloat)
                .description("F1_description")
                .build();
        inputValue = startingArg.getArgumentValue();
        resolvedValue = GraphQLArgument.getArgumentValue(startingArg);
        inputDefaultValue = startingArg.getArgumentDefaultValue();
        resolvedDefaultValue = GraphQLArgument.getArgumentDefaultValue(startingArg);

        assertThat(inputValue.isNotSet()).isTrue();
        assertThat(inputValue.getValue()).isNull();
        assertThat(resolvedValue).isNull();
        assertThat(inputDefaultValue.isNotSet()).isTrue();
        assertThat(inputDefaultValue.getValue()).isNull();
        assertThat(resolvedDefaultValue).isNull();
    }

    @Test
    @DisplayName("records field visibility")
    public void case3218() {
        var visibility = BlockedFields.newBlock().addPattern("Query.secret").build();
        var codeRegistry = GraphQLCodeRegistry.newCodeRegistry().fieldVisibility(visibility).build();

        assertThat(codeRegistry.getFieldVisibility()).isSameAs(visibility);
    }

    @Test
    @DisplayName("schema delegates field visibility to code registry")
    public void case3219() {
        var visibility = BlockedFields.newBlock().addPattern("Query.secret").build();
        var codeRegistry = GraphQLCodeRegistry.newCodeRegistry().fieldVisibility(visibility).build();
        var schema = newSchema().query(objectType("Query")).codeRegistry(codeRegistry).build();

        assertThat(schema.getCodeRegistry().getFieldVisibility()).isSameAs(visibility);
    }

    @Test
    @DisplayName("builder can track changes - internal methods")
    public void case3227() {
        DataFetcher<Object> dfSystem = environment -> "system";
        DataFetcher<Object> dfUser = environment -> "user";
        var systemFieldDef = newFieldDefinition().name("__system").type(GraphQLInt).build();
        var userFieldDef = newFieldDefinition().name("field").type(GraphQLInt).build();
        var systemCoords = FieldCoordinates.systemCoordinates(systemFieldDef.getName());
        var userCoords = FieldCoordinates.coordinates("User", userFieldDef.getName());
        var codeRegistry = GraphQLCodeRegistry.newCodeRegistry();

        assertThat(codeRegistry.hasChanged()).isFalse();
        codeRegistry.dataFetcher(systemCoords, dfSystem);
        codeRegistry.dataFetcher(userCoords, dfUser);

        assertThat(codeRegistry.hasChanged()).isTrue();
        codeRegistry.trackChanges();

        assertThat(codeRegistry.hasChanged()).isFalse();
        codeRegistry.clearDataFetchers();

        assertThat(codeRegistry.hasChanged()).isTrue();
        var newCodeRegistry = GraphQLCodeRegistry.newCodeRegistry(codeRegistry.build());

        assertThat(newCodeRegistry.hasChanged()).isFalse();
        newCodeRegistry = GraphQLCodeRegistry.newCodeRegistry(codeRegistry.build());

        assertThat(newCodeRegistry.hasChanged()).isFalse();
        newCodeRegistry.dataFetcher(systemCoords, dfSystem);
        newCodeRegistry.dataFetcher(userCoords, dfUser);

        assertThat(newCodeRegistry.hasChanged()).isTrue();
    }

    @Test
    @DisplayName("object can be transformed")
    public void case3228() {
        var startingDirective = GraphQLDirective.newDirective()
                .name("D1")
                .description("D1_description")
                .validLocation(ARGUMENT_DEFINITION)
                .validLocations(FIELD_DEFINITION, OBJECT)
                .argument(GraphQLArgument.newArgument().name("argStr").type(GraphQLString))
                .argument(GraphQLArgument.newArgument().name("argInt").type(GraphQLInt))
                .build();
        var transformedDirective = startingDirective.transform(builder -> builder.name("D2")
                    .description("D2_description")
                    .clearValidLocations()
                    .validLocations(INTERFACE, UNION)
                    .argument(GraphQLArgument.newArgument().name("argInt").type(GraphQLBoolean))
                    .argument(GraphQLArgument.newArgument().name("argIntAdded").type(GraphQLInt)));

        assertThat(startingDirective.getName()).isEqualTo("D1");
        assertThat(startingDirective.getDescription()).isEqualTo("D1_description");
        assertThat(startingDirective.validLocations()).isEqualTo(Set.copyOf(List.of(ARGUMENT_DEFINITION, FIELD_DEFINITION, OBJECT)));
        assertThat(startingDirective.getArguments().size()).isEqualTo(2);
        assertThat(startingDirective.getArgument("argStr").getType()).isEqualTo(GraphQLString);
        assertThat(startingDirective.getArgument("argInt").getType()).isEqualTo(GraphQLInt);
        assertThat(transformedDirective.getName()).isEqualTo("D2");
        assertThat(transformedDirective.getDescription()).isEqualTo("D2_description");
        assertThat(transformedDirective.validLocations()).isEqualTo(Set.copyOf(List.of(INTERFACE, UNION)));
        assertThat(transformedDirective.getArguments().size()).isEqualTo(3);
        assertThat(transformedDirective.getArgument("argStr").getType()).isEqualTo(GraphQLString);
        assertThat(transformedDirective.getArgument("argInt").getType()).isEqualTo(GraphQLBoolean);
        assertThat(transformedDirective.getArgument("argIntAdded").getType()).isEqualTo(GraphQLInt);
    }

    @Test
    @DisplayName("integration test of directives on elements")
    public void case3229() {
        var sdl = DOCUMENTS.text("case3229-schema");
        var schema = schema(sdl);

        assertThat(schema.getSchemaAppliedDirective("d1").getName()).isEqualTo("d1");
        assertThat(schema.getAllSchemaAppliedDirectivesByName().keySet()).isEqualTo(Set.copyOf(List.of("d1", "dr")));
        assertThat(schema.getAllSchemaAppliedDirectivesByName().get("d1").size()).isEqualTo(1);
        assertThat(schema.getAllSchemaAppliedDirectivesByName().get("dr").size()).isEqualTo(2);
        assertThat(schema.getAllSchemaAppliedDirectivesByName().get("dr").stream().map(directive -> printAst((Node<?>) directive.getArgument("arg").getArgumentValue().getValue())).toList()).isEqualTo(List.of("\"a1\"", "\"a2\""));
        var queryType = schema.getObjectType("Query");

        assertDirectiveContainer(queryType);
        var fieldDef = queryType.getFieldDefinition("field");

        assertDirectiveContainer(fieldDef);
        var arg = fieldDef.getArgument("arg");

        assertDirectiveContainer(arg);
        var inputType = GraphQLInputObjectType.class.cast(schema.getType("Input"));

        assertDirectiveContainer(inputType);
        var inputField = inputType.getField("inputField");

        assertDirectiveContainer(inputField);
        var enumType = GraphQLEnumType.class.cast(schema.getType("EnumType"));

        assertDirectiveContainer(enumType);
        var enumVal = enumType.getValue("EnumVal");

        assertDirectiveContainer(enumVal);
        var interfaceType = GraphQLInterfaceType.class.cast(schema.getType("InterfaceType"));

        assertDirectiveContainer(interfaceType);
        var interfaceField = interfaceType.getFieldDefinition("interfaceField");

        assertDirectiveContainer(interfaceField);
        var unionType = GraphQLUnionType.class.cast(schema.getType("UnionType"));

        assertDirectiveContainer(unionType);
        var scalarType = GraphQLScalarType.class.cast(schema.getType("ScalarType"));

        assertDirectiveContainer(scalarType);
    }

    @Test
    @DisplayName("throws an error on missing required properties")
    public void case3230() {
        var directive = mkDirective("dir", DirectiveLocation.SCALAR);

        assertThat(failureOf(() -> directive.transform(builder -> builder.name(null))))
                .isInstanceOf(AssertException.class).hasMessageContaining("Name must be non-null, non-empty");
        assertThat(failureOf(() -> directive.transform(builder -> builder.replaceArguments(null))))
                .isInstanceOf(AssertException.class).hasMessageContaining("arguments must not be null");
        assertThat(failureOf(() -> directive.transform(GraphQLDirective.Builder::clearValidLocations)))
                .isInstanceOf(AssertException.class).hasMessageContaining("locations can't be empty");
    }

    @Test
    @DisplayName("null values are not allowed")
    public void case3241() {

        RuntimeException failure = null;
        try {
            newEnum().name("AnotherTestEnum")
                .value("NAME", null);
        } catch (RuntimeException exception) {
            failure = exception;
        }
        assertThat(failure).isInstanceOf(AssertException.class);
    }

    @Test
    @DisplayName("duplicate value definition overwrites")
    public void case3242() {
        var enumType = newEnum().name("AnotherTestEnum")
                .value("NAME", 42)
                .value("NAME", 43)
                .build();

        assertThat(enumType.getValue("NAME").getValue()).isEqualTo(43);
    }

    @Test
    @DisplayName("object can be transformed")
    public void case3246() {
        var startEnum = newEnum().name("E1")
                .description("E1_description")
                .value("A")
                .value("B")
                .value("C")
                .value("D")
                .build();
        var transformedEnum = startEnum.transform(builder -> builder
                    .name("E2")
                    .clearValues()
                    .value("X", 1)
                    .value("Y", 2)
                    .value("Z", 3));

        assertThat(startEnum.getName()).isEqualTo("E1");
        assertThat(startEnum.getDescription()).isEqualTo("E1_description");
        assertThat(startEnum.getValues().size()).isEqualTo(4);
        assertThat(startEnum.getValue("A").getValue()).isEqualTo("A");
        assertThat(startEnum.getValue("B").getValue()).isEqualTo("B");
        assertThat(startEnum.getValue("C").getValue()).isEqualTo("C");
        assertThat(startEnum.getValue("D").getValue()).isEqualTo("D");
        assertThat(transformedEnum.getName()).isEqualTo("E2");
        assertThat(transformedEnum.getDescription()).isEqualTo("E1_description");
        assertThat(transformedEnum.getValues().size()).isEqualTo(3);
        assertThat(transformedEnum.getValue("X").getValue()).isEqualTo(1);
        assertThat(transformedEnum.getValue("Y").getValue()).isEqualTo(2);
        assertThat(transformedEnum.getValue("Z").getValue()).isEqualTo(3);
    }

    @Test
    @DisplayName("object can be transformed")
    public void case3247() {
        var startEnumValue = newEnumValueDefinition().name("EV1")
                .description("EV1_description")
                .value("A")
                .withDirective(mkDirective("directive1", DirectiveLocation.ENUM_VALUE))
                .build();
        var transformedEnumValue = startEnumValue.transform(builder -> builder
                    .name("EV2")
                    .value("X")
                    .withDirective(mkDirective("directive2", DirectiveLocation.ENUM_VALUE)));

        assertThat(startEnumValue.getName()).isEqualTo("EV1");
        assertThat(startEnumValue.getDescription()).isEqualTo("EV1_description");
        assertThat(startEnumValue.getValue()).isEqualTo("A");
        assertThat(startEnumValue.getDirectives().size()).isEqualTo(1);
        assertThat(startEnumValue.getDirective("directive1")).isNotNull();
        assertThat(transformedEnumValue.getName()).isEqualTo("EV2");
        assertThat(transformedEnumValue.getDescription()).isEqualTo("EV1_description");
        assertThat(transformedEnumValue.getValue()).isEqualTo("X");
        assertThat(transformedEnumValue.getDirectives().size()).isEqualTo(2);
        assertThat(transformedEnumValue.getDirective("directive1")).isNotNull();
        assertThat(transformedEnumValue.getDirective("directive2")).isNotNull();
    }

    @Test
    @DisplayName("dataFetcher can't be null")
    public void case3248() {
        assertThat(failureOf(() -> newFieldDefinition().dataFetcher(null)))
                .isInstanceOf(AssertException.class).hasMessageContaining("dataFetcher");
    }

    @Test
    @DisplayName("object can be transformed")
    public void case3249() {
        var startingField = newFieldDefinition()
                .name("F1")
                .type(GraphQLFloat)
                .description("F1_description")
                .deprecate("F1_deprecated")
                .argument(newArgument().name("argStr").type(GraphQLString))
                .argument(newArgument().name("argInt").type(GraphQLInt))
                .withDirective(mkDirective("directive1", Introspection.DirectiveLocation.FIELD_DEFINITION))
                .withDirective(mkDirective("directive2", Introspection.DirectiveLocation.FIELD_DEFINITION))
                .build();
        var transformedField = startingField.transform(builder -> builder.name("F2")
                    .type(GraphQLInt)
                    .deprecate(null)
                    .argument(newArgument().name("argStr").type(GraphQLString))
                    .argument(newArgument().name("argInt").type(GraphQLBoolean))
                    .argument(newArgument().name("argIntAdded").type(GraphQLInt))
                    .withDirective(mkDirective("directive3", Introspection.DirectiveLocation.FIELD_DEFINITION)));

        assertThat(startingField.getName()).isEqualTo("F1");
        assertThat(startingField.getType()).isEqualTo(GraphQLFloat);
        assertThat(startingField.getDescription()).isEqualTo("F1_description");
        assertThat(startingField.isDeprecated()).isTrue();
        assertThat(startingField.getDeprecationReason()).isEqualTo("F1_deprecated");
        assertThat(startingField.getArguments().size()).isEqualTo(2);
        assertThat(startingField.getArgument("argStr").getType()).isEqualTo(GraphQLString);
        assertThat(startingField.getArgument("argInt").getType()).isEqualTo(GraphQLInt);
        assertThat(startingField.getDirectives().size()).isEqualTo(2);
        assertThat(startingField.getDirective("directive1")).isNotNull();
        assertThat(startingField.getDirective("directive2")).isNotNull();
        assertThat(transformedField.getName()).isEqualTo("F2");
        assertThat(transformedField.getType()).isEqualTo(GraphQLInt);
        assertThat(transformedField.getDescription()).isEqualTo("F1_description");
        assertThat(transformedField.isDeprecated()).isFalse();
        assertThat(transformedField.getDeprecationReason()).isNull();
        assertThat(transformedField.getArguments().size()).isEqualTo(3);
        assertThat(transformedField.getArgument("argStr").getType()).isEqualTo(GraphQLString);
        assertThat(transformedField.getArgument("argInt").getType()).isEqualTo(GraphQLBoolean);
        assertThat(transformedField.getArgument("argIntAdded").getType()).isEqualTo(GraphQLInt);
        assertThat(transformedField.getDirectives().size()).isEqualTo(3);
        assertThat(transformedField.getDirective("directive1")).isNotNull();
        assertThat(transformedField.getDirective("directive2")).isNotNull();
        assertThat(transformedField.getDirective("directive3")).isNotNull();
    }

    @Test
    @DisplayName("test deprecated argument builder for list")
    public void case3250() {
        var arguments = List.of(newArgument().name("a").type(GraphQLInt).build(),
                newArgument().name("bb").type(GraphQLInt).build());
        var field = newFieldDefinition().name("field").type(GraphQLInt).argument(arguments).build();
        var type = newObject().name("Query").field(field).build();
        var registry = newComparators()
                .addComparator(builder -> builder.parentType(GraphQLFieldDefinition.class).elementType(GraphQLArgument.class),
                        GraphQLType.class, Comparator.comparingInt((GraphQLSchemaElement element) -> ((GraphQLNamedSchemaElement) element).getName().length()).reversed())
                .build();
        var printer = new SchemaPrinter(defaultOptions().setComparators(registry));

        assertThat(printer.print(type)).contains("field(bb: Int, a: Int): Int");
    }

    @Test
    @DisplayName("object can be transformed")
    public void case3251() {
        var startingField = newInputObjectField()
                .name("F1")
                .type(GraphQLFloat)
                .description("F1_description")
                .withDirective(mkDirective("directive1", Introspection.DirectiveLocation.INPUT_FIELD_DEFINITION))
                .withDirective(mkDirective("directive2", Introspection.DirectiveLocation.INPUT_FIELD_DEFINITION))
                .deprecate("No longer useful")
                .build();
        var transformedField = startingField.transform(builder -> builder.name("F2")
                    .type(GraphQLInt)
                    .deprecate(null)
                    .withDirective(mkDirective("directive3", Introspection.DirectiveLocation.INPUT_FIELD_DEFINITION)));

        assertThat(startingField.getName()).isEqualTo("F1");
        assertThat(startingField.getType()).isEqualTo(GraphQLFloat);
        assertThat(startingField.getDescription()).isEqualTo("F1_description");
        assertThat(startingField.isDeprecated()).isTrue();
        assertThat(startingField.getDeprecationReason()).isEqualTo("No longer useful");
        assertThat(startingField.getDirectives().size()).isEqualTo(2);
        assertThat(startingField.getDirective("directive1")).isNotNull();
        assertThat(startingField.getDirective("directive2")).isNotNull();
        assertThat(transformedField.getName()).isEqualTo("F2");
        assertThat(transformedField.getType()).isEqualTo(GraphQLInt);
        assertThat(transformedField.getDescription()).isEqualTo("F1_description");
        assertThat(transformedField.isDeprecated()).isFalse();
        assertThat(transformedField.getDeprecationReason()).isNull();
        assertThat(transformedField.getDirectives().size()).isEqualTo(3);
        assertThat(transformedField.getDirective("directive1")).isNotNull();
        assertThat(transformedField.getDirective("directive2")).isNotNull();
        assertThat(transformedField.getDirective("directive3")).isNotNull();
    }

    @Test
    @DisplayName("can get default values statically")
    public void case3252() {
        var startingField = newInputObjectField()
                .name("F1")
                .type(GraphQLFloat)
                .description("F1_description")
                .defaultValueProgrammatic(1.23d)
                .build();
        var inputValue = startingField.getInputFieldDefaultValue();
        var resolvedValue = GraphQLInputObjectField.getInputFieldDefaultValue(startingField);

        assertThat(inputValue.isExternal()).isTrue();
        assertThat(inputValue.getValue()).isEqualTo(1.23d);
        assertThat(resolvedValue).isEqualTo(1.23d);
        startingField = newInputObjectField()
                .name("F1")
                .type(GraphQLFloat)
                .description("F1_description")
                .defaultValueLiteral(FloatValue.newFloatValue().value(BigDecimal.valueOf(1.23)).build())
                .build();
        inputValue = startingField.getInputFieldDefaultValue();
        resolvedValue = GraphQLInputObjectField.getInputFieldDefaultValue(startingField);

        assertThat(inputValue.isLiteral()).isTrue();
        assertThat(FloatValue.class.cast(inputValue.getValue()).getValue().doubleValue()).isEqualTo(1.23d);
        assertThat(resolvedValue).isEqualTo(1.23d);
        startingField = newInputObjectField()
                .name("F1")
                .type(GraphQLFloat)
                .description("F1_description")
                .build();
        inputValue = startingField.getInputFieldDefaultValue();
        resolvedValue = GraphQLInputObjectField.getInputFieldDefaultValue(startingField);

        assertThat(inputValue.isNotSet()).isTrue();
        assertThat(inputValue.getValue()).isNull();
        assertThat(resolvedValue).isNull();
    }

    @Test
    @DisplayName("duplicate field definition overwrites")
    public void case3253() {
        var inputObjectType = newInputObject().name("TestInputObjectType")
                .field(newInputObjectField().name("NAME").type(GraphQLString))
                .field(newInputObjectField().name("NAME").type(GraphQLInt))
                .build();

        assertThat(inputObjectType.getName()).isEqualTo("TestInputObjectType");
        assertThat(inputObjectType.getFieldDefinition("NAME").getType()).isEqualTo(GraphQLInt);
    }

    @Test
    @DisplayName("builder can change existing object into a new one")
    public void case3254() {
        var inputObjectType = newInputObject().name("StartType")
                .description("StartingDescription")
                .field(newInputObjectField().name("Str").type(GraphQLString))
                .field(newInputObjectField().name("Int").type(GraphQLInt))
                .build();
        var transformedInputType = inputObjectType.transform(builder -> builder
                    .name("NewObjectName")
                    .description("NewDescription")
                    .field(newInputObjectField().name("AddedInt").type(GraphQLInt))
                    .field(newInputObjectField().name("Int").type(GraphQLInt))
                    .field(newInputObjectField().name("Str").type(GraphQLBoolean)));

        assertThat(inputObjectType.getName()).isEqualTo("StartType");
        assertThat(inputObjectType.getDescription()).isEqualTo("StartingDescription");
        assertThat(inputObjectType.getFieldDefinitions().size()).isEqualTo(2);
        assertThat(inputObjectType.getFieldDefinition("Int").getType()).isEqualTo(GraphQLInt);
        assertThat(inputObjectType.getFieldDefinition("Str").getType()).isEqualTo(GraphQLString);
        assertThat(transformedInputType.getName()).isEqualTo("NewObjectName");
        assertThat(transformedInputType.getDescription()).isEqualTo("NewDescription");
        assertThat(transformedInputType.getFieldDefinitions().size()).isEqualTo(3);
        assertThat(transformedInputType.getFieldDefinition("AddedInt").getType()).isEqualTo(GraphQLInt);
        assertThat(transformedInputType.getFieldDefinition("Int").getType()).isEqualTo(GraphQLInt);
        assertThat(transformedInputType.getFieldDefinition("Str").getType()).isEqualTo(GraphQLBoolean);
    }

    @Test
    @DisplayName("can detect one of support")
    public void case3256() {
        var inputObjectType = newInputObject().name("TestInputObjectType")
                .field(newInputObjectField().name("NAME").type(GraphQLInt))
                .build();

        assertThat(inputObjectType.isOneOf()).isFalse();
        inputObjectType = newInputObject().name("TestInputObjectType")
                .field(newInputObjectField().name("NAME").type(GraphQLInt))
                .withDirective(Directives.OneOfDirective)
                .build();

        assertThat(inputObjectType.isOneOf()).isTrue();
        inputObjectType = newInputObject().name("TestInputObjectType")
                .field(newInputObjectField().name("NAME").type(GraphQLInt))
                .withAppliedDirective(Directives.OneOfDirective.toAppliedDirective())
                .build();

        assertThat(inputObjectType.isOneOf()).isTrue();
    }

    @Test
    @DisplayName("duplicate field definition overwrites existing value")
    public void case3258() {
        var interfaceType = newInterface().name("TestInterfaceType")
                .description("description")
                .fields(List.of(
                        newFieldDefinition().name("NAME").type(GraphQLString).build(),
                        newFieldDefinition().name("NAME").type(GraphQLInt).build()
                ))
                .build();

        assertThat(interfaceType.getName()).isEqualTo("TestInterfaceType");
        assertThat(interfaceType.getFieldDefinition("NAME").getType()).isEqualTo(GraphQLInt);
    }

    @Test
    @DisplayName("builder can change existing object into a new one")
    public void case3259() {
        var startingInterface = newInterface().name("StartingType")
                .description("StartingDescription")
                .field(newFieldDefinition().name("Str").type(GraphQLString))
                .field(newFieldDefinition().name("Int").type(GraphQLInt))
                .build();
        var objectType2 = startingInterface.transform(builder -> builder
                    .name("NewName")
                    .description("NewDescription")
                    .field(newFieldDefinition().name("AddedInt").type(GraphQLInt))
                    .field(newFieldDefinition().name("Int").type(GraphQLInt))
                    .field(newFieldDefinition().name("Str").type(GraphQLBoolean)));

        assertThat(startingInterface.getName()).isEqualTo("StartingType");
        assertThat(startingInterface.getDescription()).isEqualTo("StartingDescription");
        assertThat(startingInterface.getFieldDefinitions().size()).isEqualTo(2);
        assertThat(startingInterface.getFieldDefinition("Int").getType()).isEqualTo(GraphQLInt);
        assertThat(startingInterface.getFieldDefinition("Str").getType()).isEqualTo(GraphQLString);
        assertThat(objectType2.getName()).isEqualTo("NewName");
        assertThat(objectType2.getDescription()).isEqualTo("NewDescription");
        assertThat(objectType2.getFieldDefinitions().size()).isEqualTo(3);
        assertThat(objectType2.getFieldDefinition("AddedInt").getType()).isEqualTo(GraphQLInt);
        assertThat(objectType2.getFieldDefinition("Int").getType()).isEqualTo(GraphQLInt);
        assertThat(objectType2.getFieldDefinition("Str").getType()).isEqualTo(GraphQLBoolean);
    }

    @Test
    @DisplayName("schema transformer accepts interface with type reference")
    public void case3260() {
        var iFace = newInterface().name("iFace")
                    .field(builder -> builder.type(GraphQLString).name("field"))
                    .withInterface(typeRef("iFace2"))
                    .build();
        var iFace2 = newInterface().name("iFace2")
                    .field(builder -> builder.type(GraphQLString).name("field"))
                    .build();
        var impl = newObject().name("impl")
                    .field(builder -> builder.type(GraphQLString).name("field"))
                    .withInterfaces(typeRef("iFace"))
                    .withInterfaces(typeRef("iFace2"))
                    .build();
        var codeRegBuilder = newCodeRegistry().typeResolver(iFace, env -> impl)
                                .typeResolver(iFace2, env -> impl);
        var schema = newSchema()
                        .codeRegistry(codeRegBuilder.build())
                        .additionalType(iFace).additionalType(iFace2)
                        .query(newObject()
                                .name("test")
                                .field(builder -> builder.name("iFaceField").type(impl))
                        ).build();
        var transformed = SchemaTransformer.transformSchema(schema, new AddStringArgumentToFields());

        assertThat(transformed.getQueryType().getField("iFaceField").getArgument("arg")).isNotNull();
    }

    @Test
    @DisplayName("non null wrapping")
    public void case3262() {
        var nonNullScalar = GraphQLNonNull.nonNull(GraphQLString);

        assertThat(nonNullScalar.getWrappedType()).isEqualTo(GraphQLString);
        var nonNullList = GraphQLNonNull.nonNull(GraphQLList.list(GraphQLString));

        assertThat(nonNullList.getWrappedType()).isInstanceOf(GraphQLList.class);

        RuntimeException failure = null;
        try {
            GraphQLNonNull.nonNull(GraphQLNonNull.nonNull(GraphQLList.list(GraphQLString)));
        } catch (RuntimeException exception) {
            failure = exception;
        }
        assertThat(failure).isInstanceOf(AssertException.class);
    }

    @Test
    @DisplayName("duplicate field definition overwrites existing value")
    public void case3263() {
        var objectType = newObject().name("TestObjectType")
                .field(newFieldDefinition().name("NAME").type(GraphQLString))
                .field(newFieldDefinition().name("NAME").type(GraphQLInt))
                .build();

        assertThat(objectType.getName()).isEqualTo("TestObjectType");
        assertThat(objectType.getFieldDefinition("NAME").getType()).isEqualTo(GraphQLInt);
    }

    @Test
    @DisplayName("builder can change existing object into a new one")
    public void case3264() {
        var objectType = newObject().name("StartObjectType")
                .description("StartingDescription")
                .field(newFieldDefinition().name("Str").type(GraphQLString))
                .field(newFieldDefinition().name("Int").type(GraphQLInt))
                .build();
        var objectType2 = objectType.transform(builder -> builder
                    .name("NewObjectName")
                    .description("NewDescription")
                    .field(newFieldDefinition().name("AddedInt").type(GraphQLInt))
                    .field(newFieldDefinition().name("Int").type(GraphQLInt))
                    .field(newFieldDefinition().name("Str").type(GraphQLBoolean)));

        assertThat(objectType.getName()).isEqualTo("StartObjectType");
        assertThat(objectType.getDescription()).isEqualTo("StartingDescription");
        assertThat(objectType.getFieldDefinitions().size()).isEqualTo(2);
        assertThat(objectType.getFieldDefinition("Int").getType()).isEqualTo(GraphQLInt);
        assertThat(objectType.getFieldDefinition("Str").getType()).isEqualTo(GraphQLString);
        assertThat(objectType2.getName()).isEqualTo("NewObjectName");
        assertThat(objectType2.getDescription()).isEqualTo("NewDescription");
        assertThat(objectType2.getFieldDefinitions().size()).isEqualTo(3);
        assertThat(objectType2.getFieldDefinition("AddedInt").getType()).isEqualTo(GraphQLInt);
        assertThat(objectType2.getFieldDefinition("Int").getType()).isEqualTo(GraphQLInt);
        assertThat(objectType2.getFieldDefinition("Str").getType()).isEqualTo(GraphQLBoolean);
        assertThat(objectType.getField("Int").getType()).isEqualTo(GraphQLInt);
        assertThat(objectType.getField("Str").getType()).isEqualTo(GraphQLString);
        assertThat(objectType.getFields().size()).isEqualTo(2);
    }

    @Test
    @DisplayName("builder works as expected")
    public void case3265() {
        var coercing = GraphQLString.getCoercing();
        var startingScalar = GraphQLScalarType.newScalar()
                .name("S1")
                .description("S1_description")
                .coercing(coercing)
                .withDirective(mkDirective("directive1", Introspection.DirectiveLocation.SCALAR))
                .withDirective(mkDirective("directive2", Introspection.DirectiveLocation.SCALAR))
                .build();
        var transformedScalar = startingScalar.transform(builder -> builder.name("S2")
                    .description("S2_description")
                    .withDirective(mkDirective("directive3", Introspection.DirectiveLocation.SCALAR)));

        assertThat(startingScalar.getName()).isEqualTo("S1");
        assertThat(startingScalar.getDescription()).isEqualTo("S1_description");
        assertThat(startingScalar.getCoercing()).isEqualTo(coercing);
        assertThat(startingScalar.getDirectives().size()).isEqualTo(2);
        assertThat(startingScalar.getDirective("directive1")).isNotNull();
        assertThat(startingScalar.getDirective("directive2")).isNotNull();
        assertThat(transformedScalar.getName()).isEqualTo("S2");
        assertThat(transformedScalar.getDescription()).isEqualTo("S2_description");
        assertThat(startingScalar.getCoercing()).isEqualTo(coercing);
        assertThat(transformedScalar.getDirectives().size()).isEqualTo(3);
        assertThat(transformedScalar.getDirective("directive1")).isNotNull();
        assertThat(transformedScalar.getDirective("directive2")).isNotNull();
        assertThat(transformedScalar.getDirective("directive3")).isNotNull();
    }

    @Test
    @DisplayName("the same reference can be used multiple times without throwing exception")
    public void case3288() {
        GraphQLTypeReference ref = new GraphQLTypeReference("String");
        var inputObject = newInputObject()
                .name("ObjInput")
                .field(newInputObjectField()
                .name("value")
                .type(ref))
                .field(newInputObjectField()
                .name("value2")
                .type(ref))
                .build();
        GraphQLSchema schema = newSchema()
                .query(
                newObject()
                        .name("Query")
                        .field(newFieldDefinition()
                        .name("test")
                        .type(Scalars.GraphQLString)
                        .argument(newArgument()
                        .name("in")
                        .type(inputObject))
                )).build();

        assertThat(schema).isNotNull();
        GraphQLInputObjectType objInput = GraphQLInputObjectType.class.cast(schema.getType("ObjInput"));
        assertThat(objInput.getField("value").getType()).isNotSameAs(ref);
        assertThat(objInput.getField("value").getType()).isInstanceOf(GraphQLScalarType.class);
        assertThat(objInput.getField("value2").getType()).isNotSameAs(ref);
        assertThat(objInput.getField("value2").getType()).isInstanceOf(GraphQLScalarType.class);
    }

    @Test
    @DisplayName("no possible types in union fails")
    public void case3315() {

        RuntimeException failure = null;
        try {
            newUnionType()
                .name("TestUnionType")
                .build();
        } catch (RuntimeException exception) {
            failure = exception;
        }
        assertThat(failure).isInstanceOf(AssertException.class);
    }

    @Test
    @DisplayName("object transformation works as expected")
    public void case3316() {
        var objType1 = objectType("T1");
        var objType2 = objectType("T2");
        var objType3 = objectType("T3");
        var startingUnion = newUnionType().name("StartingType")
                .description("StartingDescription")
                .possibleType(objType1)
                .possibleType(objType2)
                .build();
        var transformedUnion = startingUnion.transform(builder -> builder
                    .name("NewName")
                    .description("NewDescription")
                    .clearPossibleTypes()
                    .possibleType(objType3));

        assertThat(startingUnion.getName()).isEqualTo("StartingType");
        assertThat(startingUnion.getDescription()).isEqualTo("StartingDescription");
        assertThat(startingUnion.getTypes().size()).isEqualTo(2);
        assertThat(startingUnion.isPossibleType(objType2)).isTrue();
        assertThat(startingUnion.isPossibleType(objType3)).isFalse();
        assertThat(transformedUnion.getName()).isEqualTo("NewName");
        assertThat(transformedUnion.getDescription()).isEqualTo("NewDescription");
        assertThat(transformedUnion.getTypes().size()).isEqualTo(1);
        assertThat(transformedUnion.isPossibleType(objType2)).isFalse();
        assertThat(transformedUnion.isPossibleType(objType3)).isTrue();
    }

    private static void assertDirectiveContainer(GraphQLDirectiveContainer container) {
        assertThat(container.hasDirective("d1")).isTrue();
        assertThat(container.hasAppliedDirective("d1")).isTrue();
        assertThat(container.hasAppliedDirective("dr")).isTrue();
        assertThat(container.hasAppliedDirective("non existent")).isFalse();
        assertThat(container.getDirectives().stream().map(GraphQLNamedSchemaElement::getName).toList()).isEqualTo(List.of("d1", "dr", "dr"));
        assertThat(container.getAppliedDirectives().stream().map(GraphQLNamedSchemaElement::getName).toList()).isEqualTo(List.of("d1", "dr", "dr"));
        assertThat(container.getAppliedDirective("d1").getName()).isEqualTo("d1");
        assertThat(container.getDirectivesByName().keySet()).isEqualTo(Set.copyOf(List.of("d1")));
        assertThat(container.getAllDirectivesByName().keySet()).isEqualTo(Set.copyOf(List.of("d1", "dr")));
        assertThat(container.getAllAppliedDirectivesByName().keySet()).isEqualTo(Set.copyOf(List.of("d1", "dr")));
        assertThat(container.getAllAppliedDirectivesByName().get("d1").size()).isEqualTo(1);
        assertThat(container.getAllAppliedDirectivesByName().get("dr").size()).isEqualTo(2);
        assertThat(container.getAppliedDirectives("d1").size()).isEqualTo(1);
        assertThat(container.getAppliedDirectives("dr").size()).isEqualTo(2);
        assertThat(container.getAppliedDirectives("dr").stream().map(directive -> printAst((Node<?>) directive.getArgument("arg").getArgumentValue().getValue())).toList()).isEqualTo(List.of("\"a1\"", "\"a2\""));
    }

    private static GraphQLDirective mkDirective(String name, DirectiveLocation location) {
        return GraphQLDirective.newDirective().name(name).validLocation(location).build();
    }

    private static GraphQLSchema schema(String sdl) {
        return new SchemaGenerator().makeExecutableSchema(new SchemaParser().parse(sdl), RuntimeWiring.MOCKED_WIRING);
    }

    private static GraphQLObjectType objectType(String name) {
        return newObject().name(name).field(builder -> builder.name("field").type(GraphQLString)).build();
    }

    private static @Nullable RuntimeException failureOf(Runnable action) {
        try {
            action.run();
            return null;
        } catch (RuntimeException failure) {
            return failure;
        }
    }
}
