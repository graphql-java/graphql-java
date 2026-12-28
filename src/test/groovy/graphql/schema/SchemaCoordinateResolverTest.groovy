package graphql.schema

import graphql.AssertException
import graphql.TestUtil
import spock.lang.Specification

import static graphql.parser.SchemaCoordinateParser.parseSchemaCoordinate
import static graphql.schema.SchemaCoordinateResolver.resolveSchemaCoordinate

class SchemaCoordinateResolverTest extends Specification {

    static GraphQLSchema schema = TestUtil.schema('''
        directive @private(scope: String!) on FIELD_DEFINITION

        type Query {
            searchBusiness(criteria: SearchCriteria!): [Business]
            node(id: ID): Node
            all: Everything
        }

        interface Node {
            id(format: String): ID
        }

        type Business implements Node {
            id(format: String): ID
            email: String @private(scope: "loggedIn")
        }

        union Everything = Business

        input SearchCriteria {
            filter: SearchFilter
        }

        enum SearchFilter {
            OPEN_NOW
        }
    ''')

    def "resolves #coordinate"() {
        when:
        def element = resolveSchemaCoordinate(schema, parseSchemaCoordinate(coordinate))

        then:
        element.is(expected)
        element != null

        where:
        coordinate                        | expected
        "Business"                        | schema.getObjectType("Business")
        "Everything"                      | schema.getType("Everything")
        "String"                          | schema.getType("String")
        "Business.email"                  | schema.getObjectType("Business").getFieldDefinition("email")
        "Node.id"                         | schema.getType("Node").getFieldDefinition("id")
        "SearchCriteria.filter"           | schema.getType("SearchCriteria").getField("filter")
        "SearchFilter.OPEN_NOW"           | schema.getType("SearchFilter").getValue("OPEN_NOW")
        "Query.searchBusiness(criteria:)" | schema.queryType.getFieldDefinition("searchBusiness").getArgument("criteria")
        "Node.id(format:)"                | schema.getType("Node").getFieldDefinition("id").getArgument("format")
        "@private"                        | schema.getDirective("private")
        "@private(scope:)"                | schema.getDirective("private").getArgument("scope")
        "@deprecated(reason:)"            | schema.getDirective("deprecated").getArgument("reason")
    }

    def "#coordinate does not exist and gives null"() {
        expect:
        resolveSchemaCoordinate(schema, parseSchemaCoordinate(coordinate)) == null

        where:
        coordinate << ["Unknown", "Business.unknown", "Node.unknown", "SearchCriteria.unknown", "SearchFilter.UNKNOWN",
                       "Query.node(unknown:)", "@unknown", "@private(unknown:)"]
    }

    def "#coordinate has no valid containing element"() {
        when:
        resolveSchemaCoordinate(schema, parseSchemaCoordinate(coordinate))

        then:
        def e = thrown(AssertException)
        e.message.contains(message)
        e.message.contains("'$coordinate'")

        where:
        coordinate                   | message
        "Unknown.field"              | "does not exist"
        "Unknown.field(arg:)"        | "does not exist"
        "Query.unknown(arg:)"        | "does not exist"
        "@unknown(arg:)"             | "does not exist"
        "String.length"              | "has no fields, input fields or enum values"
        "Everything.id"              | "has no fields, input fields or enum values"
        "SearchFilter.OPEN_NOW(a:)"  | "is not an object or interface type"
        "SearchCriteria.filter(a:)"  | "is not an object or interface type"
    }
}
