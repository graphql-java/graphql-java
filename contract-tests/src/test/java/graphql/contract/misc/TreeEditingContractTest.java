package graphql.contract.misc;

import graphql.AssertException;
import graphql.Internal;
import graphql.language.Field;
import graphql.language.Node;
import graphql.language.NodeParentTree;
import graphql.language.SelectionSet;
import graphql.util.Breadcrumb;
import graphql.util.DefaultTraverserContext;
import graphql.util.NodeLocation;
import graphql.util.NodeZipper;
import graphql.util.TreeTransformerUtil;
import org.junit.jupiter.api.Test;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;

import static graphql.language.AstNodeAdapter.AST_NODE_ADAPTER;
import static graphql.util.NodeZipper.ModificationType.DELETE;
import static graphql.util.NodeZipper.ModificationType.INSERT_BEFORE;
import static graphql.util.TraversalControl.CONTINUE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

@Internal
public class TreeEditingContractTest {
    @Test
    public void modifiesAChildWhileReusingUntouchedNodes() {
        var sibling = field("sibling");
        var leaf = field("leaf");
        var secondChild = field("oldChild", leaf);
        var firstBranch = field("firstBranch", sibling, secondChild);
        var secondBranch = field("secondBranch", field("anotherLeaf"), field("lastLeaf"));
        SelectionSet root = selections(firstBranch, secondBranch);
        List<Breadcrumb<Node>> breadcrumbs = List.of(
                new Breadcrumb<>(firstBranch.getSelectionSet(), new NodeLocation("selections", 1)),
                new Breadcrumb<>(firstBranch, new NodeLocation("selectionSet", 0)),
                new Breadcrumb<>(root, new NodeLocation("selections", 0)));
        var zipper = new NodeZipper<Node>(secondChild, breadcrumbs, AST_NODE_ADAPTER);

        var updatedRoot = (SelectionSet) zipper.modifyNode(node -> ((Field) node).transform(builder -> builder.name("newChild"))).toRoot();
        var updatedFirstBranch = (Field) updatedRoot.getSelections().get(0);
        var updatedChild = (Field) updatedFirstBranch.getSelectionSet().getSelections().get(1);

        assertThat(updatedRoot).isNotSameAs(root);
        assertThat(updatedFirstBranch).isNotSameAs(firstBranch);
        assertThat(updatedChild).isNotSameAs(secondChild).extracting(Field::getName).isEqualTo("newChild");
        assertThat(updatedChild.getSelectionSet().getSelections()).containsExactly(leaf);
        assertThat(updatedFirstBranch.getSelectionSet().getSelections().get(0)).isSameAs(sibling);
        assertThat(updatedRoot.getSelections().get(1)).isSameAs(secondBranch);
    }

    @Test
    public void rejectsMissingParentsForANodeParentTree() {
        assertThat(catchThrowable(() -> new NodeParentTree<>(new ArrayDeque<Field>()))).isInstanceOf(AssertException.class);
        assertThat(catchThrowable(() -> new NodeParentTree<Field>(null))).isInstanceOf(AssertException.class);
    }

    @Test
    public void recordsNodeDeletionInTheSharedQueue() {
        Field field = field("remove");
        var changes = new ArrayDeque<NodeZipper<Node>>();
        var context = context(field, changes);

        var control = TreeTransformerUtil.deleteNode(context);

        assertThat(control).isEqualTo(CONTINUE);
        assertThat(context.isDeleted()).isTrue();
        assertThat(changes).singleElement().satisfies(change -> {
            assertThat(change.getCurNode()).isSameAs(field);
            assertThat(change.getModificationType()).isEqualTo(DELETE);
        });
    }

    @Test
    public void recordsAnInsertionBeforeTheCurrentNode() {
        var toInsert = field("inserted");
        var changes = new ArrayDeque<NodeZipper<Node>>();
        var context = context(field("current"), changes);

        var control = TreeTransformerUtil.insertBefore(context, toInsert);

        assertThat(control).isEqualTo(CONTINUE);
        assertThat(changes).singleElement().satisfies(change -> {
            assertThat(change.getCurNode()).isSameAs(toInsert);
            assertThat(change.getModificationType()).isEqualTo(INSERT_BEFORE);
        });
    }

    private static DefaultTraverserContext<Node> context(Node field, ArrayDeque<NodeZipper<Node>> changes) {
        var context = new DefaultTraverserContext<Node>(field, null, new HashSet<>(), new HashMap<>(), changes, null, false);
        context.setVar(NodeZipper.class, new NodeZipper<>(field, List.of(), AST_NODE_ADAPTER));
        return context;
    }

    private static Field field(String name, Field... children) {
        var builder = Field.newField(name);
        if (children.length > 0) {
            builder.selectionSet(selections(children));
        }
        return builder.build();
    }

    private static SelectionSet selections(Field... children) {
        return SelectionSet.newSelectionSet(List.of(children)).build();
    }
}
