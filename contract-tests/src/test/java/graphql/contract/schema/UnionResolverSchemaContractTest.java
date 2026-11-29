package graphql.contract.schema;

import graphql.AssertException;
import graphql.Internal;
import graphql.schema.GraphQLUnionType;
import graphql.schema.TypeResolverProxy;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

@Internal
public class UnionResolverSchemaContractTest {
    @Test
    public void deprecatedUnionResolverStillRequiresPossibleTypes() {
        RuntimeException failure = null;
        try {
            GraphQLUnionType.newUnionType().name("TestUnionType").typeResolver(new TypeResolverProxy()).build();
        } catch (RuntimeException exception) {
            failure = exception;
        }

        assertThat(failure).isInstanceOf(AssertException.class);
    }
}
