package graphql.parser;

import com.google.common.collect.ImmutableList;
import graphql.Internal;
import graphql.PublicApi;
import graphql.i18n.I18n;
import graphql.language.Document;
import graphql.language.FieldDefinition;
import graphql.language.Node;
import graphql.language.SourceLocation;
import graphql.language.Type;
import graphql.language.Value;
import graphql.parser.antlr.GraphqlBaseListener;
import graphql.parser.antlr.GraphqlLexer;
import graphql.parser.antlr.GraphqlParser;
import graphql.parser.antlr.NumericLiteralTooLongException;
import graphql.parser.exceptions.ParseCancelledException;
import graphql.parser.exceptions.ParseCancelledTooDeepException;
import graphql.parser.exceptions.ParseCancelledTooManyCharsException;
import graphql.parser.exceptions.ParseCancelledTooManyNumericLiteralCharactersException;
import org.antlr.v4.runtime.BaseErrorListener;
import org.antlr.v4.runtime.CodePointBuffer;
import org.antlr.v4.runtime.CodePointCharStream;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.IntStream;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.RecognitionException;
import org.antlr.v4.runtime.Recognizer;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.atn.PredictionMode;
import org.antlr.v4.runtime.tree.ParseTreeListener;
import org.antlr.v4.runtime.tree.TerminalNode;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.io.Reader;
import java.io.StringReader;
import java.io.UncheckedIOException;
import java.nio.CharBuffer;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Supplier;

import static graphql.Assert.assertNotNull;

/**
 * This can parse graphql syntax, both Query syntax and Schema Definition Language (SDL) syntax, into an
 * Abstract Syntax Tree (AST) represented by a {@link Document}
 * <p>
 * You should not generally need to call this class as the {@link graphql.GraphQL} code sets this up for you
 * but if you are doing specific graphql utilities this class is essential.
 * <p>
 * Graphql syntax has a series of characters, such as spaces, new lines and commas that are not considered relevant
 * to the syntax.  However they can be captured and associated with the AST elements they belong to.
 * <p>
 * This costs more memory but for certain use cases (like editors) this maybe be useful.  We have chosen to no capture
 * ignored characters by default but you can turn this on, either per parse or statically for the whole JVM
 * via {@link ParserOptions#setDefaultParserOptions(ParserOptions)} ()}}
 *
 * @see graphql.language.IgnoredChar
 */
@PublicApi
@NullMarked
public class Parser {

    @Internal
    public static final int CHANNEL_COMMENTS = 2;
    @Internal
    public static final int CHANNEL_WHITESPACE = 3;

    private static final GrammarRule DOCUMENT_RULE = new GrammarRule(OperationParser::parseDocument, (parser, toLanguage) -> {
        GraphqlParser.DocumentContext context = parser.document();
        return new Object[]{context, toLanguage.createDocument(context)};
    });
    private static final GrammarRule VALUE_RULE = new GrammarRule(OperationParser::parseValue, (parser, toLanguage) -> {
        GraphqlParser.ValueContext context = parser.value();
        return new Object[]{context, toLanguage.createValue(context)};
    });
    private static final GrammarRule TYPE_RULE = new GrammarRule(OperationParser::parseType, (parser, toLanguage) -> {
        GraphqlParser.TypeContext context = parser.type();
        return new Object[]{context, toLanguage.createType(context)};
    });
    private static final GrammarRule FIELD_DEFINITION_RULE = new GrammarRule(null, (parser, toLanguage) -> {
        GraphqlParser.FieldDefinitionContext context = parser.fieldDefinition();
        return new Object[]{context, toLanguage.createFieldDefinition(context)};
    });

    /**
     * Parses a string input into a graphql AST {@link Document}
     *
     * @param environment the parser environment to use
     *
     * @return an AST {@link Document}
     *
     * @throws InvalidSyntaxException if the document    is not valid graphql syntax
     */
    public static Document parse(ParserEnvironment environment) throws InvalidSyntaxException {
        return new Parser().parseDocument(environment);
    }

    /**
     * Parses a string input into a graphql AST {@link Document}
     *
     * @param input the input to parse
     *
     * @return an AST {@link Document}
     *
     * @throws InvalidSyntaxException if the input is not valid graphql syntax
     */
    public static Document parse(String input) throws InvalidSyntaxException {
        return new Parser().parseDocument(input);
    }


    /**
     * Parses a string input into a graphql AST {@link Value}
     *
     * @param input the input to parse
     *
     * @return an AST {@link Value}
     *
     * @throws InvalidSyntaxException if the input is not valid graphql syntax
     */
    public static Value<?> parseValue(String input) throws InvalidSyntaxException {
        return new Parser().parseValueImpl(input);
    }

    /**
     * Parses a string input into a graphql AST {@link FieldDefinition}
     *
     * @param input the input to parse
     *
     * @return an AST {@link FieldDefinition}
     *
     * @throws InvalidSyntaxException if the input is not valid graphql syntax
     */
    public static FieldDefinition parseFieldDefinition(String input) throws InvalidSyntaxException {
        return new Parser().parseFieldDefinitionImpl(input);
    }

    /**
     * Parses a string input into a graphql AST Type
     *
     * @param input the input to parse
     *
     * @return an AST {@link Type}
     *
     * @throws InvalidSyntaxException if the input is not valid graphql syntax
     */
    public static Type<?> parseType(String input) throws InvalidSyntaxException {
        return new Parser().parseTypeImpl(input);
    }

    /**
     * Parses document text into a graphql AST {@link Document}
     *
     * @param environment the parser environment to sue
     *
     * @return an AST {@link Document}
     *
     * @throws InvalidSyntaxException if the input is not valid graphql syntax
     */
    public Document parseDocument(ParserEnvironment environment) throws InvalidSyntaxException {
        return parseDocumentImpl(environment);
    }

    /**
     * Parses a string input into a graphql AST {@link Document}
     *
     * @param input the input to parse
     *
     * @return an AST {@link Document}
     *
     * @throws InvalidSyntaxException if the input is not valid graphql syntax
     */
    public Document parseDocument(String input) throws InvalidSyntaxException {
        return (Document) parseImpl(environmentOf(input), true, DOCUMENT_RULE);
    }

    /**
     * Parses reader  input into a graphql AST {@link Document}
     *
     * @param reader the reader input to parse
     *
     * @return an AST {@link Document}
     *
     * @throws InvalidSyntaxException if the input is not valid graphql syntax
     */
    public Document parseDocument(Reader reader) throws InvalidSyntaxException {
        ParserEnvironment parserEnvironment = ParserEnvironment.newParserEnvironment()
                .document(reader)
                .build();
        return parseDocumentImpl(parserEnvironment);
    }

    private Document parseDocumentImpl(ParserEnvironment environment) throws InvalidSyntaxException {
        return (Document) parseImpl(environment, false, DOCUMENT_RULE);
    }

    private Value<?> parseValueImpl(String input) throws InvalidSyntaxException {
        return (Value<?>) parseImpl(environmentOf(input), true, VALUE_RULE);
    }

    private Type<?> parseTypeImpl(String input) throws InvalidSyntaxException {
        return (Type<?>) parseImpl(environmentOf(input), true, TYPE_RULE);
    }

    private FieldDefinition parseFieldDefinitionImpl(String input) throws InvalidSyntaxException {
        return (FieldDefinition) parseImpl(environmentOf(input), true, FIELD_DEFINITION_RULE);
    }

    private ParserEnvironment environmentOf(String input) {
        ParserEnvironment.Builder builder = ParserEnvironment.newParserEnvironment();
        if (hasStandardAst()) {
            return builder.document(input).build();
        }
        // subclasses can see the environment, and its document has always been one of these
        MultiSourceReader multiSourceReader = MultiSourceReader.newMultiSourceReader()
                .string(input, null)
                .trackData(true)
                .build();
        return builder.document(multiSourceReader).build();
    }

    /**
     * Subclasses can replace the code that turns the ANTLR parse tree into an AST, so they always need the parse tree.
     */
    private boolean hasStandardAst() {
        return getClass() == Parser.class;
    }

    private Node<?> parseImpl(ParserEnvironment environment, boolean alwaysTrackData, GrammarRule rule) throws InvalidSyntaxException {
        // default in the parser options if they are not set
        ParserOptions parserOptions = environment.getParserOptions();
        if (parserOptions == null) {
            parserOptions = ParserOptions.getDefaultParserOptions();
        }
        OperationRule operationRule = hasStandardAst() && OperationParser.supports(parserOptions) ? rule.operationRule : null;

        Reader document = environment.getDocument();
        if (operationRule != null && document instanceof DocumentTextReader) {
            String text = ((DocumentTextReader) document).takeText();
            if (text != null) {
                Node<?> node = text.length() > parserOptions.getMaxCharacters() ? null
                        : operationRule.parse(text, null, parserOptions, environment::getI18N);
                if (node != null) {
                    return node;
                }
                document = new StringReader(text);
                operationRule = null;
            }
        }

        MultiSourceReader multiSourceReader = setupMultiSourceReader(document, alwaysTrackData || parserOptions.isReaderTrackData());
        Reader characters = setupSafeTokenReader(environment, parserOptions, multiSourceReader);
        if (operationRule != null) {
            String text = readText(characters);
            Node<?> node = operationRule.parse(text, multiSourceReader, parserOptions, environment::getI18N);
            if (node != null) {
                return node;
            }
            characters = new StringReader(text);
        }

        try {
            return parseWithAntlr(environment, rule.antlrRule, parserOptions, multiSourceReader, characters);
        } catch (NumericLiteralTooLongException exception) {
            SourceLocation sourceLocation = AntlrHelper.createSourceLocation(multiSourceReader, exception.getLine(), exception.getColumn());
            throw new ParseCancelledTooManyNumericLiteralCharactersException(environment.getI18N(), sourceLocation, exception.getMaxCharacters());
        }
    }

    private Node<?> parseWithAntlr(ParserEnvironment environment, BiFunction<GraphqlParser, GraphqlAntlrToLanguage, Object[]> nodeFunction,
                                   ParserOptions parserOptions, MultiSourceReader multiSourceReader, Reader characters) {
        CodePointCharStream charStream = setupCharStream(characters);

        GraphqlLexer lexer = setupGraphqlLexer(environment, multiSourceReader, charStream);

        // this lexer wrapper allows us to stop lexing when too many tokens are in place.  This prevents DOS attacks.
        SafeTokenSource safeTokenSource = getSafeTokenSource(environment, parserOptions, multiSourceReader, lexer);

        CommonTokenStream tokens = new CommonTokenStream(safeTokenSource);

        GraphqlParser parser = new GraphqlParser(tokens);
        parser.removeErrorListeners();
        parser.getInterpreter().setPredictionMode(PredictionMode.SLL);

        ExtendedBailStrategy bailStrategy = new ExtendedBailStrategy(multiSourceReader, environment);
        parser.setErrorHandler(bailStrategy);

        // preserve old protected call semantics - remove at some point
        GraphqlAntlrToLanguage toLanguage = getAntlrToLanguage(tokens, multiSourceReader, environment);

        setupParserListener(environment, multiSourceReader, parser, toLanguage);


        //
        // parsing starts ...... now!
        //
        Object[] contextAndNode = nodeFunction.apply(parser, toLanguage);
        ParserRuleContext parserRuleContext = (ParserRuleContext) contextAndNode[0];
        Node<?> node = (Node<?>) contextAndNode[1];

        Token stop = parserRuleContext.getStop();
        List<Token> allTokens = tokens.getTokens();
        if (stop != null && allTokens != null && !allTokens.isEmpty()) {
            Token last = allTokens.get(allTokens.size() - 1);
            //
            // do we have more tokens in the stream than we consumed in the parse?
            // if yes then it's invalid.  We make sure it's the same channel
            boolean notEOF = last.getType() != Token.EOF;
            boolean lastGreaterThanDocument = last.getTokenIndex() > stop.getTokenIndex();
            boolean sameChannel = last.getChannel() == stop.getChannel();
            if (notEOF && lastGreaterThanDocument && sameChannel) {
                throw bailStrategy.mkMoreTokensException(last);
            }
        }
        return node;
    }

    private static MultiSourceReader setupMultiSourceReader(Reader reader, boolean trackData) {
        if (reader instanceof MultiSourceReader) {
            return (MultiSourceReader) reader;
        }
        return MultiSourceReader.newMultiSourceReader()
                .reader(reader, null)
                .trackData(trackData)
                .build();
    }

    private static SafeTokenReader setupSafeTokenReader(ParserEnvironment environment, ParserOptions parserOptions, MultiSourceReader multiSourceReader) {
        int maxCharacters = parserOptions.getMaxCharacters();
        Consumer<Integer> onTooManyCharacters = it -> {
            throw new ParseCancelledTooManyCharsException(environment.getI18N(), maxCharacters);
        };
        return new SafeTokenReader(multiSourceReader, maxCharacters, onTooManyCharacters);
    }

    // matches the chunk size ANTLR's CharStreams.fromReader() uses internally
    private static final int CHAR_STREAM_BUFFER_SIZE = 4096;

    private static CodePointCharStream setupCharStream(Reader reader) {
        try {
            return readCodePointCharStream(reader, CHAR_STREAM_BUFFER_SIZE);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static String readText(Reader reader) {
        try {
            StringBuilder text = new StringBuilder();
            char[] buffer = new char[CHAR_STREAM_BUFFER_SIZE];
            try {
                int read;
                while ((read = reader.read(buffer)) != -1) {
                    text.append(buffer, 0, read);
                }
            } finally {
                reader.close();
            }
            return text.toString();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * This mirrors {@link CharStreams#fromReader(Reader)}, except that a surrogate pair split across
     * two chunk reads is held back and carried into the next chunk instead of being mis-decoded.
     * <p>
     * ANTLR's {@link CodePointBuffer.Builder#append(CharBuffer)} keeps a pending high surrogate across
     * calls, but its flush at the end of a chunk fails to clear that pending state, so a surrogate pair
     * split across two {@code append()} calls gets decoded into two separate code points instead of one.
     * Never handing it a chunk that ends on an unpaired high surrogate avoids the bug entirely.
     *
     * @see <a href="https://github.com/antlr/antlr4/pull/4943">antlr/antlr4#4943</a>
     */
    private static CodePointCharStream readCodePointCharStream(Reader reader, int bufferSize) throws IOException {
        CodePointBuffer.Builder builder = CodePointBuffer.builder(bufferSize);
        CharBuffer charBuffer = CharBuffer.allocate(bufferSize);
        try {
            while (reader.read(charBuffer) != -1) {
                charBuffer.flip();
                int realLimit = charBuffer.limit();
                if (realLimit > charBuffer.position() && Character.isHighSurrogate(charBuffer.get(realLimit - 1))) {
                    charBuffer.limit(realLimit - 1);
                }
                builder.append(charBuffer);
                charBuffer.limit(realLimit);
                charBuffer.compact();
            }
            charBuffer.flip();
            if (charBuffer.hasRemaining()) {
                builder.append(charBuffer);
            }
            return CodePointCharStream.fromBuffer(builder.build(), IntStream.UNKNOWN_SOURCE_NAME);
        } finally {
            reader.close();
        }
    }

    private static GraphqlLexer setupGraphqlLexer(ParserEnvironment environment, MultiSourceReader multiSourceReader, CodePointCharStream charStream) {
        GraphqlLexer lexer = new GraphqlLexer(charStream);
        lexer.setInterpreter(new GraphqlLexerATNSimulator(lexer));
        lexer.removeErrorListeners();
        lexer.addErrorListener(new BaseErrorListener() {
            @Override
            public void syntaxError(Recognizer<?, ?> recognizer, Object offendingSymbol, int line, int charPositionInLine, String antlerMsg, RecognitionException e) {
                SourceLocation sourceLocation = AntlrHelper.createSourceLocation(multiSourceReader, line, charPositionInLine);
                String preview = AntlrHelper.createPreview(multiSourceReader, line);
                String msgKey;
                List<Object> args;
                if (antlerMsg == null || assertNotNull(environment.getParserOptions(), "Lexer error rendering requires parser options").isRedactTokenParserErrorMessages()) {
                    msgKey = "InvalidSyntax.noMessage";
                    args = ImmutableList.of(sourceLocation.getLine(), sourceLocation.getColumn());
                } else {
                    msgKey = "InvalidSyntax.full";
                    args = ImmutableList.of(antlerMsg, sourceLocation.getLine(), sourceLocation.getColumn());
                }
                String msg = environment.getI18N().msg(msgKey, args);
                throw new InvalidSyntaxException(msg, sourceLocation, null, preview, null);
            }
        });
        return lexer;
    }

    private SafeTokenSource getSafeTokenSource(ParserEnvironment environment, ParserOptions parserOptions, MultiSourceReader multiSourceReader, GraphqlLexer lexer) {
        int maxTokens = parserOptions.getMaxTokens();
        int maxWhitespaceTokens = parserOptions.getMaxWhitespaceTokens();
        int maxNumericLiteralCharacters = parserOptions.getMaxNumericLiteralCharacters();
        BiConsumer<Integer, Token> onTooManyTokens = (maxTokenCount, token) -> throwIfTokenProblems(
                environment,
                token,
                maxTokenCount,
                multiSourceReader,
                ParseCancelledException.class);
        return new SafeTokenSource(
                lexer,
                maxTokens,
                maxWhitespaceTokens,
                maxNumericLiteralCharacters,
                onTooManyTokens
        );
    }

    private void setupParserListener(ParserEnvironment environment, MultiSourceReader multiSourceReader, GraphqlParser parser, GraphqlAntlrToLanguage toLanguage) {
        ParserOptions parserOptions = toLanguage.getParserOptions();
        ParsingListener parsingListener = parserOptions.getParsingListener();
        int maxTokens = parserOptions.getMaxTokens();
        int maxRuleDepth = parserOptions.getMaxRuleDepth();
        // prevent a billion laugh attacks by restricting how many tokens we allow
        ParseTreeListener listener = new GraphqlBaseListener() {
            int count = 0;
            int depth = 0;


            @Override
            public void enterEveryRule(ParserRuleContext ctx) {
                depth++;
                if (depth > maxRuleDepth) {
                    throwIfTokenProblems(
                            environment,
                            ctx.getStart(),
                            maxRuleDepth,
                            multiSourceReader,
                            ParseCancelledTooDeepException.class
                    );
                }
            }

            @Override
            public void exitEveryRule(ParserRuleContext ctx) {
                depth--;
            }

            @Override
            public void visitTerminal(TerminalNode node) {

                final Token token = node.getSymbol();
                parsingListener.onToken(new ParsingListener.Token() {
                    @Override
                    public @Nullable String getText() {
                        return token == null ? null : token.getText();
                    }

                    @Override
                    public int getLine() {
                        return token == null ? -1 : token.getLine();
                    }

                    @Override
                    public int getCharPositionInLine() {
                        return token == null ? -1 : token.getCharPositionInLine();
                    }
                });

                count++;
                if (count > maxTokens) {
                    throwIfTokenProblems(
                            environment,
                            token,
                            maxTokens,
                            multiSourceReader,
                            ParseCancelledException.class
                    );
                }
            }
        };
        parser.addParseListener(listener);
    }

    private void throwIfTokenProblems(ParserEnvironment environment, @Nullable Token token, int maxLimit, MultiSourceReader multiSourceReader, Class<? extends InvalidSyntaxException> targetException) throws ParseCancelledException {
        String tokenType = "grammar";
        @Nullable SourceLocation sourceLocation = null;
        @Nullable String offendingToken = null;
        if (token != null) {
            int channel = token.getChannel();
            tokenType = channel == CHANNEL_WHITESPACE ? "whitespace" : (channel == CHANNEL_COMMENTS ? "comments" : "grammar");

            offendingToken = token.getText();
            sourceLocation = AntlrHelper.createSourceLocation(multiSourceReader, token.getLine(), token.getCharPositionInLine());
        }
        if (targetException.equals(ParseCancelledTooDeepException.class)) {
            throw new ParseCancelledTooDeepException(environment.getI18N(), sourceLocation, offendingToken, maxLimit, tokenType);
        }
        throw new ParseCancelledException(environment.getI18N(), sourceLocation, offendingToken, maxLimit, tokenType);
    }

    /**
     * Allows you to override the ANTLR to AST code.
     *
     * @param tokens            the token stream
     * @param multiSourceReader the source of the query document
     * @param environment       the parser environment
     *
     * @return a new GraphqlAntlrToLanguage instance
     */
    protected GraphqlAntlrToLanguage getAntlrToLanguage(CommonTokenStream tokens, MultiSourceReader multiSourceReader, ParserEnvironment environment) {
        return new GraphqlAntlrToLanguage(tokens, multiSourceReader, environment.getParserOptions(), environment.getI18N(), null);
    }

    private interface OperationRule {
        /**
         * @return the node or null if the text has to be parsed with ANTLR
         */
        @Nullable Node<?> parse(String text, @Nullable MultiSourceReader sources, ParserOptions options, Supplier<I18n> i18n);
    }

    /**
     * What to parse, and the two ways to do that. The first one is much faster, but it does not support everything.
     */
    private static final class GrammarRule {
        final @Nullable OperationRule operationRule;
        final BiFunction<GraphqlParser, GraphqlAntlrToLanguage, Object[]> antlrRule;

        GrammarRule(@Nullable OperationRule operationRule, BiFunction<GraphqlParser, GraphqlAntlrToLanguage, Object[]> antlrRule) {
            this.operationRule = operationRule;
            this.antlrRule = antlrRule;
        }
    }
}
