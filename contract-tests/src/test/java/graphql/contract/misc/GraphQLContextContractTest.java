package graphql.contract.misc;

import graphql.GraphQLContext;
import graphql.Internal;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;

@Internal
public class GraphQLContextContractTest {
    @Test
    public void contextFactoriesAndBuilderOverloadsStoreEveryPair() {
        List<GraphQLContext> contexts = List.of(
                GraphQLContext.newContext().of("k1", "v1").build(),
                GraphQLContext.newContext().of("k1", "v1", "k2", "v2").build(),
                GraphQLContext.newContext().of("k1", "v1", "k2", "v2", "k3", "v3").build(),
                GraphQLContext.newContext().of("k1", "v1", "k2", "v2", "k3", "v3", "k4", "v4").build(),
                GraphQLContext.newContext().of("k1", "v1", "k2", "v2", "k3", "v3", "k4", "v4", "k5", "v5").build());
        for (int index = 0; index < contexts.size(); index++) {
            assertPairs(contexts.get(index), index + 1);
        }
        assertPairs(GraphQLContext.newContext().of("k1", "v1").of("k2", "v2").of(Map.of("k3", "v3")).build(), 3);
        assertPairs(GraphQLContext.of(Map.of("k1", "v1", "k2", "v2")), 2);
        assertPairs(GraphQLContext.of(builder -> builder.of("k1", "v1")), 1);
    }

    @Test
    public void putReplacesAnExistingValue() {
        GraphQLContext context = GraphQLContext.of(Map.of("k1", "v1"));

        context.put("k1", "v1delta");

        assertThat(context.<String>get("k1")).isEqualTo("v1delta");
        assertThat(context.hasKey("k1")).isTrue();
        assertThat(context.stream()).hasSize(1);
    }

    @Test
    public void putAllAcceptsContextsMapsBuildersAndCallbacks() {
        GraphQLContext entry = GraphQLContext.of(Map.of("k2", "v2"));
        List<Consumer<GraphQLContext>> transfers = List.of(
                target -> target.putAll(entry),
                target -> target.putAll(Map.of("k2", "v2")),
                target -> target.putAll(GraphQLContext.newContext().of("k2", "v2")),
                target -> target.putAll(builder -> builder.of(Map.of("k2", "v2"))));

        for (Consumer<GraphQLContext> transfer : transfers) {
            GraphQLContext context = GraphQLContext.of(Map.of("k1", "v1"));

            transfer.accept(context);

            assertPairs(context, 2);
        }
    }

    @Test
    public void hasKeyReportsPresentAndMissingKeys() {
        GraphQLContext context = base();

        assertThat(context.hasKey("k1")).isTrue();
        assertThat(context.hasKey("k2")).isTrue();
        assertThat(context.hasKey("k3")).isFalse();
    }

    @Test
    public void computeCanReplaceInsertAndKeepAKeyAbsent() {
        GraphQLContext context = GraphQLContext.of(Map.of("k1", "foo"));

        String first = context.compute("k1", (key, old) -> old == null ? "default" : old + "bar");
        String second = context.compute("k2", (key, old) -> old == null ? "default" : "new");
        Object missing = context.compute("k3", (key, old) -> null);

        assertThat(first).isEqualTo("foobar");
        assertThat(second).isEqualTo("default");
        assertThat(missing).isNull();
        assertThat(context.<String>get("k1")).isEqualTo(first);
        assertThat(context.<String>get("k2")).isEqualTo(second);
        assertThat(context.hasKey("k3")).isFalse();
        assertThat(context.stream()).hasSize(2);
    }

    @Test
    public void computeIfAbsentPreservesValuesAndOnlyInsertsNonNullResults() {
        GraphQLContext context = base();

        String first = context.computeIfAbsent("k1", key -> "default");
        String second = context.computeIfAbsent("k2", key -> null);
        String inserted = context.computeIfAbsent("k3", key -> "default");
        Object missing = context.computeIfAbsent("k4", key -> null);

        assertThat(first).isEqualTo("v1");
        assertThat(second).isEqualTo("v2");
        assertThat(inserted).isEqualTo("default");
        assertThat(missing).isNull();
        assertThat(context.<String>get("k3")).isEqualTo(inserted);
        assertThat(context.hasKey("k4")).isFalse();
        assertThat(context.stream()).hasSize(3);
    }

    @Test
    public void computeIfPresentCanReplaceOrRemoveOnlyExistingEntries() {
        GraphQLContext context = GraphQLContext.of(Map.of("k1", "foo", "k2", "v2"));

        String changed = context.computeIfPresent("k1", (key, old) -> old + "bar");
        Object removed = context.computeIfPresent("k2", (key, old) -> null);
        Object missingWithValue = context.computeIfPresent("k3", (key, old) -> old + "bar");
        Object missingWithNull = context.computeIfPresent("k4", (key, old) -> null);

        assertThat(changed).isEqualTo("foobar");
        assertThat(removed).isNull();
        assertThat(missingWithValue).isNull();
        assertThat(missingWithNull).isNull();
        assertThat(context.<String>get("k1")).isEqualTo(changed);
        assertThat(context.stream()).hasSize(1);
    }

    @Test
    public void defaultLookupReturnsTheSuppliedFallbackForAnAbsentKey() {
        GraphQLContext context = base();

        String result = context.getOrDefault("k3", "default");

        assertThat(result).isEqualTo("default");
    }

    @Test
    public void optionalLookupReportsWhetherAKeyIsPresent() {
        GraphQLContext context = base();

        assertThat(context.getOrEmpty("k1")).contains("v1");
        assertThat(context.getOrEmpty("k2")).contains("v2");
        assertThat(context.getOrEmpty("k3")).isEmpty();
    }

    @Test
    public void streamExposesTheStoredEntries() {
        GraphQLContext context = base();

        List<Object> keys = context.stream().map(Map.Entry::getKey).toList();

        assertThat(keys).containsExactly("k1", "k2");
    }

    @Test
    public void deletingAKeyRestoresAbsentLookupBehavior() {
        GraphQLContext context = GraphQLContext.of(Map.of("k1", "v1"));

        context.delete("k1");

        assertThat(context.hasKey("k1")).isFalse();
        assertThat(context.<Object>get("k1")).isNull();
        assertThat(context.getOrDefault("k1", "default")).isEqualTo("default");
        assertThat(context.stream()).isEmpty();
    }

    @Test
    public void booleanLookupAcceptsBooleansAndUsesTheDefaultWhenMissing() {
        GraphQLContext context = GraphQLContext.of(Map.of("f", false, "t", true, "notABool", "true"));

        assertThat(context.getBoolean("f")).isFalse();
        assertThat(context.getBoolean("t")).isTrue();
        assertThat(context.getBoolean("notABool")).isFalse();
        assertThat(context.getBoolean("missing")).isFalse();
        assertThat(context.getBoolean("missing", true)).isTrue();
    }

    private static GraphQLContext base() {
        return GraphQLContext.of(Map.of("k1", "v1", "k2", "v2"));
    }

    private static void assertPairs(GraphQLContext context, int count) {
        for (int number = 1; number <= count; number++) {
            assertThat(context.<String>get("k" + number)).isEqualTo("v" + number);
        }
        assertThat(context.stream()).hasSize(count);
    }
}
