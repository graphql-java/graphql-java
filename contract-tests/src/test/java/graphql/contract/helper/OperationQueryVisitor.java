package graphql.contract.helper;

import graphql.Internal;
import graphql.analysis.QueryVisitorFieldEnvironment;
import graphql.analysis.QueryVisitorFragmentDefinitionEnvironment;
import graphql.analysis.QueryVisitorFragmentSpreadEnvironment;
import graphql.analysis.QueryVisitorInlineFragmentEnvironment;
import graphql.analysis.QueryVisitorStub;
import graphql.util.TraversalControl;

import java.util.function.Consumer;
import java.util.function.Function;

@Internal
public final class OperationQueryVisitor extends QueryVisitorStub {
    private final Function<QueryVisitorFieldEnvironment, TraversalControl> field;
    private final Consumer<QueryVisitorInlineFragmentEnvironment> inline;
    private final Consumer<QueryVisitorFragmentSpreadEnvironment> spread;
    private final Consumer<QueryVisitorFragmentDefinitionEnvironment> definition;

    public OperationQueryVisitor(Function<QueryVisitorFieldEnvironment, TraversalControl> field) {
        this(field, environment -> { }, environment -> { }, environment -> { });
    }

    public OperationQueryVisitor(Function<QueryVisitorFieldEnvironment, TraversalControl> field,
                                 Consumer<QueryVisitorInlineFragmentEnvironment> inline,
                                 Consumer<QueryVisitorFragmentSpreadEnvironment> spread,
                                 Consumer<QueryVisitorFragmentDefinitionEnvironment> definition) {
        this.field = field;
        this.inline = inline;
        this.spread = spread;
        this.definition = definition;
    }

    @Override
    public TraversalControl visitFieldWithControl(QueryVisitorFieldEnvironment environment) {
        return field.apply(environment);
    }

    @Override
    public void visitInlineFragment(QueryVisitorInlineFragmentEnvironment environment) {
        inline.accept(environment);
    }

    @Override
    public void visitFragmentSpread(QueryVisitorFragmentSpreadEnvironment environment) {
        spread.accept(environment);
    }

    @Override
    public void visitFragmentDefinition(QueryVisitorFragmentDefinitionEnvironment environment) {
        definition.accept(environment);
    }
}
