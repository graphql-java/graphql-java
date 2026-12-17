package graphql.contract.helper;

import graphql.Internal;
import graphql.analysis.QueryVisitorFieldEnvironment;
import graphql.analysis.QueryVisitorFragmentDefinitionEnvironment;
import graphql.analysis.QueryVisitorStub;
import graphql.util.TraversalControl;

import java.util.function.Consumer;
import java.util.function.Function;

@Internal
public final class QueryVisitorCallbacks extends QueryVisitorStub {
    private final Function<QueryVisitorFieldEnvironment, TraversalControl> field;
    private final Consumer<QueryVisitorFragmentDefinitionEnvironment> fragment;

    public QueryVisitorCallbacks(Function<QueryVisitorFieldEnvironment, TraversalControl> field,
                                 Consumer<QueryVisitorFragmentDefinitionEnvironment> fragment) {
        this.field = field;
        this.fragment = fragment;
    }

    @Override
    public TraversalControl visitFieldWithControl(QueryVisitorFieldEnvironment environment) {
        return field.apply(environment);
    }

    @Override
    public void visitFragmentDefinition(QueryVisitorFragmentDefinitionEnvironment environment) {
        fragment.accept(environment);
    }
}
