package graphql.execution

import graphql.GraphQLContext
import graphql.TestUtil
import graphql.execution.values.InputInterceptor
import graphql.language.Field
import graphql.language.OperationDefinition
import graphql.parser.Parser
import graphql.schema.GraphQLSchema
import spock.lang.Specification

import static graphql.Scalars.GraphQLInt
import static graphql.schema.GraphQLArgument.newArgument

class PreparedArgumentsTest extends Specification {

    GraphQLSchema schema = TestUtil.schema('''
        type Query {
            leaves(id: ID, int: Int = 5, text: String! = "t", color: Color = RED): Int
            objects(filter: Filter, list: [Int], one: One): Int
            required(id: ID!): Int
        }
        enum Color { RED GREEN }
        input Filter { id: ID, size: Int = 3 }
        input One @oneOf { a: Int, b: Int }
    ''')

    def "evaluates like the unprepared arguments: #query with #variables"() {
        given:
        def field = parse(query)
        def coerced = CoercedVariables.of(variables)

        when:
        def values = prepare(field).getValues(coerced, GraphQLContext.getDefault(), Locale.ENGLISH)

        then:
        values == ValuesResolver.getArgumentValues(schema.codeRegistry, definitions(field), field.arguments, coerced, GraphQLContext.getDefault(), Locale.ENGLISH)
        values == expected
        values.keySet().toList() == expected.keySet().toList()

        where:
        query                                                | variables             || expected
        '{ leaves }'                                         | [:]                   || [int: 5, text: 't', color: 'RED']
        '{ leaves(color: GREEN, id: 4, int: null) }'         | [:]                   || [id: '4', int: null, text: 't', color: 'GREEN']
        'query($v: Int, $w: ID) { leaves(int: $v, id: $w) }' | [:]                   || [int: 5, text: 't', color: 'RED']
        'query($v: Int, $w: ID) { leaves(int: $v, id: $w) }' | [v: null, w: 'w']     || [id: 'w', int: null, text: 't', color: 'RED']
        '{ objects(filter: { id: 1 }, list: 2) }'            | [:]                   || [filter: [id: '1', size: 3], list: [2]]
        'query($v: One) { objects(one: $v) }'                | [v: [a: 1]]           || [one: [a: 1]]
    }

    def "one evaluation per request is enough for #query: #enough"() {
        expect:
        prepare(parse(query)).dependOnlyOnVariables(GraphQLContext.getDefault()) == enough

        where:
        query                                                 || enough
        '{ leaves }'                                          || true
        'query($v: Int) { leaves(int: $v, id: 3) }'           || true
        'query($v: Filter) { objects(filter: $v) }'           || true
        '{ objects(filter: { id: 1 }) }'                      || false
        '{ objects(list: [1]) }'                              || false
    }

    def "arguments that have no value take no room"() {
        given:
        def optional = (0..<40).collect { newArgument().name("a$it").type(GraphQLInt).build() }
        def withDefault = newArgument().name("b").type(GraphQLInt).defaultValueProgrammatic(1).build()

        expect:
        PreparedArguments.prepare(schema.codeRegistry, optional, []).size == 0
        PreparedArguments.prepare(schema.codeRegistry, optional + withDefault, []).size == PreparedArguments.prepare(schema.codeRegistry, [withDefault], []).size
    }

    def "data fetchers receive their own copy of a literal"() {
        given:
        def prepared = prepare(parse('{ objects(filter: { id: 1 }) }'))

        when:
        def first = prepared.getValues(CoercedVariables.emptyVariables(), GraphQLContext.getDefault(), Locale.ENGLISH)
        first.filter.id = 'changed'

        then:
        prepared.getValues(CoercedVariables.emptyVariables(), GraphQLContext.getDefault(), Locale.ENGLISH) == [filter: [id: '1', size: 3]]
    }

    def "errors are raised on every evaluation"() {
        given:
        def prepared = prepare(parse(query))

        when:
        prepared.getValues(CoercedVariables.of(variables), GraphQLContext.getDefault(), Locale.ENGLISH)

        then:
        thrown(expected)

        when:
        prepared.getValues(CoercedVariables.of(variables), GraphQLContext.getDefault(), Locale.ENGLISH)

        then:
        thrown(expected)

        where:
        query                                  | variables      || expected
        '{ required }'                         | [:]            || NonNullableValueCoercedAsNullException
        'query($v: ID) { required(id: $v) }'   | [v: null]      || NonNullableValueCoercedAsNullException
        'query($v: One) { objects(one: $v) }'  | [v: [a: 1, b: 2]] || OneOfTooManyKeysException
        '{ objects(one: { a: null }) }'        | [:]            || OneOfNullValueException
    }

    def "an interceptor still sees external default values"() {
        given:
        def definitions = [newArgument().name("size").type(GraphQLInt).defaultValueProgrammatic(1).build()]
        def prepared = PreparedArguments.prepare(schema.codeRegistry, definitions, [])
        InputInterceptor interceptor = { value, type, context, locale -> value + 1 }
        def contextWithInterceptor = GraphQLContext.newContext().of(InputInterceptor, interceptor).build()

        expect:
        prepared.dependOnlyOnVariables(GraphQLContext.getDefault())
        !prepared.dependOnlyOnVariables(contextWithInterceptor)
        prepared.getValues(CoercedVariables.emptyVariables(), GraphQLContext.getDefault(), Locale.ENGLISH) == [size: 1]
        prepared.getValues(CoercedVariables.emptyVariables(), contextWithInterceptor, Locale.ENGLISH) == [size: 2]
    }

    private PreparedArguments prepare(Field field) {
        PreparedArguments.prepare(schema.codeRegistry, definitions(field), field.arguments)
    }

    private definitions(Field field) {
        schema.queryType.getFieldDefinition(field.name).arguments
    }

    private static Field parse(String query) {
        Parser.parse(query).getFirstDefinitionOfType(OperationDefinition).get().selectionSet.selections[0] as Field
    }
}
