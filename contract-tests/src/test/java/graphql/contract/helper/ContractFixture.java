package graphql.contract.helper;

import graphql.Internal;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

@Internal
public final class ContractFixture {
    private static final Map<String, ContractFixture> DOCUMENTS = new ConcurrentHashMap<>();

    private final String resource;
    private final Map<String, Object> data;

    private ContractFixture(String resource, Map<String, Object> data) {
        this.resource = resource;
        this.data = data;
    }

    public static ContractFixture read(String resource) {
        assertThat(resource).endsWith(".yaml");
        return DOCUMENTS.computeIfAbsent(resource, ContractFixture::load);
    }

    private static ContractFixture load(String resource) {
        // Gradle parses the YAML with its bundled parser and puts the resulting data on the test classpath.
        String json = resource.substring(0, resource.length() - ".yaml".length()) + ".json";
        try {
            return new ContractFixture(resource, ContractJson.read(json));
        } catch (IOException failure) {
            throw new UncheckedIOException("Could not read contract fixture " + resource, failure);
        }
    }

    public boolean has(String key) {
        return data.containsKey(key);
    }

    public boolean flag(String key) {
        return Boolean.parseBoolean(text(key));
    }

    public int integer(String key) {
        return Integer.parseInt(text(key));
    }

    public String text(String key) {
        return textValue(data.get(key));
    }

    private String textValue(@Nullable Object value) {
        if (value instanceof Map<?, ?> reference) {
            return referencedText(reference);
        }
        return value == null ? "" : value.toString();
    }

    private String referencedText(Map<?, ?> reference) {
        if (reference.size() != 1 || !(reference.get("ref") instanceof String ref)) {
            throw new IllegalArgumentException("Invalid document reference in " + resource + ": " + reference);
        }
        int separator = ref.lastIndexOf('#');
        if (separator < 0) {
            return readText(resolve(ref));
        }
        ContractFixture shared = read(resolve(ref.substring(0, separator)));
        String name = ref.substring(separator + 1);
        assertThat(shared.has(name)).as("document %s in %s", name, shared.resource).isTrue();
        return shared.text(name);
    }

    public ContractFixture row(String key) {
        return new ContractFixture(resource, object(data.getOrDefault(key, Map.of())));
    }

    public Stream<ContractFixture> rows(String key) {
        return list(key).stream().map(row -> new ContractFixture(resource, object(row)));
    }

    public List<String> strings(String key) {
        return list(key).stream().map(this::textValue).toList();
    }

    public Map<String, Object> values(String key) {
        return values(object(data.getOrDefault(key, Map.of())), false);
    }

    public Map<String, Object> literalValues(String key) {
        return values(object(data.getOrDefault(key, Map.of())), true);
    }

    private List<?> list(String key) {
        return (List<?>) data.getOrDefault(key, List.of());
    }

    private String resolve(String relative) {
        if (relative.startsWith("/")) {
            return relative;
        }
        return resource.substring(0, resource.lastIndexOf('/') + 1) + relative;
    }

    private static String readText(String resource) {
        try (var input = ContractFixture.class.getResourceAsStream(resource)) {
            assertThat(input).as("fixture document %s", resource).isNotNull();
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException failure) {
            throw new UncheckedIOException("Could not read fixture document " + resource, failure);
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> object(Object value) {
        return (Map<String, Object>) value;
    }

    private static Map<String, Object> values(Map<String, Object> input, boolean literalIntegers) {
        Map<String, Object> converted = new LinkedHashMap<>();
        input.forEach((key, value) -> converted.put(key, value(value, literalIntegers)));
        return converted;
    }

    private static @Nullable Object value(@Nullable Object value, boolean literalIntegers) {
        if (value instanceof Map<?, ?>) {
            return values(object(value), literalIntegers);
        }
        if (value instanceof List<?> list) {
            return list.stream().map(item -> value(item, literalIntegers)).toList();
        }
        if (value instanceof BigDecimal number && number.scale() == 0) {
            BigInteger integer = number.toBigIntegerExact();
            if (!literalIntegers && integer.bitLength() < Integer.SIZE) {
                return integer.intValueExact();
            }
            return integer;
        }
        return value;
    }
}
