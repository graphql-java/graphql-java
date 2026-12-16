package graphql.validation

import graphql.TestUtil
import graphql.language.Document
import graphql.language.Field
import graphql.language.FragmentSpread
import graphql.language.InlineFragment
import graphql.language.OperationDefinition
import graphql.language.Selection
import graphql.language.SelectionSet
import graphql.parser.Parser
import graphql.parser.ParserEnvironment
import graphql.parser.ParserOptions
import graphql.schema.GraphQLFieldDefinition
import graphql.schema.GraphQLFieldsContainer
import graphql.schema.GraphQLSchema
import graphql.schema.visibility.GraphqlFieldVisibility
import spock.lang.Specification
import spock.lang.Timeout

import java.util.concurrent.atomic.AtomicInteger

/**
 * The quick check decides whether the check that reports errors runs at all, so these are about both sides of that decision.
 */
class MergedFieldsPreCheckTest extends Specification {

    static int TYPES = 80

    GraphQLSchema schema = TestUtil.schema("""
        type Query { node: Node any: Any }
        interface Node { id: ID node: Node named(name: String): String pair(a: Int, b: Int): Int }
        union Any = ${(0..<TYPES).collect { "T$it" }.join(' | ')}
        ${(0..<TYPES).collect { "type T$it implements Node { id: ID node: Node named(name: String): String pair(a: Int, b: Int): Int own: ${it % 2 ? 'Int' : 'String'} x: T$it }" }.join('\n')}
    """)

    def "accepts #description"() {
        expect:
        validate(query).empty

        where:
        description                                     | query
        "the same leaf on many types"                   | "{ any { ${onEachType('__typename id')} } }"
        "different fields on many types"                | "{ any { ${onEachType('x { id }')} } }"
        "different arguments on different object types" | '{ node { ... on T0 { a: named(name: "a") } ... on T1 { a: named(name: "b") } } }'
        "arguments in another order and repeated nodes" | '{ node { ...F ...F named(name: "a") } node { ...F } } fragment F on Node { named(name: "a") node { ...G } } fragment G on Node { id }'
        "more response names than are scanned"          | "{ node { ${(0..40).collect { "a$it: id" }.join(' ')} a3: id a40: id } }"
        "response names with the same hash code"        | "{ node { ${(0..<8).collect { colliding(it) + ': id' }.join(' ')} other: id ${colliding(5)}: id } }"
        "colliding response names"                      | "{ node { ${(0..<200).collect { colliding(it) + ': id' }.join(' ')} } }"
    }

    def "reports #description"() {
        when:
        def errors = validate(query)

        then:
        errors*.validationErrorType == [ValidationErrorType.FieldsConflict] * count
        errors[0].description.contains(message)

        where:
        description                                      | query                                                                                        || count | message
        "different shapes on different object types"     | '{ node { ... on T0 { own } ... on T1 { own } } }'                                           || 1     | "'node/own' : returns different types 'String' and 'Int'"
        "a conflict among many types"                    | "{ any { ${onEachType('a: id')} ... on T3 { a: named } } }"                                  || 2     | "any/a"
        "a conflict with a field on an interface"        | '{ node { ... on T0 { a: named(name: "a") } ... on T1 { a: id } a: named(name: "a") } }'     || 2     | "node/a"
        "a repeated argument that hides another one"     | '{ node { a: pair(a: 1, b: 2) ... on T0 { a: pair(a: 1, a: 1) } } }'                         || 1     | "'node/a' : fields have different arguments"
        "a repeated argument on one of two object types" | '{ node { ... on T1 { a: pair(a: 1, b: 2) } ... on T0 { a: pair(a: 1, a: 1) } ... on T0 { a: pair(a: 1, b: 2) } } }' || 1 | "'node/a' : fields have different arguments"
        "a conflict in a fragment that is spread twice"  | '{ a: node { ...F } b: node { ...F } } fragment F on Node { node { x: id x: named } }'        || 1     | "a/node/x"
        "a conflict between fragments in a nested field" | '{ node { ...F ...G } } fragment F on Node { node { x: id } } fragment G on Node { node { x: named } }' || 1     | "node/node/x"
    }

    def "the limits count merged fields and not nodes"() {
        given:
        def query = '{ a: node { ...F } b: node { ...F node { id } } } fragment F on Node { node { id id } }'
        def limits = { count, depth -> QueryComplexityLimits.newLimitsWithDefaults().maxMergedFieldCount(count).maxDepth(depth).build() }

        expect:
        validate(query, limits(6, 3)).empty
        validate(query, limits(5, 3))*.description == ['Query has 6 merged fields, exceeding the maximum allowed 5']
        validate(query, limits(6, 2))*.description == ['Query depth 3 exceeds maximum allowed depth 2']
    }

    @Timeout(20)
    def "the limits stop fields on different object types that expand to exponentially many groups"() {
        given: "fragments that reach another set of fragments for nearly every path of response names"
        def levels = 40
        def leafSchema = TestUtil.schema('type Query { any: Any } union Any = A | B type A { next: T } type B { next: T } type T { next: T id: ID }')
        def fragments = (0..<levels).collect {
            """
            fragment P$it on T { a: next { ...P${it + 1} ...Q1 } b: next { ...P${it + 1} } }
            fragment Q$it on T { a: next { ...Q${it + 1} } b: next { ...Q${it + 1} } }
            """
        }.join('')
        def query = "{ any { ... on A { next { ...P0 ...Q0 } } ... on B { next { ...P0 ...Q0 } } } } $fragments fragment P$levels on T { id } fragment Q$levels on T { id }"

        when:
        def errors = new Validator().validateDocument(leafSchema, Parser.parse(query), Locale.ENGLISH)

        then:
        errors*.validationErrorType == [ValidationErrorType.MaxQueryMergedFieldCountExceeded]
    }

    def "deep fields need no more of the stack than before with #description"() {
        given:
        def query = '{ any { ...F0 } } fragment F' + levels + ' on Any { __typename } ' + (0..<levels).collect {
            "fragment F$it on Any { ... on T0 { next { ...F${it + 1} } } ... on T1 { next { ...F${it + 1} } } }"
        }.join(' ')
        def deepSchema = TestUtil.schema('type Query { any: Any } union Any = T0 | T1 type T0 { next: Any } type T1 { next: Any }')
        def document = Parser.parse(query)
        def outcome = null

        when:
        def thread = new Thread(null, {
            try {
                outcome = new Validator().validateDocument(deepSchema, document, { true }, Locale.ENGLISH, limits)*.validationErrorType
            } catch (StackOverflowError e) {
                outcome = e
            }
        }, "small stack", 256 * 1024)
        thread.start()
        thread.join()

        then:
        outcome == expected

        where:
        description      | levels | limits                     || expected
        "default limits" | 490    | null                       || [ValidationErrorType.MaxQueryDepthExceeded]
        "no limits"      | 250    | QueryComplexityLimits.NONE || []
    }

    @Timeout(20)
    def "many arguments are compared once, no matter how many selections the fields are part of"() {
        given: "fragments that reach another set of fields for nearly every path of response names, each with the same two fields"
        def levels = 11
        def leafSchema = TestUtil.schema('type Query { t: T } type T { t: T n: Int f(l: [Int]): Int }')
        def fragments = (0..<levels).collectMany { d ->
            (0..d).collect { i ->
                def next = "...S${i == 0 ? 0 : i + 1}x${d + 1}"
                def selections = d == levels - 1 ? 'e: n' : "a: t { $next ${i == 0 ? "...S1x${d + 1}" : ''} } b: t { $next }"
                "fragment S${i}x$d on T { ${i == 0 ? '...X' : ''} $selections }"
            }
        }.join(' ')
        def options = ParserOptions.defaultOperationParserOptions.transform { it.maxTokens(1_000_000).maxWhitespaceTokens(1_000_000) }
        def field = "k: f(${(0..<4000).collect { "a$it: 1" }.join(' ')})"
        def query = "{ t { ...S0x0 } } $fragments fragment X on T { $field $field }"
        def document = Parser.parse(ParserEnvironment.newParserEnvironment().document(query).parserOptions(options).build())

        when:
        def errors = new Validator().validateDocument(leafSchema, document, Locale.ENGLISH)

        then:
        errors*.validationErrorType.unique() == [ValidationErrorType.UnknownArgument, ValidationErrorType.MaxValidationErrorsReached]
    }

    def "the arguments are the same if each field has the same arguments as another one"() {
        expect:
        validate('{ a: node { ...F ...G } b: node { ...G ...H } c: node { ...H ...F } } ' + fragments('1', '1')).empty
        validate('{ a: node { ...F ...G } b: node { ...G ...H } c: node { ...H ...F } } ' + fragments('1', '2'))*.validationErrorType == [ValidationErrorType.FieldsConflict] * 2
    }

    private static String fragments(String second, String third) {
        """
            fragment F on Node { x: pair(a: 1, b: 2) }
            fragment G on Node { x: pair(b: 2, a: $second) }
            fragment H on Node { x: pair(a: $third, b: 2) }
        """
    }

    def "a document built by hand can use a node twice"() {
        given:
        def id = new Field("id")
        def selections = new SelectionSet([id, id])
        def node = new Field("node", selections)
        def operation = OperationDefinition.newOperationDefinition().selectionSet(new SelectionSet([node, node])).build()
        def limits = QueryComplexityLimits.newLimitsWithDefaults().maxMergedFieldCount(2).build()

        expect:
        new Validator().validateDocument(schema, new Document([operation]), { true }, Locale.ENGLISH, limits).empty
    }

    def "operations with different root types can share nodes"() {
        given:
        def twoRoots = TestUtil.schema('type Query { a: Int } type Mutation { a: String }')
        def query = Parser.parse('{ a ... on Query { a } }').getFirstDefinitionOfType(OperationDefinition).get().transform { it.name("q") }
        def mutation = query.transform { it.name("m").operation(OperationDefinition.Operation.MUTATION) }
        def conflicts = { operations ->
            new Validator().validateDocument(twoRoots, new Document(operations), Locale.ENGLISH).findAll { it.validationErrorType == ValidationErrorType.FieldsConflict }
        }

        expect: "the fields are checked with the types of the first operation"
        conflicts([query, mutation]).empty
        conflicts([mutation, query]).size() == 1
    }

    def "every operation checks the variables in shared fragments"() {
        given:
        def query = '''
            query A($v: String) { node { ...F ...G } }
            query B { node { ...F } }
            query C { node { ...H ...G } }
            fragment F on Node { node { ...G } id }
            fragment G on Node { named(name: $v) }
            fragment H on Node { id }
        '''

        when:
        def errors = validate(query)

        then:
        errors*.validationErrorType == [ValidationErrorType.UndefinedVariable] * 2
        errors*.queryPath == [["node", "F", "node", "G", "named"], ["node", "G", "named"]]
    }

    def "a variable used by a directive before it is defined is undefined but not unused"() {
        given:
        def withDirective = TestUtil.schema('directive @d(v: Int) on VARIABLE_DEFINITION type Query { f(a: Int): Int }')

        when:
        def errors = new Validator().validateDocument(withDirective, Parser.parse('query($a: Int @d(v: $b), $b: Int) { f(a: $a) }'), Locale.ENGLISH)

        then:
        errors*.validationErrorType == [ValidationErrorType.VariableNotAllowed, ValidationErrorType.UndefinedVariable]
    }

    def "a document that spends the budget is still checked"() {
        given: "many places that have the same fields, each with another one"
        def fields = 'id ' * 200
        def query = { last -> "{ ${(0..<300).collect { "p$it: node { x$it: id ...F }" }.join(' ')} } fragment F on Node { $fields $last }" }

        expect:
        validate(query('id')).empty
        validate(query('id: named'))*.validationErrorType == [ValidationErrorType.FieldsConflict]
    }

    def "the work is bounded by the size of the document if #description"() {
        given: "fields that count how often they are collected"
        def collected = new AtomicInteger()
        def limits = QueryComplexityLimits.newLimitsWithDefaults().maxMergedFieldCount(90_000).maxFieldOccurrences(1_000_000).build()
        def document = Parser.parse("{ node { $selections } } ${doubling('D', length)} ${doubling('K', length)} ${manySets(13)} fragment X on Node { ${'id ' * 200} }")
        def counting = withSelections(document) { countingFields(it, collected) }

        when:
        def errors = new Validator().validateDocument(schema, counting, { true }, Locale.ENGLISH, limits)

        then: "it is not the millions of fields that could be merged"
        errors*.validationErrorType == [ValidationErrorType.MaxQueryMergedFieldCountExceeded]
        collected.get() in 1..<100_000

        where:
        description                                                 | length | selections
        "the fields on an object type come last and exceed a limit" | 17     | 'x: node { e: node { ...S0x0 } } ... on T0 { x: node { y: node { ...D0 } } }'
        "the first of several object types exceeds a limit"         | 15     | 'y: node { ...D0 } ... on T0 { x: node { ...K0 } } ... on T1 { x: node { ...S0x0 } }'
    }

    def "a fragment is not looked up by name each time a spread of it is met"() {
        given: "many fields with the same selections, below them a spread that counts how often its name is needed"
        def names = new AtomicInteger()
        def document = Parser.parse("{ ${(0..<500).collect { "a$it: node { ...S id }" }.join(' ')} } fragment S on Node { $selections } fragment N on Node { id }")
        def counting = withSelections(document) { countingSpreads(it, names) }

        when:
        def errors = new Validator().validateDocument(schema, counting, Locale.ENGLISH)

        then:
        errors.empty
        names.get() < 20

        where:
        selections << ['node { ...N }', 'node { ...N id }', '...N']
    }

    def "a field visibility is asked once for each field of a type"() {
        given:
        def asked = []
        def visibility = new GraphqlFieldVisibility() {
            List<GraphQLFieldDefinition> getFieldDefinitions(GraphQLFieldsContainer container) {
                container.fieldDefinitions
            }

            GraphQLFieldDefinition getFieldDefinition(GraphQLFieldsContainer container, String name) {
                asked << container.name + '.' + name
                name == 'own' ? null : container.getFieldDefinition(name)
            }
        }
        def askingSchema = schema.transform { it.codeRegistry(schema.codeRegistry.transform { it.fieldVisibility(visibility) }) }
        def places = (0..<8).toList().permutations().take(200).withIndex().collect { order, i -> "a$i: node { ${order.collect { "...F$it" }.join(' ')} }" }
        def query = "{ ${places.join(' ')} hidden: node { ... on T0 { own own } } } ${(0..<8).collect { "fragment F$it on Node { id node { id node { id } } }" }.join(' ')}"

        when:
        def errors = new Validator().validateDocument(askingSchema, Parser.parse(query), Locale.ENGLISH)

        then:
        errors*.validationErrorType.unique() == [ValidationErrorType.FieldUndefined]
        asked.toSorted() == ['Node.id', 'Node.node', 'Query.node', 'T0.own']
    }

    private static Document withSelections(Document document, Closure<SelectionSet> change) {
        document.transform { builder ->
            builder.definitions(document.definitions.collect { definition -> definition.transform { it.selectionSet(change(definition.selectionSet)) } })
        }
    }

    private static SelectionSet countingFields(SelectionSet selectionSet, AtomicInteger counter) {
        changeSelections(selectionSet) { it instanceof Field ? new CountingField(it, it.selectionSet ? countingFields(it.selectionSet, counter) : null, counter) : it }
    }

    private static SelectionSet countingSpreads(SelectionSet selectionSet, AtomicInteger counter) {
        changeSelections(selectionSet) {
            if (it instanceof FragmentSpread) {
                return it.name == 'N' ? new CountingSpread(it, counter) : it
            }
            it.selectionSet ? it.transform { builder -> builder.selectionSet(countingSpreads(it.selectionSet, counter)) } : it
        }
    }

    private static SelectionSet changeSelections(SelectionSet selectionSet, Closure<Selection> change) {
        def changed = selectionSet.selections.collect { selection ->
            selection instanceof InlineFragment ? selection.transform { it.selectionSet(changeSelections(selection.selectionSet, change)) } : change(selection)
        }
        new SelectionSet(changed)
    }

    /**
     * Fragments that each expand to twice as many fields as the next one.
     */
    private static String doubling(String name, int length) {
        (0..<length).collect {
            "fragment $name$it on Node { ${it == length - 1 ? 'id' : "a: node { ...$name${it + 1} } b: node { ...$name${it + 1} }"} }"
        }.join(' ')
    }

    /**
     * Fragments that reach another set of fragments for each path of response names. Every set has the fragment X.
     */
    private static String manySets(int levels) {
        (0..<levels).collectMany { d ->
            (0..d).collect { i ->
                def next = "...S${i == 0 ? 0 : i + 1}x${d + 1}"
                def selections = d == levels - 1 ? 'id' : "a: node { $next ${i == 0 ? "...S1x${d + 1}" : ''} } b: node { $next }"
                "fragment S${i}x$d on Node { ${i == 0 ? '...X' : ''} $selections }"
            }
        }.join(' ')
    }

    private static String onEachType(String selections) {
        (0..<TYPES).collect { "... on T$it { $selections }" }.join(' ')
    }

    private static String colliding(int number) {
        (0..<8).collect { (number >> it) & 1 ? 'Aa' : 'BB' }.join('')
    }

    private List<ValidationError> validate(String query, QueryComplexityLimits limits = null) {
        // so that a conflict is the only error of a field with a repeated argument
        def rules = { it != OperationValidationRule.UNIQUE_ARGUMENT_NAMES }
        new Validator().validateDocument(schema, Parser.parse(query), rules, Locale.ENGLISH, limits)
    }
}

/**
 * Counts how often the response name is needed, which is at least once each time the field is collected.
 */
class CountingField extends Field {
    private final AtomicInteger counter

    CountingField(Field field, SelectionSet selectionSet, AtomicInteger counter) {
        super(field.name, field.alias, field.arguments, field.directives, selectionSet, field.sourceLocation, field.comments, field.ignoredChars, field.additionalData)
        this.counter = counter
    }

    @Override
    String getResultKey() {
        counter.incrementAndGet()
        super.getResultKey()
    }
}

class CountingSpread extends FragmentSpread {
    private final AtomicInteger counter

    CountingSpread(FragmentSpread spread, AtomicInteger counter) {
        super(spread.name, spread.directives, spread.sourceLocation, spread.comments, spread.ignoredChars, spread.additionalData)
        this.counter = counter
    }

    @Override
    String getName() {
        counter?.incrementAndGet()
        super.getName()
    }
}
