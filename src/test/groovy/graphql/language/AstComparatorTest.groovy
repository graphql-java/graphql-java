package graphql.language

import graphql.parser.Parser
import spock.lang.Specification

class AstComparatorTest extends Specification {

    static Value parseArgumentValue(String valueLiteral) {
        def document = new Parser().parseDocument("{ field(arg: $valueLiteral) }")
        return document.definitions[0].selectionSet.selections[0].arguments[0].value
    }

    def "object values with the same fields in a different order are equal"() {
        expect:
        AstComparator.sameValue(parseArgumentValue(value1), parseArgumentValue(value2))

        where:
        value1                    | value2
        '{}'                      | '{}'
        '{a: 1}'                  | '{a: 1}'
        '{a: 1, b: 2}'            | '{b: 2, a: 1}'
        '{a: 1, b: 2, c: 3}'      | '{c: 3, b: 2, a: 1}'
        '{a: {x: 1, y: 2}, b: 2}' | '{b: 2, a: {y: 2, x: 1}}'
        '{a: [{x: 1, y: 2}]}'     | '{a: [{y: 2, x: 1}]}'
        '{a: "x", b: [1, 2]}'     | '{b: [1, 2], a: "x"}'
        '{a: $v, b: null}'        | '{b: null, a: $v}'
        '{a: 1, a: 2}'            | '{a: 2, a: 1}'
    }

    def "object values with different fields are not equal"() {
        expect:
        !AstComparator.sameValue(parseArgumentValue(value1), parseArgumentValue(value2))

        where:
        value1                  | value2
        '{a: 1}'                | '{a: 2}'
        '{a: 1}'                | '{a: "1"}'
        '{a: 1, b: 2}'          | '{a: 1, b: 3}'
        '{a: 1, b: 2}'          | '{a: 1, c: 2}'
        '{a: 1, b: 2}'          | '{b: 2, a: 1, c: 3}'
        '{a: 1}'                | '{a: 1, b: 2}'
        '{a: 1, b: 2}'          | '{a: 1}'
        '{a: {x: 1, y: 2}}'     | '{a: {x: 1, y: 3}}'
        '{a: {x: 1, y: 2}}'     | '{a: {y: 2, x: 1, z: 3}}'
        '{a: [{x: 1}, {y: 2}]}' | '{a: [{y: 2}, {x: 1}]}'
        '{a: 1, a: 2}'          | '{a: 1, a: 3}'
        '{a: 1}'                | '1'
        '{a: 1}'                | '[1]'
        '{a: 1}'                | 'null'
    }

    def "values that are not object values keep their order sensitivity"() {
        expect:
        AstComparator.sameValue(parseArgumentValue(value1), parseArgumentValue(value2)) == equal

        where:
        value1   | value2   | equal
        '[1, 2]' | '[1, 2]' | true
        '[1, 2]' | '[2, 1]' | false
        '1'      | '1'      | true
        '1'      | '2'      | false
        '1.0'    | '1.0'    | true
        '"a"'    | '"a"'    | true
        'ENUM'   | 'ENUM'   | true
        'ENUM'   | 'OTHER'  | false
        'null'   | 'null'   | true
        'true'   | 'true'   | true
        'true'   | 'false'  | false
        '$v'     | '$v'     | true
        '$v'     | '$w'     | false
    }

    def "same value handles nulls"() {
        expect:
        AstComparator.sameValue(null, null)
        !AstComparator.sameValue(null, parseArgumentValue('1'))
        !AstComparator.sameValue(parseArgumentValue('1'), null)
    }

    def "nodes with object value arguments in a different field order are equal"() {
        given:
        def document1 = new Parser().parseDocument('{ field(arg: {a: 1, b: 2}) }')
        def document2 = new Parser().parseDocument('{ field(arg: {b: 2, a: 1}) }')
        def document3 = new Parser().parseDocument('{ field(arg: {a: 1, b: 3}) }')

        expect:
        AstComparator.isEqual(document1, document2)
        !AstComparator.isEqual(document1, document3)
        AstComparator.isEqual(document1.definitions, document2.definitions)
        !AstComparator.isEqual(document1.definitions, document3.definitions)
    }
}
