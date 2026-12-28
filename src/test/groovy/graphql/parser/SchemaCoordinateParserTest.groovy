package graphql.parser

import graphql.AssertException
import graphql.schema.SchemaCoordinate
import spock.lang.Specification

import static graphql.parser.SchemaCoordinateParser.parseSchemaCoordinate

class SchemaCoordinateParserTest extends Specification {

    def "parses #coordinate"() {
        when:
        def parsed = parseSchemaCoordinate(coordinate)

        then:
        parsed.typeName == typeName
        parsed.memberName == memberName
        parsed.directiveName == directiveName
        parsed.argumentName == argumentName
        parsed.toString() == coordinate
        parsed == expected
        parsed.hashCode() == expected.hashCode()

        where:
        coordinate                        | typeName       | memberName       | directiveName | argumentName | expected
        "Business"                        | "Business"     | null             | null          | null         | SchemaCoordinate.typeCoordinate("Business")
        "Business.name"                   | "Business"     | "name"           | null          | null         | SchemaCoordinate.memberCoordinate("Business", "name")
        "SearchFilter.OPEN_NOW"           | "SearchFilter" | "OPEN_NOW"       | null          | null         | SchemaCoordinate.memberCoordinate("SearchFilter", "OPEN_NOW")
        "Query.searchBusiness(criteria:)" | "Query"        | "searchBusiness" | null          | "criteria"   | SchemaCoordinate.argumentCoordinate("Query", "searchBusiness", "criteria")
        "@private"                        | null           | null             | "private"     | null         | SchemaCoordinate.directiveCoordinate("private")
        "@private(scope:)"                | null           | null             | "private"     | "scope"      | SchemaCoordinate.directiveArgumentCoordinate("private", "scope")
        "__Type.fields(includeDeprecated:)" | "__Type"     | "fields"         | null          | "includeDeprecated" | SchemaCoordinate.argumentCoordinate("__Type", "fields", "includeDeprecated")
        "_a1._2(_3:)"                     | "_a1"          | "_2"             | null          | "_3"         | SchemaCoordinate.argumentCoordinate("_a1", "_2", "_3")
    }

    def "rejects invalid syntax '#coordinate'"() {
        when:
        parseSchemaCoordinate(coordinate)

        then:
        def e = thrown(InvalidSyntaxException)
        e.message == "Invalid schema coordinate '$coordinate'"
        e.sourcePreview == coordinate

        where:
        coordinate << ["", " ", "@", ".", "1A", "A.", ".b", "A.1b", "A.b.c", "A..b", "A(b:)", "A.b(", "A.b()", "A.b(c)",
                       "A.b(c:", "A.b(c: )", "A.b(c:1)", "A.b(c:).d", "A.b(c:d:)", "@a.b", "@a.b(c:)", "@a()", "@a(b)", "@@a", "A@b",
                       " A", "A ", "A .b", "A. b", "A.b (c:)", "@ a", "A\n", "A,", "#A", "\uFEFFA", "\u00C9"]
    }

    def "different coordinates are not equal"() {
        given:
        def coordinates = ["a", "@a", "a.b", "a.b(c:)", "@a(b:)", "a.c", "a.b(d:)"].collect { parseSchemaCoordinate(it) }

        expect:
        coordinates.toSet().size() == coordinates.size()
    }

    def "a coordinate cannot be created with an invalid name"() {
        when:
        create.call()

        then:
        thrown(AssertException)

        where:
        create << [{ SchemaCoordinate.typeCoordinate("A.b") },
                   { SchemaCoordinate.memberCoordinate("A", "") },
                   { SchemaCoordinate.argumentCoordinate("A", "b", "c:") },
                   { SchemaCoordinate.directiveCoordinate("@a") },
                   { SchemaCoordinate.directiveArgumentCoordinate("a", null) }]
    }
}
