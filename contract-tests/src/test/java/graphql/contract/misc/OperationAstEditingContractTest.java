package graphql.contract.misc;

import graphql.Internal;
import graphql.contract.helper.AstEditingVisitor;
import graphql.contract.helper.ContractFixture;
import graphql.language.Argument;
import graphql.language.AstTransformer;
import graphql.language.Directive;
import graphql.language.Document;
import graphql.language.Field;
import graphql.language.IntValue;
import graphql.language.Node;
import graphql.language.OperationDefinition;
import graphql.language.Selection;
import graphql.language.SelectionSet;
import graphql.parser.Parser;
import graphql.util.Breadcrumb;
import graphql.util.NodeLocation;
import graphql.util.NodeMultiZipper;
import graphql.util.NodeZipper;
import graphql.util.TraverserContext;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.stream.Stream;

import static graphql.language.AstNodeAdapter.AST_NODE_ADAPTER;
import static graphql.language.AstPrinter.printAstCompact;
import static graphql.util.TreeTransformerUtil.changeNode;
import static graphql.util.TreeTransformerUtil.deleteNode;
import static graphql.util.TreeTransformerUtil.insertAfter;
import static graphql.util.TreeTransformerUtil.insertBefore;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@Internal
public class OperationAstEditingContractTest {
    private static final ContractFixture DOCUMENTS = ContractFixture.read(
            "/graphql/contract/misc/operation-ast-editing-documents.yaml");
    private static final String SUBTREE = DOCUMENTS.text("subtree");
    private static final String DIRECTIVES_AND_ARGUMENTS = DOCUMENTS.text("directives-and-arguments");

    @ParameterizedTest(name = "{0}")
    @MethodSource("transformationCases")
    public void editsNodesAndKeepsTheExpectedSiblingOrder(String label, String source, String expected,
                                                         BiConsumer<Node<?>, TraverserContext<Node>> edits) {
        Document original = Parser.parse(source);
        AstEditingVisitor visitor = new AstEditingVisitor(edits);

        Node<?> transformed = new AstTransformer().transform(original, visitor, Map.of(String.class, "toDelete"));

        if (expected == null) {
            assertThat(transformed).isNull();
        } else if (expected.isEmpty()) {
            assertThat(transformed).isSameAs(original);
        } else {
            assertThat(printAstCompact(transformed)).isEqualTo(expected);
        }
    }

    private static Stream<Arguments> transformationCases() {
        return Stream.concat(Stream.concat(fieldEdits(), selectionEdits()), mixedEdits());
    }

    private static Stream<Arguments> fieldEdits() {
        return Stream.of(
                edit(2101, DOCUMENTS.text("field-edits-query"),
                        DOCUMENTS.text("field-edits-query-2"),
                        (node, context) -> {
                            if (node instanceof Field field && field.getName().startsWith("mid")) {
                                rename(field, context, field.getName() + "-modified");
                            }
                        }),
                edit(2102, DOCUMENTS.text("field-edits-query-3"), "", (node, context) -> { }),
                edit(2103, DOCUMENTS.text("field-edits-query-3"), DOCUMENTS.text("field-edits-query-4"), fieldEdit("foo", (field, context) -> rename(field, context, "foo2"))),
                edit(2104, DOCUMENTS.text("field-edits-query-3"), DOCUMENTS.text("field-edits-query-5"), fieldEdit("foo", (field, context) -> changeNode(context,
                        field.transform(builder -> builder.name("foo2").selectionSet(selection("a", "b")))))),
                edit(2107, SUBTREE, DOCUMENTS.text("field-edits-query-6"), fieldEdit("toDelete", (field, context) -> deleteNode(context))),
                edit(2108, SUBTREE, DOCUMENTS.text("field-edits-query-6"), (node, context) -> {
                    if (node instanceof Field field && field.getName().equals(context.getVarFromParents(String.class))) {
                        deleteNode(context);
                    }
                }),
                edit(2110, DOCUMENTS.text("field-edits-query-3"), DOCUMENTS.text("field-edits-query-7"), fieldEdit("foo", (field, context) -> insertAfter(context, new Field("foo2")))),
                edit(2111, DOCUMENTS.text("field-edits-query-3"), DOCUMENTS.text("field-edits-query-8"), fieldEdit("foo", (field, context) -> insertBefore(context, new Field("foo2")))),
                edit(2112, DOCUMENTS.text("field-edits-query-3"), DOCUMENTS.text("field-edits-query-9"), fieldEdit("foo", (field, context) -> {
                    insertBefore(context, new Field("foo2"));
                    insertAfter(context, new Field("foo3"));
                })),
                edit(2113, SUBTREE, DOCUMENTS.text("field-edits-query-10"),
                        fieldEdit("toDelete", (field, context) -> deleteNode(context))
                                .andThen(fieldEdit("a", (field, context) -> insertAfter(context, new Field("newOne"))))),
                edit(2114, SUBTREE, DOCUMENTS.text("field-edits-query-11"),
                        fieldEdit("toDelete", (field, context) -> deleteNode(context))
                                .andThen(fieldEdit("a", (field, context) -> rename(field, context, "a-changed")))),
                edit(2119, DOCUMENTS.text("field-edits-query-12"), DOCUMENTS.text("field-edits-query-13"),
                        fieldEdit("first", (field, context) -> rename(field, context, "first-changed"))
                                .andThen(fieldEdit("second", (field, context) -> {
                                    insertAfter(context, new Field("after-second-1"));
                                    insertAfter(context, new Field("after-second-2"));
                                    rename(field, context, "second-changed");
                                }))),
                edit(2120, DOCUMENTS.text("field-edits-query-14"), DOCUMENTS.text("field-edits-query-15"),
                        fieldEdit("field", (field, context) -> {
                            insertBefore(context, new Field("before-1"));
                            rename(field, context, "changed");
                            insertAfter(context, new Field("after-1"));
                            insertAfter(context, new Field("after-2"));
                            rename(field, context, "changed");
                            insertBefore(context, new Field("before-2"));
                            insertAfter(context, new Field("after-3"));
                        })),
                edit(2121, DOCUMENTS.text("field-edits-query-14"), DOCUMENTS.text("field-edits-query-16"), fieldEdit("field", (field, context) -> {
                    rename(field, context, "change1");
                    rename(field, context, "change2");
                    rename(field, context, "change3");
                })));
    }

    private static Stream<Arguments> selectionEdits() {
        return Stream.of(
                edit(2105, DOCUMENTS.text("selection-edits-query"), DOCUMENTS.text("selection-edits-query-2"),
                        (node, context) -> {
                            if (node instanceof SelectionSet set) {
                                List<Selection> sorted = new ArrayList<>(set.getSelections());
                                sorted.sort(Comparator.comparing(field -> ((Field) field).getName()));
                                changeNode(context, set.transform(builder -> builder.selections(sorted)));
                            }
                        }),
                edit(2106, SUBTREE, DOCUMENTS.text("field-edits-query-6"), (node, context) -> {
                    if (node instanceof SelectionSet set && context.getParentContext().thisNode() instanceof Field parent
                            && parent.getName().equals("root")) {
                        changeNode(context, set.transform(builder -> builder.selections(List.of(set.getSelections().get(0)))));
                    }
                }),
                edit(2109, DOCUMENTS.text("selection-edits-query-3"), DOCUMENTS.text("selection-edits-query-4"),
                        fieldEdit("x1", (field, context) -> deleteNode(context))
                                .andThen(fieldEdit("x2", (field, context) -> deleteNode(context)))
                                .andThen(fieldEdit("a", (field, context) -> rename(field, context, "aChanged")))
                                .andThen(fieldEdit("root", (field, context) -> {
                                    SelectionSet newSet = field.getSelectionSet().transform(builder -> builder.selection(new Field("new")));
                                    changeNode(context, field.transform(builder -> builder.selectionSet(newSet)));
                                }))),
                edit(2115, DOCUMENTS.text("selection-edits-query-5"), DOCUMENTS.text("selection-edits-query-6"), (node, context) -> {
                    if (node instanceof Document document) {
                        changeNode(context, document.transform(builder -> builder.definitions(document.getDefinitions().subList(1, 2))));
                    }
                }),
                edit(2122, DOCUMENTS.text("field-edits-query-14"), null, (node, context) -> {
                    if (node instanceof Document) {
                        deleteNode(context);
                    }
                }));
    }

    private static Stream<Arguments> mixedEdits() {
        return Stream.of(
                edit(2116, DIRECTIVES_AND_ARGUMENTS, DOCUMENTS.text("mixed-edits-query"),
                        (node, context) -> editArgumentsAndDirectives(node, context)),
                edit(2117, DOCUMENTS.text("mixed-edits-query-2"), DOCUMENTS.text("mixed-edits-query-3"), (node, context) -> {
                    if (node instanceof Directive directive && directive.getName().equals("directive1")) {
                        insertAfter(context, new Directive("after"));
                        insertBefore(context, new Directive("before"));
                    }
                }),
                edit(2118, DIRECTIVES_AND_ARGUMENTS, DOCUMENTS.text("mixed-edits-query-4"),
                        (node, context) -> mixArgumentAndDirectiveEdits(node, context)));
    }

    private static void editArgumentsAndDirectives(Node<?> node, TraverserContext<Node> context) {
        if (node instanceof Directive directive) {
            if (directive.getName().equals("directive1")) {
                insertAfter(context, new Directive("after1Directive"));
                return;
            }
            deleteNode(context);
            insertAfter(context, new Directive("newDirective2"));
        } else if (node instanceof Argument argument) {
            if (argument.getName().equals("arg1")) {
                deleteNode(context);
                insertAfter(context, new Argument("newArg1", IntValue.of(10)));
                return;
            }
            insertAfter(context, new Argument("arg3", IntValue.of(10)));
        }
    }

    private static void mixArgumentAndDirectiveEdits(Node<?> node, TraverserContext<Node> context) {
        if (node instanceof Directive directive) {
            editDirectiveOrder(directive, context);
        } else if (node instanceof Argument argument) {
            editArgumentOrder(argument, context);
        }
    }

    private static void editDirectiveOrder(Directive directive, TraverserContext<Node> context) {
        if (directive.getName().equals("directive1")) {
            insertAfter(context, new Directive("d4"));
            insertBefore(context, new Directive("d5"));
            return;
        }
        insertBefore(context, new Directive("d1"));
        insertBefore(context, new Directive("d2"));
        deleteNode(context);
        insertAfter(context, new Directive("d3"));
    }

    private static void editArgumentOrder(Argument argument, TraverserContext<Node> context) {
        if (argument.getName().equals("arg1")) {
            insertAfter(context, new Argument("a1", IntValue.of(10)));
            return;
        }
        deleteNode(context);
        insertAfter(context, new Argument("a2", IntValue.of(10)));
        insertAfter(context, new Argument("a3", IntValue.of(10)));
        insertBefore(context, new Argument("a4", IntValue.of(10)));
    }

    private static Arguments edit(int id, String source, String expected, BiConsumer<Node<?>, TraverserContext<Node>> edits) {
        return arguments("Spock " + id, source, expected, edits);
    }

    private static BiConsumer<Node<?>, TraverserContext<Node>> fieldEdit(
            String name, BiConsumer<Field, TraverserContext<Node>> edits) {
        return (node, context) -> {
            if (node instanceof Field field && field.getName().equals(name)) {
                edits.accept(field, context);
            }
        };
    }

    private static void rename(Field field, TraverserContext<Node> context, String name) {
        changeNode(context, field.transform(builder -> builder.name(name)));
    }

    private static SelectionSet selection(String first, String second) {
        return SelectionSet.newSelectionSet().selection(new Field(first)).selection(new Field(second)).build();
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(ints = {1, 2})
    public void rebuildsTheRootAfterEditingWithOneOrTwoZippers(int count) {
        Document document = Parser.parse(DOCUMENTS.text("rebuilds-the-root-after-editing-with-one-or-two-zippers-query"));
        OperationDefinition operation = document.getDefinitionsOfType(OperationDefinition.class).get(0);
        Field root = operation.getSelectionSet().getSelectionsOfType(Field.class).get(0);
        List<Field> fields = root.getSelectionSet().getSelectionsOfType(Field.class);
        List<NodeZipper<Node>> changes = new ArrayList<>();
        for (int index = 0; index < count; index++) {
            changes.add(zipper(document, operation, root, fields.get(index), index));
        }

        Node<?> reassembled = new NodeMultiZipper<Node>(document, changes, AST_NODE_ADAPTER).toRootNode();

        String expected = count == 1
                ? DOCUMENTS.text("rebuilds-the-root-after-editing-with-one-or-two-zippers-query-2")
                : DOCUMENTS.text("rebuilds-the-root-after-editing-with-one-or-two-zippers-query-3");
        assertThat(printAstCompact(reassembled)).isEqualTo(expected);
    }

    private static NodeZipper<Node> zipper(Document document, OperationDefinition operation, Field root, Field field, int index) {
        List<Breadcrumb<Node>> parents = List.of(
                new Breadcrumb<>(root.getSelectionSet(), new NodeLocation(SelectionSet.CHILD_SELECTIONS, index)),
                new Breadcrumb<>(root, new NodeLocation(Field.CHILD_SELECTION_SET, 0)),
                new Breadcrumb<>(operation.getSelectionSet(), new NodeLocation(SelectionSet.CHILD_SELECTIONS, 0)),
                new Breadcrumb<>(operation, new NodeLocation(OperationDefinition.CHILD_SELECTION_SET, 0)),
                new Breadcrumb<>(document, new NodeLocation(Document.CHILD_DEFINITIONS, 0)));
        return new NodeZipper<Node>(field, parents, AST_NODE_ADAPTER)
                .withNewNode(field.transform(builder -> builder.name(field.getName() + "-changed")));
    }
}
