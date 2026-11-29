package graphql.contract.helper;

import graphql.Internal;
import graphql.language.NodeBuilder;
import graphql.org.antlr.v4.runtime.CommonTokenStream;
import graphql.org.antlr.v4.runtime.ParserRuleContext;
import graphql.parser.GraphqlAntlrToLanguage;
import graphql.parser.MultiSourceReader;
import graphql.parser.ParserEnvironment;

@Internal
public class AdditionalDataAntlrToLanguage extends GraphqlAntlrToLanguage {
    public AdditionalDataAntlrToLanguage(CommonTokenStream tokens, MultiSourceReader source, ParserEnvironment environment) {
        super(tokens, source, environment.getParserOptions(), environment.getI18N(), null);
    }

    @Override
    public void addCommonData(NodeBuilder node, ParserRuleContext context) {
        super.addCommonData(node, context);
        node.additionalData("key", "value");
    }
}
