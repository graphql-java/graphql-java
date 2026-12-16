package graphql.parser;

import com.google.common.collect.ImmutableList;
import graphql.Internal;
import graphql.i18n.I18n;
import graphql.language.Argument;
import graphql.language.Comment;
import graphql.language.Definition;
import graphql.language.Description;
import graphql.language.Directive;
import graphql.language.Document;
import graphql.language.ObjectField;
import graphql.language.OperationDefinition;
import graphql.language.ParsedNodes;
import graphql.language.Selection;
import graphql.language.SelectionSet;
import graphql.language.SourceLocation;
import graphql.language.Type;
import graphql.language.TypeName;
import graphql.language.Value;
import graphql.language.VariableDefinition;
import graphql.parser.exceptions.ParseCancelledException;
import graphql.util.Interning;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.Arrays;
import java.util.function.Supplier;

import static graphql.collect.ImmutableKit.emptyList;

/**
 * A single pass, recursive descent parser that goes straight from text to AST nodes for executable documents, values and
 * types.
 * <p>
 * It only handles text it is sure about. For everything else (type system definitions, syntax errors, most of the limits)
 * it returns null, and the caller parses the same text again with the ANTLR grammar, which is the authority on what is
 * valid and on every error message. So this class must accept nothing the grammar rejects, and must build the same nodes
 * as {@link GraphqlAntlrToLanguage}, but it is free to give up.
 * <p>
 * Too many tokens are an exception to that, because hostile text should not be parsed twice. Everything before the token over the limit is
 * known to be valid at that point, so ANTLR would get there too and complain about the same token.
 */
@Internal
@NullMarked
public class OperationParser {

    // the kinds of token, a punctuator is represented by its own character
    private static final int END = 0;
    private static final int NAME = 1;
    private static final int INT = 2;
    private static final int FLOAT = 3;
    private static final int STRING = 4;
    private static final int BLOCK_STRING = 5;
    private static final int SPREAD = 6;

    // Nested rules are nested calls here, so depth is always bounded, even if the options do not bound it.
    private static final int MAX_DEPTH = 1000;
    // No rule reaches further down than this without passing through another depth check.
    private static final int DEPTH_BETWEEN_CHECKS = 6;
    // Converting digits to a number is quadratic, it must not be done twice for a long literal.
    private static final int MAX_NUMERIC_CHARACTERS = 1000;
    private static final int MAX_LONG_DIGITS = 18;

    // must be a power of two
    private static final int FIELD_NAMES = 128;
    private static final int MIN_LENGTH_FOR_FIELD_NAMES = 512;

    private static final boolean[] NAME_CHARACTERS = nameCharacters();

    private final String text;
    private final int length;
    private final @Nullable MultiSourceReader sources;
    private final Supplier<I18n> i18n;

    private final boolean captureSourceLocation;
    private final boolean captureLineComments;
    private final int maxTokens;
    private final int maxWhitespaceTokens;
    private final int maxNumericCharacters;
    private final int maxDepth;

    // lexer state
    private int position;
    private int line;
    // subtracting this from a position gives the column, which counts code points and not characters
    private int columnOrigin;
    private int tokenCount;
    private int whitespaceCount;
    private int commentCount;

    // the current token
    private int kind;
    private int start;
    private int tokenLine;
    private int tokenColumn;
    private boolean escaped;
    private @Nullable SourceLocation tokenLocation;
    private ImmutableList<Comment> tokenComments = emptyList();

    // the source of the most recently used line, most tokens are on the same line as the one before
    private int mappedLine = -1;
    private int mappedLineInSource;
    private @Nullable String mappedSourceName;

    // elements of all the lists that are being parsed, the innermost list is at the end
    private Object[] elements = new Object[16];
    private int elementCount;

    // interned names by hash, a later name replaces an earlier one with the same hash
    private final String @Nullable [] fieldNames;

    private OperationParser(String text, @Nullable MultiSourceReader sources, ParserOptions options, Supplier<I18n> i18n) {
        this.text = text;
        this.length = text.length();
        this.sources = sources;
        this.i18n = i18n;
        this.fieldNames = length < MIN_LENGTH_FOR_FIELD_NAMES ? null : new String[FIELD_NAMES];
        this.captureSourceLocation = options.isCaptureSourceLocation();
        this.captureLineComments = options.isCaptureLineComments();
        this.maxTokens = options.getMaxTokens();
        this.maxWhitespaceTokens = options.getMaxWhitespaceTokens();
        this.maxNumericCharacters = Math.min(options.getMaxNumericLiteralCharacters(), MAX_NUMERIC_CHARACTERS);
        this.maxDepth = Math.min(options.getMaxRuleDepth(), MAX_DEPTH);
    }

    /**
     * @param options the parser options
     *
     * @return true if this parser can honour these options
     */
    public static boolean supports(ParserOptions options) {
        return !options.isCaptureIgnoredChars() && options.getParsingListener() == ParsingListener.NOOP;
    }

    /**
     * @param text    the whole text
     * @param sources the reader the text was read from, or null if the text is a single unnamed source
     * @param options the parser options
     * @param i18n    used to describe problems
     *
     * @return the document or null if it has to be parsed with the grammar
     */
    public static @Nullable Document parseDocument(String text, @Nullable MultiSourceReader sources, ParserOptions options, Supplier<I18n> i18n) {
        try {
            return new OperationParser(text, sources, options, i18n).document();
        } catch (GiveUpException e) {
            return null;
        }
    }

    public static @Nullable Value<?> parseValue(String text, @Nullable MultiSourceReader sources, ParserOptions options, Supplier<I18n> i18n) {
        try {
            OperationParser parser = new OperationParser(text, sources, options, i18n);
            parser.next();
            Value<?> value = parser.value(1, true);
            parser.expect(END);
            return value;
        } catch (GiveUpException e) {
            return null;
        }
    }

    public static @Nullable Type<?> parseType(String text, @Nullable MultiSourceReader sources, ParserOptions options, Supplier<I18n> i18n) {
        try {
            OperationParser parser = new OperationParser(text, sources, options, i18n);
            parser.next();
            Type<?> type = parser.type(1);
            parser.expect(END);
            return type;
        } catch (GiveUpException e) {
            return null;
        }
    }

    // ---- the grammar. A depth parameter is the depth of the grammar rule that the method implements. ----

    private Document document() {
        next();
        SourceLocation location = location();
        ImmutableList<Comment> comments = tokenComments;
        int first = elementCount;
        do {
            // document -> definition -> operationDefinition or fragmentDefinition
            add(definition(3));
        } while (kind != END);
        return ParsedNodes.document(takeElements(first), location, comments);
    }

    private Definition<?> definition(int depth) {
        checkDepth(depth);
        SourceLocation location = location();
        ImmutableList<Comment> comments = tokenComments;
        if (kind == '{') {
            return ParsedNodes.operationDefinition(null, OperationDefinition.Operation.QUERY, emptyList(), emptyList(), selectionSet(depth + 1), null, location, comments);
        }
        Description description = description();
        if (tokenIs("fragment")) {
            next();
            return fragmentDefinition(depth, description, location, comments);
        }
        OperationDefinition.Operation operation = operation();
        next();
        String name = null;
        if (kind == NAME) {
            name = name();
        }
        ImmutableList<VariableDefinition> variableDefinitions = variableDefinitions(depth + 1);
        ImmutableList<Directive> directives = directives(depth + 1);
        return ParsedNodes.operationDefinition(name, operation, variableDefinitions, directives, selectionSet(depth + 1), description, location, comments);
    }

    private OperationDefinition.Operation operation() {
        if (tokenIs("query")) {
            return OperationDefinition.Operation.QUERY;
        }
        if (tokenIs("mutation")) {
            return OperationDefinition.Operation.MUTATION;
        }
        if (tokenIs("subscription")) {
            return OperationDefinition.Operation.SUBSCRIPTION;
        }
        throw GiveUpException.INSTANCE;
    }

    private Definition<?> fragmentDefinition(int depth, @Nullable Description description, SourceLocation location, ImmutableList<Comment> comments) {
        if (tokenIs("on")) {
            throw GiveUpException.INSTANCE;
        }
        String name = name();
        if (!tokenIs("on")) {
            throw GiveUpException.INSTANCE;
        }
        next();
        // unlike every other type name this one has never had a source location or comments
        TypeName typeCondition = ParsedNodes.typeName(name(), null, emptyList());
        ImmutableList<Directive> directives = directives(depth + 1);
        return ParsedNodes.fragmentDefinition(name, typeCondition, directives, selectionSet(depth + 1), description, location, comments);
    }

    private ImmutableList<VariableDefinition> variableDefinitions(int depth) {
        if (kind != '(') {
            return emptyList();
        }
        next();
        int first = elementCount;
        do {
            add(variableDefinition(depth + 1));
        } while (kind != ')');
        next();
        return takeElements(first);
    }

    private VariableDefinition variableDefinition(int depth) {
        checkDepth(depth);
        SourceLocation location = location();
        ImmutableList<Comment> comments = tokenComments;
        Description description = description();
        skip('$');
        String name = name();
        skip(':');
        Type<?> type = type(depth + 1);
        Value<?> defaultValue = null;
        if (kind == '=') {
            next();
            defaultValue = value(depth + 2, true);
        }
        return ParsedNodes.variableDefinition(name, type, defaultValue, directives(depth + 1), description, location, comments);
    }

    private SelectionSet selectionSet(int depth) {
        checkDepth(depth);
        SourceLocation location = location();
        ImmutableList<Comment> comments = tokenComments;
        skip('{');
        int first = elementCount;
        do {
            // selectionSet -> selection -> field, fragmentSpread or inlineFragment
            add(selection(depth + 2));
        } while (kind != '}');
        next();
        return ParsedNodes.selectionSet(takeElements(first), location, comments);
    }

    private Selection<?> selection(int depth) {
        SourceLocation location = location();
        ImmutableList<Comment> comments = tokenComments;
        if (kind == SPREAD) {
            next();
            return fragment(depth, location, comments);
        }
        expect(NAME);
        int nameStart = start;
        int nameEnd = position;
        next();
        String alias = null;
        if (kind == ':') {
            alias = text.substring(nameStart, nameEnd);
            next();
            expect(NAME);
            nameStart = start;
            nameEnd = position;
            next();
        }
        String name = fieldName(nameStart, nameEnd);
        ImmutableList<Argument> arguments = arguments(depth + 1);
        ImmutableList<Directive> directives = directives(depth + 1);
        SelectionSet selectionSet = kind == '{' ? selectionSet(depth + 1) : null;
        return ParsedNodes.field(name, alias, arguments, directives, selectionSet, location, comments);
    }

    private Selection<?> fragment(int depth, SourceLocation location, ImmutableList<Comment> comments) {
        TypeName typeCondition = null;
        if (tokenIs("on")) {
            next();
            typeCondition = typeName();
        } else if (kind == NAME) {
            String name = name();
            return ParsedNodes.fragmentSpread(name, directives(depth + 1), location, comments);
        }
        ImmutableList<Directive> directives = directives(depth + 1);
        return ParsedNodes.inlineFragment(typeCondition, directives, selectionSet(depth + 1), location, comments);
    }

    private ImmutableList<Directive> directives(int depth) {
        if (kind != '@') {
            return emptyList();
        }
        checkDepth(depth);
        int first = elementCount;
        do {
            SourceLocation location = location();
            ImmutableList<Comment> comments = tokenComments;
            next();
            String name = name();
            // directives -> directive -> arguments
            add(ParsedNodes.directive(name, arguments(depth + 2), location, comments));
        } while (kind == '@');
        return takeElements(first);
    }

    private ImmutableList<Argument> arguments(int depth) {
        if (kind != '(') {
            return emptyList();
        }
        next();
        int first = elementCount;
        do {
            SourceLocation location = location();
            ImmutableList<Comment> comments = tokenComments;
            String name = name();
            skip(':');
            // arguments -> argument -> valueWithVariable
            add(ParsedNodes.argument(name, value(depth + 2, false), location, comments));
        } while (kind != ')');
        next();
        return takeElements(first);
    }

    private Value<?> value(int depth, boolean constant) {
        checkDepth(depth);
        SourceLocation location = location();
        ImmutableList<Comment> comments = tokenComments;
        switch (kind) {
            case STRING:
            case BLOCK_STRING:
                String string = string(location);
                next();
                return ParsedNodes.stringValue(string, location, comments);
            case INT:
                BigInteger integer = integer();
                next();
                return ParsedNodes.intValue(integer, location, comments);
            case FLOAT:
                BigDecimal decimal = decimal();
                next();
                return ParsedNodes.floatValue(decimal, location, comments);
            case NAME:
                return namedValue(location, comments);
            case '$':
                if (constant) {
                    throw GiveUpException.INSTANCE;
                }
                next();
                return ParsedNodes.variableReference(name(), location, comments);
            case '[':
                return arrayValue(depth, constant, location, comments);
            case '{':
                return objectValue(depth, constant, location, comments);
            default:
                throw GiveUpException.INSTANCE;
        }
    }

    private Value<?> namedValue(SourceLocation location, ImmutableList<Comment> comments) {
        boolean isTrue = tokenIs("true");
        if (isTrue || tokenIs("false")) {
            next();
            return ParsedNodes.booleanValue(isTrue, location, comments);
        }
        if (tokenIs("null")) {
            next();
            return ParsedNodes.nullValue(location, comments);
        }
        return ParsedNodes.enumValue(name(), location, comments);
    }

    private Value<?> arrayValue(int depth, boolean constant, SourceLocation location, ImmutableList<Comment> comments) {
        next();
        int first = elementCount;
        while (kind != ']') {
            // value -> arrayValue -> value
            add(value(depth + 2, constant));
        }
        next();
        return ParsedNodes.arrayValue(takeElements(first), location, comments);
    }

    private Value<?> objectValue(int depth, boolean constant, SourceLocation location, ImmutableList<Comment> comments) {
        next();
        int first = elementCount;
        while (kind != '}') {
            String name = name();
            skip(':');
            // value -> objectValue -> objectField -> value, and an object field has never had a source location
            ObjectField field = ParsedNodes.objectField(name, value(depth + 3, constant));
            add(field);
        }
        next();
        return ParsedNodes.objectValue(takeElements(first), location, comments);
    }

    private Type<?> type(int depth) {
        checkDepth(depth);
        SourceLocation location = location();
        ImmutableList<Comment> comments = tokenComments;
        Type<?> type;
        if (kind == '[') {
            next();
            // type -> nonNullType -> listType -> type. It is one less if no ! follows, but that is not known yet.
            Type<?> elementType = type(depth + 3);
            skip(']');
            type = ParsedNodes.listType(elementType, location, comments);
        } else {
            type = typeName();
        }
        if (kind != '!') {
            return type;
        }
        next();
        return ParsedNodes.nonNullType(type, location, comments);
    }

    private TypeName typeName() {
        SourceLocation location = location();
        ImmutableList<Comment> comments = tokenComments;
        return ParsedNodes.typeName(name(), location, comments);
    }

    private @Nullable Description description() {
        if (kind != STRING && kind != BLOCK_STRING) {
            return null;
        }
        SourceLocation location = location();
        Description description = new Description(string(location), location, kind == BLOCK_STRING);
        next();
        return description;
    }

    private String name() {
        if (kind != NAME) {
            throw GiveUpException.INSTANCE;
        }
        String name = text.substring(start, position);
        next();
        return name;
    }

    /**
     * Operations select fields with the same name over and over again, and looking it up here is much cheaper than
     * creating and interning another copy.
     */
    private String fieldName(int from, int to) {
        if (fieldNames == null) {
            return Interning.intern(text.substring(from, to));
        }
        int hash = to - from;
        for (int i = from; i < to; i++) {
            hash = hash * 31 + text.charAt(i);
        }
        int index = (hash ^ hash >>> 8) & (fieldNames.length - 1);
        String known = fieldNames[index];
        if (known != null && known.length() == to - from && text.startsWith(known, from)) {
            return known;
        }
        String name = Interning.intern(text.substring(from, to));
        fieldNames[index] = name;
        return name;
    }

    private void skip(int expectedKind) {
        expect(expectedKind);
        next();
    }

    private void expect(int expectedKind) {
        if (kind != expectedKind) {
            throw GiveUpException.INSTANCE;
        }
    }

    private void checkDepth(int depth) {
        if (depth + DEPTH_BETWEEN_CHECKS > maxDepth) {
            throw GiveUpException.INSTANCE;
        }
    }

    private boolean tokenIs(String name) {
        return kind == NAME && position - start == name.length() && text.startsWith(name, start);
    }

    private void add(Object element) {
        if (elementCount == elements.length) {
            elements = Arrays.copyOf(elements, elementCount * 2);
        }
        elements[elementCount++] = element;
    }

    @SuppressWarnings("unchecked")
    private <T> ImmutableList<T> takeElements(int first) {
        int size = elementCount - first;
        elementCount = first;
        if (size == 0) {
            return emptyList();
        }
        if (size == 1) {
            return ImmutableList.of((T) elements[first]);
        }
        ImmutableList.Builder<T> list = ImmutableList.builderWithExpectedSize(size);
        for (int i = first; i < first + size; i++) {
            list.add((T) elements[i]);
        }
        return list.build();
    }

    // ---- the content of the current token ----

    private BigInteger integer() {
        if (position - start > MAX_LONG_DIGITS) {
            return new BigInteger(text.substring(start, position));
        }
        return BigInteger.valueOf(Long.parseLong(text, start, position, 10));
    }

    private BigDecimal decimal() {
        try {
            return new BigDecimal(text.substring(start, position));
        } catch (NumberFormatException e) {
            // the exponent is too large
            throw GiveUpException.INSTANCE;
        }
    }

    private String string(SourceLocation location) {
        if (kind == BLOCK_STRING) {
            return StringValueParsing.parseTripleQuotedString(text.substring(start, position));
        }
        if (!escaped) {
            return text.substring(start + 1, position - 1);
        }
        try {
            return StringValueParsing.parseSingleQuotedString(i18n.get(), text.substring(start, position), location);
        } catch (InvalidSyntaxException e) {
            // an escape that is not a valid code point, but a syntax error further on takes precedence
            throw GiveUpException.INSTANCE;
        }
    }

    private SourceLocation location() {
        if (!captureSourceLocation) {
            return SourceLocation.EMPTY;
        }
        SourceLocation location = tokenLocation;
        if (location == null) {
            mapLine(tokenLine);
            location = new SourceLocation(mappedLineInSource + 1, tokenColumn + 1, mappedSourceName);
            tokenLocation = location;
        }
        return location;
    }

    private void mapLine(int overallLine) {
        if (overallLine == mappedLine) {
            return;
        }
        mappedLine = overallLine;
        if (sources == null) {
            mappedLineInSource = overallLine;
            return;
        }
        MultiSourceReader.SourceAndLine sourceAndLine = sources.getSourceAndLineFromOverallLine(overallLine);
        mappedLineInSource = sourceAndLine.getLine();
        mappedSourceName = sourceAndLine.getSourceName();
    }

    private Comment comment(int from, int to) {
        String content = text.substring(from + 1, to);
        if (!captureSourceLocation) {
            return new Comment(content, SourceLocation.EMPTY);
        }
        // Comments have always been reported one line too far down, unless they are on the last line, and with a zero
        // based column.
        boolean onLastLine = to == length;
        int reportedLine = onLastLine && sources == null ? line : line + 1;
        mapLine(reportedLine);
        return new Comment(content, new SourceLocation(mappedLineInSource + 1, from - columnOrigin, mappedSourceName));
    }

    // ---- the lexer ----

    /**
     * Moves to the next token. The current token is the text between {@link #start} and {@link #position}.
     */
    private void next() {
        tokenLocation = null;
        if (captureLineComments) {
            tokenComments = emptyList();
        }
        skipIgnored();
        start = position;
        tokenLine = line;
        tokenColumn = position - columnOrigin;
        readToken();
        if (++tokenCount > maxTokens) {
            throw tooManyTokens(maxTokens, "grammar", kind == END ? "<EOF>" : text.substring(start, position), tokenLine, tokenColumn);
        }
    }

    private void readToken() {
        if (position == length) {
            kind = END;
            return;
        }
        char c = text.charAt(position);
        if (isNameStart(c)) {
            kind = NAME;
            position = endOfName(position + 1);
            return;
        }
        switch (c) {
            case '{':
            case '}':
            case '(':
            case ')':
            case '[':
            case ']':
            case ':':
            case '=':
            case '!':
            case '@':
            case '$':
                kind = c;
                position++;
                return;
            case '.':
                if (!text.startsWith("...", position)) {
                    throw GiveUpException.INSTANCE;
                }
                kind = SPREAD;
                position += 3;
                return;
            case '"':
                if (!text.startsWith("\"\"\"", position)) {
                    kind = STRING;
                    position = endOfString(position + 1);
                    return;
                }
                kind = BLOCK_STRING;
                position = endOfBlockString(position + 3);
                return;
            default:
                position = endOfNumber(position);
        }
    }

    private ParseCancelledException tooManyTokens(int limit, String tokenType, String token, int tokenLine, int tokenColumn) {
        mapLine(tokenLine);
        return new ParseCancelledException(i18n.get(), new SourceLocation(mappedLineInSource + 1, tokenColumn + 1, mappedSourceName), token, limit, tokenType);
    }

    /**
     * The limits are there to bound the work for hostile text, so each comment and each character of whitespace is checked, also in the middle
     * of a run of them.
     */
    private void countWhitespace(int at) {
        if (++whitespaceCount > maxWhitespaceTokens) {
            throw tooManyTokens(maxWhitespaceTokens, "whitespace", text.substring(at, at + 1), line, at - columnOrigin);
        }
    }

    private void skipIgnored() {
        int firstComment = elementCount;
        int current = position;
        while (current < length) {
            char c = text.charAt(current);
            if (c == ' ' || c == ',' || c == '\t' || c == '\uFEFF') {
                countWhitespace(current);
                current++;
            } else if (c == '\n' || c == '\r') {
                countWhitespace(current);
                current++;
                endLine(c, current);
            } else if (c == '#') {
                // the end is searched for first because that moves the column origin
                int origin = columnOrigin;
                int end = endOfComment(current + 1);
                if (++commentCount > maxTokens) {
                    throw tooManyTokens(maxTokens, "comments", text.substring(current, end), line, current - origin);
                }
                if (captureLineComments) {
                    int next = columnOrigin;
                    columnOrigin = origin;
                    add(comment(current, end));
                    columnOrigin = next;
                }
                current = end;
            } else {
                break;
            }
        }
        position = current;
        if (elementCount > firstComment) {
            tokenComments = takeElements(firstComment);
        }
    }

    /**
     * @param terminator the character before next
     * @param next       the position after the terminator
     */
    private void endLine(char terminator, int next) {
        if (terminator == '\r' && isAt(next, '\n')) {
            // the line feed ends the line
            return;
        }
        line++;
        columnOrigin = next;
    }

    private int endOfComment(int from) {
        int current = from;
        while (current < length) {
            char c = text.charAt(current);
            if (c == '\n' || c == '\r') {
                return current;
            }
            current = Character.isSurrogate(c) ? endOfSurrogatePair(current) : current + 1;
        }
        return current;
    }

    private int endOfName(int from) {
        int current = from;
        while (current < length) {
            char c = text.charAt(current);
            if (c >= NAME_CHARACTERS.length || !NAME_CHARACTERS[c]) {
                break;
            }
            current++;
        }
        return current;
    }

    private int endOfString(int from) {
        escaped = false;
        int current = from;
        while (current < length) {
            char c = text.charAt(current);
            if (c == '"') {
                return current + 1;
            }
            if (c == '\n' || c == '\r') {
                break;
            }
            if (c == '\\') {
                escaped = true;
                current = endOfEscape(current + 1);
            } else {
                current = Character.isSurrogate(c) ? endOfSurrogatePair(current) : current + 1;
            }
        }
        throw GiveUpException.INSTANCE;
    }

    private int endOfEscape(int from) {
        char c = charAt(from);
        if (c != 'u') {
            if ("\"\\/bfnrt".indexOf(c) < 0) {
                throw GiveUpException.INSTANCE;
            }
            return from + 1;
        }
        boolean braced = charAt(from + 1) == '{';
        int firstDigit = braced ? from + 2 : from + 1;
        int current = firstDigit;
        while (isHexDigit(charAt(current)) && (braced || current < firstDigit + 4)) {
            current++;
        }
        if (braced) {
            if (current == firstDigit || charAt(current) != '}') {
                throw GiveUpException.INSTANCE;
            }
            return current + 1;
        }
        if (current != firstDigit + 4) {
            throw GiveUpException.INSTANCE;
        }
        return current;
    }

    /**
     * This gives up if there is no closing delimiter. The grammar then accepts an escaped delimiter as the closing one.
     */
    private int endOfBlockString(int from) {
        int current = from;
        while (current < length) {
            char c = text.charAt(current);
            if (c == '"' && text.startsWith("\"\"\"", current)) {
                return current + 3;
            }
            if (c == '\\' && text.startsWith("\"\"\"", current + 1)) {
                current += 4;
            } else if (Character.isSurrogate(c)) {
                current = endOfSurrogatePair(current);
            } else {
                current++;
                if (c == '\n' || c == '\r') {
                    endLine(c, current);
                }
            }
        }
        throw GiveUpException.INSTANCE;
    }

    private int endOfSurrogatePair(int from) {
        if (!Character.isSurrogatePair(charAt(from), charAt(from + 1))) {
            throw GiveUpException.INSTANCE;
        }
        // two characters but only one column
        columnOrigin++;
        return from + 2;
    }

    private int endOfNumber(int from) {
        int current = isAt(from, '-') ? from + 1 : from;
        current = isAt(current, '0') ? current + 1 : endOfDigits(current);
        kind = INT;
        if (isAt(current, '.')) {
            kind = FLOAT;
            current = endOfDigits(current + 1);
        }
        if (isAt(current, 'e') || isAt(current, 'E')) {
            kind = FLOAT;
            current++;
            current = endOfDigits(isAt(current, '+') || isAt(current, '-') ? current + 1 : current);
        }
        char c = charAt(current);
        if (current - from > maxNumericCharacters || isDigit(c) || c == '.' || isNameStart(c)) {
            throw GiveUpException.INSTANCE;
        }
        return current;
    }

    private int endOfDigits(int from) {
        int current = from;
        while (isDigit(charAt(current))) {
            current++;
            if (current - start > maxNumericCharacters) {
                throw GiveUpException.INSTANCE;
            }
        }
        if (current == from) {
            throw GiveUpException.INSTANCE;
        }
        return current;
    }

    private boolean isAt(int index, char c) {
        return index < length && text.charAt(index) == c;
    }

    /**
     * Only for places where a NUL character is not valid either, because it stands for the end of the text.
     */
    private char charAt(int index) {
        return index < length ? text.charAt(index) : '\0';
    }

    private static boolean isDigit(char c) {
        return c >= '0' && c <= '9';
    }

    private static boolean isHexDigit(char c) {
        return isDigit(c) || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
    }

    private static boolean isNameStart(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || c == '_';
    }

    private static boolean[] nameCharacters() {
        boolean[] result = new boolean[128];
        for (char c = 0; c < result.length; c++) {
            result[c] = isNameStart(c) || isDigit(c);
        }
        return result;
    }

    /**
     * It carries no information, so one instance without a stack trace is enough.
     */
    private static final class GiveUpException extends RuntimeException {
        static final GiveUpException INSTANCE = new GiveUpException();

        private GiveUpException() {
            super(null, null, false, false);
        }
    }
}
