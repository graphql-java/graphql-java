package graphql.parser;

import graphql.Assert;
import graphql.Internal;
import graphql.i18n.I18n;
import graphql.language.SourceLocation;

/**
 * Contains parsing code for the StringValue types in the grammar
 */
@Internal
public class StringValueParsing {
    private final static String ESCAPED_TRIPLE_QUOTES = "\\\"\"\"";
    private final static String THREE_QUOTES = "\"\"\"";

    public static String parseTripleQuotedString(String strText) {
        int end = strText.length() - 3;
        String s = strText.substring(3, end);
        s = s.replace(ESCAPED_TRIPLE_QUOTES, THREE_QUOTES);
        return removeIndentation(s);
    }

    /**
     * The lines are only looked at in place, since a string can consist of very many of them.
     *
     * @param rawValue the text between the quotes
     *
     * @return the text without the indentation that all lines but the first have in common, and without blank lines at the start and the end
     *
     * @see <a href="https://github.com/facebook/graphql/pull/327/files#diff-fe406b08746616e2f5f00909488cce66R758">the algorithm</a>
     */
    public static String removeIndentation(String rawValue) {
        int length = rawValue.length();
        int commonIndent = Integer.MAX_VALUE;
        // of the lines that are not blank
        int firstStart = -1;
        int lastEnd = -1;
        for (int start = 0; start <= length; ) {
            int end = endOfLine(rawValue, start);
            int text = endOfWhitespace(rawValue, start, end);
            if (text < end) {
                if (start > 0) {
                    commonIndent = Math.min(commonIndent, text - start);
                }
                if (firstStart < 0) {
                    firstStart = start;
                }
                lastEnd = end;
            }
            start = startOfNextLine(rawValue, end);
        }
        if (firstStart < 0) {
            return "";
        }

        StringBuilder formatted = new StringBuilder(lastEnd - firstStart);
        for (int start = firstStart; start <= lastEnd; ) {
            int end = endOfLine(rawValue, start);
            if (start > firstStart) {
                formatted.append('\n');
            }
            // a blank line can be shorter than the indentation, and then it stays as it is
            boolean indented = start > 0 && end - start > commonIndent;
            formatted.append(rawValue, indented ? start + commonIndent : start, end);
            start = startOfNextLine(rawValue, end);
        }
        return formatted.toString();
    }

    private static int endOfLine(String text, int start) {
        int end = start;
        while (end < text.length() && text.charAt(end) != '\n' && text.charAt(end) != '\r') {
            end++;
        }
        return end;
    }

    /**
     * @param end where a line ends
     *
     * @return where the next one starts, which is after the end of the text if there is none
     */
    private static int startOfNextLine(String text, int end) {
        return text.startsWith("\r\n", end) ? end + 2 : end + 1;
    }

    /**
     * According to the GraphQL specification and graphql-js, only spaces and tabs are whitespace here.
     */
    private static int endOfWhitespace(String text, int start, int end) {
        int current = start;
        while (current < end && (text.charAt(current) == ' ' || text.charAt(current) == '\t')) {
            current++;
        }
        return current;
    }

    public static String parseSingleQuotedString(I18n i18n, String string, SourceLocation sourceLocation) {
        StringBuilder writer = new StringBuilder(string.length() - 2);
        int end = string.length() - 1;
        for (int i = 1; i < end; i++) {
            char c = string.charAt(i);
            if (c != '\\') {
                writer.append(c);
                continue;
            }
            char escaped = string.charAt(i + 1);
            i += 1;
            switch (escaped) {
                case '"':
                    writer.append('"');
                    continue;
                case '/':
                    writer.append('/');
                    continue;
                case '\\':
                    writer.append('\\');
                    continue;
                case 'b':
                    writer.append('\b');
                    continue;
                case 'f':
                    writer.append('\f');
                    continue;
                case 'n':
                    writer.append('\n');
                    continue;
                case 'r':
                    writer.append('\r');
                    continue;
                case 't':
                    writer.append('\t');
                    continue;
                case 'u':
                    i = UnicodeUtil.parseAndWriteUnicode(i18n, writer, string, i, sourceLocation);
                    continue;
                default:
                    Assert.assertShouldNeverHappen();
            }
        }
        return writer.toString();
    }
}
