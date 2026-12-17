package graphql.contract.helper;

import graphql.Internal;
import graphql.execution.instrumentation.InstrumentationContext;
import graphql.execution.instrumentation.InstrumentationState;
import graphql.execution.instrumentation.SimplePerformantInstrumentation;
import graphql.execution.instrumentation.parameters.InstrumentationExecutionParameters;
import graphql.language.Document;

import java.util.concurrent.atomic.AtomicInteger;

@Internal
public final class ParseCountingInstrumentation extends SimplePerformantInstrumentation {
    private final AtomicInteger parseCount = new AtomicInteger();

    @Override
    public InstrumentationContext<Document> beginParse(InstrumentationExecutionParameters parameters,
                                                       InstrumentationState state) {
        parseCount.incrementAndGet();
        return super.beginParse(parameters, state);
    }

    public int getParseCount() {
        return parseCount.get();
    }
}
