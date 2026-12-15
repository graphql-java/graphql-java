package graphql.execution

import graphql.ExecutionInput
import graphql.GraphQL
import graphql.TestUtil
import graphql.execution.instrumentation.SimpleInstrumentationContext
import graphql.execution.instrumentation.SimplePerformantInstrumentation
import graphql.schema.DataFetcher
import graphql.schema.DataFetchingEnvironment
import org.dataloader.BatchLoader
import org.dataloader.DataLoaderFactory
import org.dataloader.DataLoaderRegistry
import spock.lang.Specification

import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

import static graphql.execution.PlannedSelectionSet.ENABLED
import static java.util.concurrent.CompletableFuture.completedFuture

class PlannedDifferentialTest extends Specification {
    private static final String SDL = '''
        enum Colour { RED BLUE }
        type Query { rows: [Row], matrix: [[Int!]], colour: Colour }
        type Row { id: Int!, name: String!, colour: Colour, score(n: Int!): Int, child: Row }
    '''
    private static final String QUERY = 'query Q($n: Int!) { rows { id score(n: $n) colour } }'

    private static GraphQL.Builder engine() {
        def entries = new ConcurrentHashMap()
        DataFetcher score = { DataFetchingEnvironment env ->
            env.getGraphQlContext().get('calls').add([env.executionStepInfo.path.toList(), env.arguments, env.source.id])
            int value = env.source.id + env.getArgument('n') + env.getGraphQlContext().get('offset')
            switch (env.source.mode) {
                case 1: return completedFuture(value)
                case 2: return CompletableFuture.failedFuture(new IllegalStateException("failed ${value}"))
                case 3: throw new IllegalArgumentException("bad ${value}")
                case 4: return DataFetcherResult.newResult().data(value).build()
                default: return value
            }
        }
        TestUtil.graphQL(SDL, [Row: [score: score]]).preparsedDocumentProvider { input, compute ->
            completedFuture(entries.computeIfAbsent(input.query) { compute.apply(input) })
        }
    }

    private static ExecutionInput.Builder input(String query, Map root, Map variables, boolean enabled, PlannedExecutionTrace trace,
                                                 List calls = [], int offset = 0) {
        ExecutionInput.newExecutionInput(query).root(root).variables(variables)
                .graphQLContext([(ENABLED): enabled, (PlannedExecutionTrace): trace, calls: calls, offset: offset])
    }

    private static Map generate(Random random) {
        def fields = ['id', 'name', 'colour', 's: score(n: $n)', 'child { id name }', '... on Row { alias: name }']
        Collections.shuffle(fields, random)
        def selected = fields.take(1 + random.nextInt(fields.size())).join(' ')
        def query = 'query Q($n: Int!, $show: Boolean!) { rows { score(n: $n) ' + selected +
                ' ...R } rows { id } matrix colour } fragment R on Row { c: colour @include(if: $show) }'
        def rows = (0..random.nextInt(5)).collect { i ->
            [id: i, mode: random.nextInt(5), name: random.nextInt(5) ? "name${i}".toString() : null,
             colour: ['RED', 'BLUE', null, 'BAD'][random.nextInt(4)], child: [id: 11, name: 'kid']]
        }
        [query: query, variables: [n: random.nextInt(12), show: random.nextBoolean()],
         root: [rows: rows, matrix: [[1, random.nextBoolean() ? 2 : null], null, [3]], colour: 'RED']]
    }

    private static Map runCase(GraphQL gql, Map sample, boolean enabled, List events, boolean observed) {
        events.clear()
        def calls = []
        def trace = new PlannedExecutionTrace()
        def request = input(sample.query, sample.root, sample.variables, enabled, trace, calls).build()
        def result = gql.execute(request)
        assert trace.count(!enabled ? 'original' : observed ? 'queryWithFieldInfo' : 'query') == 1
        assert calls.size() == sample.root.rows.size() + (sample.query.contains('s: score') ? sample.root.rows.size() : 0)
        assert !observed || !events.empty
        def counts = request.graphQLContext.get(ResultNodesInfo.RESULT_NODES_INFO)
        [response: result.toSpecification(), order: result.data.rows.collect { it?.keySet()?.toList() },
         calls: calls, events: events.toList(), nodes: counts.resultNodesCount]
    }

    private static SimpleInstrumentationContext observe(List events, String phase, def parameters) {
        def path = parameters.executionStepInfo.path.toList()
        events.add([phase, 'begin', path])
        SimpleInstrumentationContext.whenCompleted { result, failure ->
            events.add([phase, 'end', path, failure?.class?.name])
        }
    }

    def "seeded operations agree on data, errors, paths, resolver calls and callbacks (observed=#observed)"() {
        given:
        def events = []
        def builder = engine()
        if (observed) {
            builder.instrumentation(Spy(SimplePerformantInstrumentation) {
                beginFieldExecution(_, _) >> { p, state -> observe(events, 'execute', p) }
                beginFieldFetch(_, _) >> { p, state -> observe(events, 'fetch', p) }
                beginFieldCompletion(_, _) >> { p, state -> observe(events, 'complete', p) }
                beginFieldListCompletion(_, _) >> { p, state -> observe(events, 'list', p) }
            })
        }
        def gql = builder.build()
        def random = new Random(4585L)

        expect:
        100.times {
            def sample = generate(random)
            def original = runCase(gql, sample, false, events, observed)
            def planned = runCase(gql, sample, true, events, observed)
            assert original == planned: "iteration ${it}, sample ${sample}"
        }

        where:
        observed << [false, true]
    }

    def "a shared plan retains no arguments, contexts or results across concurrent executions"() {
        given:
        def gql = engine().build()
        def pool = Executors.newFixedThreadPool(6)
        def warmup = new PlannedExecutionTrace()
        def data = [rows: [[id: 0, colour: 'RED']]]
        gql.execute(input(QUERY, data, [n: 2], true, warmup))

        when:
        def requests = (1..100).collect { n ->
            CompletableFuture.supplyAsync({
                def trace = new PlannedExecutionTrace()
                def result = gql.execute(input(QUERY, [rows: [[id: n, colour: 'BLUE']]], [n: n * 2], true, trace, [], n * 3))
                assert result.errors.empty
                assert result.data.rows == [[id: n, score: n * 6, colour: 'BLUE']]
                assert ['hit', 'query', 'object', 'list', 'enum'].every { trace.count(it) == 1 }
                trace.count('scalar')
            }, pool)
        }

        then:
        warmup.count('miss') == 1
        requests.every { it.get(10, TimeUnit.SECONDS) == 2 }

        cleanup:
        pool.shutdownNow()
    }

    def "a document with named operations or conditional fragments selects the right fields on every request"() {
        given:
        def gql = engine().build()
        def source = [colour: 'RED', rows: [[id: 4, name: 'Ada']]]
        def query = 'query A { colour } query B { rows { id } }'
        def conditional = 'query C($on: Boolean!) { rows { id ...F } } fragment F on Row { name @include(if: $on) }'
        def trace = new PlannedExecutionTrace()

        expect:
        gql.execute(input(query, source, [:], true, trace).operationName('A')).data == [colour: 'RED']
        gql.execute(input(query, source, [:], true, trace).operationName('B')).data == [rows: [[id: 4]]]
        gql.execute(input(query, source, [:], true, trace).operationName('A')).data == [colour: 'RED']
        gql.execute(input(conditional, source, [on: true], true, trace)).data.rows == [[id: 4, name: 'Ada']]
        gql.execute(input(conditional, source, [on: false], true, trace)).data.rows == [[id: 4]]
        gql.execute(input(conditional, source, [on: true], true, trace)).data.rows == [[id: 4, name: 'Ada']]
        trace.count('miss') == 4
        trace.count('hit') == 2
        trace.count('bypass') == 0
    }

    def "cached Boolean variants preserve ordinary variables, sibling order and context under concurrency"() {
        given:
        def gql = engine().build()
        def query = 'query Q($x: Boolean!, $y: Boolean!, $n: Int!) { rows { id a: name @include(if: $x) b: name @skip(if: $y) score(n: $n) } }'
        def source = [rows: [[id: 7, name: 'Grace', mode: 0]]]
        def trace = new PlannedExecutionTrace()
        def requests = (0..<64).collect { int i ->
            def vars = [x: (i & 1) == 1, y: (i & 2) == 2, n: i]
            def expected = [id: 7]
            if (vars.x) expected.a = 'Grace'
            if (!vars.y) expected.b = 'Grace'
            expected.score = 7 + 2 * i
            CompletableFuture.supplyAsync {
                def output = gql.execute(input(query, source, vars, true, trace, [], i))
                assert output.errors.empty
                assert output.data.rows.first().keySet().toList() == expected.keySet().toList()
                output.data.rows.first() == expected
            }
        }

        expect:
        requests.every { it.get(10, TimeUnit.SECONDS) }
        trace.count('hit') > 0
        trace.count('bypass') == 0
    }

    def "operations with more than three independent Boolean conditions bypass reuse"() {
        given:
        def gql = engine().build()
        def query = 'query Q($a:Boolean!,$b:Boolean!,$c:Boolean!,$d:Boolean!) { rows { a:id @skip(if:$a) b:id @skip(if:$b) c:id @skip(if:$c) d:id @skip(if:$d) } }'
        def source = [rows: [[id: 3]]]
        def trace = new PlannedExecutionTrace()

        expect:
        gql.execute(input(query, source, [a: true, b: false, c: true, d: false], true, trace)).data.rows == [[b: 3, d: 3]]
        gql.execute(input(query, source, [a: false, b: true, c: false, d: true], true, trace)).data.rows == [[a: 3, c: 3]]
        trace.count('bypass') == 2
    }

    def "instrumentation replacing a schema or the execution context bypasses an existing plan"() {
        given:
        def alternate = TestUtil.schema('type Query { colour: Int }', [:])
        def mode = 'base'
        def observer = Spy(SimplePerformantInstrumentation) {
            instrumentSchema(_, _, _) >> { schema, params, state -> mode == 'schema' ? alternate : schema }
            instrumentExecutionContext(_, _, _) >> { context, params, state ->
                mode == 'context' ? context.transform { it.localContext('local') } : context
            }
        }
        def gql = engine().instrumentation(observer).build()
        def trace = new PlannedExecutionTrace()

        when:
        def values = ['base', 'schema', 'context', 'base'].collect { setting ->
            mode = setting
            def value = setting == 'schema' ? 123 : 'RED'
            def result = gql.execute(input('{ colour }', [colour: value], [:], true, trace))
            assert result.errors.empty
            result.data.colour
        }

        then:
        values == ['RED', 123, 'RED', 'RED']
        trace.count('bypass') == 2
        trace.count('miss') == 1
        trace.count('hit') == 1
    }

    def "a pending list element keeps the original path, source and local context"() {
        given:
        def pending = new CompletableFuture()
        def calls = []
        DataFetcher fetch = { env ->
            calls.add([env.executionStepInfo.path.toList(), env.source.id, env.localContext])
            env.source.id == 1 ? pending : 'now'
        }
        def gql = TestUtil.graphQL(SDL, [Row: [name: fetch]]).build()
        def rows = (1..2).collect { n -> DataFetcherResult.newResult().data([id: n]).localContext("row-${n}".toString()).build() }
        def trace = new PlannedExecutionTrace()

        when:
        def response = gql.executeAsync(input('{ rows { id alias: name } }', [rows: rows], [:], true, trace))
        pending.complete('later')
        def result = response.get(5, TimeUnit.SECONDS)

        then:
        result.errors.empty
        result.data.rows == [[id: 1, alias: 'later'], [id: 2, alias: 'now']]
        calls == [[['rows', 0, 'alias'], 1, 'row-1'], [['rows', 1, 'alias'], 2, 'row-2']]
        trace.count('async') == 1
    }

    def "trace distinguishes direct completion, per-level dispatch and custom strategies"() {
        given:
        def batches = []
        BatchLoader loader = { keys ->
            batches.add(keys)
            completedFuture(keys)
        }
        def registry = new DataLoaderRegistry().register('ids', DataLoaderFactory.newDataLoader(loader))
        DataFetcher fetcher = { env -> env.getDataLoader('ids').load(env.source.id) }
        def gql = TestUtil.graphQL(SDL, [Row: [id: fetcher]]).build()
        def rows = [rows: [[id: 2], [id: 3]]]
        def trace = new PlannedExecutionTrace()
        def custom = engine().queryExecutionStrategy(Spy(AsyncExecutionStrategy)).build()

        when:
        def batched = gql.execute(input('{ rows { id } }', rows, [:], true, trace).dataLoaderRegistry(registry))
        def fallback = custom.execute(input('{ rows { id } }', rows, [:], true, trace))
        def direct = engine().build().execute(input(QUERY, [rows: [[id: 1, mode: 1]]], [n: 3], true, trace))

        then:
        batched.data == rows
        batches == [[2, 3]]
        fallback.data == rows
        direct.data.rows[0].score == 4
        trace.count('queryPerLevel') == 1
        trace.count('withFieldInfo') == 0
        trace.count('level') == 2
        trace.count('customStrategy') == 1
        trace.count('completedFuture') == 1
        trace.count('query') == 1
    }
}
