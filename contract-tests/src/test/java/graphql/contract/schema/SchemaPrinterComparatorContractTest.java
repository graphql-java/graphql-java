package graphql.contract.schema;

import graphql.Internal;
import graphql.contract.helper.ContractFixture;
import graphql.schema.DefaultGraphqlTypeComparatorRegistry;
import graphql.schema.GraphQLAppliedDirective;
import graphql.schema.GraphQLAppliedDirectiveArgument;
import graphql.schema.GraphQLArgument;
import graphql.schema.GraphQLEnumType;
import graphql.schema.GraphQLEnumValueDefinition;
import graphql.schema.GraphQLFieldDefinition;
import graphql.schema.GraphQLInputObjectField;
import graphql.schema.GraphQLInputObjectType;
import graphql.schema.GraphQLInterfaceType;
import graphql.schema.GraphQLNamedSchemaElement;
import graphql.schema.GraphQLObjectType;
import graphql.schema.GraphQLOutputType;
import graphql.schema.GraphQLScalarType;
import graphql.schema.GraphQLSchemaElement;
import graphql.schema.GraphQLType;
import graphql.schema.GraphQLUnionType;
import graphql.schema.GraphqlTypeComparatorEnvironment;
import graphql.schema.idl.SchemaPrinter;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.math.BigInteger;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

import static graphql.Scalars.GraphQLInt;
import static graphql.Scalars.GraphQLString;
import static graphql.schema.DefaultGraphqlTypeComparatorRegistry.DEFAULT_COMPARATOR;
import static graphql.schema.DefaultGraphqlTypeComparatorRegistry.newComparators;
import static graphql.schema.GraphQLNonNull.nonNull;
import static org.assertj.core.api.Assertions.assertThat;

@Internal
public class SchemaPrinterComparatorContractTest {
    private static final List<String> ELEMENT_NAMES = List.of("a", "bb");
    private static final Comparator<GraphQLSchemaElement> LONGEST_NAME_FIRST = Comparator.comparingInt(
            (GraphQLSchemaElement element) -> ((GraphQLNamedSchemaElement) element).getName().length()).reversed();

    @ParameterizedTest(name = "{0}")
    @MethodSource("cases")
    public void printsInConfiguredOrder(String label, ContractFixture row) {
        int id = row.integer("id");
        var options = SchemaPrinter.Options.defaultOptions().includeScalarTypes(true).setComparators(comparators(id));
        SchemaPrinter printer = new SchemaPrinter(options);

        row.rows("expectations").forEach(expected -> assertThat(
                print(printer, expected.text("kind"), id)).isEqualTo(expected.text("output")));
    }

    @Test
    public void findsRegisteredComparator() {
        var environment = GraphqlTypeComparatorEnvironment.newEnvironment().elementType(GraphQLFieldDefinition.class).build();
        var registry = newComparators().addComparator(environment, GraphQLType.class, LONGEST_NAME_FIRST).build();

        assertThat(registry.getComparator(environment)).isSameAs(LONGEST_NAME_FIRST);
    }

    @Test
    public void usesDefaultComparatorForUnknownEnvironment() {
        var environment = GraphqlTypeComparatorEnvironment.newEnvironment().elementType(GraphQLFieldDefinition.class).build();

        assertThat(newComparators().build().getComparator(environment)).isSameAs(DEFAULT_COMPARATOR);
    }

    @Test
    public void sortsWrappedSchemaTypesByTheirNames() {
        var a = nonNull(scalar("a").build());
        var b = nonNull(scalar("b").build());

        assertThat(Stream.of(b, a).sorted(DEFAULT_COMPARATOR).toList()).containsExactly(a, b);
    }

    public static Stream<Arguments> cases() throws Exception {
        return ContractFixture.read("/graphql/contract/schema/schema-printer-comparator-cases.yaml").rows("cases")
                .map(row -> Arguments.of("Spock " + row.text("id"), row));
    }

    private static String print(SchemaPrinter printer, String kind, int id) {
        return switch (kind) {
            case "scalar" -> printer.print(scalar("TestScalar").withAppliedDirectives(directives(true)).build());
            case "noValue" -> printer.print(scalar("TestScalar").withAppliedDirectives(directives(false)).build());
            case "enum" -> printer.print(enumType());
            case "union" -> printer.print(unionType());
            case "interface", "interfaceType" -> printer.print(interfaceType(id == 3411 ? "TestInterfaceType" : "TypeA"));
            case "object", "objectType" -> printer.print(objectType(id == 3411 ? "TestObjectType" : "TypeA"));
            case "inputObject", "inputObjectType" -> printer.print(inputType(id == 3411 ? "TestInputObjectType" : "TypeA"));
            case "argsString" -> printer.print(GraphQLObjectType.newObject().name("Fixture").field(
                    GraphQLFieldDefinition.newFieldDefinition().name("field").type(GraphQLInt).arguments(arguments())).build());
            case "directivesString" -> printer.directivesString(id == 3394 ? null : GraphQLFieldDefinition.class, field("field"));
            default -> throw new IllegalArgumentException("Unknown schema element " + kind);
        };
    }

    private static GraphQLScalarType.Builder scalar(String name) {
        return GraphQLScalarType.newScalar().name(name).description(name).coercing(GraphQLString.getCoercing());
    }

    private static GraphQLEnumType enumType() {
        return GraphQLEnumType.newEnum().name("TestEnum").withAppliedDirectives(directives(true))
                .value(enumValue("a", 0)).value(enumValue("bb", 1)).build();
    }

    private static GraphQLEnumValueDefinition enumValue(String name, int value) {
        return GraphQLEnumValueDefinition.newEnumValueDefinition().name(name).value(value)
                .withAppliedDirectives(directives(true)).build();
    }

    private static GraphQLUnionType unionType() {
        return GraphQLUnionType.newUnionType().name("TestUnion").withAppliedDirectives(directives(true))
                .possibleType(GraphQLObjectType.newObject().name("a").build())
                .possibleType(GraphQLObjectType.newObject().name("bb").build()).build();
    }

    private static GraphQLInterfaceType interfaceType(String name) {
        return GraphQLInterfaceType.newInterface().name(name).withAppliedDirectives(directives(true))
                .field(field("a")).field(field("bb")).build();
    }

    private static GraphQLObjectType objectType(String name) {
        return GraphQLObjectType.newObject().name(name).withAppliedDirectives(directives(true))
                .withInterfaces(GraphQLInterfaceType.newInterface().name("a").build(),
                        GraphQLInterfaceType.newInterface().name("bb").build())
                .field(field("a")).field(field("bb")).build();
    }

    private static GraphQLInputObjectType inputType(String name) {
        return GraphQLInputObjectType.newInputObject().name(name).withAppliedDirectives(directives(true))
                .field(inputField("a")).field(inputField("bb")).build();
    }

    private static GraphQLInputObjectField inputField(String name) {
        return GraphQLInputObjectField.newInputObjectField().name(name).type(GraphQLString)
                .withAppliedDirectives(directives(true)).build();
    }

    private static GraphQLFieldDefinition field(String name) {
        return GraphQLFieldDefinition.newFieldDefinition().name(name).type(GraphQLString).arguments(arguments())
                .withAppliedDirectives(directives(true)).build();
    }

    private static List<GraphQLArgument> arguments() {
        return ELEMENT_NAMES.stream().map(name -> GraphQLArgument.newArgument().name(name).type(GraphQLInt).build()).toList();
    }

    private static GraphQLAppliedDirective[] directives(boolean withValues) {
        return ELEMENT_NAMES.stream().map(name -> directive(name, withValues)).toArray(GraphQLAppliedDirective[]::new);
    }

    private static GraphQLAppliedDirective directive(String name, boolean withValues) {
        var builder = GraphQLAppliedDirective.newDirective().name(name);
        ELEMENT_NAMES.forEach(argument -> builder.argument(directiveArgument(argument, withValues)));
        return builder.build();
    }

    private static GraphQLAppliedDirectiveArgument directiveArgument(String name, boolean withValue) {
        var builder = GraphQLAppliedDirectiveArgument.newArgument().name(name).type(GraphQLInt);
        if (withValue) {
            builder.valueProgrammatic(BigInteger.ZERO);
        }
        return builder.build();
    }

    private static DefaultGraphqlTypeComparatorRegistry comparators(int id) {
        return switch (id) {
            case 3395 -> newComparators()
                    .addComparator(environment -> environment.parentType(GraphQLScalarType.class).elementType(GraphQLAppliedDirective.class),
                            GraphQLType.class, LONGEST_NAME_FIRST)
                    .addComparator(environment -> environment.parentType(GraphQLAppliedDirective.class).elementType(GraphQLAppliedDirectiveArgument.class),
                            GraphQLType.class, LONGEST_NAME_FIRST)
                    .build();
            case 3396 -> newComparators()
                    .addComparator(environment -> environment.elementType(GraphQLAppliedDirective.class),
                            GraphQLType.class, LONGEST_NAME_FIRST)
                    .addComparator(environment -> environment.elementType(GraphQLAppliedDirectiveArgument.class),
                            GraphQLType.class, LONGEST_NAME_FIRST)
                    .build();
            case 3397 -> newComparators()
                    .addComparator(environment -> environment.parentType(GraphQLEnumType.class).elementType(GraphQLAppliedDirective.class),
                            GraphQLType.class, LONGEST_NAME_FIRST)
                    .addComparator(environment -> environment.parentType(GraphQLEnumType.class).elementType(GraphQLEnumValueDefinition.class),
                            GraphQLType.class, LONGEST_NAME_FIRST)
                    .addComparator(environment -> environment.parentType(GraphQLEnumValueDefinition.class).elementType(GraphQLAppliedDirective.class),
                            GraphQLType.class, LONGEST_NAME_FIRST)
                    .addComparator(environment -> environment.parentType(GraphQLAppliedDirective.class).elementType(GraphQLAppliedDirectiveArgument.class),
                            GraphQLType.class, LONGEST_NAME_FIRST)
                    .build();
            case 3398 -> newComparators()
                    .addComparator(environment -> environment.elementType(GraphQLAppliedDirective.class),
                            GraphQLType.class, LONGEST_NAME_FIRST)
                    .addComparator(environment -> environment.elementType(GraphQLEnumValueDefinition.class),
                            GraphQLType.class, LONGEST_NAME_FIRST)
                    .addComparator(environment -> environment.elementType(GraphQLAppliedDirectiveArgument.class),
                            GraphQLType.class, LONGEST_NAME_FIRST)
                    .build();
            case 3399 -> newComparators()
                    .addComparator(environment -> environment.parentType(GraphQLUnionType.class).elementType(GraphQLAppliedDirective.class),
                            GraphQLType.class, LONGEST_NAME_FIRST)
                    .addComparator(environment -> environment.parentType(GraphQLUnionType.class).elementType(GraphQLOutputType.class),
                            GraphQLType.class, LONGEST_NAME_FIRST)
                    .addComparator(environment -> environment.parentType(GraphQLAppliedDirective.class).elementType(GraphQLAppliedDirectiveArgument.class),
                            GraphQLType.class, LONGEST_NAME_FIRST)
                    .build();
            case 3400 -> newComparators()
                    .addComparator(environment -> environment.elementType(GraphQLAppliedDirective.class),
                            GraphQLType.class, LONGEST_NAME_FIRST)
                    .addComparator(environment -> environment.elementType(GraphQLOutputType.class),
                            GraphQLType.class, LONGEST_NAME_FIRST)
                    .addComparator(environment -> environment.elementType(GraphQLAppliedDirectiveArgument.class),
                            GraphQLType.class, LONGEST_NAME_FIRST)
                    .build();
            case 3401 -> newComparators()
                    .addComparator(environment -> environment.parentType(GraphQLInterfaceType.class).elementType(GraphQLAppliedDirective.class),
                            GraphQLType.class, LONGEST_NAME_FIRST)
                    .addComparator(environment -> environment.parentType(GraphQLInterfaceType.class).elementType(GraphQLFieldDefinition.class),
                            GraphQLType.class, LONGEST_NAME_FIRST)
                    .addComparator(environment -> environment.parentType(GraphQLFieldDefinition.class).elementType(GraphQLArgument.class),
                            GraphQLType.class, LONGEST_NAME_FIRST)
                    .addComparator(environment -> environment.parentType(GraphQLFieldDefinition.class).elementType(GraphQLAppliedDirective.class),
                            GraphQLType.class, LONGEST_NAME_FIRST)
                    .addComparator(environment -> environment.parentType(GraphQLAppliedDirective.class).elementType(GraphQLAppliedDirectiveArgument.class),
                            GraphQLType.class, LONGEST_NAME_FIRST)
                    .build();
            case 3402 -> newComparators()
                    .addComparator(environment -> environment.elementType(GraphQLAppliedDirective.class),
                            GraphQLType.class, LONGEST_NAME_FIRST)
                    .addComparator(environment -> environment.elementType(GraphQLFieldDefinition.class),
                            GraphQLType.class, LONGEST_NAME_FIRST)
                    .addComparator(environment -> environment.elementType(GraphQLArgument.class),
                            GraphQLType.class, LONGEST_NAME_FIRST)
                    .addComparator(environment -> environment.elementType(GraphQLAppliedDirectiveArgument.class),
                            GraphQLType.class, LONGEST_NAME_FIRST)
                    .build();
            case 3403 -> newComparators()
                    .addComparator(environment -> environment.parentType(GraphQLObjectType.class).elementType(GraphQLAppliedDirective.class),
                            GraphQLType.class, LONGEST_NAME_FIRST)
                    .addComparator(environment -> environment.parentType(GraphQLObjectType.class).elementType(GraphQLOutputType.class),
                            GraphQLType.class, LONGEST_NAME_FIRST)
                    .addComparator(environment -> environment.parentType(GraphQLObjectType.class).elementType(GraphQLFieldDefinition.class),
                            GraphQLType.class, LONGEST_NAME_FIRST)
                    .addComparator(environment -> environment.parentType(GraphQLFieldDefinition.class).elementType(GraphQLArgument.class),
                            GraphQLType.class, LONGEST_NAME_FIRST)
                    .addComparator(environment -> environment.parentType(GraphQLFieldDefinition.class).elementType(GraphQLAppliedDirective.class),
                            GraphQLType.class, LONGEST_NAME_FIRST)
                    .addComparator(environment -> environment.parentType(GraphQLAppliedDirective.class).elementType(GraphQLAppliedDirectiveArgument.class),
                            GraphQLType.class, LONGEST_NAME_FIRST)
                    .build();
            case 3404 -> newComparators()
                    .addComparator(environment -> environment.elementType(GraphQLAppliedDirective.class),
                            GraphQLType.class, LONGEST_NAME_FIRST)
                    .addComparator(environment -> environment.elementType(GraphQLOutputType.class),
                            GraphQLType.class, LONGEST_NAME_FIRST)
                    .addComparator(environment -> environment.elementType(GraphQLFieldDefinition.class),
                            GraphQLType.class, LONGEST_NAME_FIRST)
                    .addComparator(environment -> environment.elementType(GraphQLArgument.class),
                            GraphQLType.class, LONGEST_NAME_FIRST)
                    .addComparator(environment -> environment.elementType(GraphQLAppliedDirectiveArgument.class),
                            GraphQLType.class, LONGEST_NAME_FIRST)
                    .build();
            case 3405 -> newComparators()
                    .addComparator(environment -> environment.parentType(GraphQLInputObjectType.class).elementType(GraphQLAppliedDirective.class),
                            GraphQLType.class, LONGEST_NAME_FIRST)
                    .addComparator(environment -> environment.parentType(GraphQLInputObjectType.class).elementType(GraphQLInputObjectField.class),
                            GraphQLType.class, LONGEST_NAME_FIRST)
                    .addComparator(environment -> environment.parentType(GraphQLInputObjectField.class).elementType(GraphQLAppliedDirective.class),
                            GraphQLType.class, LONGEST_NAME_FIRST)
                    .addComparator(environment -> environment.parentType(GraphQLAppliedDirective.class).elementType(GraphQLAppliedDirectiveArgument.class),
                            GraphQLType.class, LONGEST_NAME_FIRST)
                    .build();
            case 3406 -> newComparators()
                    .addComparator(environment -> environment.elementType(GraphQLAppliedDirective.class),
                            GraphQLType.class, LONGEST_NAME_FIRST)
                    .addComparator(environment -> environment.elementType(GraphQLInputObjectField.class),
                            GraphQLType.class, LONGEST_NAME_FIRST)
                    .addComparator(environment -> environment.elementType(GraphQLAppliedDirectiveArgument.class),
                            GraphQLType.class, LONGEST_NAME_FIRST)
                    .build();
            case 3407 -> newComparators()
                    .addComparator(environment -> environment.parentType(GraphQLFieldDefinition.class).elementType(GraphQLArgument.class),
                            GraphQLType.class, LONGEST_NAME_FIRST)
                    .build();
            case 3408 -> newComparators()
                    .addComparator(environment -> environment.elementType(GraphQLArgument.class),
                            GraphQLType.class, LONGEST_NAME_FIRST)
                    .build();
            case 3409 -> newComparators()
                    .addComparator(environment -> environment.parentType(GraphQLFieldDefinition.class).elementType(GraphQLAppliedDirective.class),
                            GraphQLType.class, LONGEST_NAME_FIRST)
                    .addComparator(environment -> environment.parentType(GraphQLAppliedDirective.class).elementType(GraphQLAppliedDirectiveArgument.class),
                            GraphQLType.class, LONGEST_NAME_FIRST)
                    .build();
            case 3410 -> newComparators()
                    .addComparator(environment -> environment.elementType(GraphQLAppliedDirective.class),
                            GraphQLType.class, LONGEST_NAME_FIRST)
                    .addComparator(environment -> environment.parentType(GraphQLAppliedDirective.class).elementType(GraphQLAppliedDirectiveArgument.class),
                            GraphQLType.class, LONGEST_NAME_FIRST)
                    .build();
            case 3411 -> newComparators()
                    .addComparator(environment -> environment.elementType(GraphQLFieldDefinition.class),
                            GraphQLType.class, LONGEST_NAME_FIRST)
                    .addComparator(environment -> environment.elementType(GraphQLInputObjectField.class),
                            GraphQLType.class, LONGEST_NAME_FIRST)
                    .addComparator(environment -> environment.elementType(GraphQLEnumValueDefinition.class),
                            GraphQLType.class, LONGEST_NAME_FIRST)
                    .addComparator(environment -> environment.elementType(GraphQLOutputType.class),
                            GraphQLType.class, LONGEST_NAME_FIRST)
                    .addComparator(environment -> environment.elementType(GraphQLAppliedDirective.class),
                            GraphQLType.class, LONGEST_NAME_FIRST)
                    .addComparator(environment -> environment.elementType(GraphQLAppliedDirectiveArgument.class),
                            GraphQLType.class, LONGEST_NAME_FIRST)
                    .addComparator(environment -> environment.elementType(GraphQLArgument.class),
                            GraphQLType.class, LONGEST_NAME_FIRST)
                    .build();
            default -> newComparators().build();
        };
    }
}
