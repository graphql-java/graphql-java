package graphql.contract.misc;

import graphql.ExecutionInput;
import graphql.Internal;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;

@Internal
public class TestSupportContractTest {
    @Test
    public void libraryMethodParametersRetainTheirSourceNames() throws Exception {
        Method method = ExecutionInput.class.getDeclaredMethod("transform", Consumer.class);

        assertThat(method.getParameters()).singleElement().satisfies(parameter -> {
            assertThat(parameter.isNamePresent()).isTrue();
            assertThat(parameter.getName()).isEqualTo("builderConsumer");
        });
    }
}
