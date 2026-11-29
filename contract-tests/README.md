# GraphQL Java contract tests

This subproject ports GraphQL Java behavior from the root project's Spock suite to Java and JUnit Jupiter. Operation tests exercise parsing, validation, input coercion, execution, and error handling through `GraphQL.execute(...)` or `GraphQL.executeAsync(...)`. Standalone schema and miscellaneous tests exercise their respective APIs directly. The tests use AssertJ `assertThat(...)`.

## Collecting Spock cases

We ran the root Gradle `:test` task and captured the JUnit Platform results from the Spock engine. We matched each invocation to its Groovy feature declaration and recorded the source location, display name, unique test ID, and outcome.

- Each data-driven input has its own row. Inherited features run under each concrete spec also have separate rows.
- Repeated attempts for the same input share a row with an attempt count.
- Sorting by spec, source location, and input row gives each case a stable one-based row ID within that inventory.

## Mapping cases to Java tests

Source review and runtime tracing helped identify what the Spock cases exercised. For operation cases, a Java test submits a request and verifies the response or a callback. This also covers behavior exposed through fetchers or instrumentation, such as `DataFetchingEnvironment.getQueryDirectives()`. Standalone schema and utility cases exercise the relevant APIs directly.

The migration ledger records a list of Java case IDs for each Spock row ID. A Java ID uses `fully.qualified.Class#method` with `[row label]` appended for parameterized tests. Mappings can be many-to-many. An excluded case has an empty list and a reason. A disabled Java case can keep its mapping and record the skip reason in the test or its fixture. The inventory and ledger are local migration artifacts.

## Cases excluded from the Java suite

- **Internal implementation details** such as `Assert`, `Async`, the generic `Traverser`, internal builders, and schema validation rule registration order.
- **Test-only helpers** such as `TestUtil`'s ordered-sublist matching and the `DynamicJavacSupport` compiler and class loader.
- **Test reporting fixtures** such as the deliberate failures in `AlwaysFailsTest`.
- **Benchmark configuration checks** such as JMH fork settings.
