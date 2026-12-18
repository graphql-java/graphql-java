package graphql.schema.idl

import graphql.schema.idl.errors.RootOperationTypesMustBeDifferentError
import graphql.schema.idl.errors.SchemaProblem
import spock.lang.Specification
import spock.lang.Unroll

class RootOperationTypesMustBeDifferentTest extends Specification {

    static final String TYPES = '''
        type Root { f: String }
        type Other { f: String }
        type Query { f: String }
        type Mutation { f: String }
        type Subscription { f: String }
    '''

    static TypeDefinitionRegistry typeRegistry(String rootOperations) {
        new SchemaParser().parse(TYPES + rootOperations)
    }

    @Unroll
    def "the same object type cannot be two root operation types: #rootOperations"() {
        when:
        def errors = []
        SchemaExtensionsChecker.checkSchemaInvariants(errors, typeRegistry(rootOperations))

        then:
        errors.size() == 1
        errors[0] instanceof RootOperationTypesMustBeDifferentError
        errors[0].message == "The '${firstOperation}' and '${secondOperation}' root operation types MUST be different types, but both are '${typeName}' ${location}"

        where:
        rootOperations                                                       | firstOperation | secondOperation | typeName       | location
        'schema { query: Root mutation: Root }'                              | "query"        | "mutation"      | "Root"         | "[@7:26]"
        'schema { query: Root subscription: Root }'                          | "query"        | "subscription"  | "Root"         | "[@7:26]"
        'schema { mutation: Root subscription: Root }'                       | "mutation"     | "subscription"  | "Root"         | "[@7:29]"
        'schema { query: Root } extend schema { mutation: Root }'            | "query"        | "mutation"      | "Root"         | "[@7:44]"
        'schema { query: Root } extend schema { subscription: Root }'        | "query"        | "subscription"  | "Root"         | "[@7:44]"
        'extend schema { query: Root } extend schema { mutation: Root }'     | "query"        | "mutation"      | "Root"         | "[@7:51]"
        'extend schema { mutation: Root } extend schema { query: Root }'     | "query"        | "mutation"      | "Root"         | "[@7:21]"
        'extend schema { query: Root } extend schema { subscription: Root }' | "query"        | "subscription"  | "Root"         | "[@7:51]"
        // the query root type defaults to the type named Query
        'schema { subscription: Query }'                                     | "query"        | "subscription"  | "Query"        | "[@7:14]"
        'extend schema { mutation: Query }'                                  | "query"        | "mutation"      | "Query"        | "[@7:21]"
        // without a schema definition the other root types default to the types named Mutation and Subscription
        'extend schema { query: Mutation }'                                  | "query"        | "mutation"      | "Mutation"     | "[@7:21]"
        'extend schema { subscription: Mutation }'                           | "mutation"     | "subscription"  | "Mutation"     | "[@7:21]"
        'extend schema { mutation: Subscription }'                           | "mutation"     | "subscription"  | "Subscription" | "[@7:21]"
    }

    def "the error points at the operation type definition that shares its type"() {
        given:
        def sdl = '''
            type Root { f: String }
            schema {
                query: Root
                mutation: Root
            }
        '''

        when:
        def errors = []
        SchemaExtensionsChecker.checkSchemaInvariants(errors, new SchemaParser().parse(sdl))

        then:
        errors.size() == 1
        errors[0] instanceof RootOperationTypesMustBeDifferentError
        errors[0].locations[0].line == 5
    }

    def "one error is reported for each pair of operations sharing a root type"() {
        when:
        def errors = []
        SchemaExtensionsChecker.checkSchemaInvariants(errors, typeRegistry('schema { query: Root mutation: Root subscription: Root }'))

        then:
        errors.size() == 2
        errors.every { it instanceof RootOperationTypesMustBeDifferentError }
        errors[0].message.startsWith("The 'query' and 'mutation' root operation types MUST be different types")
        errors[1].message.startsWith("The 'query' and 'subscription' root operation types MUST be different types")
    }

    @Unroll
    def "distinct root operation types are accepted: #rootOperations"() {
        when:
        def errors = []
        SchemaExtensionsChecker.checkSchemaInvariants(errors, typeRegistry(rootOperations))

        then:
        errors.isEmpty()

        where:
        rootOperations << [
                '',
                'schema { query: Root mutation: Other subscription: Query }',
                'schema { query: Root }',
                'schema { query: Mutation }',
                'schema { mutation: Root subscription: Other }',
                'schema { query: Root } extend schema { mutation: Other }',
                'extend schema { query: Root } extend schema { subscription: Other }',
                'extend schema { query: Root }',
        ]
    }

    @Unroll
    def "executable schema creation fails with a schema problem: #rootOperations"() {
        when:
        new SchemaGenerator().makeExecutableSchema(typeRegistry(rootOperations), RuntimeWiring.MOCKED_WIRING)

        then:
        def schemaProblem = thrown(SchemaProblem)
        schemaProblem.errors.size() == 1
        schemaProblem.errors[0] instanceof RootOperationTypesMustBeDifferentError

        when:
        new FastSchemaGenerator().makeExecutableSchema(typeRegistry(rootOperations), RuntimeWiring.MOCKED_WIRING)

        then:
        def fastSchemaProblem = thrown(SchemaProblem)
        fastSchemaProblem.errors.size() == 1
        fastSchemaProblem.errors[0] instanceof RootOperationTypesMustBeDifferentError

        where:
        rootOperations << [
                'schema { query: Root mutation: Root }',
                'schema { query: Root subscription: Root }',
                'schema { mutation: Root subscription: Root }',
                'schema { query: Root } extend schema { mutation: Root }',
                'schema { query: Root } extend schema { subscription: Root }',
                'extend schema { query: Root } extend schema { mutation: Root }',
                'extend schema { mutation: Query }',
                'extend schema { query: Mutation }',
        ]
    }

    @Unroll
    def "executable schema creation succeeds with distinct root operation types: #rootOperations"() {
        when:
        def schema = new SchemaGenerator().makeExecutableSchema(typeRegistry(rootOperations), RuntimeWiring.MOCKED_WIRING)
        def fastSchema = new FastSchemaGenerator().makeExecutableSchema(typeRegistry(rootOperations), RuntimeWiring.MOCKED_WIRING)

        then:
        [schema, fastSchema].each { built ->
            built.queryType.name == queryTypeName
            built.mutationType?.name == mutationTypeName
            built.subscriptionType?.name == subscriptionTypeName
        }

        where:
        rootOperations                                                    | queryTypeName | mutationTypeName | subscriptionTypeName
        ''                                                                | "Query"       | "Mutation"       | "Subscription"
        'schema { query: Root mutation: Other subscription: Query }'      | "Root"        | "Other"          | "Query"
        'schema { query: Root }'                                          | "Root"        | null             | null
        'schema { query: Mutation }'                                      | "Mutation"    | null             | null
        'schema { mutation: Root subscription: Other }'                   | "Query"       | "Root"           | "Other"
        'extend schema { query: Root } extend schema { mutation: Other }' | "Root"        | "Other"          | "Subscription"
    }

    def "a merged registry is checked once it is made executable"() {
        given:
        def registry = new SchemaParser().parse('type Root { f: String } schema { query: Root }')
        registry.merge(new SchemaParser().parse('extend schema { mutation: Root }'))

        when:
        new SchemaGenerator().makeExecutableSchema(registry, RuntimeWiring.MOCKED_WIRING)

        then:
        def schemaProblem = thrown(SchemaProblem)
        schemaProblem.errors.size() == 1
        schemaProblem.errors[0] instanceof RootOperationTypesMustBeDifferentError
    }
}
