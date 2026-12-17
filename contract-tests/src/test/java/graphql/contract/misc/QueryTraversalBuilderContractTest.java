package graphql.contract.misc;

import graphql.AssertException;
import graphql.Internal;
import graphql.analysis.QueryTraverser;
import graphql.contract.helper.ContractFixture;
import graphql.language.Document;
import graphql.language.Field;
import graphql.language.FragmentDefinition;
import graphql.parser.Parser;
import graphql.schema.GraphQLObjectType;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.Map;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

@Internal
public class QueryTraversalBuilderContractTest {
    private static final ContractFixture DOCUMENTS = ContractFixture.read(
            "/graphql/contract/misc/query-traversal-builder-documents.yaml");
    private static final Document DOCUMENT = Parser.parse(DOCUMENTS.text("document"));
    private static final Field ROOT = Field.newField("dummy").build();
    private static final GraphQLObjectType PARENT = GraphQLObjectType.newObject().name("Query").build();

    @ParameterizedTest(name = "{0}")
    @MethodSource("incompleteBuilders")
    public void rejectsNullTraversalInputs(String label, @Nullable Document document, @Nullable String operationName,
                                           @Nullable Field root, @Nullable GraphQLObjectType parent,
                                           @Nullable Map<String, FragmentDefinition> fragments) {
        assertThat(catchThrowable(() -> QueryTraverser.newQueryTraverser().document(document)
                .operationName(operationName).root(root).rootParentType(parent).fragmentsByName(fragments).build()))
                .isInstanceOf(AssertException.class);
    }

    @Test
    public void rejectsSimultaneousDocumentAndRootInputs() {
        assertThat(catchThrowable(() -> QueryTraverser.newQueryTraverser().document(DOCUMENT)
                .operationName("foo").root(ROOT).rootParentType(PARENT).fragmentsByName(Map.of()).build()))
                .isInstanceOf(IllegalStateException.class).hasMessage("ambiguous builder");
    }

    public static Stream<Arguments> incompleteBuilders() {
        return Stream.of(
                Arguments.of("Spock 842", DOCUMENT, null, ROOT, null, null),
                Arguments.of("Spock 843", DOCUMENT, "foo", ROOT, null, null),
                Arguments.of("Spock 844", DOCUMENT, "foo", ROOT, PARENT, null),
                Arguments.of("Spock 845", DOCUMENT, "foo", ROOT, null, Map.of()),
                Arguments.of("Spock 846", null, "foo", ROOT, PARENT, null),
                Arguments.of("Spock 847", null, "foo", ROOT, PARENT, Map.of()),
                Arguments.of("Spock 848", null, "foo", ROOT, PARENT, Map.of()),
                Arguments.of("Spock 849", null, "foo", ROOT, null, Map.of()),
                Arguments.of("Spock 850", null, "foo", null, PARENT, Map.of()),
                Arguments.of("Spock 851", null, "foo", null, PARENT, null),
                Arguments.of("Spock 852", null, "foo", null, null, Map.of()));
    }
}
