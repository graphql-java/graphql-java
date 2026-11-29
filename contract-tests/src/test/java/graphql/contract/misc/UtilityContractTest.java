package graphql.contract.misc;

import graphql.Internal;
import graphql.validation.QueryComplexityLimits;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

@Internal
public class UtilityContractTest {
    @ParameterizedTest(name = "limit {0}")
    @ValueSource(ints = {0, -1})
    public void rejectsNonPositiveFieldOccurrenceLimits(int limit) {
        assertThat(catchThrowable(() -> QueryComplexityLimits.newLimitsWithDefaults().maxFieldOccurrences(limit).build()))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
