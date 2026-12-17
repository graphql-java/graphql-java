package graphql.contract.helper;

import graphql.Internal;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

@Internal
public final class ContractJson {
    private static final Pattern TOKENS = Pattern.compile(
            "\\G\\s*+(\"(?:[^\"\\\\]++|\\\\.)*+\"|[{}\\[\\],:]|true|false|null|-?\\d++(?:\\.\\d++)?(?:[eE][+-]?\\d++)?)");

    private final Matcher tokens;
    private @Nullable String current;

    private ContractJson(String text) {
        tokens = TOKENS.matcher(text);
        advance();
    }

    public static Map<String, Object> read(String resource) throws IOException {
        try (var stream = ContractJson.class.getResourceAsStream(resource)) {
            assertThat(stream).as("fixture %s", resource).isNotNull();
            var fixture = new ContractJson(new String(stream.readAllBytes(), StandardCharsets.UTF_8));
            return fixture.object();
        }
    }

    private Map<String, Object> object() {
        expect("{");
        Map<String, Object> fields = new LinkedHashMap<>();
        if ("}".equals(current)) {
            advance();
            return fields;
        }
        do {
            String key = quoted(take());
            expect(":");
            fields.put(key, value());
        } while (consumeComma());
        expect("}");
        return fields;
    }

    private List<Object> array() {
        expect("[");
        List<Object> items = new ArrayList<>();
        if ("]".equals(current)) {
            advance();
            return items;
        }
        do {
            items.add(value());
        } while (consumeComma());
        expect("]");
        return items;
    }

    private @Nullable Object value() {
        if ("{".equals(current)) {
            return object();
        }
        if ("[".equals(current)) {
            return array();
        }
        String token = take();
        return switch (token) {
            case "true" -> true;
            case "false" -> false;
            case "null" -> null;
            default -> token.startsWith("\"") ? quoted(token) : new BigDecimal(token);
        };
    }

    private boolean consumeComma() {
        if (!",".equals(current)) {
            return false;
        }
        advance();
        return true;
    }

    private void expect(String expected) {
        String actual = take();
        if (!actual.equals(expected)) {
            throw new IllegalArgumentException("Expected " + expected + " but found " + actual);
        }
    }

    private String take() {
        if (current == null) {
            throw new IllegalArgumentException("Unexpected end of JSON fixture");
        }
        String token = current;
        advance();
        return token;
    }

    private void advance() {
        current = tokens.find() ? tokens.group(1) : null;
    }

    private static String quoted(String token) {
        var output = new StringBuilder(token.length() - 2);
        for (int i = 1; i < token.length() - 1; i++) {
            char character = token.charAt(i);
            if (character != '\\') {
                output.append(character);
                continue;
            }
            char escape = token.charAt(++i);
            if (escape == 'u') {
                output.append((char) Integer.parseInt(token.substring(i + 1, i + 5), 16));
                i += 4;
                continue;
            }
            output.append(unescape(escape));
        }
        return output.toString();
    }

    private static char unescape(char escaped) {
        return switch (escaped) {
            case '"', '\\', '/' -> escaped;
            case 'b' -> '\b';
            case 'f' -> '\f';
            case 'n' -> '\n';
            case 'r' -> '\r';
            case 't' -> '\t';
            default -> throw new IllegalArgumentException("Unknown JSON escape " + escaped);
        };
    }
}
