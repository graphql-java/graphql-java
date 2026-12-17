package graphql.contract.helper;

import graphql.ExecutionResult;
import graphql.Internal;
import graphql.execution.Async;
import graphql.execution.ExecutionContext;
import graphql.execution.ExecutionStrategy;
import graphql.execution.ExecutionStrategyParameters;
import graphql.execution.MergedSelectionSet;
import graphql.execution.NonNullableFieldWasNullException;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

@Internal
public final class BatchingQueryStrategy extends ExecutionStrategy {

    private final boolean startAllFetchesFirst;

    public BatchingQueryStrategy(boolean startAllFetchesFirst) {
        this.startAllFetchesFirst = startAllFetchesFirst;
    }

    @Override
    public CompletableFuture<ExecutionResult> execute(ExecutionContext context, ExecutionStrategyParameters parameters) {
        MergedSelectionSet fields = parameters.getFields();
        Map<String, ExecutionStrategyParameters> steps = new LinkedHashMap<>();
        Map<String, CompletableFuture<Object>> values = new LinkedHashMap<>();
        for (String name : fields.getKeys()) {
            ExecutionStrategyParameters step = parameters.transform(builder ->
                    builder.field(fields.getSubField(name)).path(parameters.getPath().segment(name)));
            steps.put(name, step);
            CompletableFuture<Object> value = Async.toCompletableFuture(fetchField(context, step)).orTimeout(5, TimeUnit.SECONDS);
            values.put(name, value);
            if (!startAllFetchesFirst) {
                value.join();
            }
        }

        Map<String, Object> result = new LinkedHashMap<>();
        try {
            values.forEach((name, fetched) -> result.put(name, completeField(context, steps.get(name), fetched.join())
                    .getFieldValueFuture().orTimeout(5, TimeUnit.SECONDS).join()));
            return completed(context, result);
        } catch (NonNullableFieldWasNullException error) {
            assertNonNullFieldPrecondition(error);
            return completed(context, null);
        }
    }

    private static CompletableFuture<ExecutionResult> completed(ExecutionContext context, Map<String, Object> result) {
        return CompletableFuture.completedFuture(ExecutionResult.newExecutionResult().data(result).errors(context.getErrors()).build());
    }
}
