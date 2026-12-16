import graphql.ExecutionInput;
import graphql.GraphQL;
import graphql.Scalars;
import graphql.execution.instrumentation.ChainedInstrumentation;
import graphql.execution.instrumentation.SimplePerformantInstrumentation;
import graphql.schema.GraphQLSchema;
import graphql.schema.PropertyDataFetcher;
import graphql.schema.PropertyDataFetcherHelper;
import graphql.schema.idl.RuntimeWiring;
import graphql.schema.idl.SchemaGenerator;
import graphql.schema.idl.SchemaParser;

import java.io.File;
import java.net.URI;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * Uses the library once with objects whose classes stay loaded when the library is dropped. Whatever the library attaches to those classes must
 * not lead back to it. Whether it does is found out by {@link Differential}, because it takes a class loader for each case.
 */
public class UnloadCases {

    static String run(String name) {
        Map<String, Supplier<Object>> cases = cases();
        return name.equals("names") ? String.join("\n", cases.keySet()) : String.valueOf(cases.get(name).get());
    }

    private static Map<String, Supplier<Object>> cases() {
        Map<String, Supplier<Object>> cases = new LinkedHashMap<>();
        cases.put("no use", () -> "nothing");
        cases.put("getter of a class of the parent loader", () -> read("name", outliving()));
        cases.put("getter of a JDK class", () -> read("name", new File("/x/y")));
        cases.put("getter of a JDK class that returns a primitive", () -> read("year", LocalDate.of(2020, 1, 1)));
        cases.put("getter of a JDK class that always throws", () -> read("orElseThrow", Optional.empty()));
        cases.put("no such property", () -> read("missing", new File("/x/y")));
        cases.put("getter found by reflection", () -> {
            PropertyDataFetcherHelper.setUseLambdaFactory(false);
            return read("host", URI.create("http://h/p"));
        });
        cases.put("cache cleared at the end", () -> {
            Object value = read("host", URI.create("http://h/p"));
            PropertyDataFetcher.clearReflectionCache();
            return value;
        });
        cases.put("request", UnloadCases::request);
        return cases;
    }

    private static Object outliving() {
        try {
            return Class.forName("Differential$Outliving", true, Thread.currentThread().getContextClassLoader()).getConstructor().newInstance();
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    private static Object read(String property, Object source) {
        List<Object> values = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            try {
                values.add(PropertyDataFetcherHelper.getPropertyValue(property, source, Scalars.GraphQLString));
            } catch (RuntimeException e) {
                values.add(e.toString());
            }
        }
        return values;
    }

    private static Object request() {
        GraphQLSchema schema = new SchemaGenerator().makeExecutableSchema(new SchemaParser().parse("type Query { file: File date: Date } type File { name: String } type Date { year: Int }"),
                RuntimeWiring.newRuntimeWiring().type("Query", type -> type.dataFetcher("file", environment -> new File("/x/y")).dataFetcher("date", environment -> LocalDate.of(2020, 1, 1))).build());
        ChainedInstrumentation instrumentation = new ChainedInstrumentation(new SimplePerformantInstrumentation(), new SimplePerformantInstrumentation());
        return GraphQL.newGraphQL(schema).instrumentation(instrumentation).build().execute(ExecutionInput.newExecutionInput("{ file { name } date { year } }").build()).toSpecification();
    }
}
