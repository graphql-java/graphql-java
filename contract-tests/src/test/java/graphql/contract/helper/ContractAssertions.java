package graphql.contract.helper;

import graphql.ExecutionResult;
import graphql.Internal;
import org.jspecify.annotations.Nullable;

import static org.assertj.core.api.Assertions.assertThat;

@Internal
public final class ContractAssertions {

    private ContractAssertions() {
    }

    public static void assertSuccessfulResult(ExecutionResult result) {
        assertThat(result.getErrors()).isEmpty();
        assertThat(result.isDataPresent()).as("response contains data").isTrue();
    }

    public static void assertSuccessfulData(ExecutionResult result, @Nullable Object expectedData) {
        assertSuccessfulResult(result);
        assertThat(result.<Object>getData()).isEqualTo(expectedData);
    }

    public static void assertRequestError(ExecutionResult result) {
        assertThat(result.getErrors()).isNotEmpty();
        assertThat(result.isDataPresent()).as("response omits data").isFalse();
    }
}
