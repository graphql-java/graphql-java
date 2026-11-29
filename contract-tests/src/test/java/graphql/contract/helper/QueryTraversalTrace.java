package graphql.contract.helper;

import graphql.Internal;
import graphql.analysis.QueryVisitorFieldArgumentEnvironment;
import graphql.analysis.QueryVisitorFieldArgumentValueEnvironment;
import graphql.analysis.QueryVisitorFieldEnvironment;
import graphql.analysis.QueryVisitorFragmentDefinitionEnvironment;
import graphql.analysis.QueryVisitorFragmentSpreadEnvironment;
import graphql.analysis.QueryVisitorInlineFragmentEnvironment;
import graphql.analysis.QueryVisitorStub;
import graphql.language.Node;
import graphql.schema.GraphQLTypeUtil;
import graphql.util.TraversalControl;

import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;
import java.util.stream.Collectors;

import static graphql.language.AstPrinter.printAstCompact;

@Internal
public final class QueryTraversalTrace extends QueryVisitorStub {
    private final List<String> events = new ArrayList<>();
    private final boolean accumulate;

    public QueryTraversalTrace(boolean accumulate) {
        this.accumulate = accumulate;
    }

    @Override
    public void visitField(QueryVisitorFieldEnvironment environment) {
        var parent = environment.getParentEnvironment();
        var context = environment.getTraverserContext();
        if (accumulate) {
            context.setAccumulate("RESULT");
        }
        events.add(String.join("|",
                "field",
                environment.getField().getResultKey(),
                GraphQLTypeUtil.simplePrint(environment.getFieldDefinition().getType()),
                GraphQLTypeUtil.simplePrint(environment.getParentType()),
                parent == null ? "" : parent.getField().getResultKey(),
                printNode(environment.getSelectionSetContainer()),
                stableValue(environment.getArguments()).toString(),
                context.getPhase().name(),
                context.getParentNodes().stream().map(QueryTraversalTrace::printNode).collect(Collectors.joining("~")),
                fieldContainer(environment)));
    }

    private static String fieldContainer(QueryVisitorFieldEnvironment environment) {
        if (!environment.isTypeNameIntrospectionField()) {
            return environment.getFieldsContainer().getName();
        }
        try {
            environment.getFieldsContainer();
            throw new IllegalArgumentException("Expected __typename to have no fields container");
        } catch (IllegalStateException expected) {
            return "typename";
        }
    }

    @Override
    public void visitInlineFragment(QueryVisitorInlineFragmentEnvironment environment) {
        events.add("inline|" + printNode(environment.getInlineFragment()));
    }

    @Override
    public void visitFragmentSpread(QueryVisitorFragmentSpreadEnvironment environment) {
        events.add("spread|" + printNode(environment.getFragmentSpread()));
    }

    @Override
    public void visitFragmentDefinition(QueryVisitorFragmentDefinitionEnvironment environment) {
        events.add("fragment|" + printNode(environment.getFragmentDefinition()));
    }

    @Override
    public TraversalControl visitArgument(QueryVisitorFieldArgumentEnvironment environment) {
        events.add(String.join("|", "argument", environment.getFieldDefinition().getName(), environment.getArgument().getName(),
                GraphQLTypeUtil.simplePrint(environment.getGraphQLArgument().getType()),
                String.valueOf(stableValue(environment.getArgumentValue()))));
        return TraversalControl.CONTINUE;
    }

    @Override
    public TraversalControl visitArgumentValue(QueryVisitorFieldArgumentValueEnvironment environment) {
        var input = environment.getArgumentInputValue();
        events.add(String.join("|", "input", environment.getFieldDefinition().getName(), environment.getGraphQLArgument().getName(),
                input.getName(), GraphQLTypeUtil.simplePrint(input.getInputType()), printNode(input.getValue())));
        return TraversalControl.CONTINUE;
    }

    public List<String> getEvents() {
        return events;
    }

    private static Object stableValue(Object value) {
        if (value instanceof java.util.Map<?, ?> map) {
            var sorted = new TreeMap<String, Object>();
            map.forEach((key, entry) -> sorted.put(key.toString(), stableValue(entry)));
            return sorted;
        }
        if (value instanceof List<?> list) {
            return list.stream().map(QueryTraversalTrace::stableValue).toList();
        }
        return value;
    }

    private static String printNode(Node<?> node) {
        return node == null ? "" : printAstCompact(node).trim();
    }
}
