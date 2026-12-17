# AI Agent Context for graphql-java

## Rules

- **Root project tests** use Spock (Groovy) in `src/test/groovy/graphql/`.
- **Contract tests** use Java and JUnit Jupiter in `contract-tests/src/test/java/`. Start operations through `GraphQL.execute(...)` or `GraphQL.executeAsync(...)`. Use AssertJ `assertThat(...)` for assertions.
- **No new dependencies** (firm policy). AssertJ is an exception for the contract test classpath only.
- **No wildcard imports**, no inner classes, no `Optional`
- Max 2 indent levels; early returns; extract methods to reduce nesting
- Immutable data classes w/ Builder: `newFoo()` factory, `foo(value)` setters, `transform()` method
- Use `graphql.Assert` not `Objects.requireNonNull`
- Use `@Public`/`@Internal` annotations — never package-private/protected
- `@NullMarked` on all public API classes; `@NullUnmarked` on their Builder classes; use `@Nullable` for nullable params/returns; NullAway enforced via ErrorProne
- Full style guide: `coding-guidelines.md`

## Test Execution

```bash
./gradlew test
```

The library requires Java 17 or later; the build toolchain uses Java 25.
This runs tests on Java 25 only. Other supported JVM versions (17, 21) require explicit tasks (e.g. `testWithJava17`).

Run the contract suite on its own with `./gradlew :contract-tests:test`. Use `:contract-tests:testWithJava17` or `:contract-tests:testWithJava21` to select those JVMs.
