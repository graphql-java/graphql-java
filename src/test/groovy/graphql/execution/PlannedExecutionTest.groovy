package graphql.execution

import graphql.ExecutionInput
import graphql.GraphQL
import graphql.TestUtil
import graphql.execution.conditional.ConditionalNodeDecision
import graphql.execution.instrumentation.SimplePerformantInstrumentation
import graphql.schema.DataFetcher
import graphql.schema.DataFetcherFactory
import graphql.schema.DataFetchingEnvironment
import graphql.schema.LightDataFetcher
import graphql.schema.idl.RuntimeWiring
import graphql.schema.visibility.DefaultGraphqlFieldVisibility
import spock.lang.Specification

import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.function.Supplier

import static graphql.execution.PlannedSelectionSet.ENABLED
import static graphql.schema.FieldCoordinates.coordinates

class PlannedExecutionTest extends Specification {

    private static final String SDL = '''
        type Query { rows: [Row] }
        type Row { name: String! number: Int other: String }
    '''

    private static ExecutionInput request(String query, List rows, Map context = [:]) {
        ExecutionInput.newExecutionInput(query)
                .root([rows: rows])
                .graphQLContext([(ENABLED): true] + context)
                .build()
    }

    def "the engine switch controls plan reuse without changing the public strategy"() {
        given:
        def selections = []
        def instrumentation = Spy(SimplePerformantInstrumentation) {
            beginExecuteObject(_, _) >> { parameters, state ->
                selections.add(parameters.executionStrategyParameters.fields)
                null
            }
        }
        def graphQL = TestUtil.graphQL(SDL, [:]).instrumentation(instrumentation).build()
        def rows = [[name: 'first'], [name: 'second']]

        when:
        def input = ExecutionInput.newExecutionInput('{ rows { name } }').root([rows: rows])
        if (override != null) {
            input.graphQLContext([(ENABLED): override])
        }
        def result = graphQL.execute(input)

        then:
        result.errors.empty
        result.data.rows == rows
        graphQL.queryStrategy.class == AsyncExecutionStrategy
        selections.size() == 2
        (selections.first() instanceof PlannedSelectionSet) == enabled
        selections.first().is(selections.last()) == enabled

        where:
        override << [true, false, null]
        enabled = override == null ? Boolean.getBoolean(ENABLED) : override
    }

    def "plans distinguish abstract types, aliases and merged selections"() {
        given:
        def schema = '''
            type Query { rows: [Item!]! }
            interface Item { name: String! }
            type One implements Item { name: String! a: Int }
            type Two implements Item { name: String! b: Int }
        '''
        def wiring = RuntimeWiring.newRuntimeWiring().type('Item') {
            it.typeResolver { env -> env.schema.getObjectType(env.object.type) }
        }
        def graphQL = TestUtil.graphQL(schema, wiring).build()
        def rows = [[type: 'One', name: 'x', a: 1], [type: 'Two', name: 'y', b: 2], [type: 'One', name: 'z', a: 3]]
        def query = '''
            query Items($show: Boolean!) {
                rows { label: name ... on One { a @include(if: $show) } }
                rows { ... on Two { b } }
                other: rows { name }
            }
        '''

        when:
        def result = graphQL.execute(request(query, rows).transform { it.variables([show: show]) })

        then:
        result.errors.empty
        result.data.rows == expected
        result.data.other == [[name: 'x'], [name: 'y'], [name: 'z']]
        result.data.rows*.keySet()*.toList() == expected*.keySet()*.toList()

        where:
        show  | expected
        true  | [[label: 'x', a: 1], [label: 'y', b: 2], [label: 'z', a: 3]]
        false | [[label: 'x'], [label: 'y', b: 2], [label: 'z']]
    }

    def "custom inclusion runs separately for every list element"() {
        given:
        def graphQL = TestUtil.graphQL(SDL, [:]).build()
        def calls = new AtomicInteger()
        ConditionalNodeDecision decision = { env ->
            env.directivesContainer.name != 'name' || calls.incrementAndGet() % 2 == 1
        }
        def rows = [[name: 'x'], [name: 'y'], [name: 'z']]

        when:
        def result = graphQL.execute(request('{ rows { name } }', rows, [(ConditionalNodeDecision): decision]))

        then:
        result.errors.empty
        result.data.rows == [[name: 'x'], [:], [name: 'z']]
        calls.get() == 3
    }

    def "a resolver can change inclusion for subsequent elements of this list"() {
        given:
        ConditionalNodeDecision decision = { env -> env.directivesContainer.name != 'other' }
        def graph = TestUtil.graphQL(SDL, [Row: [name: { env ->
            if (env.source.name == 'first') {
                env.graphQlContext.put(ConditionalNodeDecision, decision)
            } else {
                env.graphQlContext.delete(ConditionalNodeDecision)
            }
            env.source.name
        } as DataFetcher]]).build()
        def rows = ['first', 'second', 'third'].collect { [name: it, other: 'x'] }

        when:
        def actual = graph.execute(request('{ rows { name other } }', rows))

        then:
        actual.errors.empty
        actual.data.rows == [[name: 'first', other: 'x'], [name: 'second'], [name: 'third', other: 'x']]
        actual.toSpecification() == graph.execute(request('{ rows { name other } }', rows, [(ENABLED): false])).toSpecification()
    }

    def "a planned field calls a user factory for each occurrence"() {
        given:
        def calls = new AtomicInteger()
        DataFetcherFactory factory = { env ->
            def invocation = calls.incrementAndGet()
            return { dataEnv -> "value-${invocation}" } as DataFetcher
        }
        def schema = TestUtil.schema(SDL, [:])
        def registry = schema.codeRegistry.transform { it.dataFetcher(coordinates('Row', 'name'), factory) }
        def graphQL = GraphQL.newGraphQL(schema.transform { it.codeRegistry(registry) }).build()
        calls.set(0)

        when:
        def result = graphQL.execute(request('{ rows { name } }', [[:], [:], [:]]))

        then:
        result.errors.empty
        result.data.rows*.name == ['value-1', 'value-2', 'value-3']
        calls.get() == 3
    }

    def "light fetchers keep their original environment and execute once even when results arrive out of order"() {
        given:
        def pending = [new CompletableFuture<String>(), new CompletableFuture<String>()]
        List<Supplier<DataFetchingEnvironment>> environments = []
        def light = Mock(LightDataFetcher) {
            get(_, _, _) >> { definition, source, supplier ->
                environments.add(supplier)
                pending[source.index]
            }
        }
        def graphQL = TestUtil.graphQL(SDL, [Row: [name: light]]).build()

        when:
        def result = graphQL.executeAsync(request('{ rows { first: name number } }', [[index: 0, number: 1], [index: 1, number: 2]]))
        pending[1].complete('y')

        then:
        environments.size() == 2
        !result.done

        when:
        pending[0].complete('x')
        def response = result.get(5, TimeUnit.SECONDS)

        then:
        response.errors.empty
        response.data.rows == [[first: 'x', number: 1], [first: 'y', number: 2]]
        response.data.rows*.keySet()*.toList() == [['first', 'number'], ['first', 'number']]
        environments*.get()*.executionStepInfo*.path*.toList() == [['rows', 0, 'first'], ['rows', 1, 'first']]
        environments[0].get().is(environments[0].get())
        environments*.get()*.source*.index == [0, 1]
    }

    def "failed and null non-null leaves propagate once at the indexed path"() {
        given:
        def graphQL = TestUtil.graphQL(SDL, [:]).build()
        def rows = [[name: 'a'], [name: value], [name: 'c']]

        when:
        def response = graphQL.execute(request('{ rows { alias: name } }', rows))

        then:
        response.data.rows == [[alias: 'a'], null, [alias: 'c']]
        response.errors*.path == [['rows', 1, 'alias']]

        where:
        value << [null, CompletableFuture.failedFuture(new RuntimeException('oops')), CompletableFuture.completedFuture(null)]
    }

    def "node limits, serialization errors and data fetcher results match the original executor"() {
        given:
        def graphQL = TestUtil.graphQL(SDL, [:]).build()
        def rows = [[number: 'bad'], [number: DataFetcherResult.newResult().data(4).build()], [number: 5]]
        def results = [false, true].collect { enabled ->
            def input = request('{ rows { n: number } }', rows, [(ENABLED): enabled, (ResultNodesInfo.MAX_RESULT_NODES): limit])
            def response = graphQL.execute(input)
            def counts = input.graphQLContext.get(ResultNodesInfo.RESULT_NODES_INFO)
            [response.toSpecification(), counts.resultNodesCount, counts.maxResultNodesExceeded]
        }

        expect:
        results.first() == results.last()

        where:
        limit << [1, 3, 6, 7, 20]
    }

    def "a cached document never shares conditions or results across requests"() {
        given:
        def cached
        def query = 'query Rows($show: Boolean!) { rows { name number @include(if: $show) } }'
        def graphQL = TestUtil.graphQL(SDL, [:]).preparsedDocumentProvider { input, compute ->
            if (cached == null) {
                cached = compute.apply(input)
            }
            CompletableFuture.completedFuture(cached)
        }.build()
        def pending = new CompletableFuture<String>()

        when:
        def first = graphQL.executeAsync(request(query, [[name: pending, number: 1]]).transform { it.variables([show: true]) })
        def second = graphQL.execute(request(query, [[name: 'second', number: 2]]).transform { it.variables([show: false]) })
        pending.complete('first')

        then:
        second.errors.empty
        second.data.rows == [[name: 'second']]
        first.get(5, TimeUnit.SECONDS).data.rows == [[name: 'first', number: 1]]
    }

    def "custom visibility retains the same per-occurrence callbacks"() {
        given:
        def calls = []
        def visibility = Spy(DefaultGraphqlFieldVisibility) {
            getFieldDefinition(_, _) >> { type, name ->
                calls.add([type.name, name])
                callRealMethod()
            }
        }
        def schema = TestUtil.schema(SDL, [:])
        def registry = schema.codeRegistry.transform { it.fieldVisibility(visibility) }
        def graphQL = GraphQL.newGraphQL(schema.transform { it.codeRegistry(registry) }).build()
        def rows = [[name: 'a'], [name: 'b']]

        when:
        def traces = [false, true].collect { enabled ->
            calls.clear()
            def response = graphQL.execute(request('{ rows { name } }', rows, [(ENABLED): enabled]))
            [response.toSpecification(), calls.toList()]
        }

        then:
        traces.first() == traces.last()
        traces.first()[1].count(['Row', 'name']) >= 2
    }

    def "ordered response factories see completed slot values even with a pending sibling"() {
        given:
        def calls = []
        ResponseMapFactory factory = { keys, values ->
            calls.add([keys, values])
            ResponseMapFactory.DEFAULT.createInsertionOrdered(keys, values)
        }
        def graphQL = TestUtil.graphQL(SDL, [:]).build()
        def pending = new CompletableFuture<String>()
        def input = request('{ rows { alias: name number other } }', [[name: pending, number: 1]])
        GraphQL.unusualConfiguration(input).responseMapFactory().setFactory(factory)

        when:
        def response = graphQL.executeAsync(input)
        pending.complete('x')

        then:
        response.get(5, TimeUnit.SECONDS).errors.empty
        calls == [[['alias', 'number', 'other'], ['x', 1, null]], [['rows'], [[[alias: 'x', number: 1, other: null]]]]]
    }
}
