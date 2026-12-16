# Executing requests faster

This branch replaces the internals behind `GraphQL.execute`: parsing, validation, coercion of variables and arguments, and
the execution engine. The public API is unchanged, there are no new dependencies, and Java 17 is still the minimum. Nothing has
to be switched on. The contract tests of [#4585](https://github.com/graphql-java/graphql-java/pull/4585) pass unmodified.

Schema building, AST printing and normalized operations are untouched, and `GraphQLSchema` is used as it is.

## Results

Measured in process with JMH: one thread, 4 GB heap, Xeon 6975P-C, two JVMs per number. The original is `1613d4175`, the head of
#4585. #4587 is Andi's planned engine at `261b2ead0`, switched on with `-Dgraphql.execution.v2=true`. Documents are cached unless noted.
Times are microseconds per request on Java 25; bytes are what a request allocates compared with the original.

| Benchmark | Original | #4587 | This branch | Speedup | Bytes |
| --- | ---: | ---: | ---: | ---: | ---: |
| 1,000 nested objects | 1,578 | 730 | 262 | 6.0x | 14% |
| 1,000 objects, field with arguments | 708 | 391 | 115 | 6.1x | 11% |
| 2,000 objects behind a union | 1,290 | 458 | 158 | 8.2x | 9% |
| 100 objects with pending futures | 183 | 77 | 35 | 5.2x | 16% |
| 256 maps, two fields | 72 | 11.4 | 10.3 | 7.0x | 10% |
| 256 custom data fetchers | 50 | 15.6 | 11.2 | 4.4x | 15% |
| DataLoader, per level | 260 | 99 | 75 | 3.5x | 22% |
| Built-in tracing | 175 | 83 | 78 | 2.3x | 32% |
| 512 maps, four fields, with JSON encoding | 325 | 120 | 130 | 2.5x | 16% |
| Small query | 0.82 | 0.40 | 0.24 | 3.4x | 31% |
| Small queries, 1,024 in rotation | 0.88 | 0.96 | 0.34 | 2.6x | 31% |
| Typical query, parsed and validated each time | 35.7 | 32.6 | 8.8 | 4.1x | 19% |
| Parsing a typical query | 17.7 | 17.6 | 1.8 | 9.8x | 7% |
| Parsing a 70 KB query | 3,145 | 3,206 | 359 | 8.8x | 9% |
| Validating a typical query | 10.3 | 9.6 | 3.1 | 3.3x | 24% |
| Validating a 70 KB query | 4,106 | 4,125 | 1,666 | 2.5x | 14% |
| Parsing a schema (SDL) | 9,206 | 9,069 | 9,142 | 1.0x | 99% |

How far this goes:

- **It does not beat #4587 everywhere.** With JSON encoding #4587 is faster (120 against 130 µs). With a single pending future among 256 values,
  and on deeply nested objects, the two are level. On Java 21 #4587 is faster in two of its own benchmarks: custom data fetchers (31 against 36 µs) and deep nesting (4.0
  against 4.5 µs). In the others we ran there this branch is level or faster, for example 680 against 2,241 µs for the nested objects.
- **Instrumentations that watch every step gain little:** between 1.1x and 1.4x on the nested objects. If they only watch the fetching of fields it is
  about 3.3x.
- **This is only the library's own work.** A service that mostly waits for other systems will see much less of it.
- The machine is shared. Benchmarks that were visibly disturbed were repeated with four or five JVMs per build, taking turns.

## What changed

| Part | Before | Now |
| --- | --- | --- |
| Parsing an operation | ANTLR tokens and a parse tree, then the AST | `OperationParser` goes from text straight to the AST. ANTLR parses anything it is not sure about |
| Validation | A set of fields for every response name of every selection | `MergedFieldsPreCheck` first decides whether there can be a problem at all. If so, the original check runs and reports it. The first check has a work budget, so it cannot add more than a small part that grows with the document |
| Arguments | Coerced again for every object | `PreparedArguments` does once what depends only on the schema and the document |
| Selected fields | Collected again for every object of a list | `ExecutionPlan` keeps them per field and object type, and for later requests with the same `PreparsedDocumentEntry` |
| Executing a field | About a dozen objects that describe the step, whether or not anybody looks | `PlannedExecution` creates paths, step infos and environments when user code or an error asks for them |
| Asynchronous fields | A tree of futures per object and list | Each object counts the parts it waits for. The only futures are those of data fetchers |
| Reading properties | A cache key and up to four map lookups per read | One class comparison for the classes a field has already seen |
| Instrumentation | Every callback is prepared and called | Callbacks that no instrumentation implements are skipped, also inside a chain |
| DataLoader dispatch | Maps and a new state object per update | One atomic number per level |
| Execution ids | One random generator shared by all threads | No shared state |

Three of the ideas come from Andi's planned engine in [#4587](https://github.com/graphql-java/graphql-java/pull/4587): writing plain
objects straight into the response map, taking values of the built-in scalars as they are, and tracing without building
environments.

## When the fast path is used

`PlannedExecution` is used when nobody can observe the steps it leaves out. Otherwise the methods of `ExecutionStrategy` run as
before, and still benefit from the shared plans, the parser, validation and coercion. The original path is used when:

- the query strategy is not exactly `AsyncExecutionStrategy`. A subclass keeps all of its hooks;
- for the root fields of mutations and subscriptions, which have strategies of their own. The objects below them can use the fast path;
- an instrumentation implements a callback for strategies, objects, or the execution or completion of fields. Watching only the
  *fetching* of fields is supported, which is what tracing and metrics usually do;
- the schema has a custom `GraphqlFieldVisibility`, since its answers may change;
- profiling or an `EngineRunningObserver` is active;
- `@defer` support is on, or a `ConditionalNodeDecision` is present.

These settings can change while a request runs, and the engine follows them at the same moments as before.

## Behaviour that differs

Each of these was found by comparing builds and kept on purpose.

| Situation | Before | Now |
| --- | --- | --- |
| A `ResponseMapFactory` throws for an object with asynchronous fields | The request never completes | It fails with that exception |
| A later member of an instrumentation chain throws an `Error` from `instrumentExecutionResult` | The request never completes | It fails with that error |
| `NonNullableFieldWasNullException` on the fast path | Has a stack trace | Has none. The error in the response is the same |
| A custom rule predicate for validation | Asked at every node | Asked once per rule |
| A custom `GraphqlFieldVisibility` | Asked several times for the same field during validation | Asked at most once per type and field name in one validation |
| Documents built by hand with a null argument value or null children | Some fail with a `NullPointerException` | Some of these no longer fail |

Costs to know about:

- A document with a syntax error is parsed twice, by the new parser and then by ANTLR, because the error messages come from ANTLR. If the error is
  at the end of the document that adds 10 to 25% to the time it takes to reject it. It is still faster than parsing a valid document of that size was before.
- Each `GraphQL` instance keeps the plans of recently used cached documents, up to a fixed total size of 16 MB. With more
  documents than fit, some requests plan again, which is still faster than before. The plans go away with the `GraphQL` instance.

Parsed documents and `PreparsedDocumentEntry` objects can be exchanged with the original build in both directions, so a shared
cache keeps working during a rollout.

## What the public API still costs

No public API was changed. These are the places where it sets the limit:

- **Response maps.** `ResponseMapFactory` documents `LinkedHashMap` as the default, and its maps are now more than half of what large
  responses allocate. A compact map would save most of that. #4587 measured one: it makes execution faster, but execution and
  JSON encoding together slower (118 to 141 µs), so there is no case for changing the default.
- **Instrumentations that watch every step.** Their callbacks receive `ExecutionStrategyParameters`, `ExecutionStepInfo` and
  `FieldValueInfo`, so these have to be built. Such requests gain 1.1x to 1.4x instead of about 6x.
- **A mutable `GraphQLContext`.** Any code can add a limit or a setting during a request, so the engine cannot check once at the start. It
  now remembers whether such a key was ever added, which makes the check cheap.

## How it was checked

The contract tests say what must stay the same, but not what happens on inputs they do not cover. So most of the evidence
comes from running this build and the original side by side on the same inputs and comparing everything that can be observed.
See [harness/README.md](harness/README.md) for the tools.

- **Differential tests** generate documents, operations, schemas, fetchers that fail, block, batch or cancel, and settings that change
  at random moments. They compare results, errors, the order of every call to user code, allocation, processing time, serialized
  forms, and whether the class loader can be unloaded.
- **Independent reviews.** Each area was reviewed by somebody who had not written it and was told to assume there was a mistake. Most
  of what they found was outside the contract tests:
  - property reads that kept graphql-java's class loader alive;
  - settings that were ignored when they changed during a request;
  - documents that were cheap to reject before and became very expensive to validate, up to 54 seconds for 2 KB. After four such
    findings that check got its work budget, which bounds the cost whatever the document looks like;
  - futures returned by a custom `ValueUnboxer` that were not awaited;
  - plans that filled the heap of a service with thousands of cached documents.
- **What came of that.** Every such case is now part of the differential tests.

## Problems in the original that are still there

Two rare hangs turned up while comparing the builds. They happen in both #4585 and this branch, and were left alone:

- With DataLoader chaining on, a request can wait forever: about 3 times in 10 million requests with many threads on one `GraphQL`. The likely cause is
  in java-dataloader, which makes the future visible in its cache before it queues the key.
- With partial results on cancellation, a request that is cancelled after one of its values has failed can wait forever. `Async.CombinedBuilder.await`
  calls `join()` on the failed future inside a callback. Master has fixed this since #4585 branched off (`ea91b88b9`); this branch does not have that
  commit yet.

## Before this can be merged into master

The branch is based on #4585. Master has five more commits in the library since then. Merging them has two small conflicts, in `Execution`
and `ExecutionStrategy`, and two of them need the same change in `PlannedExecution`, which copies behaviour that they change:

- `ea91b88b9` fixes the second hang above in `Async`. `PlannedExecution` has its own copy of taking partial results and needs the same fix: a
  field or value that failed with the cancellation becomes null, and any other failure makes the object fail.
- `589bd27cb` adds `InstrumentationFieldFetchParameters.getPath()`, which reads the strategy parameters. `PlannedExecution` passes those of the
  object, so it has to answer with the path of the field.
- `748f1afb1` completes the instrumentation context of the operation when the strategy throws. That happens in `Execution`, which both paths
  share, so the merge is enough.
- `7fb4b18a4` and `878dc9cfa` change `@defer`, for which the original path is always used.

A merge with these changes, and tests that run them on both paths, has been prepared separately so that this diff stays against #4585.

Against master at `4adb00b1d` the speedups are the same as in the table above, for example 1,498 to 255 µs for the nested objects and 38.0 to 8.4 µs for the
typical query that is parsed and validated each time.
