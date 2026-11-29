package graphql.contract.helper;

import graphql.Internal;
import graphql.org.antlr.v4.runtime.CommonTokenStream;
import graphql.parser.GraphqlAntlrToLanguage;
import graphql.parser.MultiSourceReader;
import graphql.parser.Parser;
import graphql.parser.ParserEnvironment;

@Internal
public class AdditionalDataParser extends Parser {
    @Override
    public GraphqlAntlrToLanguage getAntlrToLanguage(CommonTokenStream tokens, MultiSourceReader source,
                                                    ParserEnvironment environment) {
        return new AdditionalDataAntlrToLanguage(tokens, source, environment);
    }
}
