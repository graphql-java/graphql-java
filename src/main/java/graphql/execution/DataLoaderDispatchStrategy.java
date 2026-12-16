package graphql.execution;

import graphql.Internal;
import graphql.execution.incremental.AlternativeCallContext;
import graphql.schema.DataFetcher;
import graphql.schema.DataFetchingEnvironment;

import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.function.Supplier;

@Internal
public interface DataLoaderDispatchStrategy {

    DataLoaderDispatchStrategy NO_OP = new DataLoaderDispatchStrategy() {
    };


    default void executionStrategy(ExecutionContext executionContext, ExecutionStrategyParameters parameters, int fieldCount) {

    }

    default void executionSerialStrategy(ExecutionContext executionContext, ExecutionStrategyParameters parameters) {

    }

    default void executionStrategyOnFieldValuesInfo(List<FieldValueInfo> fieldValueInfoList, ExecutionStrategyParameters parameters) {

    }

    default void executionStrategyOnFieldValuesException(Throwable t, ExecutionStrategyParameters parameters) {

    }


    default void executeObject(ExecutionContext executionContext, ExecutionStrategyParameters executionStrategyParameters, int fieldCount) {

    }

    default void executeObjectOnFieldValuesInfo(List<FieldValueInfo> fieldValueInfoList, ExecutionStrategyParameters parameters) {

    }

    default void deferredOnFieldValue(String resultKey, FieldValueInfo fieldValueInfo, Throwable throwable, ExecutionStrategyParameters parameters) {

    }

    default void executeObjectOnFieldValuesException(Throwable t, ExecutionStrategyParameters parameters) {

    }

    default void fieldFetched(ExecutionContext executionContext,
                              ExecutionStrategyParameters executionStrategyParameters,
                              DataFetcher<?> dataFetcher,
                              Object fetchedValue,
                              Supplier<DataFetchingEnvironment> dataFetchingEnvironment) {

    }


    default void newSubscriptionExecution(AlternativeCallContext alternativeCallContext) {

    }

    default void subscriptionEventCompletionDone(AlternativeCallContext alternativeCallContext) {

    }

    default void subscriptionEventExecutionDone(AlternativeCallContext alternativeCallContext) {

    }

    default void finishedFetching(ExecutionContext executionContext, ExecutionStrategyParameters newParameters) {

    }

    default void deferFieldFetched(ExecutionStrategyParameters executionStrategyParameters) {

    }

    default void startComplete(ExecutionStrategyParameters parameters) {

    }

    default void stopComplete(ExecutionStrategyParameters parameters) {

    }

    // The same callbacks for an engine that keeps no ExecutionStrategyParameters. Per field and object, the only things that matter are the
    // level and the alternative call context, which is present for deferred fields and subscription events.

    default void executeObject(int level, @Nullable AlternativeCallContext alternativeCallContext) {

    }

    /**
     * All fields of an object have been fetched and completed, whether successfully or not
     */
    default void executeObjectOnFieldValuesDone(int level, @Nullable AlternativeCallContext alternativeCallContext) {

    }

    default void fieldFetched(int level, @Nullable AlternativeCallContext alternativeCallContext) {

    }

    default void startComplete(@Nullable AlternativeCallContext alternativeCallContext) {

    }

    default void stopComplete(@Nullable AlternativeCallContext alternativeCallContext) {

    }
}
