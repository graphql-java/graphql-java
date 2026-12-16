package graphql.execution

import graphql.GraphQLContext
import graphql.TestUtil
import graphql.execution.preparsed.PreparsedDocumentEntry
import graphql.parser.Parser
import spock.lang.Specification

class DocumentPlanTest extends Specification {

    static final SDL = 'type Query { a: String b(n: Int): String self: Query }'

    def schema = TestUtil.schema(SDL)
    def document = Parser.parse('''
        query One($x: Boolean!, $y: Boolean! $n: Int) { a @skip(if: $x) ...F }
        query Two($z: Boolean!) { self @include(if: $z) { a } }
        fragment F on Query { self { ... @include(if: $y) { b(n: $n) } } }
    ''')

    def cache = new DocumentPlanCache()

    private static CoercedVariables variables(Map<String, Object> values) {
        return CoercedVariables.of(values)
    }

    def "an entry has the plan from its second use on, for one schema at a time"() {
        given:
        def entry = new PreparsedDocumentEntry(document)
        def otherSchema = TestUtil.schema(SDL)

        when:
        def first = entry.getDocumentPlan(document, schema, cache)
        def second = entry.getDocumentPlan(document, schema, cache)
        def third = entry.getDocumentPlan(document, schema, cache)

        then:
        !first.is(second)
        second.is(third)
        second.schema.is(schema)

        when: "the schema changes for good"
        def others = (0..<10).collect { entry.getDocumentPlan(document, otherSchema, cache) }

        then:
        others.every { it.schema.is(otherSchema) }
        !others[0].is(others[1])
        others[8].is(others[9])
        !entry.getDocumentPlan(document, schema, cache).is(second)
        entry.getDocumentPlan(document, otherSchema, cache).is(others[9])
    }

    def "schemas that take turns do not replace each other's plan"() {
        given:
        def entry = new PreparsedDocumentEntry(document)
        def otherSchemas = (0..<3).collect { TestUtil.schema(SDL) }
        entry.getDocumentPlan(document, schema, cache)
        def plan = entry.getDocumentPlan(document, schema, cache)

        when:
        def others = (0..<20).collect {
            def used = otherSchemas.collect { entry.getDocumentPlan(document, it, cache) }
            assert entry.getDocumentPlan(document, schema, cache).is(plan)
            used
        }.flatten()

        then:
        others.every { !it.is(plan) && it.size == 0 }
        cache.keptCount == 1
    }

    def "everything that is kept for an operation counts"() {
        given:
        def text = (0..<50).collect { "query q$it { ...f$it } fragment f$it on Query { a b(n: $it) }" }.join(' ')
        def plan = new DocumentPlan(Parser.parse(text), schema, cache)

        when:
        def sizes = [plan.size]
        def operations = (0..<50).collect {
            def operation = plan.getOperation("q$it")
            sizes << plan.size
            operation
        }

        then:
        operations.every { it.fragmentsByName.is(operations[0].fragmentsByName) }
        operations[0].fragmentsByName.size() == 50
        (1..50).every { sizes[it] > sizes[it - 1] }

        when:
        def executionPlan = operations[1].getExecutionPlan(variables([:]))
        def size = plan.size

        then:
        size > sizes[50]

        when:
        def executionContext = ExecutionContextBuilder.newExecutionContextBuilder().graphQLContext(GraphQLContext.newContext().build()).graphQLSchema(schema).executionId(ExecutionId.from("1")).build()
        def selection = OwnSelectionSet.planOf(executionPlan.collectRootFields(executionContext, schema.queryType, operations[1].operationDefinition.selectionSet))
        def sizeWithFields = plan.size
        2.times { selection.plannedFields[1].getPreparedArguments(schema.codeRegistry) }

        then:
        sizeWithFields > size
        plan.size == sizeWithFields + selection.plannedFields[1].getPreparedArguments(schema.codeRegistry).size
        plan.size > sizeWithFields
    }

    def "requests share an execution plan if they have the same values in skip and include"() {
        given:
        def one = new DocumentPlan(document, schema, cache).getOperation("One")

        when:
        def plan = one.getExecutionPlan(variables(x: true, y: false, n: 1))

        then:
        plan.is(one.getExecutionPlan(variables(x: true, y: false, n: 2)))
        !plan.is(one.getExecutionPlan(variables(x: true, y: true, n: 1)))
        !plan.is(one.getExecutionPlan(variables(x: false, y: false, n: 1)))
        plan.is(one.getExecutionPlan(variables(x: true, y: false)))
    }

    def "a plan that is not reused is made for each request"() {
        given:
        def one = new DocumentPlan(document, schema).getOperation("One")

        expect:
        !one.getExecutionPlan(variables(x: true, y: false)).is(one.getExecutionPlan(variables(x: true, y: false)))
    }

    def "a plan is only used in an execution context with the same operation and conditions"() {
        given:
        def one = new DocumentPlan(document, schema, cache).getOperation("One")
        def two = new DocumentPlan(document, schema, cache).getOperation("Two")
        def plan = one.getExecutionPlan(variables(x: true, y: false))

        expect:
        plan.isFor(schema, one.operationDefinition, one.fragmentsByName, variables(x: true, y: false, n: 3))
        !plan.isFor(schema, one.operationDefinition, one.fragmentsByName, variables(x: true, y: true))
        !plan.isFor(schema, two.operationDefinition, one.fragmentsByName, variables(x: true, y: false))
        !plan.isFor(TestUtil.schema(SDL), one.operationDefinition, one.fragmentsByName, variables(x: true, y: false))
    }

    def "only a limited number of combinations is kept"() {
        given:
        def names = (0..5).collect { "v$it".toString() }
        def text = "query Q(${names.collect { "\$$it: Boolean!" }.join(' ')}) { ${names.collect { "$it: a @skip(if: \$$it)" }.join(' ')} }"
        def operation = new DocumentPlan(Parser.parse(text), schema, cache).getOperation(null)
        def combinations = (0..<64).collect { bits -> variables(names.withIndex().collectEntries { name, i -> [name, (bits & (1 << i)) != 0] }) }

        when:
        def plans = combinations.collect { operation.getExecutionPlan(it) }
        def again = combinations.collect { operation.getExecutionPlan(it) }

        then:
        (0..<64).count { plans[it].is(again[it]) } == 16
    }

    def "combinations are only kept as long as the document does not take more than its share"() {
        given:
        def names = (0..3).collect { "v$it".toString() }
        def text = "query Q(${names.collect { "\$$it: Boolean!" }.join(' ')}) { ${names.collect { "$it: a @skip(if: \$$it)" }.join(' ')} ${(0..<1500).collect { "a$it: a" }.join(' ')} }"
        def documentPlan = new DocumentPlan(Parser.parse(text), schema, cache)
        def operation = documentPlan.getOperation(null)
        def executionContext = ExecutionContextBuilder.newExecutionContextBuilder().graphQLContext(GraphQLContext.newContext().build()).graphQLSchema(schema).executionId(ExecutionId.from("1")).build()

        when:
        def reused = (0..<16).collect { bits ->
            def values = variables(names.withIndex().collectEntries { name, i -> [name, (bits & (1 << i)) != 0] })
            def plan = operation.getExecutionPlan(values)
            plan.collectRootFields(executionContext, schema.queryType, operation.operationDefinition.selectionSet)
            plan.is(operation.getExecutionPlan(values))
        }

        then:
        reused.count(true) in 2..4
        !documentPlan.isTooLarge()
    }

    def "an operation is found by the rules for names every time"() {
        given:
        def plan = new DocumentPlan(document, schema, cache)

        expect:
        plan.getOperation("One").is(plan.getOperation("One"))
        plan.getOperation("Two").operationDefinition.name == "Two"
        plan.getOperation("").operationDefinition.name == "One"

        when:
        plan.getOperation(null)
        then:
        thrown(UnknownOperationException)

        when:
        plan.getOperation("Three")
        then:
        thrown(UnknownOperationException)
    }
}
