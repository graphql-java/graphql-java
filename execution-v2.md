# Experimental execution engine

The original engine is still the default. Both engines support Java 17 and newer. See [measurements and compatibility checks](execution-v2-results.md) for the comparison with PR #4585 and [earlier JIT experiments](execution-v2-jit.md) for background. Set `-Dgraphql.execution.v2=true` when starting the JVM to use planned execution for the built-in strategies. To choose an engine per request, put a Boolean in the GraphQL context. This internal switch overrides the JVM setting in either direction.

```java
ExecutionInput input = ExecutionInput.newExecutionInput(query)
        .graphQLContext(context -> context.put("graphql.execution.v2", true))
        .build();
ExecutionResult result = graphQL.execute(input);
```

## Optional flat responses

The response contract requires `LinkedHashMap` by default. Callers that accept a different mutable `Map` implementation can install the internal factory explicitly. Any application-supplied response factory still takes precedence over the engine's shortcuts.

```java
import graphql.execution.FlatResponseMapFactory;

// After building input and before executing the operation
GraphQL.unusualConfiguration(input).responseMapFactory().setFactory(FlatResponseMapFactory.INSTANCE);
```

The flat representation stores one array per object and shares immutable ordered keys. Reads and iteration need no per-row hash table. Replacing an existing value writes through to its slot. Structural mutations switch to a linked map while preserving existing views. Selections above 16 keys use the default map to bound linear lookup. The live view, null, insertion-order, entry mutation, Java serialization and Jackson output cases are covered in `PlannedProjectionTest`.

## Shared execution behavior

Both engines use the same default execution ID generator. It initializes two values from `SecureRandom` once and combines them with values from `ThreadLocalRandom` for each UUID. This avoids a shared mutable random stream and per-worker library state. IDs are opaque correlation values. Explicit IDs and custom providers still take precedence.

Both engines also share the single-operation selection shortcut, the empty-variable path, lazy incremental state, and the built-in per-level dispatch counters. Disabling V2 selects the original strategy path. To compare against the unmodified PR, use that build as the baseline.

## What gets reused

V2 changes execution. It uses the same schema, parser, validator and variable coercion rules. A single operation with no variable definitions can skip the operation index and empty coercion maps. The normal strategies still coordinate mutations and subscriptions. A custom strategy, including a subclass of a built-in strategy, keeps its protected hooks.

A GraphQL instance with a preparsed document provider can keep up to 128 operation plans. Set `-Dgraphql.execution.v2.cacheSize=N` before loading the library to choose a capacity from 0 through 4096. Zero disables reuse. Hits check schema, document and operation identity, including when two documents share an operation node and supply different fragments. Hits need no insertion lock. On a miss the engine traverses the document outside the lock and replaces the oldest entry when full. A preparsed provider that returns a fresh AST on every request cannot benefit from reuse.

The cache retains documents and schema references until eviction or disposal of the engine. Each operation can retain up to eight variants for combinations of three Boolean variables in `@skip` and `@include`. Literal conditions are fixed by the document. More variables, unsupported directives, incremental delivery and custom inclusion decisions use uncached collection. No field value, resolver environment or request variable map enters a shared plan. The entry bound is a count, so the total retained bytes depend on the documents and concrete types reached.

## Executing a selection

* Each ordered field stores its definition under default visibility, source name, response key and factory. A user factory still runs for every occurrence. Only the exact built-in singleton property factory qualifies for a stable property read.
* Selections made entirely of argument-free properties on a map can write directly to a new `LinkedHashMap`. Nested values take the ordinary completion path. The built-in String, Int and Boolean scalars accept their canonical Java values directly with the default unboxer. Other values follow normal completion, including nulls, enums, custom scalars, futures, errors and `DataFetcherResult`. A failed read or a pending value never causes the source to be read twice.
* Bean and record sources can reuse the ordinary property fetcher's cached getter functions. Binding lasts for a single list traversal, covers at most two Java classes, and respects reflection-cache invalidation. Unrecognized getters use the regular fetcher.
* Every non-null interface or union element invokes the application's type resolver. The traversal reuses the two most recent concrete selections while checking for dynamic collection. It never caches the resolver's answer for a source.
* A synchronous list cursor holds the current position. Resolver environments have a stable snapshot of the row, local context and metadata. A resolver can retain, copy or inspect its environment on another thread after traversal. Steps, paths, query directives and selection metadata are built as needed.
* Node counting and cancellation checks still run while visiting the tree. The live node limit is read once a context or any alias of its builder has ever set the limit. The context map stays authoritative after updates and deletions.

### Asynchronous results and observability

`PlannedAwait` creates a coordinator on the first pending slot. Callbacks write to distinct slots. The count includes a registration barrier so callbacks may finish inline. If multiple slots fail, the first failure in response order wins.

For ordinary unobserved `CompletableFuture` values, a callback handles unboxing and completion. Exception handlers may themselves finish asynchronously. Observer hooks, custom future subclasses and partial-result cancellation retain the library's existing handling. The built-in per-level DataLoader dispatcher receives first-level fetch notifications, then advances each level after its fetch phase, before waiting for child results. Exhausted dispatch retains start and stop notifications around completion.

A root selection records whether it contains `__schema` or `__type`, including aliases. If it does, the engine checks the current introspection policy on every request. For successful, already completed standard futures with no observer, the engine can omit identity callbacks. A single pending slot can complete without an atomic sibling counter.

Custom instrumentation, profiling, custom visibility, incremental delivery and partial cancellation retain the full field metadata path where required. The exact built-in tracer can use planned slots when dispatch is disabled. On a map projection, it captures the path and schema metadata before the read. A late or failed value ends the timer through the usual callback. The trace still includes resolver timings, paths, field names, parent types and return types.

## Adaptive compilation

A reusable concrete list projection becomes eligible after 64 batches with at least 128 elements each. Its first non-null source must be a map. It needs the default response map, default unboxer, direct completion, and 1 through 16 argument-free String, Int or Boolean property fields. Disable compilation with `-Dgraphql.execution.v2.compile=false` or set the same context key to a Boolean for one request. The ordinary Java loop remains available during warm-up, when the compiler is busy, and if the runtime disallows hidden classes.

`ProjectionCompiler` emits Java 17 class files with fixed instruction sequences and method targets. A generated reader performs ordered property reads, direct response writes and detection of pending values. The scalar helpers retain cancellation, node checks and fallback handling. Source names and aliases are bound as data to each plan's method handle. This preserves identity-based map lookup. Application strings and application code never enter the generated class file.

The library shares up to 64 unbound readers per class loader by width and helper sequence. Each operation can submit up to eight readers across all its variants and concrete types. Up to four jobs can be queued or running at once. Eviction releases the plan's bound names and handle once outstanding executions and compilation finish. The shared readers hold no query names, schema references or user classes. HotSpot decides when to compile a reader to native code. The library does not require a runtime Java compiler.

These thresholds are tuning choices for repeated operations. Measure with representative query diversity, concurrency and result consumers before enabling V2 for a service.

## Verification and route diagnostics

```sh
./gradlew test
./gradlew -PexecutionV2=true -PexecutionV2Trace=true test
./gradlew -PexecutionV2=true -PexecutionV2Trace=true :contract-tests:testWithJava17 :contract-tests:testWithJava21
./gradlew -PexecutionV2=true :testWithJava17 :testWithJava21
./gradlew -PexecutionV2=true :testng :testngWithJava17 :testngWithJava21
./gradlew -PexecutionV2=true :test --tests 'graphql.execution.Planned*'
grep -ho 'Execution route [a-zA-Z]*' contract-tests/build/test-results/test/TEST-*.xml | sort | uniq -c
```

The diagnostic property logs root routes without query text. Keep it off for benchmarks. The Spock tests install a fresh `PlannedExecutionTrace` under its class in `GraphQLContext` for per-request counters. The tests compare original and planned results for 100 generated operations with seed 4585 in each instrumentation mode. Comparisons include ordered field names, error specifications, arguments, resolver calls, callback order and node counts. Separate tests exercise out-of-order completions and concurrent reuse of a single document.

## Running the benchmarks

Build the benchmark JAR with Java 25. Each command starts a new JMH run. Use the same heap and JVM when comparing modes. The local toggle compares both engines in this checkout. The [results](execution-v2-results.md) also use a separate baseline JAR built from the PR to capture improvements in shared code.

```sh
./gradlew :jmhJar
jar=$(ls build/libs/*execution-v2-SNAPSHOT-jmh.jar)
heap="-Xms1g -Xmx1g -Djmh.shutdownTimeout=1 -Djmh.shutdownTimeout.step=1"
benchmark_execution() {
    java -jar "$jar" "$@" -wi 5 -i 7 -w 1s -r 1s -f 3 -prof gc -jvmArgs "$heap"
}
benchmark_execution '^benchmark.ExecutionWorkloadBenchmark.execute$' -p planned=true,false
benchmark_execution '^benchmark.ExecutionAsyncBenchmark.execute$' -p planned=true,false
benchmark_execution '^benchmark.ExecutionSourcesBenchmark.execute$' -p planned=true,false
benchmark_execution '^benchmark.ExecutionPlanCacheBenchmark.execute$' -p planned=true,false
benchmark_execution '^benchmark.ExecutionResponseBenchmark.executeAndSerialize$' -p mode=classic,loop,auto,flat
benchmark_execution '^benchmark.ExecutionListBenchmark.execute$' -p size=1000 -p planned=true -p walk=true -p mode=compiled,loop,flat
benchmark_execution '^benchmark.ExecutionListBenchmark.execute$' -p size=1000 -p planned=false -p walk=true
for planned in true false
do
    benchmark_execution '^benchmark.ExecutionBenchmark.benchmark(DataLoader)?AvgTime$' -jvmArgsAppend "-Dgraphql.execution.v2=$planned"
done
```

The list benchmark reuses one immutable input row. Its `compiled` mode checks entry into generated code before measurement. The `loop` mode disables compilation, and `flat` uses the loop with the optional response factory. With `walk=true` the benchmark visits every entry. The response benchmark uses 512 independent input maps, mixed scalar types, aliases, and a byte-for-byte JSON check during setup. The asynchronous benchmark completes one or 256 pending futures in reverse order after execution starts. None of these fixtures include network latency.
