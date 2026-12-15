# Execution V2 measurements

V2 is opt-in. The [engine guide](execution-v2.md) covers configuration, supported fast paths and benchmark commands. The implementation runs on Java 17 and uses the existing schema and public API. These measurements cover in-process GraphQL execution on a single machine.

For 256 two-field maps, V2 took **10.914 ± 0.047 µs** against 79.878 ± 0.525 µs for the PR and 16.780 ± 1.097 µs for the earlier V2 build. That is **7.32×** the speed of the PR and **89% less allocation**. The larger nested fixture took 63.82 µs, a 4.35× speedup over the PR and 1.34× over earlier V2.

Parsing and validating a fresh query took 7.254 ± 0.091 µs on V2 and 7.282 ± 0.042 µs on the PR. Most gains come from reusable operations and repeated work within results. Measure your actual mix of parsing, resolver latency and serialization before predicting service throughput.

## What changed the most

* Bindings, ordered keys, field types and child selections move out of per-row resolution. Each application factory and type resolver still runs when required. The execution path can defer steps, paths, directives and selection helpers while keeping an independent environment for an escaping resolver.
* Built-in property reads write directly into the final map when every field permits it. Unusual values enter normal completion without repeating a read. A broader experiment that eagerly assembled all resolver maps increased the all-pending trial from 47.9 to 53.3 µs. The retained version restricts direct writes to known property fields.
* A bounded set of JVM readers specializes hot scalar lists. Alias and property strings are bound outside generated code. Sixty-four differently aliased documents used one reader definition, down from 64 in the earlier prototype. Deep nesting, dispatch, tracing and asynchronous completion also benefit from changes in ordinary Java.
* Indexed counters track per-level dispatch. One pending slot needs no sibling barrier. The tracer can capture the path of a property without constructing a full environment. A request that includes introspection fields still checks the live policy.

## Java 25 timings

The baseline is [PR 4585](https://github.com/graphql-java/graphql-java/pull/4585) at `1613d417524ba3b70cab51635f7b74c86093cb1e`. Earlier V2 is the working implementation before this iteration. V2 is the final combined build. Each baseline retained its library classes byte for byte. We added the same JMH fixtures to all three builds. Comparing with the original PR includes the effect of common improvements that also apply with V2 disabled.

The main runs used JMH 1.37, Corretto 25.0.2 on an Apple M1 Pro, one worker, a fixed 1 GiB heap and the GC profiler. Each configuration ran in three JVM forks with five one-second warm-ups and seven one-second measurements per fork. The tables use mean wall time per operation and allocated bytes per operation. Ratios above one favor V2. Values marked ± use JMH's reported error. Timing differences of a few percent can depend on host load or JIT decisions.

| Workload | PR µs | Earlier V2 µs | V2 µs | Vs PR | Vs earlier | PR B/op | V2 B/op |
|---|---:|---:|---:|---:|---:|---:|---:|
| One scalar | 0.550 | 0.476 | 0.337 | 1.63× | 1.41× | 3,755 | 2,064 |
| 128 scalar aliases | 11.09 | 3.51 | 1.97 | 5.62× | 1.78× | 42,933 | 8,664 |
| 32 nested children | 10.14 | 5.70 | 2.21 | 4.58× | 2.57× | 53,939 | 10,120 |
| 256 two-field maps | 79.88 | 16.78 | 10.91 | 7.32× | 1.54× | 451,209 | 48,555 |
| 256 interfaces | 77.13 | 25.10 | 14.25 | 5.41× | 1.76× | 381,966 | 42,699 |
| 256 union members | 62.07 | 23.75 | 12.81 | 4.85× | 1.85× | 339,899 | 36,603 |
| 256 custom resolvers | 52.78 | 32.98 | 19.62 | 2.69× | 1.68× | 442,336 | 93,765 |
| 256 completed futures | 79.18 | 36.26 | 17.60 | 4.50× | 2.06× | 566,419 | 93,755 |
| Per-level DataLoader | 236.3 | 169.8 | 86.96 | 2.72× | 1.95× | 993,948 | 316,838 |
| Built-in tracing | 172.3 | 154.3 | 69.53 | 2.48× | 2.22× | 1,086,325 | 382,587 |
| Nested fixture | 277.9 | 85.29 | 63.82 | 4.35× | 1.34× | 1,137,722 | 190,487 |
| Exhausted DataLoader | 490.0 | 243.1 | 185.6 | 2.64× | 1.31× | 1,744,993 | 583,334 |
| 1 pending of 256 | 78.98 | 35.58 | 17.97 | 4.40× | 1.98× | 603,228 | 104,480 |
| 256 pending of 256 | 128.9 | 94.65 | 42.92 | 3.00× | 2.21× | 713,026 | 202,424 |

Both nested fixtures returned 2,032 non-null scalar values. We checked the ordered response digest against the PR with each engine. The pending-future fixture completes outstanding requests in reverse order after traversal. It excludes network and backend latency.

| Workload | PR µs | Earlier V2 µs | V2 µs | Vs PR | Vs earlier | PR B/op | V2 B/op |
|---|---:|---:|---:|---:|---:|---:|---:|
| Two-field maps | 154.7 | 29.71 | 20.43 | 7.57× | 1.45× | 919,579 | 94,723 |
| Java beans | 161.0 | 60.55 | 24.93 | 6.46× | 2.43× | 950,381 | 113,296 |
| Records | 158.0 | 59.77 | 25.23 | 6.26× | 2.37× | 950,348 | 113,286 |
| Alternating beans and records | 161.2 | 63.64 | 26.06 | 6.19× | 2.44× | 950,401 | 113,395 |
| Four mixed fields | 271.0 | 48.24 | 32.59 | 8.31× | 1.48× | 1,308,733 | 143,875 |
| 2,048 integers | 43.35 | 22.86 | 14.96 | 2.90× | 1.53× | 346,179 | 10,616 |
| Cached document | 0.938 | 0.606 | 0.411 | 2.28× | 1.48× | 5,688 | 2,520 |
| Cached with Boolean variable | 1.000 | 1.04 | 0.542 | 1.84× | 1.92× | 6,113 | 3,347 |
| Parse and validate each time | 7.28 | 7.44 | 7.25 | 1.00× | 1.03× | 47,685 | 47,128 |

The source fixtures use 512 rows, apart from the integer list. The conditional query alternates a Boolean variable on the same document. The uncached query includes parsing and validation.

## Concurrency and latency distribution

The initial integrated build reached 3.12 million requests per second for one scalar across four workers. The PR reached 3.96 million. After changing the ID generator the final build reached **9.98 million** (2.52× the PR). The remaining workloads also share a GraphQL instance and a validated document across four workers. Each request builds fresh input.

| Four threads | PR ops/s | Earlier V2 ops/s | V2 ops/s | Vs PR | Vs earlier | PR B/op | V2 B/op |
|---|---:|---:|---:|---:|---:|---:|---:|
| One scalar | 3,960,737 | 3,629,358 | 9,978,352 | 2.52× | 2.75× | 3,899 | 2,160 |
| 256 custom resolvers | 56,044 | 122,823 | 220,438 | 3.93× | 1.79× | 488,107 | 93,757 |
| 256 two-field maps | 46,573 | 241,883 | 339,030 | 7.28× | 1.40× | 460,736 | 48,565 |
| Per-level DataLoader | 15,471 | 21,861 | 43,302 | 2.80× | 1.98× | 991,873 | 316,846 |

The single-worker percentiles below are in µs from separate sample-time runs with two forks, three one-second warm-ups and five one-second measurements. They exclude service queueing and network time.

| Workload | PR p50 | V2 p50 | PR p99 | Earlier V2 p99 | V2 p99 | p99 ratio |
|---|---:|---:|---:|---:|---:|---:|
| 256 two-field maps | 78.98 | 10.62 | 110.2 | 25.98 | 18.21 | 6.05× |
| 256 custom resolvers | 56.77 | 18.78 | 84.74 | 54.46 | 29.95 | 2.83× |
| Per-level DataLoader | 230.1 | 84.10 | 324.6 | 224.8 | 116.1 | 2.80× |
| 32 nested children | 10.00 | 2.16 | 18.40 | 11.20 | 3.50 | 5.26× |
| Nested fixture | 278.0 | 62.14 | 352.8 | 114.7 | 84.48 | 4.18× |
| Exhausted DataLoader | 471.0 | 179.5 | 619.5 | 354.8 | 263.7 | 2.35× |

### Isolating the ID generator

Changing just the shared random generator removed contention on tiny requests. The selected generator uses two random starting values and the JDK's thread-local generator. The per-worker alternative was faster in a pool and much slower when each request started a fresh virtual thread.

| Generator | 1 worker | 4 workers | Virtual run 1 | Virtual run 2 |
|---|---:|---:|---:|---:|
| Shared Random | 2.72 | 2.94 | 2.06 | 2.47 |
| ThreadLocalRandom with initial random values | 3.02 | 9.76 | 2.44 | 2.73 |
| Per-worker SplittableRandom | 2.92 | 11.23 | 0.95 | 1.04 |

Units are millions of requests per second. The first two columns use the preceding integrated build with only ID generation varied, three forks and four warm-up and six measurement iterations of 700 ms. Each virtual-thread column is the median of eight 100,000-request batches after five warm-ups in an independent Java 25 process with scheduler parallelism four. Virtual results include thread creation. The concurrency test also checked 16,384 distinct, parseable execution IDs. The API continues to treat IDs as opaque.

## Reading and serializing the result

The list fixture repeats a four-string source map 1,000 times. Return measures engine execution, while walk also hashes every entry. The JSON fixture uses 512 distinct maps, mixed fields, and a byte-for-byte comparison against the standard executor in setup.

| Workload | PR µs | Earlier V2 µs | V2 µs | Vs PR | Vs earlier | PR B/op | V2 B/op |
|---|---:|---:|---:|---:|---:|---:|---:|
| Return with generated reader | 500.9 | 139.9 | 90.31 | 5.55× | 1.55× | 2,529,985 | 278,705 |
| Return with Java loop | 500.9 | 138.5 | 91.25 | 5.49× | 1.52× | 2,529,985 | 278,753 |
| Return with optional flat map | 500.9 | 61.21 | 50.72 | 9.88× | 1.21× | 2,529,985 | 70,664 |
| Walk with generated reader | 558.8 | 168.8 | 121.0 | 4.62× | 1.40× | 2,553,988 | 302,696 |
| Walk with Java loop | 558.8 | 162.6 | 121.8 | 4.59× | 1.33× | 2,553,988 | 302,673 |
| Walk with optional flat map | 558.8 | 78.34 | 66.64 | 8.39× | 1.18× | 2,553,988 | 70,664 |
| JSON, 1 query, 4 fields | 341.1 | 144.0 | 118.1 | 2.89× | 1.22× | 1,391,908 | 227,093 |
| JSON, 1 query, 16 fields | 1,351.4 | 471.9 | 455.6 | 2.97× | 1.04× | 4,009,572 | 734,403 |
| JSON, 16 queries, 4 fields | 342.3 | 155.7 | 123.2 | 2.78× | 1.26× | 1,393,497 | 228,466 |
| JSON, 16 queries, 16 fields | 1,395.4 | 505.7 | 467.7 | 2.98× | 1.08× | 4,015,311 | 739,946 |

With 16 rotating queries selecting four mixed fields, execution plus JSON encoding took 123.2 µs against 342.3 µs on the PR (2.78×). The optional flat response trades a smaller footprint for a different concrete map type and different traversal costs. In the 16-operation, four-field case, flat maps reduced allocation from 228 KB to 183 KB and increased encoding plus execution time from 123 to 146 µs. The default remains `LinkedHashMap`.

| Operations | Fields | Ordered µs | Flat µs | Ordered B/op | Flat B/op |
|---|---:|---:|---:|---:|---:|
| 1 | 4 | 118.1 | 141.2 | 227,093 | 182,040 |
| 1 | 16 | 455.6 | 480.3 | 734,403 | 566,507 |
| 16 | 4 | 123.2 | 145.5 | 228,466 | 183,426 |
| 16 | 16 | 467.7 | 496.0 | 739,946 | 572,048 |

### Reader compilation

Here the control is the Java loop inside V2 with the same default response factory. Automatic compilation uses the normal eligibility checks. The 16-operation runs rotate query aliases within one engine. Measurements use three forks with four warm-ups and six measurements of 800 ms each. The ratio is loop time divided by automatic time.

| 512 rows | Loop µs | Auto µs | Ratio | 16 ops loop µs | 16 ops auto µs | Ratio |
|---|---:|---:|---:|---:|---:|---:|
| Execute, 2 fields | 26.27 | 21.87 | 1.20× | 25.35 | 24.50 | 1.03× |
| Execute, 4 fields | 42.73 | 33.35 | 1.28× | 39.57 | 36.97 | 1.07× |
| Execute, 8 fields | 80.46 | 66.59 | 1.21× | 60.49 | 64.95 | 0.93× |
| Execute, 16 fields | 161.9 | 138.0 | 1.17× | 131.1 | 140.7 | 0.93× |
| With JSON, 4 fields | 120.1 | 117.9 | 1.02× | 126.3 | 123.0 | 1.03× |
| With JSON, 16 fields | 453.3 | 440.6 | 1.03× | 438.3 | 469.2 | 0.93× |

A stable, repeated mixed projection benefited from code generation at all four widths. The benefit was much smaller once JSON was included. When rotating 16 aliases of an eight-field query, the Java loop took 60.49 µs and automatic compilation took 64.95 µs. The 16-field comparison had a wide error interval. Keep an explicit loop control when measuring a service. Set `graphql.execution.v2.compile` to `false` in request context for operations where the loop wins, or disable compilation globally while retaining planned execution.

A separate Java 25 diagnostic run used `-XX:+LogCompilation` and rotated 16 documents per width. Each fork compiled one generated class at tier 4. For four fields, HotSpot discarded two early versions on speculative class checks and installed a replacement within the first second. The last tier 4 reader remained active in each log. The timing table excludes logging. It measures steady state and does not include the total cost of bringing up the JVM.

A repeat reversed the order of the modes and used four forks with five warm-ups and six measurements of one second each. Each worker rotated 16 documents.

| Fields | Loop µs | Auto µs | Loop / auto |
|---|---:|---:|---:|
| 8 | 60.955 ± 0.284 | 65.041 ± 0.522 | 0.94× |
| 16 | 141.13 ± 2.52 | 141.59 ± 0.83 | 1.00× |

The eight-field slowdown repeated. At 16 fields, the means converged to within 0.5 µs. The result supports measuring query diversity before choosing whether to compile an operation. The built-in threshold accounts for reuse and batch size. It does not predict the relative speed of both paths on a particular host.

## Memory retained after execution

The heap probe kept the input rows alive and measured the change after releasing a batch of 1,000-row responses. Across three runs with Serial GC, the ordinary map released **300,168 bytes per result** for both engines. The flat map released **68,120 bytes**, about 77% less. Most of the default response survives until its consumer releases it. Lower allocation during execution mainly reduces transient garbage.

With documents held separately, 128 simple operations added approximately 232 KB per engine. The conditional fixture with two variants added approximately 432 KB. These estimates average 32 engines. After provider eviction, a 1,024-operation stream left 128 documents reachable under the default cap. All were released when the engines were dropped. Larger documents and more concrete types can cost more per entry.

## JVM comparison

Each value shows V2 µs per operation and the speedup over the PR on the same JVM. Java 17.0.19, 21.0.10 and 27.0.1.1 used two forks with four warm-ups and five measurements of 700 ms each. Java 25 uses the longer main run. This compares deployed runtimes on this machine. It cannot isolate the effects of changing the source language level.

| JDK | Nested | Exhausted DataLoader | 256 maps | Walk 1,000 rows | 256 pending |
|---|---:|---:|---:|---:|---:|
| 17 | 73.85 (4.93×) | 206.5 (2.64×) | 12.91 (8.04×) | 102.7 (6.68×) | 45.22 (3.69×) |
| 21 | 63.93 (4.98×) | 202.7 (2.52×) | 11.07 (7.76×) | 93.25 (6.19×) | 44.42 (3.47×) |
| 25 | 63.82 (4.35×) | 185.6 (2.64×) | 10.91 (7.32×) | 121.0 (4.62×) | 42.92 (3.00×) |
| 27 | 74.89 (3.36×) | 176.1 (2.50×) | 11.14 (6.82×) | 103.3 (4.87×) | 41.71 (3.14×) |

**Keep Java 17 as the library minimum.** All four JVMs compiled the same Java 17 readers at HotSpot tier 4. Java 21 had the lowest time for walking 1,000 rows. Java 25 performed well on the nested query. Java 27 had the lowest exhausted-dispatch time and allocated about 13% fewer bytes than Java 25 in that fixture. Applications can use a newer runtime with the same JAR. This comparison provides no reason to require a version-specific implementation.

### Resolver metadata

The same custom resolver ran over 256 rows. In the second case it also passed the environment getters to a JMH black hole, including the step, path-bearing metadata, directives, selection set, arguments, variables, document, schema and registry. This measures access to the helpers. It does not traverse a normalized selection tree. Two forks used four warm-up and six measurement iterations of 750 ms.

| Resolver | PR µs | Earlier V2 µs | V2 µs | Vs PR | PR B/op | V2 B/op |
|---|---:|---:|---:|---:|---:|---:|
| Source only | 50.83 | 31.36 | 16.81 | 3.02× | 442,417 | 93,760 |
| Read environment getters | 55.37 | 35.71 | 33.06 | 1.67× | 456,623 | 235,218 |

### Sharing call sites across queries

A separate fixture rotates 16 documents within one engine and worker. One run uses distinct four-string maps. The other interleaves widths, nested properties, ordinary and asynchronous resolvers, beans, records and a single scalar. Each benchmark invocation executes one operation. This exercises shared JIT profiles across selections in each fork.

| Traffic | PR µs | Earlier V2 µs | Loop µs | Auto µs | PR / auto | Loop / auto |
|---|---:|---:|---:|---:|---:|---:|
| Distinct string maps | 141.2 | 27.58 | 19.84 | 18.47 | 7.65× | 1.07× |
| Interleaved selections | 140.4 | 39.77 | 26.18 | 24.39 | 5.75× | 1.07× |

### Reuse under churn

Each row represents 16,384 requests with 128 rows per request. Uniform draws use seed 4585. The skewed case routes four out of five requests to one document and draws the remainder uniformly. The compiler runs in the background, so the number of compiled batches can vary. Evictions count misses after the cache fills.

With 1,024 equally likely documents, the default capacity hit 12.7% of the time. Increasing the limit to 1,024 raised that to 93.8%. No individual document reached the compilation threshold under either setting. In the skewed stream the hot query did compile. Size the plan cache for the active documents and consider compilation separately.

| Capacity | Documents | Traffic | Hit rate | Evictions | Compiled batches |
|---|---:|---:|---:|---:|---:|
| 128 | 1 | uniform | 100.0% | 0 | 16306 |
| 128 | 1 | skew | 100.0% | 0 | 16317 |
| 128 | 32 | uniform | 99.8% | 0 | 14333 |
| 128 | 32 | skew | 99.8% | 0 | 14336 |
| 128 | 128 | uniform | 99.2% | 0 | 8189 |
| 128 | 128 | skew | 99.2% | 0 | 13073 |
| 128 | 1024 | uniform | 12.7% | 14181 | 0 |
| 128 | 1024 | skew | 82.4% | 2755 | 11593 |
| 1024 | 1024 | uniform | 93.8% | 0 | 0 |
| 1024 | 1024 | skew | 94.0% | 0 | 13047 |

The timing probe cycles through 1,024 operations in order or concentrates four requests out of five on the first operation. The skewed timing probe uses a deterministic cycle. Larger caches retain more documents.

| Traffic | PR µs | 128 entries µs | 1,024 entries µs |
|---|---:|---:|---:|
| plain | 0.917 ± 0.025 | 0.880 ± 0.039 | 0.518 ± 0.014 |
| skewed | 0.981 ± 0.021 | 0.557 ± 0.005 | 0.501 ± 0.010 |

### Compact object headers

These exploratory Java 25 runs used `-XX:+UseCompactObjectHeaders`. The library sets no VM flags. The alternate configuration used two shorter forks. Repeat with your deployment JVM before choosing the flag.

| Fixture | Default µs | Compact µs | Default B/op | Compact B/op |
|---|---:|---:|---:|---:|
| Scalar | 0.337 ± 0.002 | 0.316 ± 0.002 | 2,064 | 1,816 |
| Two-field maps | 10.914 ± 0.047 | 10.378 ± 0.386 | 48,555 | 42,144 |
| Custom resolvers | 19.623 ± 0.952 | 18.878 ± 1.097 | 93,765 | 83,240 |
| Nested | 63.822 ± 0.737 | 62.126 ± 0.517 | 190,487 | 168,796 |
| Walk 1,000 | 120.96 ± 0.64 | 121.04 ± 1.02 | 302,696 | 254,417 |

### Default path after shared changes

The middle column uses the updated library with V2 disabled. This includes the effect of shared changes, including the new ID generator. The shorter screen suggested slowdowns for custom resolvers and the nested fixture.

| Fixture | PR µs | V2 disabled µs | V2 enabled µs |
|---|---:|---:|---:|
| Scalar | 0.550 | 0.504 | 0.337 |
| Two-field maps | 79.88 | 78.58 | 10.91 |
| Custom resolvers | 52.78 | 58.55 | 19.62 |
| Per-level | 236.3 | 220.9 | 86.96 |
| Nested | 277.9 | 320.1 | 63.82 |

The matched follow-up alternated the original PR and the updated default path for each workload. Both used three forks with five warm-ups and seven measurements of one second each.

| Fixture | PR µs | V2 disabled µs | PR / disabled |
|---|---:|---:|---:|
| Custom resolvers | 53.883 ± 0.461 | 58.323 ± 0.204 | 0.92× |
| Nested | 293.66 ± 3.21 | 314.75 ± 1.20 | 0.93× |

**The original path regressed in both follow-up cases.** With V2 disabled, the updated build took 8.2% longer on the custom-resolver workload and 7.2% longer on the nested fixture. Both improved with V2 enabled. The comparison did not isolate which shared change caused the default-path regressions. Investigate those changes before treating this branch as a performance upgrade for applications that leave V2 disabled.

A shorter diagnostic replaced just the two strategy classes with their PR versions on a temporary classpath. The nested mean moved from 319 to 305 µs, with overlapping error intervals. Reverting the environment implementation separately gave 310 µs. These comparisons point to shared execution code for follow-up. Neither result establishes a single cause.

The additional screens for cache size, VM flags and engine selection used two forks, three warm-ups and five measurements of 600 ms each. The original 128-entry run used one-second iterations. These are directional comparisons.

## Compatibility checks

| Check | Observed outcome |
|---|---|
| V2 root suite on Java 17, 21 and 25 | 6,259 passed, 6 skipped on each |
| Contract suite on Java 17, 21, 25 and 27 | 4,574 passed, 25 skipped on each. Every test name and outcome matched the PR reference |
| Focused Spock specs on Java 17, 21, 25 and 27 | 77 passed on each |
| Reactive Streams TestNG on Java 17, 21 and 25 | 141 passed and 49 expected skips on each |
| Default engine on Java 25 | 6,259 library tests and 4,574 contracts passed, with 6 and 25 skips respectively |
| Public and protected JVM descriptors | All 7,361 existing signatures across 911 classes preserved. There were 21 additions on existing classes |
| Packaged JAR | On all four JVMs a client compiled against the PR ran with its protected fetch override. A separate 150-request probe with `-Xverify:all` checked whole results and executed 16,800 rows through generated code |

The packaged JAR also returned identical data on every JVM with compilation disabled, with the operation cache disabled and with V2 disabled. With compilation disabled, 149 of 150 requests reused the plan. With caching disabled, all 30,000 rows ran through the ordinary projection loop.

Each traced contract run logged 1,492 direct queries, 145 queries using per-level dispatch, 1,830 queries requiring full field metadata, 563 serial strategy entries, 76 subscription entries and 16 custom strategy selections. A single test may perform several requests. Some stop before execution. The implementation preserves custom strategy hooks and keeps full metadata paths for features that need them. These checks cover the supplied fixtures and sampled clients. Applications can supply additional behaviors outside that coverage.

Java 27 used a temporary test task. No new dependency, schema rewrite, native library or minimum runtime increase is required.
