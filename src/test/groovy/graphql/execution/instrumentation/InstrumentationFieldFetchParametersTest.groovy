package graphql.execution.instrumentation

import graphql.ExecutionInput
import graphql.TestUtil
import graphql.execution.ExecutionStepInfo
import graphql.execution.ExecutionStrategyParameters
import graphql.execution.ResultPath
import graphql.execution.instrumentation.parameters.InstrumentationFieldFetchParameters
import graphql.execution.instrumentation.parameters.InstrumentationFieldParameters
import graphql.schema.DataFetchingEnvironment
import graphql.schema.GraphQLFieldDefinition
import graphql.schema.GraphQLTypeUtil
import spock.lang.Specification

import java.util.concurrent.atomic.AtomicInteger
import java.util.function.Supplier

import static graphql.Scalars.GraphQLString
import static graphql.schema.GraphQLFieldDefinition.newFieldDefinition

class InstrumentationFieldFetchParametersTest extends Specification {

    def "getField does not invoke the environment supplier when the field definition is supplied"() {
        given:
        def fieldDef = newFieldDefinition().name("name").type(GraphQLString).build()
        Supplier<DataFetchingEnvironment> throwingSupplier = { throw new IllegalStateException("environment should not be built") }

        def parameters = new InstrumentationFieldFetchParameters(null, fieldDef, throwingSupplier, null, true)

        when:
        def field = parameters.getField()

        then:
        field.is(fieldDef)
        GraphQLTypeUtil.isLeaf(field.getType())
        parameters.isTrivialDataFetcher()
    }

    def "getField falls back to the supplier when no field definition is supplied"() {
        given:
        def fieldDef = newFieldDefinition().name("name").type(GraphQLString).build()
        def callCount = new AtomicInteger()
        def stepInfo = Mock(ExecutionStepInfo) {
            getFieldDefinition() >> fieldDef
        }
        def environment = Mock(DataFetchingEnvironment) {
            getExecutionStepInfo() >> stepInfo
        }
        Supplier<DataFetchingEnvironment> countingSupplier = { callCount.incrementAndGet(); environment }

        def parameters = new InstrumentationFieldFetchParameters(null, countingSupplier, null, false)

        when:
        def field = parameters.getField()

        then:
        field.is(fieldDef)
        callCount.get() == 1
    }

    def "getPath reads the response path without invoking the environment supplier"() {
        given:
        def path = ResultPath.parse("/hero")
        def strategyParameters = Stub(ExecutionStrategyParameters) {
            getPath() >> path
        }
        Supplier<DataFetchingEnvironment> throwingSupplier = { throw new IllegalStateException("environment should not be built") }
        def parameters = new InstrumentationFieldFetchParameters(null, throwingSupplier, strategyParameters, false)

        expect:
        parameters.getPath() == path
    }

    def "InstrumentationFieldParameters getField does not invoke the step info supplier when the field definition is supplied"() {
        given:
        def fieldDef = newFieldDefinition().name("name").type(GraphQLString).build()
        Supplier<ExecutionStepInfo> throwingSupplier = { throw new IllegalStateException("step info should not be built") }

        def parameters = new InstrumentationFieldParameters(null, fieldDef, throwingSupplier)

        when:
        def field = parameters.getField()

        then:
        field.is(fieldDef)
    }

    def "instrumentation can inspect the field definition and response path in beginFieldFetching"() {
        given:
        def sdl = '''
            type Query {
                hero: Hero
            }
            type Hero {
                name: String
                friends: [Hero]
            }
        '''
        def root = [hero: [name: "Luke", friends: [[name: "Han", friends: []]]]]
        def graphQL = TestUtil.graphQL(sdl).build()

        Map<String, Boolean> leafByField = [:]
        Set<List<Object>> fetchedPaths = [] as Set
        List<Object> suppliedFieldDefinitions = []
        List<Boolean> stepInfoMatchesField = []
        def instrumentation = new SimplePerformantInstrumentation() {
            @Override
            InstrumentationContext<Object> beginFieldExecution(InstrumentationFieldParameters parameters, InstrumentationState state) {
                suppliedFieldDefinitions.add(suppliedFieldDefinition(parameters))
                // the lazily built step info is still available and agrees with the eagerly supplied definition
                stepInfoMatchesField.add(parameters.getExecutionStepInfo().getFieldDefinition() == parameters.getField())
                return SimpleInstrumentationContext.noOp()
            }

            @Override
            FieldFetchingInstrumentationContext beginFieldFetching(InstrumentationFieldFetchParameters parameters, InstrumentationState state) {
                suppliedFieldDefinitions.add(suppliedFieldDefinition(parameters))
                GraphQLFieldDefinition fieldDef = parameters.getField()
                leafByField.put(fieldDef.getName(), GraphQLTypeUtil.isLeaf(fieldDef.getType()))
                fetchedPaths.add(parameters.getPath().toList())
                return FieldFetchingInstrumentationContext.NOOP
            }
        }

        when:
        def result = graphQL.transform({ it.instrumentation(instrumentation) })
                .execute(ExecutionInput.newExecutionInput('{ lead: hero { name friends { nickname: name } } }').root(root).build())

        then:
        result.errors.isEmpty()
        leafByField == [hero: false, name: true, friends: false]
        fetchedPaths == ([['lead'], ['lead', 'name'], ['lead', 'friends'], ['lead', 'friends', 0, 'nickname']] as Set)
        // every field execution and field fetch was given the field definition eagerly by the engine
        !suppliedFieldDefinitions.isEmpty()
        suppliedFieldDefinitions.every { it != null }
        // the lazy execution step info path in beginFieldExecution still works alongside the eager definition
        !stepInfoMatchesField.isEmpty()
        stepInfoMatchesField.every { it }
    }

    private static Object suppliedFieldDefinition(InstrumentationFieldParameters parameters) {
        def field = InstrumentationFieldParameters.getDeclaredField("fieldDefinition")
        field.setAccessible(true)
        return field.get(parameters)
    }
}
