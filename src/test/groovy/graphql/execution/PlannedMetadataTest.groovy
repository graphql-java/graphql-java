package graphql.execution

import graphql.ExecutionInput
import graphql.GraphQLContext
import graphql.TestUtil
import graphql.introspection.Introspection
import graphql.schema.DataFetcher
import graphql.schema.DataFetchingEnvironment
import graphql.schema.DataFetchingEnvironmentImpl
import graphql.schema.idl.RuntimeWiring
import org.dataloader.BatchLoader
import org.dataloader.DataLoaderFactory
import org.dataloader.DataLoaderRegistry
import spock.lang.Specification

import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

import static graphql.execution.PlannedSelectionSet.ENABLED

class PlannedMetadataTest extends Specification {
    private static final String SDL = '''
        directive @label(value: String!) on FIELD
        type Query { rows: [Row] }
        type Row { child: Child! }
        type Child { detail: Detail! }
        type Detail { value(multiplier: Int = 2): Int!, group: Child }
    '''

    def "a retained environment can be read and copied after its siblings finish"() {
        given:
        List<DataFetchingEnvironment> captured = []
        def gql = TestUtil.graphQL(SDL, [Detail: [group: { env ->
            captured.add(env)
            null
        } as DataFetcher]]).build()
        def query = 'query Q($name: String!) { rows { child { detail { g: group @label(value: $name) { detail { value } } } } } }'
        def rows = [[child: [detail: [id: 1]]], [child: [detail: [id: 2]]]]
        def request = ExecutionInput.newExecutionInput(query).root([rows: rows]).variables([name: 'hello'])
                .graphQLContext([(ENABLED): true])

        when:
        def result = gql.execute(request)
        def first = captured.first()
        def tasks = (0..<32).collect {
            CompletableFuture.supplyAsync { [first.queryDirectives, first.selectionSet, first.executionStepInfo] }
        }
        def metadata = tasks.collect { it.get(5, TimeUnit.SECONDS) }
        def copy = DataFetchingEnvironmentImpl.newDataFetchingEnvironment(captured.last()).build()

        then:
        result.errors.empty
        captured*.source == [[id: 1], [id: 2]]
        metadata.every { it[0].is(first.queryDirectives) && it[1].is(first.selectionSet) && it[2].is(first.executionStepInfo) }
        first.queryDirectives.getImmediateAppliedDirective('label').first().getArgument('value').value == 'hello'
        first.selectionSet.contains('detail/value')
        first.executionStepInfo.path.toList() == ['rows', 0, 'child', 'detail', 'g']
        copy.executionStepInfo.path.toList() == ['rows', 1, 'child', 'detail', 'g']
        copy.executionStepInfo.parent.objectType.name == 'Child'
        copy.selectionSet.is(captured.last().selectionSet)
        copy.queryDirectives.is(captured.last().queryDirectives)
    }

    def "deferred steps preserve local context, argument values, parent paths and non-null failure at a list index"() {
        given:
        def values = [new CompletableFuture<Integer>(), new CompletableFuture<Integer>()]
        def captured = []
        def graph = TestUtil.graphQL(SDL, [Detail: [value: { env ->
            captured.add(env)
            values[env.source.index]
        } as DataFetcher]]).build()
        def rows = [0, 1].collect { index ->
            DataFetcherResult.newResult().data([child: [detail: [index: index]]]).localContext('local-' + index).build()
        }
        def query = '{ r: rows { child { d: detail { v: value } } } }'

        when:
        def result = graph.executeAsync(ExecutionInput.newExecutionInput(query).root([rows: rows]).graphQLContext([(ENABLED): true]).build())
        values[1].complete(4)
        values[0].completeExceptionally(new IllegalArgumentException('source failure'))
        def completed = result.get(5, TimeUnit.SECONDS)

        then:
        completed.errors*.path == [['r', 0, 'child', 'd', 'v']]
        completed.data.r == [null, [child: [d: [v: 4]]]]
        captured*.localContext == ['local-0', 'local-1']
        captured*.arguments == [[multiplier: 2], [multiplier: 2]]
        captured*.executionStepInfo*.parent*.path*.toList() == [['r', 0, 'child', 'd'], ['r', 1, 'child', 'd']]
    }

    def "abstract lists resolve every source, keeping arguments and concrete non-null steps"() {
        given:
        def sdl = """
            type Query { items(size: Int): [Item!]! }
            interface Item { id: Int! }
            type A implements Item { id: Int! }
            type B implements Item { id: Int! }
        """
        def types = []
        def paths = []
        DataFetcher fetcher = { env ->
            paths.add([env.executionStepInfo.parent.simplePrint(), env.executionStepInfo.path.toList(), env.localContext])
            env.source.id
        }
        def wiring = RuntimeWiring.newRuntimeWiring()
                .type('Item') { it.typeResolver { env ->
                    types.add([env.object.id, env.arguments.size, env.selectionSet.contains('id'), env.localContext])
                    env.schema.getObjectType(env.object.type)
                } }
                .type('A') { it.dataFetcher('id', fetcher) }
                .type('B') { it.dataFetcher('id', fetcher) }
        def gql = TestUtil.graphQL(sdl, wiring).build()
        def values = ['A', 'B', 'B', 'A'].withIndex().collect { name, i ->
            DataFetcherResult.newResult().data([type: name, id: i]).localContext('row' + i).build()
        }

        when:
        def response = gql.execute(ExecutionInput.newExecutionInput('{ a: items(size: 4) { id } }')
                .root([items: values]).graphQLContext([(ENABLED): true]))

        then:
        response.errors.empty
        response.data.a*.id == [0, 1, 2, 3]
        types == (0..<4).collect { [it, 4, true, 'row' + it] }
        paths == ['A!', 'B!', 'B!', 'A!'].withIndex().collect { type, i -> [type, ['a', i, 'id'], 'row' + i] }
    }

    def "data loader dispatch at #depth levels includes every key from the previous level exactly once"() {
        given:
        def sdl = 'type Query { rows: [Row!]! } type Row { child: Row!, loaded: Int! }'
        def batches = []
        BatchLoader loader = { keys ->
            batches.add(keys)
            CompletableFuture.completedFuture(keys)
        }
        def gql = TestUtil.graphQL(sdl, [Row: [
                child: { env -> env.source } as DataFetcher,
                loaded: { env -> env.getDataLoader('keys').load(env.source) } as DataFetcher
        ]]).build()
        def registry = new DataLoaderRegistry().register('keys', DataLoaderFactory.newDataLoader(loader))
        def query = '{ rows { ' + ('child { ' * depth) + ' loaded ' + ('}' * depth) + ' } }'
        def keys = [10, 20, 30]
        def input = ExecutionInput.newExecutionInput(query).root([rows: keys]).dataLoaderRegistry(registry)
                .graphQLContext([(ENABLED): true]).build()

        when:
        def response = gql.executeAsync(input).get(5, TimeUnit.SECONDS)
        def rows = response.data.rows
        depth.times { rows = rows*.child }

        then:
        response.errors.empty
        batches == [keys]
        rows*.loaded == keys

        where:
        depth << [0, 13, 14, 15, 16, 19, 65]
    }

    def "siblings retain separate deferred environments after a list cursor has visited the last row"() {
        given:
        def captured = []
        def sdl = 'type Query { rows: [Row!]! } type Row { a: Int!, b: Int! }'
        DataFetcher fetcher = { env ->
            captured.add(env)
            env.field.name == 'a' ? env.source.id : CompletableFuture.completedFuture(env.source.id)
        }
        def graph = TestUtil.graphQL(sdl, [Row: [a: fetcher, b: fetcher]]).build()
        def rows = (0..<64).collect { index ->
            DataFetcherResult.newResult().data([id: index]).localContext("local-" + index).build()
        }
        def input = ExecutionInput.newExecutionInput('{ r: rows { first: a last: b } }')
                .root([rows: rows]).graphQLContext([(ENABLED): true])

        when:
        def result = graph.execute(input)
        def copies = captured.reverse().collect { env ->
            CompletableFuture.supplyAsync {
                def copy = DataFetchingEnvironmentImpl.newDataFetchingEnvironment(env).build()
                [copy.executionStepInfo.path.toList(), copy.localContext, copy.source.id, copy.parentType.name,
                 copy.level, copy.arguments, copy.executionStepInfo.parent.path.toList()]
            }
        }

        then:
        result.errors.empty
        result.data.r == (0..<64).collect { [first: it, last: it] }
        copies.reverse().collect { it.get(5, TimeUnit.SECONDS) } == (0..<64).collectMany { i ->
            ['first', 'last'].collect { key -> [['r', i, key], 'local-' + i, i, 'Row', 2, [:], ['r', i]] }
        }
    }

    def "an asynchronous batch failure reports its own indexed resolver environment"() {
        given:
        def sdl = 'type Query { rows: [Row!]! } type Row { id: Int, loaded: Int }'
        def keys = [10, 20, 30]
        def pending = new CompletableFuture<List<Integer>>()
        BatchLoader loader = { requested -> pending }
        def graph = TestUtil.graphQL(sdl, [Row: [
                loaded: { env -> env.getDataLoader('keys').load(env.source.id) } as DataFetcher
        ]]).build()
        def registry = new DataLoaderRegistry().register('keys', DataLoaderFactory.newDataLoader(loader))
        def input = ExecutionInput.newExecutionInput('{ rows { id l: loaded } }').root([rows: keys.collect { [id: it] }])
                .dataLoaderRegistry(registry).graphQLContext([(ENABLED): true]).build()

        when:
        def result = graph.executeAsync(input)
        pending.completeExceptionally(new IllegalArgumentException('batch error'))
        def response = result.get(5, TimeUnit.SECONDS)

        then:
        response.errors*.path.toSet() == (0..<3).collect { ['rows', it, 'l'] }.toSet()
        response.errors.size() == 3
        response.data.rows == keys.collect { [id: it, l: null] }
    }

    def "root loader fetches finish as one batch before nested list loader dispatch"() {
        given:
        def calls = []
        def first = new CompletableFuture<List<List<Integer>>>()
        def second = new CompletableFuture<List<Integer>>()
        BatchLoader root = { keys ->
            calls.add(['root', keys])
            first
        }
        BatchLoader child = { keys ->
            calls.add(['child', keys])
            second
        }
        def registry = new DataLoaderRegistry().register('parents', DataLoaderFactory.newDataLoader(root))
                .register('children', DataLoaderFactory.newDataLoader(child))
        def sdl = 'type Query { rows(key: Int!): [Row!]! } type Row { loaded: Int! }'
        def graph = TestUtil.graphQL(sdl, [
                Query: [rows: { env -> env.getDataLoader('parents').load(env.getArgument('key')) } as DataFetcher],
                Row: [loaded: { env -> env.getDataLoader('children').load(env.source) } as DataFetcher]
        ]).build()
        def query = '{ a: rows(key: 1) { loaded } b: rows(key: 2) { loaded } }'
        def input = ExecutionInput.newExecutionInput(query).dataLoaderRegistry(registry).graphQLContext([(ENABLED): true]).build()

        when:
        def future = graph.executeAsync(input)

        then:
        !future.done
        calls == [['root', [1, 2]]]

        when:
        first.complete([[3, 4], [5, 6]])

        then:
        !future.done
        calls.size() == 2
        calls.last().first() == 'child'
        calls.last().last().sort(false) == [3, 4, 5, 6]

        when:
        second.complete(calls.last().last())
        def response = future.get(5, TimeUnit.SECONDS)

        then:
        response.errors.empty
        response.data == [a: [[loaded: 3], [loaded: 4]], b: [[loaded: 5], [loaded: 6]]]
        calls.size() == 2
    }

    def "a pending list fetch waits for its asynchronous exception handler and keeps the original row"() {
        given:
        def pending = new CompletableFuture<Integer>()
        def handled = new CompletableFuture<DataFetcherExceptionHandlerResult>()
        def failures = []
        DataFetcherExceptionHandler handler = { params ->
            def env = params.dataFetchingEnvironment
            failures.add([params.exception.message, env.source, env.executionStepInfo.path.toList()])
            handled
        }
        def graph = TestUtil.graphQL('type Query { rows: [Row!]! } type Row { value: Int }', [
                Row: [value: { env -> env.source == 7 ? pending : env.source } as DataFetcher]
        ]).defaultDataFetcherExceptionHandler(handler).build()
        def input = ExecutionInput.newExecutionInput('{ rows { v: value } }').root([rows: [5, 7, 9]])
                .graphQLContext([(ENABLED): true]).build()

        when:
        def result = graph.executeAsync(input)
        pending.completeExceptionally(new IllegalStateException("async error"))

        then:
        !result.done
        failures == [['async error', 7, ['rows', 1, 'v']]]

        when:
        handled.complete(DataFetcherExceptionHandlerResult.newResult().build())
        def response = result.get(5, TimeUnit.SECONDS)

        then:
        response.errors.empty
        response.data == [rows: [[v: 5], [v: null], [v: 9]]]
        failures.size() == 1
    }

    def "copied environments keep field-specific scalar types, child selections and directive variables"() {
        given:
        def sdl = '''
            directive @label(value: String!) on FIELD
            type Query { rows: [Row!]! }
            type Row { name: String!, details: Details }
            type Details { key: Int!, other: Boolean! }
        '''
        def captured = []
        DataFetcher fetcher = { env ->
            captured.add(env)
            env.source[env.field.name]
        }
        def graph = TestUtil.graphQL(sdl, [Row: [name: fetcher, details: fetcher]]).build()
        def rows = [[name: 'Ada', details: [key: 17]], [name: 'Bea', details: [key: 42]]]
        def query = 'query Q($v: String!) { rows { name @label(value:"n") x: details @label(value:$v) { key } } }'

        when:
        def result = graph.execute(ExecutionInput.newExecutionInput(query).root([rows: rows]).variables([v: 'detail'])
                .graphQLContext([(ENABLED): true]))
        def last = captured.last()

        then:
        result.errors.empty
        result.data.rows == [[name: 'Ada', x: [key: 17]], [name: 'Bea', x: [key: 42]]]
        captured*.fieldDefinition*.name == ['name', 'details', 'name', 'details']
        captured.every { it.fieldType.is(it.fieldDefinition.type) && it.variables == [v: 'detail'] }
        captured.collect { it.queryDirectives.getImmediateAppliedDirective('label').first().getArgument('value').value } ==
                ['n', 'detail', 'n', 'detail']
        last.executionStepInfo.path.toList() == ['rows', 1, 'x']
        last.selectionSet.contains('key')
        !last.selectionSet.contains('other')
        !captured.first().selectionSet.contains('key')
    }

    def "the live node limit is visible through every alias of a context builder"() {
        given:
        def builder = GraphQLContext.newContext()
        def a = builder.build()
        def b = builder.build()
        def key = ResultNodesInfo.MAX_RESULT_NODES
        def equalKey = new String(key)

        expect:
        a.get(key) == null
        a.maxResultNodes == null

        when:
        insert(builder, b, equalKey)

        then:
        a.get(key) == 5
        a.maxResultNodes == 5

        when:
        b.stream().filter { it.key == key }.findFirst().get().setValue(7)

        then:
        a.get(key) == 7
        a.maxResultNodes == 7

        when:
        b.delete(key)

        then:
        a.get(key) == null
        a.maxResultNodes == null

        where:
        insert << [
                { writer, context, name -> writer.put(name, 5) },
                { writer, context, name -> writer.of([(name): 5]) },
                { writer, context, name -> context.put(name, 5) },
                { writer, context, name -> context.compute(name) { k, v -> 5 } },
                { writer, context, name -> context.computeIfAbsent(name) { 5 } }
        ]
    }

    def "a cached #field selection still checks the request's introspection policy"() {
        given:
        def trace = new PlannedExecutionTrace()
        def query = "{ rows { __typename } alias: " + field + " }"
        def docs = [:]
        def graph = TestUtil.graphQL(SDL, [:]).preparsedDocumentProvider { input, compute ->
            CompletableFuture.completedFuture(docs.computeIfAbsent(input.query, { compute.apply(input) }))
        }.build()
        def execute = { boolean planned, boolean disabled ->
            graph.execute(ExecutionInput.newExecutionInput(query)
                    .graphQLContext([(ENABLED): planned, (PlannedExecutionTrace): trace, (Introspection.INTROSPECTION_DISABLED): disabled]))
        }

        when:
        def initial = execute(true, false)
        def denied = execute(true, true)
        def allowed = execute(true, false)

        then:
        initial.errors.empty
        initial.data.alias != null
        !denied.errors.empty
        denied.toSpecification() == execute(false, true).toSpecification()
        allowed.toSpecification() == initial.toSpecification()
        trace.count('hit') == 2

        where:
        field << ['__schema { queryType { name } }', '__type(name: "Row") { name }']
    }
}
