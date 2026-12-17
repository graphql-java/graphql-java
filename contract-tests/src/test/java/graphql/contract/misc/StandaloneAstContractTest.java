package graphql.contract.misc;

import graphql.Internal;
import graphql.language.AstPrinter;
import graphql.language.Field;
import graphql.language.SelectionSet;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

@Internal
public class StandaloneAstContractTest {
    @Test
    public void printingAnEmptySelectionSetOmitsItsBraces() {
        Field field = Field.newField("foo").selectionSet(SelectionSet.newSelectionSet().build()).build();

        assertThat(AstPrinter.printAst(field)).isEqualTo("foo");
    }
}
