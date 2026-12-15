package graphql.execution

import graphql.ExecutionInput
import graphql.TestUtil
import graphql.schema.DataFetchingEnvironment
import graphql.schema.PropertyDataFetcher
import spock.lang.Specification

import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

import static graphql.execution.PlannedSelectionSet.ENABLED

class PlannedSourceTest extends Specification {
    def "planned getter calls remain single reads for changing source types, exceptions, futures and cache invalidation"() {
        given:
        def graph = TestUtil.graphQL('type Query { rows: [Row] } type Row { name: String, index: Int }', [:]).build()
        def query = '{ rows { label: name index } }'
        def trace = new PlannedExecutionTrace()
        def reads = []
        def delayed = new CompletableFuture<String>()
        def rows = [
                new PlannedGetterRow(number: 0, reads: reads, result: 'first'),
                new PlannedGetterRow(number: 1, reads: reads, result: delayed),
                [name: 'map', index: 2],
                new PlannedOtherRow(),
                new PlannedGetterRow(number: 4, reads: reads, result: new IllegalArgumentException('broken')),
                new PlannedGetterRow(number: 5, reads: reads, result: 'cleared'),
                new PlannedGetterRow(number: 6, reads: reads, result: 'last')
        ]
        def input = ExecutionInput.newExecutionInput(query).root([rows: rows])
                .graphQLContext([(ENABLED): true, (PlannedExecutionTrace): trace]).build()

        when:
        def pending = graph.executeAsync(input)
        delayed.complete('async')
        def result = pending.get(5, TimeUnit.SECONDS)

        then:
        reads == [0, 1, 4, 5, 6]
        result.errors*.path == [['rows', 4, 'label']]
        result.data.rows*.label == ['first', 'async', 'map', 'other', null, 'cleared', 'last']
        result.data.rows*.index == (0..6).toList()
        trace.count('getter') > 0
    }

    def "canonical and exceptional scalar list elements preserve output and paths"() {
        given:
        def graph = TestUtil.graphQL('type Query { ints: [Int] flags: [Boolean!] names: [[String]] }', [:]).build()
        def root = [ints: [0, 1, '3', 'invalid', null, 123.4, DataFetcherResult.newResult().data(15).build()],
                    flags: [true, false, null], names: [['a', 1, null], null, ['b']]]
        def request = { boolean planned ->
            graph.execute(ExecutionInput.newExecutionInput('{ ints flags names }').root(root).graphQLContext([(ENABLED): planned]))
        }

        expect:
        request(true).toSpecification() == request(false).toSpecification()
    }

    def "a resolver can introduce a node limit after the operation starts"() {
        given:
        def graph = TestUtil.graphQL('type Query { first: String second: String }', [
                Query: [first: { env ->
                    env.graphQlContext.put(new String(ResultNodesInfo.MAX_RESULT_NODES), 1)
                    'one'
                } as graphql.schema.DataFetcher]
        ]).build()
        def input = ExecutionInput.newExecutionInput('{ first second }').root([second: 'two']).graphQLContext([(ENABLED): true]).build()

        when:
        def result = graph.execute(input)
        def nodes = input.graphQLContext.get(ResultNodesInfo.RESULT_NODES_INFO)

        then:
        result.data == [first: 'one', second: null]
        nodes.resultNodesCount == 2
        nodes.maxResultNodesExceeded
    }
}

class PlannedGetterRow {
    int number
    List reads
    Object result

    Object getName() {
        reads.add(number)
        if (number == 5) {
            PropertyDataFetcher.clearReflectionCache()
        }
        if (result instanceof Exception) {
            throw result
        }
        result
    }

    int getIndex(DataFetchingEnvironment environment) {
        environment.executionStepInfo.path.parent.segmentIndex
    }
}

class PlannedOtherRow {
    String getName() {
        'other'
    }

    int getIndex() {
        3
    }
}
