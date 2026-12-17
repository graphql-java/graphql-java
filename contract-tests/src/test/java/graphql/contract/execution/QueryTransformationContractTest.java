package graphql.contract.execution;

import graphql.ExecutionInput;
import graphql.Internal;
import graphql.analysis.QueryTransformer;
import graphql.analysis.QueryTraversalOptions;
import graphql.analysis.QueryTraverser;
import graphql.analysis.QueryVisitor;
import graphql.analysis.QueryVisitorFieldEnvironment;
import graphql.contract.helper.ContractFixture;
import graphql.contract.helper.ContractSchema;
import graphql.contract.helper.ExecutionContextCapture;
import graphql.contract.helper.OperationQueryVisitor;
import graphql.execution.ExecutionContext;
import graphql.language.AstPrinter;
import graphql.language.Field;
import graphql.language.Node;
import graphql.language.TypeName;
import graphql.schema.GraphQLCompositeType;
import graphql.schema.GraphQLNamedType;
import graphql.schema.idl.RuntimeWiring;
import graphql.util.TraversalControl;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.stream.Stream;

import static graphql.util.TraversalControl.CONTINUE;
import static graphql.util.TreeTransformerUtil.changeNode;
import static graphql.util.TreeTransformerUtil.deleteNode;
import static graphql.util.TreeTransformerUtil.insertAfter;
import static org.assertj.core.api.Assertions.assertThat;

@Internal
public class QueryTransformationContractTest {
    private static final ContractFixture DOCUMENTS = ContractFixture.read(
            "/graphql/contract/execution/query-transformation-documents.yaml");
    private static final String NESTED_SCHEMA = DOCUMENTS.text("nested-schema");
    private static final String NESTED = DOCUMENTS.text("nested");
    private static final String WITH_FRAGMENT = DOCUMENTS.text("with-fragment");
    private static final String INTERFACE_SCHEMA = DOCUMENTS.text("interface-schema");
    private static final String INTERFACE_INPUT = DOCUMENTS.text("interface-input");
    private static final String UNION_SCHEMA = DOCUMENTS.text("union-schema");
    private static final String UNION_INPUT = DOCUMENTS.text("union-input");

    @ParameterizedTest(name = "{0}")
    @MethodSource("fieldEdits")
    public void editsQueryFieldsUsingTheSchemaType(String scenario, String query,
                                                   Function<QueryVisitorFieldEnvironment, TraversalControl> edit,
                                                   String expected) {
        AtomicReference<Node<?>> rewritten = new AtomicReference<>();
        var visitor = new OperationQueryVisitor(env -> fieldType(env).equals("MidA") ? edit.apply(env) : CONTINUE);
        var inspection = new ExecutionContextCapture(context -> rewritten.set(
                transform(context, context.getDocument(), context.getGraphQLSchema().getQueryType(), visitor)));
        var graphQL = ContractSchema.graphQLBuilder(NESTED_SCHEMA, RuntimeWiring.MOCKED_WIRING).instrumentation(inspection).build();

        var result = graphQL.execute(query);

        assertThat(result.getErrors()).isEmpty();
        assertThat(AstPrinter.printAstCompact(rewritten.get())).isEqualTo(expected);
    }

    private static Stream<Arguments> fieldEdits() {
        Function<QueryVisitorFieldEnvironment, TraversalControl> rename = env -> renameField(env, env.getField().getName() + "-modified");
        Function<QueryVisitorFieldEnvironment, TraversalControl> delete = env -> deleteNode(env.getTraverserContext());
        Function<QueryVisitorFieldEnvironment, TraversalControl> insert = env -> insertAfter(env.getTraverserContext(), Field.newField("addedField").build());
        return Stream.of(
                Arguments.of("rename both MidA fields", NESTED, rename,
                        DOCUMENTS.text("field-edits-query")),
                Arguments.of("delete both MidA fields", NESTED, delete, DOCUMENTS.text("field-edits-query-2")),
                Arguments.of("insert a MidA sibling", DOCUMENTS.text("field-edits-query-3"), insert,
                        DOCUMENTS.text("field-edits-query-4")));
    }

    @Test
    public void deletingTheTransformationRootReturnsNull() {
        AtomicReference<Node<?>> rewritten = new AtomicReference<>(Field.newField("unvisited").build());
        var visitor = new OperationQueryVisitor(env -> deleteNode(env.getTraverserContext()));
        var inspection = new ExecutionContextCapture(context -> rewritten.set(
                transform(context, rootField(context), context.getGraphQLSchema().getQueryType(), visitor)));
        var graphQL = ContractSchema.graphQLBuilder(DOCUMENTS.text("deleting-the-transformation-root-returns-null-schema"), RuntimeWiring.MOCKED_WIRING).instrumentation(inspection).build();

        var result = graphQL.execute(DOCUMENTS.text("deleting-the-transformation-root-returns-null-query"));

        assertThat(result.getErrors()).isEmpty();
        assertThat(rewritten.get()).isNull();
    }

    @Test
    public void canRemoveAFragmentSpreadAndAnInlineFragmentFromTheDocument() {
        String query = DOCUMENTS.text("can-remove-a-fragment-spread-and-an-inline-fragment-from-the-document-query");
        AtomicReference<Node<?>> rewritten = new AtomicReference<>();
        var visitor = new OperationQueryVisitor(env -> CONTINUE,
                env -> deleteNode(env.getTraverserContext()),
                env -> {
                    if (env.getFragmentDefinition().getName().equals("frag")) {
                        deleteNode(env.getTraverserContext());
                    }
                }, env -> { });
        var inspection = new ExecutionContextCapture(context -> rewritten.set(
                transform(context, context.getDocument(), context.getGraphQLSchema().getQueryType(), visitor)));
        var graphQL = ContractSchema.graphQLBuilder(NESTED_SCHEMA, RuntimeWiring.MOCKED_WIRING).instrumentation(inspection).build();

        var result = graphQL.execute(query);

        assertThat(result.getErrors()).isEmpty();
        assertThat(AstPrinter.printAstCompact(rewritten.get())).isEqualTo(
                DOCUMENTS.text("can-remove-a-fragment-spread-and-an-inline-fragment-from-the-document-query-2"));
    }

    @Test
    public void operationRootTraversalDoesNotVisitNamedFragmentContents() {
        List<String> visits = new ArrayList<>();
        var visitor = new OperationQueryVisitor(env -> {
            visits.add(env.getField().getName() + ":" + fieldType(env) + ":" + ((GraphQLNamedType) env.getParentType()).getName());
            return CONTINUE;
        }, env -> visits.add("inline"), env -> visits.add(env.getFragmentSpread().getName()), env -> visits.add("definition"));
        var inspection = new ExecutionContextCapture(context ->
                transform(context, context.getOperationDefinition(), context.getGraphQLSchema().getQueryType(), visitor));
        var graphQL = ContractSchema.graphQLBuilder(NESTED_SCHEMA, RuntimeWiring.MOCKED_WIRING).instrumentation(inspection).build();

        var result = graphQL.execute(WITH_FRAGMENT);

        assertThat(result.getErrors()).isEmpty();
        assertThat(visits).containsExactly("root:Root:Query", "frag");
    }

    @Test
    public void canChangeTheFragmentDefinitionWhenItIsTheTransformationRoot() {
        AtomicReference<Node<?>> rewritten = new AtomicReference<>();
        var visitor = new OperationQueryVisitor(QueryTransformationContractTest::replaceFragmentChildren,
                env -> { }, env -> { }, env -> changeNode(env.getTraverserContext(), env.getFragmentDefinition().transform(builder ->
                builder.name("newFragName").typeCondition(TypeName.newTypeName("newTypeName").build()))));
        var inspection = new ExecutionContextCapture(context -> rewritten.set(
                transform(context, context.getFragmentsByName().get("frag"), context.getGraphQLSchema().getQueryType(), visitor)));
        var graphQL = ContractSchema.graphQLBuilder(NESTED_SCHEMA, RuntimeWiring.MOCKED_WIRING).instrumentation(inspection).build();

        var result = graphQL.execute(WITH_FRAGMENT);

        assertThat(result.getErrors()).isEmpty();
        assertThat(AstPrinter.printAstCompact(rewritten.get())).isEqualTo(
                DOCUMENTS.text("can-change-the-fragment-definition-when-it-is-the-transformation-root-query"));
    }

    private static TraversalControl replaceFragmentChildren(QueryVisitorFieldEnvironment env) {
        if (env.getField().getName().equals("leafA")) {
            deleteNode(env.getTraverserContext());
        }
        if (fieldType(env).equals("String")) {
            insertAfter(env.getTraverserContext(), Field.newField("newChild1").build());
            insertAfter(env.getTraverserContext(), Field.newField("newChild2").build());
        }
        return CONTINUE;
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("abstractTypeEdits")
    public void transformsSubtreesWithAnAbstractParentType(String scenario, String sdl, String query, String parent,
                                                           boolean selectionSet, String oldName, String newName, String expected) {
        AtomicReference<Node<?>> rewritten = new AtomicReference<>();
        var visitor = new OperationQueryVisitor(env -> env.getField().getName().equals(oldName) ? renameField(env, newName) : CONTINUE);
        var inspection = new ExecutionContextCapture(context -> {
            var selections = rootField(context).getSelectionSet();
            var subtree = selectionSet ? selections : selections.getSelections().get(0);
            var parentType = (GraphQLCompositeType) context.getGraphQLSchema().getType(parent);
            rewritten.set(transform(context, subtree, parentType, visitor));
        });
        var graphQL = ContractSchema.graphQLBuilder(sdl, RuntimeWiring.MOCKED_WIRING).instrumentation(inspection).build();

        var result = graphQL.execute(query);

        assertThat(result.getErrors()).isEmpty();
        assertThat(AstPrinter.printAstCompact(rewritten.get())).isEqualTo(expected);
    }

    private static Stream<Arguments> abstractTypeEdits() {
        return Stream.of(
                Arguments.of("interface field", INTERFACE_SCHEMA, INTERFACE_INPUT, "SomeInterface", false, "field1", "field1X", "field1X"),
                Arguments.of("interface selection set", INTERFACE_SCHEMA, INTERFACE_INPUT, "SomeInterface", true, "field1", "field1X", DOCUMENTS.text("abstract-type-edits-query")),
                Arguments.of("union selection set", UNION_SCHEMA, UNION_INPUT, "SomeUnion", true, "a", "aX", DOCUMENTS.text("abstract-type-edits-query-2")));
    }

    @Test
    public void recognizesTheTypenameIntrospectionFieldOnAUnion() {
        List<Boolean> visited = new ArrayList<>();
        var visitor = new OperationQueryVisitor(env -> {
            visited.add(env.isTypeNameIntrospectionField());
            return CONTINUE;
        });
        var inspection = new ExecutionContextCapture(context -> {
            var typeNameField = rootField(context).getSelectionSet().getSelections().get(0);
            transform(context, typeNameField, (GraphQLCompositeType) context.getGraphQLSchema().getType("SomeUnion"), visitor);
        });
        var graphQL = ContractSchema.graphQLBuilder(UNION_SCHEMA, RuntimeWiring.MOCKED_WIRING).instrumentation(inspection).build();

        var result = graphQL.execute(UNION_INPUT);

        assertThat(result.getErrors()).isEmpty();
        assertThat(visited).containsExactly(true);
    }

    @Test
    public void fieldArgumentCoercionCanBeDisabledInTraversalOfAnExecutingMutation() {
        String sdl = DOCUMENTS.text("field-argument-coercion-can-be-disabled-in-traversal-of-an-executing-mutation-schema");
        List<Map<String, Object>> seen = new ArrayList<>();
        var visitor = new OperationQueryVisitor(env -> {
            seen.add(env.getArguments());
            return CONTINUE;
        });
        var inspection = new ExecutionContextCapture(context -> {
            traverseMutation(context, visitor, QueryTraversalOptions.defaultOptions());
            traverseMutation(context, visitor, QueryTraversalOptions.defaultOptions().coerceFieldArguments(false));
        });
        var graphQL = ContractSchema.graphQLBuilder(sdl, RuntimeWiring.MOCKED_WIRING).instrumentation(inspection).build();
        var input = ExecutionInput.newExecutionInput(DOCUMENTS.text("field-argument-coercion-can-be-disabled-in-traversal-of-an-executing-mutation-query"))
                .variables(Map.of("test", Map.of("x", "X"))).build();

        var result = graphQL.execute(input);

        assertThat(result.getErrors()).isEmpty();
        assertThat(seen).containsExactly(Map.of("input", Map.of("x", "X")), Map.of());
    }

    private static void traverseMutation(ExecutionContext context, QueryVisitor visitor, QueryTraversalOptions options) {
        QueryTraverser.newQueryTraverser().schema(context.getGraphQLSchema()).document(context.getDocument())
                .operationName(context.getOperationDefinition().getName()).coercedVariables(context.getCoercedVariables())
                .options(options).build().visitPreOrder(visitor);
    }

    private static @Nullable Node<?> transform(ExecutionContext context, Node<?> subtree, GraphQLCompositeType parent, QueryVisitor visitor) {
        return QueryTransformer.newQueryTransformer().schema(context.getGraphQLSchema()).fragmentsByName(context.getFragmentsByName())
                .root(subtree).rootParentType(parent).variables(context.getCoercedVariables().toMap()).build().transform(visitor);
    }

    private static Field rootField(ExecutionContext context) {
        return (Field) context.getOperationDefinition().getSelectionSet().getSelections().get(0);
    }

    private static String fieldType(QueryVisitorFieldEnvironment env) {
        return ((GraphQLNamedType) env.getFieldDefinition().getType()).getName();
    }

    private static TraversalControl renameField(QueryVisitorFieldEnvironment env, String name) {
        return changeNode(env.getTraverserContext(), env.getField().transform(builder -> builder.name(name)));
    }
}
