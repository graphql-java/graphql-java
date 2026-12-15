package graphql.execution

import graphql.ExecutionInput
import graphql.TestUtil
import graphql.execution.instrumentation.tracing.TracingInstrumentation
import graphql.schema.DataFetcher
import spock.lang.Specification

import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

import static graphql.execution.PlannedSelectionSet.ENABLED

class PlannedTracingTest extends Specification {
    def "tracing preserves resolver order, paths, schema names and failed fetches with trivial fields enabled = #include"() {
        given:
        def tracing = new TracingInstrumentation(TracingInstrumentation.Options.newOptions().includeTrivialDataFetchers(include))
        def sdl = 'type Query { rows: [Row!]! } type Row { i: Int! name: String }'
        def gql = TestUtil.graphQL(sdl, [Row: [name: { env ->
            if (env.source.i == 1) {
                return CompletableFuture.failedFuture(new IllegalArgumentException('test error'))
            }
            CompletableFuture.completedFuture('two')
        } as DataFetcher]]).instrumentation(tracing).build()
        def run = { boolean planned ->
            def result = gql.execute(ExecutionInput.newExecutionInput('{ items: rows { i alias: name } }')
                    .root([rows: [[i: 1], [i: 2]]]).graphQLContext([(ENABLED): planned]))
            def resolvers = result.extensions.tracing.execution.resolvers
            assert resolvers.every { it.startOffset >= 0 && it.duration >= 0 }
            [data: result.data, errors: result.errors*.toSpecification(), records: resolvers.collect {
                [it.path, it.fieldName, it.parentType, it.returnType, it.keySet().toList()]
            }]
        }

        when:
        def original = run(false)
        def planned = run(true)

        then:
        planned == original
        planned.errors*.path == [['items', 0, 'alias']]
        planned.records.any { it[0] == ['items', 1, 'alias'] && it[1..3] == ['name', 'Row', 'String'] }

        where:
        include << [true, false]
    }

    def "tracing a property projection captures its original path through delayed, failed and coerced values (include=#include)"() {
        given:
        def tracer = new TracingInstrumentation(TracingInstrumentation.Options.newOptions().includeTrivialDataFetchers(include))
        def sdl = 'type Query { rows: [Row!]! } type Row { id: Int! name: String }'
        def graph = TestUtil.graphQL(sdl, [:]).instrumentation(tracer).build()
        def run = { boolean planned ->
            def values = [new CompletableFuture<String>(), new CompletableFuture<String>()]
            def rows = [[id: 1, name: values[0]], [id: 2, name: values[1]], [id: 3, name: 33], [id: 4, name: 'four']]
            def input = ExecutionInput.newExecutionInput('{ items: rows { id label: name } }')
                    .root([rows: rows]).graphQLContext([(ENABLED): planned]).build()
            def pending = graph.executeAsync(input)
            assert !pending.done
            values[1].completeExceptionally(new IllegalArgumentException('failed property'))
            values[0].complete('one')
            def result = pending.get(5, TimeUnit.SECONDS)
            def records = result.extensions.tracing.execution.resolvers.collect {
                assert it.startOffset >= 0 && it.duration >= 0
                [it.path, it.fieldName, it.parentType, it.returnType, it.keySet().toList()]
            }
            [data: result.data, errors: result.errors*.toSpecification(), records: records]
        }

        when:
        def expected = run(false)
        def actual = run(true)

        then:
        actual == expected
        actual.errors*.path == [['items', 1, 'label']]
        actual.data.items*.label == ['one', null, '33', 'four']
        !include || actual.records.takeRight(2)*.first() == [['items', 1, 'label'], ['items', 0, 'label']]

        where:
        include << [true, false]
    }
}
