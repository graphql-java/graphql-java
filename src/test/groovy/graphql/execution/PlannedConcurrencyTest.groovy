package graphql.execution

import graphql.ExecutionInput
import graphql.GraphqlErrorBuilder
import graphql.TestUtil
import graphql.execution.preparsed.PreparsedDocumentEntry
import graphql.language.Document
import graphql.parser.Parser
import spock.lang.Specification

import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

import static graphql.execution.PlannedSelectionSet.ENABLED

class PlannedConcurrencyTest extends Specification {
    def "concurrent first use publishes one incremental state and one error per indexed path"() {
        given:
        def context = new ExecutionContextBuilder().executionId(ExecutionId.generate()).build()
        def error = GraphqlErrorBuilder.newError().message("bad").build()
        def pool = Executors.newFixedThreadPool(8)

        expect:
        context.errors.empty
        context.incrementalCallsIfPresent() == null

        when:
        def writes = (0..<512).collect { index ->
            CompletableFuture.supplyAsync({
                context.addError(error, ResultPath.rootPath().segment('a').segment(index % 64))
                context.incrementalCallState
            }, pool)
        }
        def values = writes.collect { it.get(5, TimeUnit.SECONDS) }
        def snapshot = context.errors
        context.addError(error, ResultPath.rootPath().segment("new"))

        then:
        snapshot.size() == 64
        context.errors.size() == 65
        values.every { it.is(context.incrementalCallsIfPresent()) }

        cleanup:
        pool.shutdownNow()
    }

    def "two documents sharing an operation never share conflicting fragment definitions"() {
        given:
        def operation = Parser.parse('{ item { ...F } }').definitions.first()
        def docs = ['a', 'b'].collectEntries { field ->
            def fragment = Parser.parse('fragment F on Item { ' + field + ' }').definitions.first()
            def document = Document.newDocument().definitions([operation, fragment]).build()
            [(field): new PreparsedDocumentEntry(document)]
        }
        def engine = TestUtil.graphQL('type Query { item: Item! } type Item { a: Int b: Int }')
                .preparsedDocumentProvider { input, parse -> CompletableFuture.completedFuture(docs[input.query]) }.build()
        def pool = Executors.newFixedThreadPool(8)

        when:
        def requests = (0..<512).collect { index ->
            CompletableFuture.supplyAsync({
                String field = index % 2 == 0 ? 'a' : 'b'
                def root = [item: [a: index, b: -index]]
                def result = engine.execute(ExecutionInput.newExecutionInput(field).root(root).graphQLContext([(ENABLED): true]))
                result.errors.empty && result.data == [item: [(field): root.item[field]]]
            }, pool)
        }

        then:
        requests.every { it.get(5, TimeUnit.SECONDS) }

        cleanup:
        pool.shutdownNow()
    }

    def "selection variants survive concurrent eviction without reusing another alias or variable"() {
        given:
        def queries = (0..<192).collect { i ->
            'query Q' + i + '($yes: Boolean!) { r' + i + ': value extra: value @include(if: $yes) }'
        }
        def docs = queries.collectEntries { [(it): new PreparsedDocumentEntry(Parser.parse(it))] }
        def graph = TestUtil.graphQL('type Query { value: Int }')
                .preparsedDocumentProvider { input, parse -> CompletableFuture.completedFuture(docs[input.query]) }.build()
        def pool = Executors.newFixedThreadPool(8)

        when:
        def tasks = (0..<1536).collect { turn ->
            CompletableFuture.supplyAsync({
                int i = turn % queries.size()
                boolean include = turn.intdiv(queries.size()) % 2 == 0
                def selected = [('r' + i): turn]
                if (include) {
                    selected.extra = turn
                }
                def result = graph.execute(ExecutionInput.newExecutionInput(queries[i]).variables([yes: include])
                        .root([value: turn]).graphQLContext([(ENABLED): true]))
                result.errors.empty && result.data == selected
            }, pool)
        }

        then:
        tasks.every { it.get(10, TimeUnit.SECONDS) }

        cleanup:
        pool.shutdownNow()
    }

    def "default execution IDs remain distinct and round-trip as UUIDs across concurrent requests"() {
        given:
        def pool = Executors.newFixedThreadPool(8)

        when:
        def workers = (0..<8).collect {
            CompletableFuture.supplyAsync({
                (0..<2048).collect { ExecutionId.generate().toString() }
            }, pool)
        }
        def ids = workers.collectMany { it.get(10, TimeUnit.SECONDS) }

        then:
        ids.toSet().size() == 8 * 2048
        ids.every { UUID.fromString(it).toString() == it }

        cleanup:
        pool.shutdownNow()
    }
}
