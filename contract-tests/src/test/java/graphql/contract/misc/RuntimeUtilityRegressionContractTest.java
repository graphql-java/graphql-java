package graphql.contract.misc;

import graphql.AssertException;
import graphql.GraphQLContext;
import graphql.Internal;
import graphql.execution.ExecutionStepInfo;
import graphql.execution.FieldValueInfo;
import graphql.execution.instrumentation.parameters.InstrumentationFieldFetchParameters;
import graphql.language.SourceLocation;
import graphql.schema.DataFetchingEnvironmentImpl;
import graphql.schema.GraphQLFieldDefinition;
import graphql.validation.ValidationError;
import graphql.validation.ValidationErrorType;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;

import static graphql.Scalars.GraphQLString;
import static graphql.execution.FieldValueInfo.CompleteValueType.SCALAR;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

@Internal
public class RuntimeUtilityRegressionContractTest {
    @Test
    public void requiresNestedFieldValueInformationInTheConstructor() {
        assertThat(catchThrowable(() -> new FieldValueInfo(SCALAR, CompletableFuture.completedFuture("A"), null)))
                .isInstanceOf(AssertException.class).hasMessageContaining("fieldValueInfos");
    }

    @Test
    public void usesTheLazyEnvironmentToGetTheFieldDefinition() {
        var field = GraphQLFieldDefinition.newFieldDefinition().name("name").type(GraphQLString).build();
        var step = ExecutionStepInfo.newExecutionStepInfo().fieldDefinition(field).type(GraphQLString).build();
        var environment = DataFetchingEnvironmentImpl.newDataFetchingEnvironment()
                .graphQLContext(GraphQLContext.getDefault()).executionStepInfo(step).build();
        AtomicInteger calls = new AtomicInteger();
        var parameters = new InstrumentationFieldFetchParameters(null, () -> {
            calls.incrementAndGet();
            return environment;
        }, null, false);

        assertThat(calls).hasValue(0);
        assertThat(parameters.getField()).isSameAs(field);
        assertThat(calls).hasValue(1);
    }

    @Test
    public void formatsValidationErrorsWithEveryField() {
        Map<String, Object> extensions = new LinkedHashMap<>();
        extensions.put("extension1", "first");
        extensions.put("extension2", true);
        extensions.put("extension3", 2);
        var error = ValidationError.newValidationError().sourceLocations(List.of(new SourceLocation(5, 0), new SourceLocation(10, 1)))
                .description("Validation Error (UnknownType)").validationErrorType(ValidationErrorType.UnknownType)
                .queryPath(List.of("home", "address")).extensions(extensions).build();

        assertThat(error).hasToString("ValidationError{validationErrorType=UnknownType, queryPath=[home, address], "
                + "message=Validation Error (UnknownType), locations=[SourceLocation{line=5, column=0}, "
                + "SourceLocation{line=10, column=1}], description='Validation Error (UnknownType)', "
                + "extensions=[extension1=first, extension2=true, extension3=2]}");
    }

    @Test
    public void formatsValidationErrorsWithoutOptionalFields() {
        var error = ValidationError.newValidationError().description("Test error").build();

        assertThat(error).hasToString("ValidationError{validationErrorType=null, queryPath=[], message=Test error, "
                + "locations=[], description='Test error', extensions=[]}");
    }
}
