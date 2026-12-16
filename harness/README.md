# Reimplementation harness

Tools for replacing GraphQL Java's internals with faster ones without changing what users can observe.
The reference is commit `1613d4175` (the head of PR #4585, which adds the contract tests).

| Question | Tool |
| --- | --- |
| Is it still GraphQL Java? | `gate.sh`: unmodified contract tests plus a public API compatibility check |
| Does it behave the same on inputs no test covers? | `differential/`: runs both builds in one JVM and compares every result |
| Is it faster? | `bench.py`: runs the same JMH benchmarks from both builds and compares time and bytes per operation |

## Setup

Build the reference once, from a separate checkout that also has this branch's `src/jmh`:

```bash
git worktree add ../baseline 1613d4175
cp src/jmh/java/benchmark/{Parser,Engine}Benchmark.java ../baseline/src/jmh/java/benchmark/
(cd ../baseline && ./gradlew assemble jmhJar)
```

`JAPICMP` must point at `japicmp-*-jar-with-dependencies.jar` from Maven Central. It is a standalone tool and is not a
dependency of the build.

## Use

```bash
# acceptance gate
BASE_JAR=baseline.jar DEPS_CP=dataloader.jar:reactive-streams.jar:jspecify.jar harness/gate.sh

# same inputs, both builds: 7,500 documents from the test suites, each also corrupted 20 times
./gradlew :contract-tests:compileYamlFixtures && harness/build-corpus.py docs.corpus
java -XX:-OmitStackTraceInFastThrow harness/differential/Differential.java baseline-jmh.jar candidate-jmh.jar parse docs.corpus 20

# random operations with fetchers that fail, block, batch and cancel: 20 per document, each under five configurations.
# "execute" compares results and the order of every callback; "executeStress" completes futures from a pool
# in a third of the "execute" cases some callback, or the caller, also changes the settings of the running request, or runs another one with its context
java -XX:-OmitStackTraceInFastThrow harness/differential/Differential.java baseline-jmh.jar candidate-jmh.jar execute docs.corpus 20
java -XX:-OmitStackTraceInFastThrow harness/differential/Differential.java baseline-jmh.jar candidate-jmh.jar executeStress docs.corpus 5

# only about the values of strings and block strings
java harness/differential/Differential.java baseline-jmh.jar candidate-jmh.jar strings docs.corpus 40

# what no operation shows: serialised forms and contexts built by hand; and bytes allocated for hostile requests and for documents that several schemas share
java harness/differential/Differential.java baseline-jmh.jar candidate-jmh.jar api docs.corpus
java harness/differential/Differential.java baseline-jmh.jar candidate-jmh.jar cost docs.corpus
# what stays in memory: objects of a finished request that can be reached from what user code keeps, the threads it ran on, and what is kept for cached documents
java -Xmx6g harness/differential/Differential.java baseline-jmh.jar candidate-jmh.jar memory docs.corpus
# requests in 20 seconds when the heap has little more room than the cached documents need, for each build
java -Xmx300m -cp candidate-jmh.jar harness/SmallHeap.java 8000
java -Xmx400m -XX:+UseParallelGC -cp candidate-jmh.jar harness/SmallHeap.java 1000 combinations
# reading properties makes many classes that the JVM never unloads, so give them room
java -XX:-OmitStackTraceInFastThrow -XX:CompressedClassSpaceSize=3g -XX:+ExitOnOutOfMemoryError harness/differential/Differential.java baseline-jmh.jar candidate-jmh.jar fetch docs.corpus 40

# can each build still be unloaded after it has been used with objects that outlive it?
java harness/differential/Differential.java baseline-jmh.jar candidate-jmh.jar unload

# generated operations against every schema in the corpus: validation errors, then coerced variables and arguments
java harness/differential/Differential.java baseline-jmh.jar candidate-jmh.jar validate docs.corpus 20
java harness/differential/Differential.java baseline-jmh.jar candidate-jmh.jar validateCoercion docs.corpus 20
# small documents that only the complexity limits stop, with a time limit and little of the stack left
java harness/differential/Differential.java baseline-jmh.jar candidate-jmh.jar validateLimits harness/README.md 400
# only about merging fields; then whether time grows faster than the document (a measurement, so one document at a time)
java harness/differential/Differential.java baseline-jmh.jar candidate-jmh.jar validateMerging docs.corpus 40
java harness/differential/Differential.java baseline-jmh.jar candidate-jmh.jar validateScaling harness/README.md 60

# whether anything takes over 1.5 times as long as in the baseline, plus a time linear in the document: long names and arguments met in
# many places, long names of every kind, slow field visibility, fragments with many sets of fields, work before a limit is exceeded; default, raised and no limits (also a measurement)
java harness/differential/Differential.java baseline-jmh.jar candidate-jmh.jar validateCost harness/README.md 600

# before and after
./gradlew jmhJar && harness/bench.py --base baseline-jmh.jar --cand candidate-jmh.jar 'EngineBenchmark' -- -p query=nested
```

Run the validate modes with `-XX:-OmitStackTraceInFastThrow`. Without it the JVM drops the message of an exception that is
thrown often, at a different time in each build.

Benchmarks are pinned to cores 0-11 and their hyper-threads. Run builds on the other cores
(`taskset -c 12-31,44-63 ./gradlew ...`) so they do not disturb a measurement; adjust `SLOTS` in `bench.py` for other
machines. Bytes per operation is the more stable of the two numbers.

## The checks are themselves checked

Comparing the reference with itself gives 0 differences, no API changes and speedups of 0.98 to 1.02. Comparing it with
a build whose `SourceLocation` reports one wrong line gives 3,309 differences, and comparing it with release 24.1
reports 494 removals.
