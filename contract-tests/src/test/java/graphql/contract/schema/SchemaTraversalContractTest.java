package graphql.contract.schema;

import graphql.Internal;
import graphql.Scalars;
import graphql.contract.helper.ContractFixture;
import graphql.contract.helper.SchemaTraversalRecorder;
import graphql.introspection.Introspection.DirectiveLocation;
import graphql.schema.GraphQLAppliedDirective;
import graphql.schema.GraphQLDirective;
import graphql.schema.GraphQLEnumType;
import graphql.schema.GraphQLEnumValueDefinition;
import graphql.schema.GraphQLFieldDefinition;
import graphql.schema.GraphQLInputObjectField;
import graphql.schema.GraphQLInputObjectType;
import graphql.schema.GraphQLInterfaceType;
import graphql.schema.GraphQLList;
import graphql.schema.GraphQLNonNull;
import graphql.schema.GraphQLObjectType;
import graphql.schema.GraphQLScalarType;
import graphql.schema.GraphQLUnionType;
import graphql.schema.SchemaTraverser;
import graphql.schema.idl.RuntimeWiring;
import graphql.schema.idl.SchemaGenerator;
import graphql.schema.idl.SchemaParser;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static graphql.schema.GraphQLArgument.newArgument;
import static graphql.schema.GraphqlTypeComparatorRegistry.BY_NAME_REGISTRY;
import static org.assertj.core.api.Assertions.assertThat;

@Internal
public class SchemaTraversalContractTest {
    private static final ContractFixture DOCUMENTS = ContractFixture.read(
            "/graphql/contract/schema/schema-traversal-documents.yaml");
    private static GraphQLDirective mkDirective(String name, DirectiveLocation location) {
        return GraphQLDirective.newDirective().name(name).validLocation(location).build();
    }

    @Test
    @DisplayName("reachable scalar type")
    public void case3444() {
        var visitor = new SchemaTraversalRecorder();
        new SchemaTraverser().depthFirst(visitor, Scalars.GraphQLString);

        assertThat(visitor.getVisits()).containsExactly(
                "scalar: String", "fallback: String");
    }

    @Test
    @DisplayName("reachable string argument type")
    public void case3445() {
        var visitor = new SchemaTraversalRecorder();

        new SchemaTraverser().depthFirst(visitor, newArgument()
                .name("Test")
                .type(Scalars.GraphQLString)
                .build());

        assertThat(visitor.getVisits()).containsExactly(
                "argument: Test", "fallback: Test", "scalar: String", "fallback: String");
    }

    @Test
    @DisplayName("reachable number argument type")
    public void case3446() {
        var visitor = new SchemaTraversalRecorder();
        new SchemaTraverser().depthFirst(visitor, newArgument()
                .name("Test")
                .type(Scalars.GraphQLInt)
                .build());

        assertThat(visitor.getVisits()).containsExactly(
                "argument: Test", "fallback: Test", "scalar: Int", "fallback: Int");
    }

    @Test
    @DisplayName("reachable enum type")
    public void case3447() {
        var visitor = new SchemaTraversalRecorder();
        new SchemaTraverser().depthFirst(visitor, GraphQLEnumType
                .newEnum()
                .name("foo")
                .value("bar")
                .value(GraphQLEnumValueDefinition.newEnumValueDefinition().name("abc").value(123).build())
                .comparatorRegistry(BY_NAME_REGISTRY)
                .build());

        assertThat(visitor.getVisits()).containsExactly(
                "enum: foo", "fallback: foo", "enum value: abc", "fallback: abc",
                "enum value: bar", "fallback: bar");
    }

    @Test
    @DisplayName("reachable field definition type")
    public void case3448() {
        var visitor = new SchemaTraversalRecorder();
        new SchemaTraverser().depthFirst(visitor, GraphQLFieldDefinition.newFieldDefinition()
                .name("foo")
                .type(Scalars.GraphQLString)
                .build());

        assertThat(visitor.getVisits()).containsExactly(
                "field: foo", "fallback: foo", "scalar: String", "fallback: String");
    }

    @Test
    @DisplayName("reachable input object field type")
    public void case3449() {
        var visitor = new SchemaTraversalRecorder();
        new SchemaTraverser().depthFirst(visitor, GraphQLInputObjectField.newInputObjectField()
                .name("bar")
                .type(Scalars.GraphQLString)
                .build());

        assertThat(visitor.getVisits()).containsExactly(
                "input object field: bar", "fallback: bar", "scalar: String", "fallback: String");
    }

    @Test
    @DisplayName("reachable input object type")
    public void case3450() {
        var visitor = new SchemaTraversalRecorder();
        new SchemaTraverser().depthFirst(visitor, GraphQLInputObjectType.newInputObject()
                .name("foo")
                .field(GraphQLInputObjectField.newInputObjectField()
                        .name("bar")
                        .type(Scalars.GraphQLString)
                        .build())
                .build());

        assertThat(visitor.getVisits()).containsExactly(
                "input object: foo", "fallback: foo", "input object field: bar", "fallback: bar",
                "scalar: String", "fallback: String");
    }

    @Test
    @DisplayName("reachable interface type")
    public void case3451() {
        var visitor = new SchemaTraversalRecorder();
        new SchemaTraverser().depthFirst(visitor, GraphQLInterfaceType.newInterface()
                .name("foo")
                .field(GraphQLFieldDefinition.newFieldDefinition()
                        .name("bar")
                        .type(Scalars.GraphQLString)
                        .build())
                .build());

        assertThat(visitor.getVisits()).containsExactly(
                "interface: foo", "fallback: foo", "field: bar", "fallback: bar",
                "scalar: String", "fallback: String");
    }

    @Test
    @DisplayName("reachable list type")
    public void case3452() {
        var visitor = new SchemaTraversalRecorder();
        new SchemaTraverser().depthFirst(visitor, GraphQLList.list(Scalars.GraphQLString));

        assertThat(visitor.getVisits()).containsExactly(
                "list: String", "fallback: [String]", "scalar: String", "fallback: String");
    }

    @Test
    @DisplayName("reachable nonNull type")
    public void case3453() {
        var visitor = new SchemaTraversalRecorder();
        new SchemaTraverser().depthFirst(visitor, GraphQLNonNull.nonNull(Scalars.GraphQLString));

        assertThat(visitor.getVisits()).containsExactly(
                "nonNull: String", "fallback: String!", "scalar: String", "fallback: String");
    }

    @Test
    @DisplayName("reachable object type")
    public void case3454() {
        var visitor = new SchemaTraversalRecorder();
        new SchemaTraverser().depthFirst(visitor, GraphQLObjectType.newObject()
                .name("myObject")
                .field(GraphQLFieldDefinition.newFieldDefinition()
                        .name("foo")
                        .type(Scalars.GraphQLString)
                        .build())
                .withInterface(GraphQLInterfaceType.newInterface()
                        .name("bar")
                        .build())
                .build());

        assertThat(visitor.getVisits()).containsExactly(
                "object: myObject", "fallback: myObject", "field: foo", "fallback: foo",
                "scalar: String", "fallback: String", "interface: bar", "fallback: bar");
    }

    @Test
    @DisplayName("reachable scalar directive")
    public void case3457() {
        var visitor = new SchemaTraversalRecorder();
        var scalarType = GraphQLScalarType.newScalar()
                .name("foo")
                .coercing(Scalars.GraphQLString.getCoercing())
                .withDirective(mkDirective("bar", DirectiveLocation.SCALAR))
                .withAppliedDirective(GraphQLAppliedDirective.newDirective()
                        .name("barApplied"))
                .build();
        new SchemaTraverser().depthFirst(visitor, scalarType);

        assertThat(visitor.getVisits()).containsExactly(
                "scalar: foo", "fallback: foo", "directive: bar", "fallback: bar",
                "appliedDirective: barApplied", "fallback: barApplied");
    }

    @Test
    @DisplayName("reachable object directive")
    public void case3458() {
        var visitor = new SchemaTraversalRecorder();
        var objectType = GraphQLObjectType.newObject()
                .name("foo")
                .withDirective(mkDirective("bar", DirectiveLocation.OBJECT))
                .withAppliedDirective(GraphQLAppliedDirective.newDirective()
                        .name("barApplied"))
                .build();
        new SchemaTraverser().depthFirst(visitor, objectType);

        assertThat(visitor.getVisits()).containsExactly(
                "object: foo", "fallback: foo", "directive: bar", "fallback: bar",
                "appliedDirective: barApplied", "fallback: barApplied");
    }

    @Test
    @DisplayName("reachable field definition directive")
    public void case3459() {
        var visitor = new SchemaTraversalRecorder();
        var fieldDefinition = GraphQLFieldDefinition.newFieldDefinition()
                .name("foo")
                .type(Scalars.GraphQLString)
                .withDirective(mkDirective("bar", DirectiveLocation.FIELD_DEFINITION))
                .withAppliedDirective(GraphQLAppliedDirective.newDirective()
                        .name("barApplied"))
                .build();
        new SchemaTraverser().depthFirst(visitor, fieldDefinition);

        assertThat(visitor.getVisits()).containsExactly(
                "field: foo", "fallback: foo", "scalar: String", "fallback: String",
                "directive: bar", "fallback: bar", "appliedDirective: barApplied", "fallback: barApplied");
    }

    @Test
    @DisplayName("reachable argument directive")
    public void case3460() {
        var visitor = new SchemaTraversalRecorder();
        var argument = newArgument()
                .name("foo")
                .type(Scalars.GraphQLString)
                .withDirective(mkDirective("bar", DirectiveLocation.ARGUMENT_DEFINITION))
                .withAppliedDirective(GraphQLAppliedDirective.newDirective()
                        .name("barApplied"))
                .build();
        new SchemaTraverser().depthFirst(visitor, argument);

        assertThat(visitor.getVisits()).containsExactly(
                "argument: foo", "fallback: foo", "scalar: String", "fallback: String",
                "directive: bar", "fallback: bar", "appliedDirective: barApplied", "fallback: barApplied");
    }

    @Test
    @DisplayName("reachable interface directive")
    public void case3461() {
        var visitor = new SchemaTraversalRecorder();
        var interfaceType = GraphQLInterfaceType.newInterface()
                .name("foo")
                .withDirective(mkDirective("bar", DirectiveLocation.INTERFACE))
                .withAppliedDirective(GraphQLAppliedDirective.newDirective()
                        .name("barApplied"))
                .build();
        new SchemaTraverser().depthFirst(visitor, interfaceType);

        assertThat(visitor.getVisits()).containsExactly(
                "interface: foo", "fallback: foo", "directive: bar", "fallback: bar",
                "appliedDirective: barApplied", "fallback: barApplied");
    }

    @Test
    @DisplayName("reachable union directive")
    public void case3462() {
        var visitor = new SchemaTraversalRecorder();
        var unionType = GraphQLUnionType.newUnionType()
                .name("foo")
                .possibleType(GraphQLObjectType.newObject().name("dummy").build())
                .withDirective(mkDirective("bar", DirectiveLocation.UNION))
                .build();
        new SchemaTraverser().depthFirst(visitor, unionType);

        assertThat(visitor.getVisits()).containsExactly(
                "union: foo", "fallback: foo", "object: dummy", "fallback: dummy",
                "directive: bar", "fallback: bar");
    }

    @Test
    @DisplayName("reachable enum directive")
    public void case3463() {
        var visitor = new SchemaTraversalRecorder();
        var enumType = GraphQLEnumType.newEnum()
                .name("foo")
                .value("dummy")
                .withDirective(mkDirective("bar", DirectiveLocation.ENUM))
                .build();
        new SchemaTraverser().depthFirst(visitor, enumType);

        assertThat(visitor.getVisits()).containsExactly(
                "enum: foo", "fallback: foo", "enum value: dummy", "fallback: dummy",
                "directive: bar", "fallback: bar");
    }

    @Test
    @DisplayName("reachable enum value directive")
    public void case3464() {
        var visitor = new SchemaTraversalRecorder();
        var enumValue = GraphQLEnumValueDefinition.newEnumValueDefinition()
                .name("foo")
                .withDirective(mkDirective("bar", DirectiveLocation.ENUM_VALUE))
                .build();
        new SchemaTraverser().depthFirst(visitor, enumValue);

        assertThat(visitor.getVisits()).containsExactly(
                "enum value: foo", "fallback: foo", "directive: bar", "fallback: bar");
    }

    @Test
    @DisplayName("reachable input object directive")
    public void case3465() {
        var visitor = new SchemaTraversalRecorder();
        var inputObjectType = GraphQLInputObjectType.newInputObject()
                .name("foo")
                .withDirective(mkDirective("bar", DirectiveLocation.INPUT_OBJECT))
                .build();
        new SchemaTraverser().depthFirst(visitor, inputObjectType);

        assertThat(visitor.getVisits()).containsExactly(
                "input object: foo", "fallback: foo", "directive: bar", "fallback: bar");
    }

    @Test
    @DisplayName("reachable input field definition directive")
    public void case3466() {
        var visitor = new SchemaTraversalRecorder();
        var inputField = GraphQLInputObjectField.newInputObjectField()
                .name("foo")
                .type(Scalars.GraphQLString)
                .withDirective(mkDirective("bar", DirectiveLocation.INPUT_FIELD_DEFINITION))
                .build();
        new SchemaTraverser().depthFirst(visitor, inputField);

        assertThat(visitor.getVisits()).containsExactly(
                "input object field: foo", "fallback: foo", "scalar: String", "fallback: String",
                "directive: bar", "fallback: bar");
    }

    @Test
    @DisplayName("can quit the schema traverser")
    public void case3468() {
        var schema = new SchemaGenerator().makeExecutableSchema(new SchemaParser().parse(DOCUMENTS.text("case3468-schema")), RuntimeWiring.MOCKED_WIRING);
        var visitor = new SchemaTraversalRecorder("fQuit");
        new SchemaTraverser().depthFirstFullSchema(visitor, schema);


        assertThat(visitor.getVisits()).containsExactly(
                "object: Query", "fallback: Query", "field: f", "fallback: f",
                "object: ObjType", "fallback: ObjType", "field: fQuit", "fallback: fQuit");
    }
}
