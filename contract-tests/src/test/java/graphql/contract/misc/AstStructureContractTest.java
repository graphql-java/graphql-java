package graphql.contract.misc;

import graphql.Internal;
import graphql.contract.helper.AstTraversalVisitor;
import graphql.contract.helper.ContractFixture;
import graphql.language.Argument;
import graphql.language.AstPrinter;
import graphql.language.AstSorter;
import graphql.language.BooleanValue;
import graphql.language.Directive;
import graphql.language.Document;
import graphql.language.Field;
import graphql.language.FieldDefinition;
import graphql.language.FragmentSpread;
import graphql.language.Node;
import graphql.language.NodeChildrenContainer;
import graphql.language.NodeParentTree;
import graphql.language.NodeTraverser;
import graphql.language.ObjectTypeDefinition;
import graphql.language.OperationDefinition;
import graphql.language.SelectionSet;
import graphql.language.StringValue;
import graphql.language.TypeName;
import graphql.language.VariableDefinition;
import graphql.parser.Parser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@Internal
public class AstStructureContractTest {
    private static final ContractFixture DOCUMENTS = ContractFixture.read(
            "/graphql/contract/misc/ast-structure-documents.yaml");
    @ParameterizedTest(name = "{0}")
    @MethodSource("sortingCases")
    public void sortsExecutableDocuments(String label, ContractFixture fixture) {
        Document original = Parser.parse(fixture.text("query"));

        Document sorted = new AstSorter().sort(original);

        assertThat(AstPrinter.printAst(sorted)).isEqualTo(fixture.text("expected"));
    }

    private static Stream<Arguments> sortingCases() throws Exception {
        return ContractFixture.read("/graphql/contract/misc/ast-sorting.yaml").rows("cases")
                .map(row -> arguments("Spock " + row.text("id"), row));
    }

    @Test
    public void directiveArgumentLookupChoosesTheFirstDuplicate() {
        Argument firstDuplicate = Argument.newArgument("repeated", StringValue.of("r1")).build();
        Directive directive = Directive.newDirective().name("d1")
                .argument(Argument.newArgument("a1", StringValue.of("v1")).build())
                .argument(Argument.newArgument("a2", StringValue.of("v2")).build())
                .argument(firstDuplicate).argument(Argument.newArgument("repeated", StringValue.of("r2")).build()).build();

        assertThat(directive.getArguments()).hasSize(4);
        assertThat(directive.getArgument("missing")).isNull();
        assertThat(directive.getArgument("a1").getValue()).isInstanceOfSatisfying(StringValue.class,
                value -> assertThat(value.getValue()).isEqualTo("v1"));
        assertThat(directive.getArgument("repeated")).isSameAs(firstDuplicate);
        assertThat(directive.getArgumentsByName()).containsOnlyKeys("a1", "a2", "repeated")
                .containsEntry("a1", directive.getArgument("a1")).containsEntry("repeated", firstDuplicate);
    }

    @Test
    public void deepCopyRetainsExecutableAndTypeDefinitions() {
        Document document = Parser.parse(DOCUMENTS.text("deep-copy-retains-executable-and-type-definitions-schema"));

        Document copied = document.deepCopy();

        assertThat(copied).isNotSameAs(document);
        assertThat(AstPrinter.printAst(copied)).isEqualTo(AstPrinter.printAst(document));
    }

    @Test
    public void documentLooksUpItsFirstAndNamedOperations() {
        Document document = Parser.parse(DOCUMENTS.text("document-looks-up-its-first-and-named-operations-query"));

        assertThat(document.getFirstDefinitionOfType(OperationDefinition.class))
                .get().extracting(OperationDefinition::getName).isEqualTo("foo");
        assertThat(document.getOperationDefinition("bar")).get().extracting(OperationDefinition::getName).isEqualTo("bar");
        assertThat(document.getOperationDefinition("baz")).isEmpty();
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("parentTrees")
    public void parentTreeRetainsNodesAndUsesOnlyNamedNodesInItsPath(String label, List<Node<?>> nodes, List<String> path) {
        var tree = new NodeParentTree<>(new ArrayDeque<>(nodes));

        assertThat(tree.toList()).containsExactlyElementsOf(nodes);
        assertThat(tree.getNode()).isSameAs(nodes.get(0));
        assertThat(tree.getPath()).containsExactlyElementsOf(path);
        if (nodes.size() == 1) {
            assertThat(tree.getParentInfo()).isEmpty();
        } else {
            assertThat(tree.getParentInfo()).get().satisfies(parent ->
                    assertThat(parent.toList()).containsExactlyElementsOf(nodes.subList(1, nodes.size())));
        }
    }

    private static Stream<Arguments> parentTrees() {
        StringValue text = StringValue.of("123");
        Argument argument = Argument.newArgument("arg", text).build();
        FieldDefinition field = FieldDefinition.newFieldDefinition().name("field").type(TypeName.newTypeName("String").build()).build();
        ObjectTypeDefinition parent = ObjectTypeDefinition.newObjectTypeDefinition().name("object").build();
        return Stream.of(arguments("Spock 2134", List.of(argument, field, parent), List.of("arg", "field", "object")),
                arguments("Spock 2135", List.of(text, argument, field, parent), List.of("arg", "field", "object")),
                arguments("Spock 2136", List.of(argument), List.of("arg")));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("traversalOrders")
    public void traversalVisitsNodesInTheRequestedOrder(String label, String order, List<String> expected) {
        Field leaf = Field.newField("leaf").build();
        Field root = Field.newField("root").selectionSet(SelectionSet.newSelectionSet().selection(leaf).build()).build();
        NodeTraverser traverser = new NodeTraverser();
        List<String> visits = new ArrayList<>();
        var visitor = new AstTraversalVisitor((node, context) -> {
            String name = node instanceof Field field ? field.getName() : "selection";
            visits.add(context.getPhase() + " " + name);
        });

        switch (order) {
            case "depth" -> traverser.depthFirst(visitor, root);
            case "pre" -> traverser.preOrder(visitor, root);
            case "post" -> traverser.postOrder(visitor, root);
            default -> throw new IllegalArgumentException(order);
        }

        assertThat(visits).containsExactlyElementsOf(expected);
    }

    private static Stream<Arguments> traversalOrders() {
        List<String> entering = List.of("ENTER root", "ENTER selection", "ENTER leaf");
        List<String> leaving = List.of("LEAVE leaf", "LEAVE selection", "LEAVE root");
        return Stream.of(arguments("Spock 2138", "depth", Stream.concat(entering.stream(), leaving.stream()).toList()),
                arguments("Spock 2140", "pre", entering), arguments("Spock 2141", "post", leaving));
    }

    @Test
    public void traversalReturnsTheAccumulatedValue() {
        Field root = Field.newField("root").build();
        var visitor = new AstTraversalVisitor((node, context) -> context.setAccumulate("RESULT"));

        Object accumulated = new NodeTraverser().depthFirst(visitor, root);

        assertThat(accumulated).isEqualTo("RESULT");
    }

    @Test
    public void traversalPassesRootVariablesToTheField() {
        Field root = Field.newField("root").build();
        NodeTraverser traverser = new NodeTraverser(Map.of(String.class, "string", Integer.class, 1), Node::getChildren);
        List<Object> variables = new ArrayList<>();
        var visitor = new AstTraversalVisitor((node, context) -> {
            variables.add(context.getParentContext().getVar(String.class));
            variables.add(context.getParentContext().getVar(Integer.class));
        });

        traverser.depthFirst(visitor, root);

        assertThat(variables).containsExactly("string", 1, "string", 1);
    }

    @Test
    public void traversalUsesTheConfiguredChildFunction() {
        Field root = Field.newField("root").build();
        Field child = Field.newField("synthetic").build();
        NodeTraverser traverser = new NodeTraverser(Map.of(), node -> node == root ? List.of(child) : List.of());
        List<Node<?>> visited = new ArrayList<>();

        traverser.depthFirst(new AstTraversalVisitor((node, context) -> visited.add(node)), root);

        assertThat(visited).containsExactly(root, child, child, root);
    }

    @Test
    public void oneVisitReturnsTheNodeAccumulatedByTheVisitor() {
        Field root = Field.newField("dummy").build();

        Object result = NodeTraverser.oneVisitWithResult(root, new AstTraversalVisitor((node, context) -> context.setAccumulate(node)));

        assertThat(result).isSameAs(root);
    }

    @Test
    public void fragmentSpreadWithNewChildrenReplacesDirectives() {
        Directive replacement = directive("include", true);
        FragmentSpread spread = FragmentSpread.newFragmentSpread("Fields").directive(directive("skip", false)).build();
        NodeChildrenContainer children = NodeChildrenContainer.newNodeChildrenContainer()
                .children(FragmentSpread.CHILD_DIRECTIVES, List.of(replacement)).build();

        FragmentSpread changed = spread.withNewChildren(children);

        assertThat(changed.getName()).isEqualTo("Fields");
        assertThat(changed.getDirectives()).containsExactly(replacement);
        assertThat(changed.hasDirective("include")).isTrue();
        assertThat(changed.getDirectives("include")).containsExactly(replacement);
        assertThat(changed.getDirectivesByName()).containsOnlyKeys("include");
    }

    @Test
    public void variableDefinitionWithNewChildrenReplacesTypeDefaultAndDirectives() {
        Directive replacement = directive("include", true);
        VariableDefinition variable = VariableDefinition.newVariableDefinition("value",
                TypeName.newTypeName("String").build(), StringValue.of("old")).directive(directive("skip", false)).build();
        NodeChildrenContainer children = NodeChildrenContainer.newNodeChildrenContainer()
                .child(VariableDefinition.CHILD_TYPE, TypeName.newTypeName("ID").build())
                .child(VariableDefinition.CHILD_DEFAULT_VALUE, StringValue.of("new"))
                .children(VariableDefinition.CHILD_DIRECTIVES, List.of(replacement)).build();

        VariableDefinition changed = variable.withNewChildren(children);

        assertThat(changed.getName()).isEqualTo("value");
        assertThat(AstPrinter.printAst(changed.getType())).isEqualTo("ID");
        assertThat(AstPrinter.printAst(changed.getDefaultValue())).isEqualTo("\"new\"");
        assertThat(changed.getDirectives()).containsExactly(replacement);
        assertThat(changed.hasDirective("include")).isTrue();
        assertThat(changed.getDirectives("include")).containsExactly(replacement);
        assertThat(changed.getDirectivesByName()).containsOnlyKeys("include");
    }

    private static Directive directive(String name, boolean value) {
        return Directive.newDirective().name(name).argument(Argument.newArgument("if", BooleanValue.of(value)).build()).build();
    }
}
