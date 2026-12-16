package nullability;

import graphql.analysis.FieldComplexityEnvironment;
import graphql.analysis.QueryReducer;
import graphql.analysis.QueryTraverser;
import graphql.analysis.QueryVisitorFieldArgumentEnvironment;
import graphql.analysis.QueryVisitorFieldArgumentValueEnvironment;
import graphql.analysis.QueryVisitorFieldEnvironment;
import graphql.normalized.ExecutableNormalizedField;
import graphql.normalized.ExecutableNormalizedOperationToAstCompiler;
import graphql.normalized.nf.NormalizedField;
import graphql.normalized.nf.NormalizedOperation;
import graphql.normalized.nf.NormalizedOperationToAstCompiler;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.util.LinkedHashMap;
import java.util.Map;

@NullMarked
public class NullableNormalizedUsage {
    public static @Nullable String reduce(QueryTraverser traverser) {
        QueryReducer<@Nullable String> reducer = (environment, previous) -> null;
        traverser.reducePreOrder(reducer, null);
        return traverser.reducePostOrder(reducer, null);
    }

    public static void absentMetadata(NormalizedField field, NormalizedOperation operation,
                                      NormalizedOperationToAstCompiler.CompilerResult compiled) {
        @Nullable String name = operation.getOperationName();
        @Nullable String alias = field.getAlias();
        @Nullable NormalizedField parent = field.getParent();
        @Nullable Map<String, @Nullable Object> variables = compiled.getVariables();
        field.replaceParent(null);
    }

    public static void nullableAnalysisAndNormalizedMaps(
            ExecutableNormalizedField normalizedField,
            ExecutableNormalizedOperationToAstCompiler.CompilerResult compiled,
            FieldComplexityEnvironment complexityEnv,
            QueryVisitorFieldEnvironment fieldEnv,
            QueryVisitorFieldArgumentEnvironment argEnv,
            QueryVisitorFieldArgumentValueEnvironment argValueEnv) {
        LinkedHashMap<String, @Nullable Object> resolvedArgs = normalizedField.getResolvedArguments();
        Map<String, @Nullable Object> compiledVars = compiled.getVariables();
        Map<String, @Nullable Object> complexityArgs = complexityEnv.getArguments();
        Map<String, @Nullable Object> fieldArgs = fieldEnv.getArguments();
        Map<String, @Nullable Object> argVars = argEnv.getVariables();
        Map<String, @Nullable Object> argValueVars = argValueEnv.getVariables();
    }
}
