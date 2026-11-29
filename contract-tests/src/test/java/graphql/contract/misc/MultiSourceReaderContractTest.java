package graphql.contract.misc;

import graphql.Internal;
import graphql.contract.helper.ContractFixture;
import graphql.parser.MultiSourceReader;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.StringReader;
import java.io.StringWriter;
import java.util.List;
import java.util.stream.IntStream;

import static java.util.stream.Collectors.joining;
import static org.assertj.core.api.Assertions.assertThat;

@Internal
public class MultiSourceReaderContractTest {
    private static final ContractFixture DOCUMENTS = ContractFixture.read(
            "/graphql/contract/misc/multi-source-reader-documents.yaml");
    @Test
    public void joinsSourcesAndTracksPerSourceAndOverallPositions() throws IOException {
        try (var source = MultiSourceReader.newMultiSourceReader().reader(part("A"), "PartA")
                .reader(part("B"), "PartB").reader(part("C"), "PartC").build()) {
            assertPosition(source, "PartA", 0, 0);
            assertThat(read(source, 1)).isEqualTo("A0*******X");
            assertPosition(source, "PartA", 1, 1);
            assertThat(read(source, 1)).isEqualTo("A1*******X");
            assertPosition(source, "PartA", 2, 2);
            assertThat(read(source, 4)).isEqualTo("A2*******XA3*******XA4*******XA5*******X");
            assertPosition(source, "PartA", 6, 6);
            assertThat(read(source, 1)).isEqualTo("B0*******X");
            assertPosition(source, "PartB", 1, 7);
            read(source, 6);
            assertThat(read(source, 1)).isEqualTo("C1*******X");
            assertPosition(source, "PartC", 2, 14);
            assertThat(read(source, 100)).isEqualTo("C2*******XC3*******XC4*******XC5*******X");
            assertPosition(source, "PartC", 6, 18);
            assertThat(read(source, 100)).isEmpty();
            assertPosition(source, "PartC", 6, 18);
        }
    }

    @Test
    public void readsAllLinesAcrossSchemaSources() throws IOException {
        try (var source = MultiSourceReader.newMultiSourceReader()
                .reader(new StringReader(DOCUMENTS.text("reads-all-lines-across-schema-sources-schema")), "SdlA")
                .reader(new StringReader(DOCUMENTS.text("reads-all-lines-across-schema-sources-schema-2")), "SdlB")
                .reader(new StringReader(DOCUMENTS.text("reads-all-lines-across-schema-sources-schema-3")), "SdlC").build()) {
            assertThat(lines(source)).containsExactly(DOCUMENTS.text("reads-all-lines-across-schema-sources-schema-4"), "    fieldC : String", "}",
                    DOCUMENTS.text("reads-all-lines-across-schema-sources-schema-5"), "    fieldC : String", "}", DOCUMENTS.text("reads-all-lines-across-schema-sources-schema-6"), "    fieldC : String", "}");
        }
    }

    @Test
    public void disablesTrackingWhenConfigured() throws IOException {
        try (var source = firstTwoParts().trackData(false).build()) {
            read(source, 100);

            assertThat(source.getData()).isEmpty();
        }
    }

    @Test
    public void tracksSourceDataByDefault() throws IOException {
        try (var source = firstTwoParts().build()) {
            read(source, 100);

            assertThat(source.getData()).containsExactly("A0*******X", "A1*******X", "A2*******X",
                    "A3*******X", "A4*******X", "A5*******X", "B0*******X", "B1*******X",
                    "B2*******X", "B3*******X", "B4*******X", "B5*******X");
        }
    }

    @Test
    public void acceptsNoSources() throws IOException {
        try (var source = MultiSourceReader.newMultiSourceReader().build()) {
            assertThat(lines(source)).isEmpty();
            assertPosition(source, null, 0, 0);
        }
    }

    @Test
    public void acceptsAnUnnamedSource() throws IOException {
        try (var source = MultiSourceReader.newMultiSourceReader().reader(new StringReader("Hello\nWorld"), null).build()) {
            assertThat(lines(source)).containsExactly("Hello", "World");
            assertPosition(source, null, 1, 1);
        }
    }

    @Test
    public void resolvesOverallLinesToTheirSources() throws IOException {
        try (var source = firstTwoParts().reader(part("B"), "PartC").trackData(true).build()) {
            read(source, 100);

            assertRelativePosition(source, 7, "PartB", 1);
            assertRelativePosition(source, 3, "PartA", 3);
            assertRelativePosition(source, 13, "PartC", 1);
            assertRelativePosition(source, 100, "PartC", 18);
        }
    }

    private static MultiSourceReader.Builder firstTwoParts() {
        return MultiSourceReader.newMultiSourceReader().reader(part("A"), "PartA").reader(part("B"), "PartB");
    }

    private static StringReader part(String prefix) {
        return new StringReader(IntStream.range(0, 6).mapToObj(i -> prefix + i + "*******X\n").collect(joining()));
    }

    private static String read(MultiSourceReader source, int lineCount) throws IOException {
        StringBuilder output = new StringBuilder();
        int lines = 0;
        while (lines < lineCount) {
            int character = source.read();
            if (character < 0) {
                break;
            }
            if (character == '\n') {
                lines++;
            } else {
                output.append((char) character);
            }
        }
        return output.toString();
    }

    private static List<String> lines(MultiSourceReader source) throws IOException {
        StringWriter content = new StringWriter();
        source.transferTo(content);
        return content.toString().lines().toList();
    }

    private static void assertPosition(MultiSourceReader source, @Nullable String name, int relative, int overall) {
        assertThat(source.getSourceName()).isEqualTo(name);
        assertThat(source.getLineNumber()).isEqualTo(relative);
        assertThat(source.getOverallLineNumber()).isEqualTo(overall);
    }

    private static void assertRelativePosition(MultiSourceReader source, int overall, String name, int relative) {
        var position = source.getSourceAndLineFromOverallLine(overall);

        assertThat(position.getSourceName()).isEqualTo(name);
        assertThat(position.getLine()).isEqualTo(relative);
    }
}
