package graphql.execution.instrumentation

import com.google.common.collect.ImmutableList
import graphql.AssertException
import graphql.execution.instrumentation.fieldvalidation.FieldValidationInstrumentation
import graphql.execution.instrumentation.fieldvalidation.SimpleFieldValidation
import graphql.execution.instrumentation.parameters.InstrumentationExecutionParameters
import graphql.execution.instrumentation.parameters.InstrumentationFieldFetchParameters
import graphql.execution.instrumentation.parameters.InstrumentationFieldParameters
import graphql.execution.instrumentation.tracing.TracingInstrumentation
import spock.lang.Specification

import java.util.function.BiFunction

class FieldCallbacksTest extends Specification {

    static class RequestOnly extends SimplePerformantInstrumentation {
        @Override
        InstrumentationContext beginExecution(InstrumentationExecutionParameters parameters, InstrumentationState state) {
            return null
        }
    }

    static class LegacyFetch extends SimplePerformantInstrumentation {
        @Override
        InstrumentationContext<Object> beginFieldFetch(InstrumentationFieldFetchParameters parameters, InstrumentationState state) {
            return null
        }
    }

    static class DerivedFromLegacyFetch extends LegacyFetch {
    }

    static class FieldExecution implements Instrumentation {
        @Override
        InstrumentationContext<Object> beginFieldExecution(InstrumentationFieldParameters parameters, InstrumentationState state) {
            return null
        }
    }

    def "instrumentation that overrides no field callback does not observe fields"() {
        expect:
        FieldCallbacks.implementedBy(instrumentation) == 0

        where:
        instrumentation << [SimplePerformantInstrumentation.INSTANCE, SimpleInstrumentation.INSTANCE, new RequestOnly(),
                            new FieldValidationInstrumentation(new SimpleFieldValidation()), new ChainedInstrumentation(),
                            new ChainedInstrumentation(new RequestOnly(), new ChainedInstrumentation(new RequestOnly()))]
    }

    def "implemented field callbacks are found wherever they are declared"() {
        expect:
        FieldCallbacks.implementedBy(instrumentation) == expected

        where:
        instrumentation                                                                       | expected
        new LegacyFetch()                                                                     | FieldCallbacks.FIELD_FETCH + FieldCallbacks.FIELD_FETCHING
        new DerivedFromLegacyFetch()                                                          | FieldCallbacks.FIELD_FETCH + FieldCallbacks.FIELD_FETCHING
        new FieldExecution()                                                                  | FieldCallbacks.FIELD_EXECUTION
        new TracingInstrumentation()                                                          | FieldCallbacks.FIELD_FETCH + FieldCallbacks.FIELD_FETCHING
        new ChainedInstrumentation(new RequestOnly(), new FieldExecution())                   | FieldCallbacks.FIELD_EXECUTION
        new NoContextChainedInstrumentation(new ChainedInstrumentation(new FieldExecution())) | FieldCallbacks.FIELD_EXECUTION
    }

    def "a class derived from a chain could do anything"() {
        expect:
        FieldCallbacks.implementedBy(new ChainedInstrumentation(new RequestOnly()) {}) == FieldCallbacks.ALL
    }

    static class CountingChain extends ChainedInstrumentation {
        int mapped = 0

        CountingChain(Instrumentation... instrumentations) {
            super(instrumentations)
        }

        @Override
        protected <T> ImmutableList<T> chainedMapAndDropNulls(InstrumentationState state, BiFunction<Instrumentation, InstrumentationState, T> mapper) {
            mapped++
            return super.chainedMapAndDropNulls(state, mapper)
        }
    }

    static class Fetching extends SimplePerformantInstrumentation {
        def context = new FieldFetchingInstrumentationContext() {
            @Override
            void onDispatched() {
            }

            @Override
            void onCompleted(Object result, Throwable t) {
            }
        }

        @Override
        FieldFetchingInstrumentationContext beginFieldFetching(InstrumentationFieldFetchParameters parameters, InstrumentationState state) {
            return context
        }
    }

    def "a class derived from a chain sees its protected method called for all callbacks but beginFieldFetching"() {
        given:
        def fetching = new Fetching()
        def idle = new CountingChain(new RequestOnly(), new RequestOnly())
        def oneFetching = new CountingChain(new RequestOnly(), fetching)
        def idleState = idle.createStateAsync(null).join()
        def oneFetchingState = oneFetching.createStateAsync(null).join()

        expect:
        idle.beginFieldFetching(null, idleState).is(FieldFetchingInstrumentationContext.NOOP)
        oneFetching.beginFieldFetching(null, oneFetchingState).is(fetching.context)
        idle.mapped == 0
        oneFetching.mapped == 0

        when:
        idle.beginFieldExecution(null, idleState)

        then:
        idle.mapped == 1
    }

    def "a chain rejects a missing state even if no member would be called"() {
        given:
        def chain = new ChainedInstrumentation(new RequestOnly(), new RequestOnly())

        when:
        callback(chain)

        then:
        thrown(AssertException)

        where:
        callback << [{ it.beginExecutionStrategy(null, null) }, { it.beginExecuteObject(null, null) }, { it.beginFieldExecution(null, null) },
                     { it.beginFieldFetch(null, null) }, { it.beginFieldFetching(null, null) }, { it.beginFieldCompletion(null, null) },
                     { it.beginFieldListCompletion(null, null) }, { it.instrumentDataFetcher(null, null, null) }]
    }
}
