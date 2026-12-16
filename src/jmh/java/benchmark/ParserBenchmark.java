package benchmark;

import graphql.language.Document;
import graphql.parser.Parser;
import graphql.parser.ParserEnvironment;
import graphql.parser.ParserOptions;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.Warmup;

import java.util.concurrent.TimeUnit;

/**
 * Parsing cost on its own: a typical operation, a large generated operation and an SDL document.
 */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@Warmup(iterations = 3, time = 2)
@Measurement(iterations = 5, time = 2)
@Fork(2)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
public class ParserBenchmark {

    @Param({"large-schema-1-query.graphql", "large-schema-4-query.graphql", "large-schema-2.graphqls"})
    public String resource;

    private String text;
    private ParserOptions options;

    @Setup
    public void setup() {
        text = BenchmarkUtils.loadResource(resource);
        options = ParserOptions.getDefaultSdlParserOptions();
    }

    @Benchmark
    public Document parse() {
        return Parser.parse(ParserEnvironment.newParserEnvironment().document(text).parserOptions(options).build());
    }
}
