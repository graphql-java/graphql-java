package graphql.execution

import com.fasterxml.jackson.databind.ObjectMapper
import graphql.ExecutionInput
import graphql.GraphQL
import graphql.TestUtil
import graphql.schema.DataFetcher
import graphql.schema.DataFetcherFactory
import graphql.schema.SingletonPropertyDataFetcher
import org.dataloader.BatchLoader
import org.dataloader.DataLoaderFactory
import org.dataloader.DataLoaderRegistry
import spock.lang.Specification
import spock.util.concurrent.PollingConditions

import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

import static graphql.execution.PlannedSelectionSet.ENABLED
import static graphql.schema.FieldCoordinates.coordinates
import static java.util.concurrent.CompletableFuture.completedFuture

class PlannedProjectionTest extends Specification {
    private static final String SDL = '''
        type Query { rows: [Row] }
        type Row { id: String! name: String city: String state: String }
    '''
    private static final String QUERY = '{ rows { id alias: name city state } }'
    private static final Map SOURCE = [id: '1', name: 'Grace', city: 'Brisbane', state: 'QLD'].asImmutable()

    private static GraphQL persisted() {
        def entry
        TestUtil.graphQL(SDL, [:]).preparsedDocumentProvider { input, compute ->
            if (entry == null) {
                entry = compute.apply(input)
            }
            completedFuture(entry)
        }.build()
    }

    private static ExecutionInput input(List rows, PlannedExecutionTrace trace, Map extra = [:]) {
        ExecutionInput.newExecutionInput(QUERY).root([rows: rows])
                .graphQLContext([(ENABLED): true, (PlannedProjection.COMPILE): true, (PlannedExecutionTrace): trace] + extra)
                .build()
    }

    def "a hot cached projection uses the compiled reader with exactly one read even on exceptional values"() {
        given:
        def gql = persisted()
        def rows = Collections.nCopies(128, SOURCE)
        def trace = new PlannedExecutionTrace()
        def conditions = new PollingConditions(timeout: 5)
        64.times { assert gql.execute(input(rows, trace)).errors.empty }

        when:
        conditions.eventually {
            assert gql.execute(input(rows, trace)).data.rows.first().alias == 'Grace'
            assert trace.count('compiled') >= 128
        }
        def pending = new CompletableFuture<String>()
        def calls = []
        def watched = [:].withDefault(false, false) { key ->
            calls.add(key)
            if (key == 'city') {
                throw new IllegalArgumentException('broken getter')
            }
            key == 'name' ? pending : SOURCE[key]
        }
        def mixed = new ArrayList(rows)
        mixed[0] = watched
        mixed[1] = SOURCE + [id: null]
        mixed[2] = SOURCE + [name: DataFetcherResult.newResult().data('wrapper').build()]
        mixed[3] = SOURCE + [name: completedFuture('ready')]
        def routes = new PlannedExecutionTrace()
        def response = gql.executeAsync(input(mixed, routes))
        pending.complete('later')
        def result = response.get(5, TimeUnit.SECONDS)

        then:
        routes.count('compiled') == rows.size()
        calls == ['id', 'name', 'city', 'state']
        result.data.rows[0] == [id: '1', alias: 'later', city: null, state: 'QLD']
        result.data.rows[1] == null
        result.data.rows[2].alias == 'wrapper'
        result.data.rows[3].alias == 'ready'
        result.errors*.path == [['rows', 0, 'city'], ['rows', 1, 'id']]

        when:
        def disabled = new PlannedExecutionTrace()
        def actual = gql.execute(input(rows, disabled, [(PlannedProjection.COMPILE): false]))
        def expected = gql.execute(input(rows, disabled, [(ENABLED): false]))

        then:
        actual.toSpecification() == expected.toSpecification()
        disabled.count('compiled') == 0
        disabled.count('projection') == rows.size()

        when:
        def limit = [(ResultNodesInfo.MAX_RESULT_NODES): 12]
        def limited = gql.execute(input(rows, routes, limit))
        def original = gql.execute(input(rows, routes, limit + [(ENABLED): false]))

        then:
        limited.toSpecification() == original.toSpecification()
    }

    def "the reader preserves aliased slots at the compilation width boundary of #width fields"() {
        given:
        def gql = persisted()
        def trace = new PlannedExecutionTrace()
        def rows = Collections.nCopies(128, SOURCE)
        def names = SOURCE.keySet().toList()
        def fields = (0..<width).collect { "f${it}: ${names[it % names.size()]}" }.join(' ')
        def query = "{ rows { ${fields} } }"
        def request = { boolean planned ->
            ExecutionInput.newExecutionInput(query).root([rows: rows])
                    .graphQLContext([(ENABLED): planned, (PlannedProjection.COMPILE): true, (PlannedExecutionTrace): trace])
                    .build()
        }
        def reference = gql.execute(request(false))
        def conditions = new PollingConditions(timeout: 5)

        when:
        65.times { assert gql.execute(request(true)).errors.empty }

        then:
        conditions.eventually {
            def result = gql.execute(request(true))
            assert result.toSpecification() == reference.toSpecification()
            assert result.data.rows.first().keySet().toList() == (0..<width).collect { 'f' + it }
            assert (trace.count('compiled') > 0) == compiled
        }

        where:
        width | compiled
        1     | true
        2     | true
        3     | true
        16    | true
        17    | false
    }

    def "a compiled mixed row reads each schema key by identity, keeps alias order and handles a late value"() {
        given:
        def schema = TestUtil.schema('type Query { rows: [Mixed] } type Mixed { id: Int! active: Boolean label: String age: Int }', [:])
        def document
        def graph = GraphQL.newGraphQL(schema).preparsedDocumentProvider { request, compute ->
            if (document == null) {
                document = compute.apply(request)
            }
            completedFuture(document)
        }.build()
        def query = '{ rows { code: id ok: active label age } }'
        def fields = schema.getObjectType('Mixed').fieldDefinitions.collectEntries { [(it.name): it.name] }
        def row = new IdentityHashMap()
        row.put(fields.id, 21)
        row.put(fields.active, true)
        row.put(fields.label, 'Ada')
        row.put(fields.age, 42)
        def rows = new ArrayList(Collections.nCopies(128, row))
        def trace = new PlannedExecutionTrace()
        def request = { boolean enabled ->
            ExecutionInput.newExecutionInput(query).root([rows: rows])
                    .graphQLContext([(ENABLED): enabled, (PlannedProjection.COMPILE): true, (PlannedExecutionTrace): trace])
                    .build()
        }
        def reference = graph.execute(request(false))
        def conditions = new PollingConditions(timeout: 5)
        64.times { assert graph.execute(request(true)).toSpecification() == reference.toSpecification() }

        when:
        conditions.eventually {
            assert graph.execute(request(true)).data == reference.data
            assert trace.count('compiled') > 0
        }
        def delayed = new CompletableFuture()
        rows[1] = [id: 22, active: 'false', label: 123, age: delayed]
        rows[2] = [id: 23, active: true, label: 'Grace', age: 'invalid int']
        def pending = graph.executeAsync(request(true))
        delayed.complete(11)
        def result = pending.get(5, TimeUnit.SECONDS)

        then:
        result.errors*.path == [['rows', 2, 'age']]
        result.data.rows[0] == [code: 21, ok: true, label: 'Ada', age: 42]
        result.data.rows[1] == [code: 22, ok: false, label: '123', age: 11]
        result.data.rows.every { it.keySet().toList() == ['code', 'ok', 'label', 'age'] }
    }

    def "a factory that initially returns a singleton is never treated as a stable binding"() {
        given:
        def schema = TestUtil.schema(SDL, [:])
        def calls = new AtomicInteger()
        DataFetcherFactory factory = { env ->
            calls.incrementAndGet() % 2 == 1 ? SingletonPropertyDataFetcher.singleton() : ({ ignored -> 'other' } as DataFetcher)
        }
        def registry = schema.codeRegistry.transform { it.dataFetcher(coordinates('Row', 'name'), factory) }
        def gql = GraphQL.newGraphQL(schema.transform { it.codeRegistry(registry) }).build()
        def trace = new PlannedExecutionTrace()
        calls.set(0)

        when:
        def result = gql.execute(input(Collections.nCopies(4, SOURCE), trace))

        then:
        result.errors.empty
        result.data.rows*.alias == ['Grace', 'other', 'Grace', 'other']
        calls.get() == 4
        trace.count('projection') == 0
    }

    def "flat maps are opt-in and preserve nulls, order, independent values and live views"() {
        given:
        def gql = persisted()
        def rows = Collections.nCopies(2, SOURCE + [name: null])
        def trace = new PlannedExecutionTrace()
        def configured = input(rows, trace)
        GraphQL.unusualConfiguration(configured).responseMapFactory().setFactory(FlatResponseMapFactory.INSTANCE)
        def result = gql.execute(configured)
        def expected = gql.execute(input(rows, trace))
        Map first = result.data.rows[0]
        def keys = first.keySet()
        def entries = first.entrySet()
        def values = first.values()

        expect:
        result.toSpecification() == expected.toSpecification()
        new ObjectMapper().writeValueAsString(result.toSpecification()) == new ObjectMapper().writeValueAsString(expected.toSpecification())
        result.data instanceof FlatResponseMap
        first instanceof FlatResponseMap
        first.containsKey('alias') && first.getOrDefault('alias', 'absent') == null
        !first.containsKey(null) && first.get(null) == null
        first.hashCode() == expected.data.rows[0].hashCode()
        entries.toList() == expected.data.rows[0].entrySet().toList()
        expected.data.rows[0] instanceof LinkedHashMap

        when:
        def iterator = entries.iterator()
        def entry = iterator.next()
        def previous = entry.setValue('new')
        first.put('id', 'updated')
        iterator.next()
        iterator.remove()
        first.put('extra', 'value')
        first.computeIfPresent('city') { k, v -> v.toUpperCase() }

        then:
        previous == '1'
        entry.value == 'updated'
        keys.toList() == ['id', 'city', 'state', 'extra']
        entries*.key == keys.toList()
        values.toList() == ['updated', 'BRISBANE', 'QLD', 'value']
        result.data.rows[1] == expected.data.rows[1]
        gql.execute(input(rows, trace)).data == expected.data

        when:
        entries.clear()

        then:
        first.isEmpty()
        keys.empty
        values.empty
    }

    def "nested flat maps support entry mutation, ordered JSON and Java serialization"() {
        given:
        def gql = persisted()
        def trace = new PlannedExecutionTrace()
        def delayed = new CompletableFuture()
        def configured = input([SOURCE + [name: delayed], SOURCE], trace)
        GraphQL.unusualConfiguration(configured).responseMapFactory().setFactory(FlatResponseMapFactory.INSTANCE)

        when:
        def response = gql.executeAsync(configured)
        delayed.complete(null)
        Map data = response.get(5, TimeUnit.SECONDS).data
        def before = new ObjectMapper().writeValueAsString(data)
        def bytes = new ByteArrayOutputStream()
        bytes.withObjectOutputStream { output -> output.writeObject(data) }
        def copy = new ObjectInputStream(new ByteArrayInputStream(bytes.toByteArray())).readObject()
        def row = data.rows[0]
        row.replaceAll { key, value -> key == 'alias' ? 'restored' : value }
        row.values().remove('QLD')
        row.putAll([extra: 5])

        then:
        data.rows.every { it instanceof FlatResponseMap }
        new ObjectMapper().writeValueAsString(copy) == before
        row == [id: '1', alias: 'restored', city: 'Brisbane', extra: 5]
        row.keySet().toList() == ['id', 'alias', 'city', 'extra']
        data.rows[1] == [id: '1', alias: 'Grace', city: 'Brisbane', state: 'QLD']
    }

    private static CompletableFuture<List> awaitSlots(List slots) {
        def promise = new CompletableFuture<List>()
        PlannedAwait.collect(slots, false).whenReady { values, failure ->
            if (failure == null) {
                promise.complete(values)
            } else {
                promise.completeExceptionally(failure)
            }
        }
        promise
    }

    def "failure reporting follows selection order even when the last sibling fails first"() {
        given:
        def first = new CompletableFuture()
        def last = new CompletableFuture()
        def slots = [first, 'done', null, last]
        def result = awaitSlots(slots)

        when:
        last.completeExceptionally(new IllegalArgumentException('last'))

        then:
        !result.done

        when:
        first.completeExceptionally(new IllegalStateException('first'))
        result.join()

        then:
        def thrownError = thrown(CompletionException)
        thrownError.cause instanceof IllegalStateException
        thrownError.cause.message == 'first'
    }

    def "compilation stays off for uncached documents and flat results"() {
        given:
        def trace = new PlannedExecutionTrace()
        def rows = Collections.nCopies(128, SOURCE)
        def cached = persisted()
        def uncached = TestUtil.graphQL(SDL, [:]).build()

        when:
        70.times {
            def configured = input(rows, trace)
            GraphQL.unusualConfiguration(configured).responseMapFactory().setFactory(FlatResponseMapFactory.INSTANCE)
            assert cached.execute(configured).errors.empty
            assert uncached.execute(input(rows, trace)).errors.empty
        }

        then:
        trace.count('projection') == 70 * 2 * 128
        trace.count('compiled') == 0
        trace.count('bypass') == 70
        trace.count('hit') == 69
    }

    def "per-level dispatch waits for parent fetches but never blocks on unfinished children"() {
        given:
        def batches = []
        def delayed = new CompletableFuture()
        BatchLoader parents = { keys ->
            batches.add(['parent', keys])
            delayed
        }
        BatchLoader children = { keys ->
            batches.add(['child', keys])
            completedFuture(keys.collect { it * 10 })
        }
        def registry = new DataLoaderRegistry()
                .register('parent', DataLoaderFactory.newDataLoader(parents))
                .register('child', DataLoaderFactory.newDataLoader(children))
        def schema = 'type Query { rows: [Row!]! } type Row { child: Child! } type Child { value: Int! }'
        def gql = TestUtil.graphQL(schema, [
                Row: [child: { env -> env.getDataLoader('parent').load(env.source) } as DataFetcher],
                Child: [value: { env -> env.getDataLoader('child').load(env.source) } as DataFetcher]
        ]).build()
        def trace = new PlannedExecutionTrace()
        def request = ExecutionInput.newExecutionInput('{ rows { child { value } } }').root([rows: [1, 2, 3]])
                .dataLoaderRegistry(registry).graphQLContext([(ENABLED): true, (PlannedExecutionTrace): trace])

        when:
        def result = gql.executeAsync(request)

        then:
        !result.done
        batches == [['parent', [1, 2, 3]]]

        when:
        delayed.complete([1, 2, 3])
        def resolved = result.get(5, TimeUnit.SECONDS)

        then:
        resolved.errors.empty
        resolved.data.rows*.child*.value == [10, 20, 30]
        batches.size() == 2
        batches[1][0] == 'child'
        batches[1][1].sort() == [1, 2, 3]
        trace.count('level') == 6
    }

    def "mixed slots settle in response order across callbacks running concurrently"() {
        given:
        def futures = (0..<256).collect { new CompletableFuture() }
        def slots = new ArrayList([null, 'ready'] + futures)
        def result = awaitSlots(slots)

        when:
        def completions = (0..<256).reverse().collect { i -> CompletableFuture.runAsync { futures[i].complete(i) } }
        completions.each { it.get(5, TimeUnit.SECONDS) }

        then:
        result.get(5, TimeUnit.SECONDS) == [null, 'ready'] + (0..<256).toList()
        PlannedAwait.collect(slots, false) == null
    }

    def "a nested map reads each sibling once when a child completes after the next list element"() {
        given:
        def graph = TestUtil.graphQL('type Query { rows: [Row] } type Row { name: String! child: Row }', [:]).build()
        def query = '{ rows { before: name nested: child { name } after: name } }'
        def trace = new PlannedExecutionTrace()
        def run = { boolean planned ->
            def reads = []
            def pending = new CompletableFuture<Map>()
            def row = [:].withDefault(false, false) { key ->
                reads.add(key)
                key == 'child' ? pending : 'one'
            }
            def input = ExecutionInput.newExecutionInput(query).root([rows: [row, [name: 'two', child: null]]])
                    .graphQLContext([(ENABLED): planned, (PlannedExecutionTrace): trace]).build()
            def result = graph.executeAsync(input)
            assert !result.done
            pending.complete([name: null])
            def resolved = result.get(5, TimeUnit.SECONDS)
            [reads: reads, data: resolved.data, errors: resolved.errors*.toSpecification(), keys: resolved.data.rows[0].keySet().toList()]
        }

        when:
        def original = run(false)
        def actual = run(true)

        then:
        actual == original
        actual.reads == ['name', 'child', 'name']
        actual.keys == ['before', 'nested', 'after']
        actual.errors*.path == [['rows', 0, 'nested', 'name']]
        trace.count('nestedProperties') == 2
    }
}
