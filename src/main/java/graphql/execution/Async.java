package graphql.execution;

import graphql.Assert;
import graphql.Internal;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import static graphql.Assert.assertTrue;
import static java.util.stream.Collectors.toList;

@Internal
@SuppressWarnings("FutureReturnValueIgnored")
public class Async {

    /**
     * A builder of materialized objects or {@link CompletableFuture}s than can present a promise to the list of them
     * <p>
     * This builder has a strict contract on size whereby if the expectedSize is five, then there MUST be five elements presented to it.
     *
     * @param <T> for two
     */
    public interface CombinedBuilder<T> {

        /**
         * Controls how {@link #await(CompletableFuture, OnCancel)} treats tracked futures that are still
         * pending when cancellation is signalled before they have all completed.
         */
        enum OnCancel {
            /**
             * Harvest immediately when cancellation is signalled; any still-pending future becomes {@code null}.
             * Safe for futures that may block indefinitely on cancellation (for example raw data fetcher futures).
             */
            DROP_PENDING,
            /**
             * Wait for still-pending futures to settle before harvesting, so their own partial data is
             * captured. Only safe for cancellation-aware futures that are guaranteed to complete promptly after
             * cancellation (for example nested object or list results that capture their own partial data).
             */
            WAIT_FOR_PENDING
        }

        /**
         * This adds a {@link CompletableFuture} into the collection of results
         *
         * @param completableFuture the CF to add
         */
        void add(CompletableFuture<T> completableFuture);

        /**
         * This adds a new value which can be either a materialized value or a {@link CompletableFuture}
         *
         * @param object the object to add
         */
        void addObject(Object object);

        /**
         * This will return a {@code CompletableFuture<List<T>>} even if the inputs are all materialized values
         *
         * @return a CompletableFuture to a List of values
         */
        CompletableFuture<List<T>> await();

        /**
         * Like {@link #await()} but also waits on the given cancellation future. This waits on two things at
         * once - all the tracked futures completing, and the cancellation future completing - and proceeds as
         * soon as either happens. If cancellation is signalled before all the tracked futures have completed,
         * the already-completed futures have their values harvested and returned as partial results rather than
         * completing exceptionally.
         *
         * <p>The {@code onCancel} policy controls what happens to the tracked futures that are still pending
         * when cancellation is signalled first:
         * <ul>
         *     <li>{@link OnCancel#DROP_PENDING} - harvest immediately, pending futures become {@code null}.
         *     Use this when the tracked futures may block indefinitely on cancellation (for example raw data
         *     fetcher futures).</li>
         *     <li>{@link OnCancel#WAIT_FOR_PENDING} - wait for the still-pending futures to settle before
         *     harvesting, so their own partial data is captured. Use this only when the tracked futures are
         *     themselves cancellation-aware and therefore guaranteed to complete promptly after cancellation
         *     (for example nested object or list results that capture their own partial data on cancel);
         *     otherwise the returned future may never complete.</li>
         * </ul>
         *
         * <p>When harvesting after cancellation, a tracked future that failed with an {@link AbortExecutionException}
         * (as futures do once execution is cancelled) becomes {@code null} too. A tracked future that failed with
         * anything else completes the returned future exceptionally, as it would without cancellation.
         *
         * <p>If {@code cancellationFuture} is {@code null}, this behaves identically to {@link #await()}.
         *
         * @param cancellationFuture a future that, when completed, signals cancellation; may be {@code null}
         * @param onCancel           how to treat still-pending tracked futures if cancellation is signalled first
         *
         * @return a CompletableFuture to a List of values (possibly partial on cancellation)
         */
        CompletableFuture<List<T>> await(@Nullable CompletableFuture<Void> cancellationFuture, OnCancel onCancel);

        /**
         * This will return a {@code CompletableFuture<List<T>>} if ANY of the input values are async
         * otherwise it just return a materialised {@code List<T>}
         *
         * @return either a CompletableFuture or a materialized list
         */
        /* CompletableFuture<List<T>> | List<T> */ Object awaitPolymorphic();
    }

    /**
     * Combines zero or more CFs into one. It is a wrapper around <code>CompletableFuture.allOf</code>.
     *
     * @param expectedSize how many we expect
     * @param <T>          for two
     *
     * @return a combined builder of CFs
     */
    public static <T> CombinedBuilder<T> ofExpectedSize(int expectedSize) {
        if (expectedSize == 0) {
            return new Empty<>();
        } else if (expectedSize == 1) {
            return new Single<>();
        } else {
            return new Many<>(expectedSize);
        }
    }

    private static class Empty<T> implements CombinedBuilder<T> {

        private int ix;

        @Override
        public void add(CompletableFuture<T> completableFuture) {
            this.ix++;
        }

        @Override
        public void addObject(Object object) {
            this.ix++;
        }

        @Override
        public CompletableFuture<List<T>> await() {
            assertTrue(ix == 0, "expected size was 0 got %d", ix);
            return typedEmpty();
        }

        @Override
        public CompletableFuture<List<T>> await(@Nullable CompletableFuture<Void> cancellationFuture, OnCancel onCancel) {
            return await();
        }

        @Override
        public Object awaitPolymorphic() {
            Assert.assertTrue(ix == 0, () -> "expected size was " + 0 + " got " + ix);
            return Collections.emptyList();
        }

        // implementation details: infer the type of Completable<List<T>> from a singleton empty
        private static final CompletableFuture<List<?>> EMPTY = CompletableFuture.completedFuture(Collections.emptyList());

        @SuppressWarnings("unchecked")
        private static <T> CompletableFuture<T> typedEmpty() {
            return (CompletableFuture<T>) EMPTY;
        }
    }

    private static class Single<T> implements CombinedBuilder<T> {

        // avoiding array allocation as there is only 1 CF
        private Object value;
        private int ix;

        @Override
        public void add(CompletableFuture<T> completableFuture) {
            this.value = completableFuture;
            this.ix++;
        }

        @Override
        public void addObject(Object object) {
            this.value = object;
            this.ix++;
        }

        @Override
        public CompletableFuture<List<T>> await() {
            commonSizeAssert();
            if (value instanceof CompletableFuture) {
                @SuppressWarnings("unchecked")
                CompletableFuture<T> cf = (CompletableFuture<T>) value;
                return cf.thenApply(Collections::singletonList);
            }
            return materialisedValue();
        }

        @Override
        public CompletableFuture<List<T>> await(@Nullable CompletableFuture<Void> cancellationFuture, OnCancel onCancel) {
            commonSizeAssert();
            if (cancellationFuture == null) {
                return await();
            }

            if (value instanceof CompletableFuture) {
                CompletableFuture<List<T>> overallResult = new CompletableFuture<>();
                //noinspection unchecked
                CompletableFuture<T> valueCF = (CompletableFuture<T>) value;
                CompletableFuture.anyOf(valueCF, cancellationFuture).whenComplete((ignored, exception) -> {
                    if (exception != null) {
                        overallResult.completeExceptionally(exception);
                        return;
                    }
                    if (onCancel == OnCancel.WAIT_FOR_PENDING && !valueCF.isDone()) {
                        // the tracked future is cancellation-aware and will complete promptly - wait for
                        // its partial data rather than harvesting a null for it (see interface javadoc)
                        valueCF.whenComplete((v, ex) -> completeWithHarvest(overallResult, () -> Collections.singletonList(doneOrNull(valueCF))));
                        return;
                    }
                    completeWithHarvest(overallResult, () -> Collections.singletonList(doneOrNull(valueCF)));
                });
                return overallResult;
            }
            return materialisedValue();
        }

        private @NonNull CompletableFuture<List<T>> materialisedValue() {
            //noinspection unchecked
            return CompletableFuture.completedFuture(Collections.singletonList((T) value));
        }

        @Override
        public Object awaitPolymorphic() {
            commonSizeAssert();
            if (value instanceof CompletableFuture) {
                @SuppressWarnings("unchecked")
                CompletableFuture<T> cf = (CompletableFuture<T>) value;
                return cf.thenApply(Collections::singletonList);
            }
            //noinspection unchecked
            return Collections.singletonList((T) value);
        }

        private void commonSizeAssert() {
            Assert.assertTrue(ix == 1, () -> "expected size was " + 1 + " got " + ix);
        }
    }

    private static class Many<T> implements CombinedBuilder<T> {

        private final Object[] array;
        private int ix;
        private int cfCount;

        private Many(int size) {
            this.array = new Object[size];
            this.ix = 0;
            cfCount = 0;
        }

        @Override
        public void add(CompletableFuture<T> completableFuture) {
            array[ix++] = completableFuture;
            cfCount++;
        }

        @Override
        public void addObject(Object object) {
            array[ix++] = object;
            if (object instanceof CompletableFuture) {
                cfCount++;
            }
        }

        @SuppressWarnings("unchecked")
        @Override
        public CompletableFuture<List<T>> await() {
            commonSizeAssert();

            CompletableFuture<List<T>> overallResult = new CompletableFuture<>();
            if (cfCount == 0) {
                overallResult.complete(materialisedList(array));
            } else {
                CompletableFuture<T>[] cfsArr = copyOnlyCFsToArray();
                CompletableFuture.allOf(cfsArr)
                        .whenComplete((ignored, exception) -> {
                            if (exception != null) {
                                overallResult.completeExceptionally(exception);
                                return;
                            }
                            List<T> results = new ArrayList<>(array.length);
                            if (cfsArr.length == array.length) {
                                // they are all CFs
                                for (CompletableFuture<T> cf : cfsArr) {
                                    results.add(cf.join());
                                }
                            } else {
                                // it's a mixed bag of CFs and materialized objects
                                for (Object object : array) {
                                    if (object instanceof CompletableFuture) {
                                        CompletableFuture<T> cf = (CompletableFuture<T>) object;
                                        // join is safe since they are all completed earlier via CompletableFuture.allOf()
                                        results.add(cf.join());
                                    } else {
                                        results.add((T) object);
                                    }
                                }
                            }
                            overallResult.complete(results);
                        });
            }
            return overallResult;
        }

        @Override
        public CompletableFuture<List<T>> await(@Nullable CompletableFuture<Void> cancellationFuture, OnCancel onCancel) {
            commonSizeAssert();
            if (cfCount == 0) {
                return CompletableFuture.completedFuture(materialisedList(array));
            }
            if (cancellationFuture == null) {
                return await();
            }

            CompletableFuture<List<T>> overallResult = new CompletableFuture<>();
            CompletableFuture<Void> allOf = CompletableFuture.allOf(copyOnlyCFsToArray());

            // Wait for either "all field futures complete" (allOf) or cancellation, whichever happens
            // first. The cancellation future always completes normally (see ExecutionInput#cancel), so
            // anyOf can only complete exceptionally when a field future fails - which we propagate.
            CompletableFuture.anyOf(allOf, cancellationFuture).whenComplete((ignored, exception) -> {
                if (exception != null) {
                    overallResult.completeExceptionally(exception);
                    return;
                }
                if (onCancel == OnCancel.WAIT_FOR_PENDING && !allOf.isDone()) {
                    // Cancellation happened before all the field futures completed, but the caller knows
                    // every tracked future is itself cancellation-aware and will complete promptly (e.g.
                    // nested object/list results that harvest their own partial data on cancel). Wait for
                    // them to settle so we capture that partial data instead of harvesting null for
                    // entries that are just about to complete.
                    allOf.whenComplete((ig, ex) -> completeWithHarvest(overallResult, () -> harvestResults(array)));
                    return;
                }
                // Either every field future is done (allOf completed first) or cancellation happened
                // first. In both cases we harvest whatever has completed; field futures that are not yet
                // done become null. If cancellation happened first, some field futures may already have
                // failed: allOf completes only once every future has, so a failure while others are still
                // pending does not take the branch above.
                completeWithHarvest(overallResult, () -> harvestResults(array));
            });

            return overallResult;
        }

        @SuppressWarnings("unchecked")
        private List<T> harvestResults(Object[] array) {
            List<T> results = new ArrayList<>(array.length);
            for (Object object : array) {
                if (object instanceof CompletableFuture) {
                    CompletableFuture<T> cf = (CompletableFuture<T>) object;
                    results.add(doneOrNull(cf));
                } else {
                    results.add((T) object);
                }
            }
            return results;
        }

        @SuppressWarnings("unchecked")
        @NonNull
        private CompletableFuture<T>[] copyOnlyCFsToArray() {
            if (cfCount == array.length) {
                // if it's all CFs - make a type safe copy via C code
                return Arrays.copyOf(array, array.length, CompletableFuture[].class);
            } else {
                int i = 0;
                CompletableFuture<T>[] dest = new CompletableFuture[cfCount];
                for (Object o : array) {
                    if (o instanceof CompletableFuture) {
                        dest[i] = (CompletableFuture<T>) o;
                        i++;
                    }
                }
                return dest;
            }
        }

        @Override
        public Object awaitPolymorphic() {
            if (cfCount == 0) {
                commonSizeAssert();
                return materialisedList(array);
            } else {
                return await();
            }
        }

        @NonNull
        @SuppressWarnings("unchecked")
        private List<T> materialisedList(Object[] array) {
            return (List<T>) Arrays.asList(array);
        }

        private void commonSizeAssert() {
            Assert.assertTrue(ix == array.length, () -> "expected size was " + array.length + " got " + ix);
        }

    }

    /**
     * Completes {@code overallResult} with the harvested results, or exceptionally if harvesting throws. Harvesting
     * runs inside a {@code whenComplete} callback, where an exception would only fail the callback's own dependent
     * future and leave {@code overallResult} incomplete forever.
     */
    private static <T> void completeWithHarvest(CompletableFuture<List<T>> overallResult, Supplier<List<T>> harvest) {
        try {
            overallResult.complete(harvest.get());
        } catch (Throwable e) {
            overallResult.completeExceptionally(e);
        }
    }

    /**
     * Harvests a tracked future after cancellation: {@code null} if it is still pending, or if it failed with an
     * {@link AbortExecutionException}, as futures do once execution is cancelled. Any other failure is thrown.
     */
    private static <T> @Nullable T doneOrNull(CompletableFuture<T> valueCF) {
        if (!valueCF.isDone()) {
            return null;
        }
        try {
            return valueCF.join();
        } catch (CompletionException e) {
            if (e.getCause() instanceof AbortExecutionException) {
                return null;
            }
            throw e;
        }
    }

    @SuppressWarnings("unchecked")
    public static <T, U> CompletableFuture<List<U>> each(Collection<T> list, Function<T, Object> cfOrMaterialisedValueFactory) {
        Object l = eachPolymorphic(list, cfOrMaterialisedValueFactory);
        if (l instanceof CompletableFuture) {
            return (CompletableFuture<List<U>>) l;
        } else {
            return CompletableFuture.completedFuture((List<U>) l);
        }
    }

    /**
     * This will run the value factory for each of the values in the provided list.
     * <p>
     * If any of the values provided is a {@link CompletableFuture} it will return a {@link CompletableFuture} result object
     * that joins on all values otherwise if none of the values are a {@link CompletableFuture} then it will return a materialized list.
     *
     * @param list                         the list to work over
     * @param cfOrMaterialisedValueFactory the value factory to call for each iterm in the list
     * @param <T>                          for two
     *
     * @return a {@link CompletableFuture} to the list of resolved values or the list of values in a materialized fashion
     */
    public static <T> /* CompletableFuture<List<U>> | List<U> */ Object eachPolymorphic(Collection<T> list, Function<T, Object> cfOrMaterialisedValueFactory) {
        CombinedBuilder<Object> futures = ofExpectedSize(list.size());
        for (T t : list) {
            try {
                Object value = cfOrMaterialisedValueFactory.apply(t);
                futures.addObject(value);
            } catch (Exception e) {
                CompletableFuture<Object> cf = new CompletableFuture<>();
                // Async.each makes sure that it is not a CompletionException inside a CompletionException
                cf.completeExceptionally(new CompletionException(e));
                futures.add(cf);
            }
        }
        return futures.awaitPolymorphic();
    }

    public static <T, U> CompletableFuture<List<U>> eachSequentially(Iterable<T> list, BiFunction<T, List<U>, Object> cfOrMaterialisedValueFactory) {
        CompletableFuture<List<U>> result = new CompletableFuture<>();
        eachSequentiallyPolymorphicImpl(list.iterator(), cfOrMaterialisedValueFactory, new ArrayList<>(), result);
        return result;
    }

    @SuppressWarnings("unchecked")
    private static <T, U> void eachSequentiallyPolymorphicImpl(Iterator<T> iterator, BiFunction<T, List<U>, Object> cfOrMaterialisedValueFactory, List<U> tmpResult, CompletableFuture<List<U>> overallResult) {
        if (!iterator.hasNext()) {
            overallResult.complete(tmpResult);
            return;
        }
        Object value;
        try {
            value = cfOrMaterialisedValueFactory.apply(iterator.next(), tmpResult);
        } catch (Exception e) {
            overallResult.completeExceptionally(new CompletionException(e));
            return;
        }
        if (value instanceof CompletableFuture) {
            CompletableFuture<U> cf = (CompletableFuture<U>) value;
            cf.whenComplete((cfResult, exception) -> {
                if (exception != null) {
                    overallResult.completeExceptionally(exception);
                    return;
                }
                tmpResult.add(cfResult);
                eachSequentiallyPolymorphicImpl(iterator, cfOrMaterialisedValueFactory, tmpResult, overallResult);
            });
        } else {
            tmpResult.add((U) value);
            eachSequentiallyPolymorphicImpl(iterator, cfOrMaterialisedValueFactory, tmpResult, overallResult);
        }
    }


    /**
     * Turns an object T into a CompletableFuture if it's not already
     *
     * @param t   - the object to check
     * @param <T> for two
     *
     * @return a CompletableFuture
     */
    @SuppressWarnings("unchecked")
    public static <T> CompletableFuture<T> toCompletableFuture(Object t) {
        if (t instanceof CompletionStage) {
            return ((CompletionStage<T>) t).toCompletableFuture();
        } else {
            return CompletableFuture.completedFuture((T) t);
        }
    }

    /**
     * Turns a CompletionStage into a CompletableFuture if it's not already, otherwise leaves it alone
     * as a materialized object.
     *
     * @param object - the object to check
     *
     * @return a CompletableFuture from a CompletionStage or the materialized object itself
     */
    public static Object toCompletableFutureOrMaterializedObject(Object object) {
        if (object instanceof CompletionStage) {
            return ((CompletionStage<?>) object).toCompletableFuture();
        } else {
            return object;
        }
    }

    public static <T> CompletableFuture<T> tryCatch(Supplier<CompletableFuture<T>> supplier) {
        try {
            return supplier.get();
        } catch (Exception e) {
            CompletableFuture<T> result = new CompletableFuture<>();
            result.completeExceptionally(e);
            return result;
        }
    }

    public static <T> CompletableFuture<T> exceptionallyCompletedFuture(Throwable exception) {
        CompletableFuture<T> result = new CompletableFuture<>();
        result.completeExceptionally(exception);
        return result;
    }

    /**
     * If the passed in CompletableFuture is null, then it creates a CompletableFuture that resolves to null
     *
     * @param completableFuture the CF to use
     * @param <T>               for two
     *
     * @return the completableFuture if it's not null or one that always resoles to null
     */
    public static <T> @NonNull CompletableFuture<T> orNullCompletedFuture(@Nullable CompletableFuture<T> completableFuture) {
        return completableFuture != null ? completableFuture : CompletableFuture.completedFuture(null);
    }

    public static <T> CompletableFuture<List<T>> allOf(List<CompletableFuture<T>> cfs) {
        return CompletableFuture.allOf(cfs.toArray(CompletableFuture[]::new))
                .thenApply(v -> cfs.stream()
                        .map(CompletableFuture::join)
                        .collect(toList())
                );
    }

    public static <K, V> CompletableFuture<Map<K, V>> allOf(Map<K, CompletableFuture<V>> cfs) {
        return CompletableFuture.allOf(cfs.values().toArray(CompletableFuture[]::new))
                .thenApply(v -> cfs.entrySet().stream()
                        .collect(
                                Collectors.toMap(
                                        Map.Entry::getKey,
                                        task -> task.getValue().join())
                        )
                );
    }

}
