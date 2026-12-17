package graphql.contract.helper;

import graphql.Internal;
import graphql.execution.directives.QueryAppliedDirective;
import graphql.normalized.ExecutableNormalizedField;
import graphql.normalized.NormalizedInputValue;
import graphql.normalized.VariablePredicate;
import org.jspecify.annotations.Nullable;

@Internal
public final class DelegatedVariablePolicy implements VariablePredicate {
    private final boolean all;

    private DelegatedVariablePolicy(boolean all) {
        this.all = all;
    }

    public static @Nullable VariablePredicate from(String name) {
        return switch (name) {
            case "none" -> null;
            case "all" -> new DelegatedVariablePolicy(true);
            case "json" -> new DelegatedVariablePolicy(false);
            default -> throw new IllegalArgumentException("Unknown delegation policy " + name);
        };
    }

    @Override
    public boolean shouldMakeVariable(ExecutableNormalizedField field, String argument, NormalizedInputValue value) {
        return all || "JSON".equals(value.getUnwrappedTypeName()) && value.getValue() != null;
    }

    @Override
    public boolean shouldMakeVariable(ExecutableNormalizedField field, QueryAppliedDirective directive,
                                      String argument, NormalizedInputValue value) {
        return shouldMakeVariable(field, argument, value);
    }
}
