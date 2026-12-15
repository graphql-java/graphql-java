# How far can graphql-java execution go on the JVM?

This report records the exploratory experiments before integration. The [current implementation and benchmarks](execution-v2.md) include the compatibility checks, fallback behavior and scheduler used by the library. The experimental 50 µs result below is specific to the restricted prototype.

## Recommendation

Keep the library loadable on Java 17 for now. Target Java 25 for the compiler and for performance testing. Use ordinary Java for the general engine. For hot persisted operations, compile the repeated synchronous parts into small JVM methods. A newer runtime and a newer compiler are independent choices. The experiment below generated one Java 17 binary with the Java 25 toolchain and executed it on all four HotSpot releases tested.

In the favorable 1,000-row experiment, V2 took 253 µs including iteration. A fused Java loop and a flat result map took 52 µs. Generating bytecode brought that to 50 µs. The highest priority is to **reduce the work per field before generating code**. Specifically, prove that a property fetch is stable, move the proof outside the list loop, project an entire row in one pass, then return a result that can be iterated without allocating a hash table per row. An optimized Java loop is the control for every compiler experiment. Preserve the full resolver and completion path at any boundary where application code can observe it.

## Evidence from the general engine

[The workload matrix](execution-v2.md) compares both execution modes in the same build. The balanced 2,032-value operation is a useful baseline for measuring improvements beyond flat records. Original and V2 results had the same ordered response digest. Two JMH forks, three one-second warmups and four one-second measurements per fork gave these means and JMH error estimates.

| Workload | Original µs | V2 µs | Speedup | Original B/op | V2 B/op |
| --- | ---: | ---: | ---: | ---: | ---: |
| Nested in-memory properties | 327 ± 15 | 97 ± 4 | 3.37× | 1,116,903 | 236,452 |
| Asynchronous exhausted dispatch | 514 ± 16 | 269 ± 5 | 1.91× | 1,730,263 | 774,193 |

The 4–5× property, 5× list and 2× DataLoader and tracing ambitions remain open for the general engine. The property operation met the 70–80% allocation reduction goal. Per-level DataLoader and tracing still spend most of their time outside the direct completion loop.

### What the profiles identified

Separate async-profiler 4.5 recordings used 1 ms CPU sampling and a 512 kB allocation interval. Both modes ran on all ten shapes at one worker. List, custom and per-level dispatch also ran with four workers. The CPU summaries attribute each sample to the first graphql-java frame on the stack. This includes library work called from that frame. Allocation samples are weighted by TLAB size when present. These short samples guide experiments. Use JMH GC bytes/op for allocation comparisons.

| Workload | Observed remaining cost | First change to test |
| --- | --- | --- |
| Scalar | Context, execution input and futures | Measure setup separately. Avoid adding per-request plan machinery to one-off documents. |
| Wide | Ordered map entries, registry and introspection checks | Store response keys and slot offsets once. Preserve introspection policy checks. |
| Deep | Step construction, parent transforms | Keep compact parent and index links. Build public paths only when requested. |
| List | Registry lookup and map creation were about 26% and 17% of attributed one-worker CPU samples. LinkedHashMap and its entries accounted for about 45% of sampled allocation. | Hoist verified bindings and avoid the per-row hash table. |
| Interfaces and unions | Paths, step metadata and maps | Select a cached concrete-type program after the resolver runs. Cache the program, never a user's type decision. |
| Custom and completed future | Environment construction, directives, step parameters | Share immutable field descriptors. Build a request-specific environment with lazy getters. Test escaping environments. |
| Per-level dispatch | Dispatch loop around 23% of attributed samples at both thread counts. Future objects and continuations recur in allocation profiles. | Batch by level and count unfinished slots. Keep dispatch signals separate from completion. |
| Tracing | Tracing field callbacks around 20% of attributed samples plus extension maps | Reduce duplicate getter and path work. Time the tracer itself and preserve all calls. |

C2 inlined some hot serialization and leaf completion paths. Compilation logs also showed refusals for the 121-byte composite path and the 57-byte step builder at some call sites. The same method can inline at one site and fail at another. The generated 45-byte row reader reached level 4 and was inlined in hot callers. These observations come from separate `PrintCompilation` and `PrintInlining` runs.

## Binary experiment

I used the standard [Class-File API](https://docs.oracle.com/en/java/javase/24/docs/api/java.base/java/lang/classfile/package-summary.html) to emit a 427-byte class file with major version 61. The reader loads the four field names as constants, calls the scalar reader and writes four fixed slots. [Lookup.defineHiddenClass](https://docs.oracle.com/en/java/javase/17/docs/api/java.base/java/lang/invoke/MethodHandles.Lookup.html) defines it in the engine package. A stable, exactly typed [MethodHandle.invokeExact](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/lang/invoke/MethodHandle.html) invokes the method. HotSpot selects and compiles hot code to native instructions for the running machine.

The experiment runs the public GraphQL entry point with a validated document selecting 1,000 four-string map rows. It changes the list loop in a separate benchmark classpath. The fixture uses repeated references to the same immutable source map, a known singleton property registry, non-null strings and no listeners. It keeps cancellation and node accounting, calls the actual String coercer, and checks the complete result during setup. It hoists the four fetcher checks and assumes the registry is stable. A general data fetcher factory can change its result on every call. **The experiment is deliberately unsuitable for arbitrary operations.** It has no general fallback or contract coverage. It never runs in the shipped library.

### What survives reading the response?

The first test stopped at `ExecutionResult`. On Temurin 25 the standard V2 list took 218 µs and a hidden class with a deferred map took 42 µs. When a caller walked every result entry, the latter rose to 141 µs because it built the deferred maps. A second prototype lets the caller iterate the slots directly. It creates an ordinary insertion-ordered map only on mutation.

The following comparison includes a complete ordered `entrySet()` walk and consumes a hash of every entry. Two forks each used three 500 ms warm-ups and four 500 ms measurements. Times include the GraphQL call, result construction and traversal. Allocation includes the traversal. The ± values are JMH's reported errors. This is a test of Java iteration. JSON serialization, transport, arbitrary resolver calls and validation on cache misses are outside this measurement.

| Implementation | Java 25 µs | Java 25 kB/op | Java 17 µs | Java 17 kB/op |
| --- | ---: | ---: | ---: | ---: |
| General V2 | 252.77 ± 8.79 | 447.7 | 278.32 ± 8.15 | 408.1 |
| Fused Java loop, normal map | 167.60 ± 4.11 | 383.4 | 159.68 ± 2.41 | 343.9 |
| Hidden class, normal map | 126.52 ± 2.56 | 383.3 | 143.26 ± 34.44 | 343.8 |
| Fused Java loop, flat map | 51.53 ± 0.67 | 71.2 | 52.85 ± 0.56 | 71.7 |
| Hidden class, flat map | 50.34 ± 0.67 | 71.3 | 51.34 ± 0.52 | 71.7 |

On Java 25, combining specialization and a flat map cut execution plus traversal from 253 to 50 µs, **5.0× faster than general V2** with **84% fewer allocated bytes** for this particular shape. Keeping the normal map makes the generated method about 2× faster than V2 and 1.32× faster than the fused Java loop. The flat-map comparison isolates whether the compiler still earns its cost after changing the result layout.

**The ordinary Java loop with flat results captured almost all the measured benefit.** On that layout the hidden class saved 1.19 µs per 1,000 rows on Java 25, about 2.3%. Using the single observed link time plus the warmed emission cost would require approximately 640 executions just to recover those costs at that rate. Including cold emission gives about 4,800. Both estimates omit JIT warm-up and vary with class loading, so use per-operation feedback. On the normal map the generated version saved 41 µs per request over the fused loop. These are very different cases for deciding when to compile.

Do not multiply this ratio by the full engine speedup. The input is deliberately favorable. A map entry may be materialized if it escapes into another consumer. The experimental map still needs full view, mutation and serialization compatibility checks.


The first class emission took 5.0 ms. A batch of 5,000 emissions averaged 14.8 µs each, including warm-up. The first hidden-class resource load, definition and linkage in one Java 25 fork took 0.74 ms. These measurements exclude time for C2 to optimize the new code. Measure compilation on a background thread and compare cost to the gain over the best Java loop, using the same response representation. The break-even request count is total compile and warm-up cost divided by time saved per request. If the measured saving is zero or negative, leave the Java loop in place.

## Runtime choice

This screen ran the same Java 17 class files on Apple M1 Pro with 1 GiB fixed heaps. Versions were Temurin 17.0.19, 21.0.10, 25.0.5.1 and 27.0.1.1 and GraalVM CE 25.6.5.1. The Graal compiler was verified with `-XX:+EagerJVMCI -Djdk.graal.ShowConfiguration=info`. One fork per case, three 500 ms warm-ups and four 500 ms measurements. These are means in µs per operation.

| VM | 256 rows | Custom | Per-level DL | 1,000 rows | Fused loop | Hidden class |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| 17 | 33.10 | 54.18 | 234.92 | 242.78 | 133.59 | 136.47 |
| 21 | 33.64 | 39.60 | 232.98 | 173.00 | 104.57 | 103.41 |
| 25 | 35.59 | 35.21 | 210.26 | 218.33 | 134.19 | 92.93 |
| 27 | 30.63 | 35.06 | 210.87 | 180.66 | 149.18 | 116.88 |
| GraalVM CE 25 | 39.19 | 35.62 | 221.73 | 217.76 | 77.63 | 73.67 |

The first four columns of numbers use the general V2 engine. The last two specialize the same 1,000-row workload with normal maps. All stop at the returned result. Java 25 took about 35% less time than 17 on the custom fetcher test but took longer on the 256-row property test. Graal was fastest on the specialized loop and slower than HotSpot 25 on the general list. A short, single-fork VM ranking is especially sensitive to compilation timing and CPU frequency. The Java 17, 21, 25 and 27 contract runs matched the same 4,574 passing cases and 25 skips. Java 27 was an additional local test using an external Gradle init script.

### Compiler controls on Temurin 25

| Configuration | List µs / kB | Custom µs / kB | Per-level µs / kB |
| --- | ---: | ---: | ---: |
| Default | 35.59 / 84.3 | 35.21 / 250.2 | 210.26 / 834.1 |
| Compact headers | 36.88 / 71.6 | 34.29 / 223.1 | 208.21 / 738.4 |
| Larger inline budgets | 35.24 / 84.2 | 36.14 / 244.0 | — |
| Escape analysis off | 33.64 / 89.8 | 49.68 / 333.5 | — |

The inline experiment set `MaxInlineLevel=24`, `FreqInlineSize=600` and `MaxInlineSize=64` together. It provided no convincing speed improvement. `-XX:-DoEscapeAnalysis` is a diagnostic control. Its custom resolver penalty is consistent with the value of object elimination. `-XX:+UseCompactObjectHeaders` saved 11–15% in allocation here. Test it under real heap pressure before deployment. Avoid global inlining flag recommendations from a microbenchmark.


On the two-fork traversal test, the same generated flat-map path took 51.34 µs on Java 17 and 50.34 µs on Java 25. A 2% difference on one favorable shape gives little reason to require a newer runtime. Deployments dominated by custom resolvers have a stronger reason to benchmark an upgrade.

The [multi-release JAR specification](https://docs.oracle.com/en/java/javase/23/docs/specs/jar/jar.html#multi-release-jar-files) allows an internal emitter implementation for Java 24+ while keeping the public surface identical. A simpler first deployment is a build-time compiler for a persisted query manifest. A Java 25 build can emit portable bytes once. Java 17+ can link them using the existing Lookup API. A new minimum becomes attractive if live generation is essential on all deployments, or broad multi-fork results on real traffic justify it. An application can already run the same library on a faster JVM.

[Java 27 enables compact object headers by default](https://blogs.oracle.com/java/the-arrival-of-java-27). [Java 25 supports enabling them explicitly](https://docs.oracle.com/en/java/javase/25/gctuning/other-considerations.html). These can change object footprint without any source changes. Java 27's lazy constants remain a preview feature and the Vector API is incubating. Neither is a dependency for this design.

## Implementation sequence

1. **Prove stable bindings.** During preparation, classify each field using the registry's actual factory identity. Only the exact built-in singleton factory, stable visibility and an eligible field shape qualify. A single call returning a singleton proves nothing about the next call. Continue looking up dynamic factories per occurrence. Revalidate the effective schema and document on every lookup. Avoid reflection into private registry fields.
2. **Fuse simple projections in Java.** Compile a small immutable array of field descriptors per concrete object. The list loop operates on row source, offsets and ordered values. Check the source representation, field arguments, visibility, unboxer, instrumentation, node limits and cancellation. Read each property once. On unexpected values such as a future, a publisher, a null or a fetcher result, continue with the already-read value at that slot. Replay could invoke user code twice. Preserve exceptions, local context, original error path and null bubbling.
3. **Make iteration cheap.** Test a shared key layout plus an Object array per result and a small mutable Map implementation. Preserve ordering, nulls, entry views, iterator removal, entry updates, equality, explicit map factories and per-response isolation. Test real serializers, tree transforms, random access and a retained-heap workload. Keep the existing default map class until downstream compatibility has been checked. A direct JSON writer could be an additional transport optimization for callers that never request data maps. It cannot replace the existing `ExecutionResult.getData()` contract.
4. **Specialize only frequently reused shapes.** Generate a method for a repeated row, not an entire graph of callbacks. Keep an outer loop with separate calls for rare errors and asynchronous resumption. Store constants in generated bytecode or stable class data. Keep all request values in arguments or request-local frames. Use symbolic field names and indices from validated selections and a fixed instruction vocabulary. Avoid source interpolation, application-controlled method targets and arbitrary class loading. Check a shape fingerprint and effective schema before binding an offline artifact.
5. **Bound compilation and unloading.** Start with allowlisted persisted operations. Add a bounded queue with a single compilation per identity, an interpreter while compilation is pending, a per-schema byte budget and an eviction policy informed by time saved. A hidden class can unload independently of its loader when reachable handles and strong references are gone. Track class count, code-cache pressure, compilation CPU, deoptimization, misses, first-use latency and native memory. A cache of strong handles can retain the entire generated code path.
6. **Improve asynchronous execution independently.** Preserve a separate signal for the end of fetching at each DataLoader level. Allocate a continuation only on the first pending value, remember its slot, allow concurrent completions and settle parent values once. Preserve serial mutations, subscription event scopes, partial cancellation, non-null propagation, deferred delivery and instrumentation callbacks. For chained loaders, test enqueues during completion, synchronous batches and failures before considering any change to dispatch frequency.

## What helps the JIT

- Give frequently invoked resolvers distinct call sites. A generic loop that sees many receiver classes is harder to inline. Use separate property, scalar, ordinary resolver and asynchronous paths. Confirm receiver profiles and generated code under mixed operations. [JVM method dispatch measurements](https://shipilev.net/blog/2015/black-magic-method-dispatch/) show why receiver distributions matter.
- Keep short-lived objects inside small methods and allocate large public metadata objects only on paths that use them. A callback that retains an environment forces it to escape. C2's [escape analysis limitations](https://cr.openjdk.org/~cslucas/escape-analysis/EscapeAnalysis.html) include control-flow merges and inlining dependence. A final field alone does not guarantee scalar replacement.
- Keep generated methods small. Split wide selections at object boundaries and reuse code for identical row shapes. The [JVM class format](https://docs.oracle.com/javase/specs/jvms/se25/html/jvms-4.html#jvms-4.7.3) limits a method's code to less than 65,536 bytes. Practical JIT budgets are much smaller. [Spark's code-generation guidance](https://github.com/apache/spark/blob/master/docs/sql-performance-tuning.md) illustrates this problem. Monitor [jcmd compiler and code-cache diagnostics](https://docs.oracle.com/en/java/javase/25/docs/specs/man/jcmd.html) during mixed traffic.
- Consider an operation-specific continuation only where it stays synchronous for many fields. Keep the generic scheduler for asynchronous branches. Vectorization offers little for heterogeneous Java maps, arbitrary resolvers and branches. Test it only for genuinely homogeneous primitive lists with identical scalar semantics.

## Other compilation choices

| Technique | Decision |
| --- | --- |
| Class-file generation and HotSpot | First choice for repeated homogeneous shapes. A useful precedent is [graphql-jit](https://github.com/zalando-incubator/graphql-jit), whose compatibility restrictions illustrate why every optimized branch needs a fallback. |
| Method handles and lambdas | Useful for stable individual accessor bindings. Compare exact invocation with generated direct calls. Dynamic chains inside one shared loop still need profiling. |
| Graal JIT | A deployment experiment. Its [partial escape analysis and polymorphic inlining](https://www.graalvm.org/jdk25.6/reference-manual/java/compiler/) are relevant to lazy metadata and resolver calls. Compiler selection can change warm-up costs. |
| Truffle partial evaluation | [Specializing a stable interpreter](https://www.graalvm.org/dev/graalvm-as-a-platform/language-implementation-framework/PartialEvaluation/) is conceptually attractive. It introduces language-runtime dependencies outside the repository constraints. Apply the same idea with a small compiler for synchronous selections. |
| HotSpot AOT cache | [Java 25 AOT method profiling](https://docs.oracle.com/en/java/javase/25/migrate/significant-changes-jdk-25.html) targets startup and warm-up. Test it with representative application training if cold starts matter. It does not compile GraphQL queries into native executors. |
| Native Image or a native binary | Native Image is a separate deployment model. [Run-time class loading](https://www.graalvm.org/dev/reference-manual/native-image/runtime-class-loading/) has separate constraints. A native library called through [FFM](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/lang/foreign/Linker.Option.html) would have to cross back to Java for resolvers, contexts and result objects. Only isolate a whole primitive kernel if profiling proves it dominates. |

## Acceptance criteria for promotion

Run every supported contract suite in both modes with route counters. Add a forced compiled route for eligible fixtures, log fallback reasons and fail if the expected route was never entered. Exercise one, two and many selection shapes, polymorphic fetchers, cold and evicted operations, schema replacement, custom visibility, non-map sources, aliases, invalid scalar data and paused futures. Compare data, error order and location, node counts, resolver and observer invocations. Benchmark realistic result consumption, allocation, retained heap, time to first result and p95/p99 under load. A production default needs repeatable improvement over the best compatible Java implementation under those conditions.
