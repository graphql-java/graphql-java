package graphql.execution

import graphql.ExecutionInput
import graphql.GraphQL
import graphql.TestUtil
import graphql.execution.instrumentation.SimplePerformantInstrumentation
import graphql.execution.preparsed.PreparsedDocumentEntry
import graphql.execution.preparsed.PreparsedDocumentProvider
import graphql.language.Argument
import graphql.language.Document
import graphql.language.Field
import graphql.language.OperationDefinition
import graphql.language.SelectionSet
import graphql.language.StringValue
import graphql.parser.Parser
import graphql.schema.DataFetcher
import graphql.schema.GraphQLSchema
import spock.lang.Specification

import java.lang.ref.WeakReference
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap

class DocumentPlanCacheTest extends Specification {

    static final SDL = "type Query { a(n: Int): String self: Query }"

    def schema = newSchema()
    def cache = new DocumentPlanCache()
    // large enough for some 100 of them to fill the cache
    def large = "{ ${(0..<2_000).collect { "a$it: a" }.join(' ')} }".toString()

    private static GraphQLSchema newSchema() {
        return TestUtil.schema(SDL, [Query: [a: { env -> "a" } as DataFetcher, self: { env -> "self" } as DataFetcher]])
    }

    private PreparsedDocumentEntry entry(String text = large) {
        return new PreparsedDocumentEntry(Parser.parse(text))
    }

    private DocumentPlan request(PreparsedDocumentEntry entry) {
        return entry.getDocumentPlan(entry.document, schema, cache)
    }

    private static PreparsedDocumentProvider provider(Map<String, PreparsedDocumentEntry> documents) {
        return { ExecutionInput input, parse -> CompletableFuture.completedFuture(documents.computeIfAbsent(input.query, { parse.apply(input) })) } as PreparsedDocumentProvider
    }

    def "documents that are used once take no place"() {
        when:
        def entries = (0..<5).collect { entry("{ a$it: a }") }
        entries.each { request(it) }

        then:
        cache.keptCount == 0

        when:
        entries.each { request(it) }

        then:
        cache.keptCount == 5
        entries.each { assert request(it).isKept }
    }

    def "the size is limited, and documents that take turns do not push each other out"() {
        given:
        def entries = (0..<300).collect { entry() }

        when:
        3.times { entries.each { request(it) } }
        def kept = entries.findAll { request(it).isKept }

        then:
        cache.totalSize <= DocumentPlanCache.MAX_SIZE
        cache.keptCount == kept.size()
        kept.size() > 50

        when:
        5.times { entries.each { request(it) } }

        then:
        kept.every { request(it).isKept }
    }

    def "a document that is used often gets the place of one that is not used any more"() {
        given:
        def old = (0..<200).collect { entry() }
        3.times { old.each { request(it) } }
        def recent = (0..<20).collect { entry() }

        when:
        200.times { recent.each { request(it) } }

        then:
        recent.every { request(it).isKept }
        cache.totalSize <= DocumentPlanCache.MAX_SIZE
    }

    def "a document that is too large is not kept"() {
        given:
        def argument = Argument.newArgument("n", StringValue.of("x" * (DocumentPlanCache.MAX_DOCUMENT_SIZE + 1))).build()
        def operation = OperationDefinition.newOperationDefinition().operation(OperationDefinition.Operation.QUERY)
                .selectionSet(SelectionSet.newSelectionSet().selection(Field.newField("a").arguments([argument]).build()).build()).build()
        def tooLarge = new PreparsedDocumentEntry(Document.newDocument().definition(operation).build())

        when:
        3.times { request(tooLarge) }

        then:
        !request(tooLarge).isKept
        cache.keptCount == 0
    }

    def "plans that grow after they got a place are counted"() {
        given:
        def documents = new ConcurrentHashMap<String, PreparsedDocumentEntry>()
        def graphQL = GraphQL.newGraphQL(schema).preparsedDocumentProvider(provider(documents)).build()
        def queries = (0..<150).collect { "query Q$it $large".toString() }

        when:
        4.times { queries.each { assert graphQL.execute(it).errors.isEmpty() } }

        then:
        graphQL.planCache.keptCount in 10..100
        graphQL.planCache.totalSize > 10_000_000
        graphQL.planCache.totalSize <= DocumentPlanCache.MAX_SIZE
    }

    def "a transformed instance shares the plans if it has the same schema"() {
        given:
        def graphQL = GraphQL.newGraphQL(schema).build()

        expect:
        graphQL.transform { it.instrumentation(new SimplePerformantInstrumentation()) }.planCache.is(graphQL.planCache)
        !graphQL.transform { it.schema(newSchema()) }.planCache.is(graphQL.planCache)
    }

    def "cached documents do not keep the schema they were used with"() {
        given:
        def documents = new ConcurrentHashMap<String, PreparsedDocumentEntry>()
        def dropped = executeAndDrop(documents)

        when:
        for (int i = 0; i < 50 && dropped.get() != null; i++) {
            System.gc()
            Thread.sleep(20)
        }

        then:
        documents.size() == 1
        dropped.get() == null
    }

    private static WeakReference<GraphQLSchema> executeAndDrop(Map<String, PreparsedDocumentEntry> documents) {
        def graphQL = GraphQL.newGraphQL(newSchema()).preparsedDocumentProvider(provider(documents)).build()
        5.times { assert graphQL.execute("{ self { a } }").data == [self: [a: "a"]] }
        return new WeakReference<>(graphQL.graphQLSchema)
    }
}
