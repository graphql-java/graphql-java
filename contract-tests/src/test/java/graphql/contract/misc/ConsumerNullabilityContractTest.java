package graphql.contract.misc;

import graphql.Internal;
import graphql.extensions.ExtensionsBuilder;
import graphql.incremental.StreamPayload;
import graphql.schema.DataFetcher;
import graphql.schema.DataFetcherFactories;
import graphql.schema.DelegatingDataFetchingEnvironment;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.InputStream;
import java.lang.reflect.AnnotatedParameterizedType;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.BiFunction;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@Internal
public class ConsumerNullabilityContractTest {
    @TempDir
    public Path tempDir;

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"NullableApiUsage", "NullableExecutionStrategyUsage", "NullableNormalizedUsage"})
    public void annotatedConsumerExamplesCompileWithNullAway(String fixture) throws Exception {
        Path output = tempDir.resolve("compiler.log");

        int exitCode = compileConsumer(fixture, output);

        assertThat(exitCode).as(Files.readString(output)).isZero();
    }

    @Test
    public void nullAwayRejectsDereferencingAbsentArgumentsTraversalStateAndDeletedRoots() throws Exception {
        Path output = tempDir.resolve("compiler.log");

        int exitCode = compileConsumer("UnsafeApiUsage", output);
        String diagnostics = Files.readString(output);

        assertThat(exitCode).as(diagnostics).isNotZero();
        assertThat(diagnostics.lines().filter(line -> line.contains("error: [NullAway]"))).hasSize(6);
        assertThat(diagnostics).contains("getArgumentOrDefault", "depthFirst", "transform", "getSharedContextData",
                "getCurrentAccumulate", "getNewAccumulate");
    }

    @Test
    public void nullAwayRejectsDereferencingNullableSpiResults() throws Exception {
        Path output = tempDir.resolve("compiler.log");

        int exitCode = compileConsumer("UnsafeSpiUsage", output);
        String diagnostics = Files.readString(output);

        assertThat(exitCode).as(diagnostics).isNotZero();
        assertThat(diagnostics.lines().filter(line -> line.contains("error: [NullAway]"))).hasSize(6);
    }

    @Test
    public void fetcherMapperAcceptsAndReturnsNullableValues() throws Exception {
        var method = DataFetcherFactories.class.getMethod("wrapDataFetcher", DataFetcher.class, BiFunction.class);
        var callback = (AnnotatedParameterizedType) method.getAnnotatedParameterTypes()[1];
        var types = callback.getAnnotatedActualTypeArguments();

        assertThat(types[0].isAnnotationPresent(Nullable.class)).isFalse();
        assertThat(types[1].isAnnotationPresent(Nullable.class)).isTrue();
        assertThat(types[2].isAnnotationPresent(Nullable.class)).isTrue();
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("mapMethods")
    public void mapContractsPreserveTheirNullableValues(String label, Class<?> owner, String method) throws Exception {
        var result = (AnnotatedParameterizedType) owner.getMethod(method).getAnnotatedReturnType();

        assertThat(result.getAnnotatedActualTypeArguments()[1].isAnnotationPresent(Nullable.class)).isTrue();
    }

    private static Stream<Arguments> mapMethods() {
        return Stream.of(arguments("Spock 887", ExtensionsBuilder.class, "buildExtensions"),
                arguments("Spock 888", DelegatingDataFetchingEnvironment.class, "getArguments"),
                arguments("Spock 889", DelegatingDataFetchingEnvironment.class, "getVariables"));
    }

    @Test
    public void streamItemsListAndItsElementsAreIndependentlyNullable() throws Exception {
        var result = (AnnotatedParameterizedType) StreamPayload.class.getMethod("getItems").getAnnotatedReturnType();

        assertThat(result.isAnnotationPresent(Nullable.class)).isTrue();
        assertThat(result.getAnnotatedActualTypeArguments()[0].isAnnotationPresent(Nullable.class)).isTrue();
    }

    private int compileConsumer(String fixture, Path output) throws Exception {
        String sourceFile = fixture + ".java";
        Path source = tempDir.resolve(sourceFile);
        try (InputStream fixtureStream = getClass().getResourceAsStream("nullability/" + sourceFile)) {
            assertThat(fixtureStream).isNotNull();
            Files.copy(fixtureStream, source);
        }
        List<String> command = new ArrayList<>();
        command.add(System.getProperty("nullability.javac"));
        compilerPackages().stream().map(name -> "-J--add-exports=jdk.compiler/com.sun.tools.javac." + name + "=ALL-UNNAMED")
                .forEach(command::add);
        command.addAll(List.of("-J--add-opens=jdk.compiler/com.sun.tools.javac.code=ALL-UNNAMED",
                "-J--add-opens=jdk.compiler/com.sun.tools.javac.comp=ALL-UNNAMED",
                "--release", "17", "-d", tempDir.toString(), "-classpath", System.getProperty("nullability.classpath"),
                "-processorpath", System.getProperty("nullability.processorpath"), "-XDcompilePolicy=simple",
                "--should-stop=ifError=FLOW",
                "-Xplugin:ErrorProne -XepDisableAllChecks -Xep:NullAway:ERROR -XepOpt:NullAway:OnlyNullMarked=true -XepOpt:NullAway:JSpecifyMode=true",
                source.toString()));
        Process process = new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(output.toFile()).start();
        boolean completed = process.waitFor(30, TimeUnit.SECONDS);
        if (!completed) {
            process.destroyForcibly();
        }
        assertThat(completed).as("Consumer compilation of %s", fixture).isTrue();
        return process.exitValue();
    }

    private static List<String> compilerPackages() {
        return List.of("api", "file", "main", "model", "parser", "processing", "tree", "util", "code", "comp");
    }
}
