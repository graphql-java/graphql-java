package graphql.contract.schema;

import graphql.Internal;
import graphql.Scalars;
import graphql.contract.helper.ContractFixture;
import graphql.schema.DataFetcher;
import graphql.schema.GraphQLScalarType;
import graphql.schema.TypeResolver;
import graphql.schema.idl.EnumValuesProvider;
import graphql.schema.idl.RuntimeWiring;
import graphql.schema.idl.SchemaGenerator;
import graphql.schema.idl.SchemaParser;
import graphql.schema.idl.TypeRuntimeWiring;
import graphql.schema.idl.errors.StrictModeWiringException;
import graphql.schema.visibility.BlockedFields;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

@Internal
@Isolated
public class SchemaRuntimeWiringContractTest {
    private static final ContractFixture DOCUMENTS = ContractFixture.read(
            "/graphql/contract/schema/schema-runtime-wiring-documents.yaml");

    private static final DataFetcher<Object> QUERY_X = environment -> "fieldX";
    private static final DataFetcher<Object> QUERY_Y = environment -> "fieldY";
    private static final DataFetcher<Object> QUERY_Z = environment -> "fieldZ";
    private static final DataFetcher<Object> MUTATION_X = environment -> "mfieldX";
    private static final DataFetcher<Object> MUTATION_Y = environment -> "mfieldY";
    private static final DataFetcher<Object> MUTATION_Z = environment -> "mfieldZ";
    private static final DataFetcher<Object> DEFAULT_QUERY = environment -> "defaultQueryDF";
    private static final DataFetcher<Object> DEFAULT_MUTATION = environment -> "defaultMutationDF";
    private static final TypeResolver QUERY_RESOLVER = environment -> environment.getSchema().getQueryType();
    private static final TypeResolver MUTATION_RESOLVER = environment -> environment.getSchema().getMutationType();
    private static final DataFetcher<Object> DF1 = environment -> "x";
    private static final DataFetcher<Object> DF2 = environment -> "y";

    @Test
    @DisplayName("mock wiring factory can be used for any schema")
    public void case3560() {
        var sdl = DOCUMENTS.text("case3560-schema");
        var registry = new SchemaParser().parse(sdl);
        var schema = new SchemaGenerator().makeExecutableSchema(registry, RuntimeWiring.MOCKED_WIRING);

        assertThat(schema).isNotNull();
        assertThat(schema.getType("Query")).isNotNull();
        assertThat(schema.getType("Foo")).isNotNull();
        assertThat(schema.getType("Bar")).isNotNull();
        assertThat(schema.getType("BarBar")).isNotNull();
        assertThat(schema.getType("BlackSheep")).isNotNull();
    }

    @Test
    @DisplayName("basic call structure")
    public void case3561() {
        var wiring = RuntimeWiring.newRuntimeWiring()
                .type("Query", builder -> builder.dataFetcher("fieldX", QUERY_X).dataFetcher("fieldY", QUERY_Y)
                        .dataFetcher("fieldZ", QUERY_Z).defaultDataFetcher(DEFAULT_QUERY).typeResolver(QUERY_RESOLVER))
                .type("Mutation", builder -> builder.dataFetcher("fieldX", MUTATION_X).dataFetcher("fieldY", MUTATION_Y)
                        .dataFetcher("fieldZ", MUTATION_Z).defaultDataFetcher(DEFAULT_MUTATION).typeResolver(MUTATION_RESOLVER))
                .build();

        assertThat(wiring.getDataFetchers().get("Query")).containsExactlyInAnyOrderEntriesOf(
                Map.of("fieldX", QUERY_X, "fieldY", QUERY_Y, "fieldZ", QUERY_Z));
        assertThat(wiring.getDataFetchers().get("Mutation")).containsExactlyInAnyOrderEntriesOf(
                Map.of("fieldX", MUTATION_X, "fieldY", MUTATION_Y, "fieldZ", MUTATION_Z));
        assertThat(wiring.getDefaultDataFetcherForType("Query")).isSameAs(DEFAULT_QUERY);
        assertThat(wiring.getDefaultDataFetcherForType("Mutation")).isSameAs(DEFAULT_MUTATION);
        assertThat(wiring.getTypeResolvers())
                .containsEntry("Query", QUERY_RESOLVER)
                .containsEntry("Mutation", MUTATION_RESOLVER);
    }

    @Test
    @DisplayName("scalars are present")
    public void case3562() {
        var customScalar = GraphQLScalarType.newScalar().name("URL").description("Custom").coercing(Scalars.GraphQLString.getCoercing()).build();
        var wiring = RuntimeWiring.newRuntimeWiring().scalar(customScalar).build();

        assertThat(wiring.getScalars().get("URL").getName()).isEqualTo("URL");
        assertThat(wiring.getScalars().get("URL")).isEqualTo(customScalar);
        assertThat(wiring.getScalars().get("Int").getName()).isEqualTo("Int");
        assertThat(wiring.getScalars().get("Float").getName()).isEqualTo("Float");
        assertThat(wiring.getScalars().get("String").getName()).isEqualTo("String");
        assertThat(wiring.getScalars().get("Boolean").getName()).isEqualTo("Boolean");
        assertThat(wiring.getScalars().get("ID").getName()).isEqualTo("ID");
    }

    @Test
    @DisplayName("newRuntimeWiring works and copies values")
    public void case3563() {
        var customScalar1 = GraphQLScalarType.newScalar()
                .name("Custom1").description("Custom 1").coercing(Scalars.GraphQLString.getCoercing()).build();
        var oldWiring = RuntimeWiring.newRuntimeWiring()
                .scalar(customScalar1)
                .build();
        var customScalar2 = GraphQLScalarType.newScalar()
                .name("Custom2").description("Custom 2").coercing(Scalars.GraphQLString.getCoercing()).build();
        var fieldVisibility = BlockedFields.newBlock().build();
        var newWiring = RuntimeWiring.newRuntimeWiring(oldWiring)
                .scalar(customScalar2)
                .fieldVisibility(fieldVisibility)
                .build();

        assertThat(newWiring.getScalars().entrySet()).containsAll(oldWiring.getScalars().entrySet());
        assertThat(newWiring.getScalars().get("Custom1")).isEqualTo(customScalar1);
        assertThat(newWiring.getScalars().get("Custom2")).isEqualTo(customScalar2);
        assertThat(newWiring.getFieldVisibility()).isEqualTo(fieldVisibility);
    }

    @Test
    @DisplayName("transform works and copies values")
    public void case3564() {
        var customScalar1 = GraphQLScalarType.newScalar()
                .name("Custom1").description("Custom 1").coercing(Scalars.GraphQLString.getCoercing()).build();
        var oldWiring = RuntimeWiring.newRuntimeWiring()
                .scalar(customScalar1)
                .build();
        var customScalar2 = GraphQLScalarType.newScalar()
                .name("Custom2").description("Custom 2").coercing(Scalars.GraphQLString.getCoercing()).build();
        var fieldVisibility = BlockedFields.newBlock().build();
        var newWiring = oldWiring.transform(builder -> builder
                    .scalar(customScalar2)
                    .fieldVisibility(fieldVisibility));

        assertThat(newWiring.getScalars().entrySet()).containsAll(oldWiring.getScalars().entrySet());
        assertThat(newWiring.getScalars().get("Custom1")).isEqualTo(customScalar1);
        assertThat(newWiring.getScalars().get("Custom2")).isEqualTo(customScalar2);
        assertThat(newWiring.getFieldVisibility()).isEqualTo(fieldVisibility);
    }

    @Test
    @DisplayName("strict mode, on by default, can stop certain redefinitions")
    public void case3565() {
        DataFetcher<Object> DF1 = env -> "x";
        DataFetcher<Object> DF2 = env -> "x";
        TypeResolver TR1 = env -> null;
        EnumValuesProvider EVP1 = name -> null;

        var e1 = failureOf(() -> RuntimeWiring.newRuntimeWiring()
                .type(TypeRuntimeWiring.newTypeWiring("Foo").dataFetcher("foo", DF1))
                .type(TypeRuntimeWiring.newTypeWiring("Foo").dataFetcher("foo", DF1)) );
        assertThat(e1).isInstanceOf(StrictModeWiringException.class);
        assertThat(e1.getMessage()).isEqualTo("The field foo on type Foo has already been defined");

        var e2 = failureOf(() -> RuntimeWiring.newRuntimeWiring()
                .type(TypeRuntimeWiring.newTypeWiring("Foo").typeResolver(TR1))
                .type(TypeRuntimeWiring.newTypeWiring("Foo").typeResolver(TR1)));
        assertThat(e2).isInstanceOf(StrictModeWiringException.class);
        assertThat(e2.getMessage()).isEqualTo("The type Foo already has a type resolver defined");

        var e3 = failureOf(() -> RuntimeWiring.newRuntimeWiring()
                .type(TypeRuntimeWiring.newTypeWiring("Foo").enumValues(EVP1))
                .type(TypeRuntimeWiring.newTypeWiring("Foo").enumValues(EVP1)));
        assertThat(e3).isInstanceOf(StrictModeWiringException.class);
        assertThat(e3.getMessage()).isEqualTo("The type Foo already has a enum provider defined");

        var e4 = failureOf(() -> RuntimeWiring.newRuntimeWiring()
                .scalar(Scalars.GraphQLString));
        assertThat(e4).isInstanceOf(StrictModeWiringException.class);
        assertThat(e4.getMessage()).isEqualTo("The scalar String is already defined");

        var e5 = failureOf(() -> TypeRuntimeWiring.newTypeWiring("Foo")
                .defaultDataFetcher(DF1)
                .defaultDataFetcher(DF2));
        assertThat(e5).isInstanceOf(StrictModeWiringException.class);
        assertThat(e5.getMessage()).isEqualTo("The type Foo has already has a default data fetcher defined");
    }

    @Test
    @DisplayName("strict mode, on by default, permits a type to be defined more than once as long as elements are not overlapping")
    public void case3566() {
        DataFetcher<Object> DF1 = env -> "x";
        DataFetcher<Object> DF2 = env -> "x";
        TypeResolver TR1 = env -> null;
        EnumValuesProvider EVP1 = name -> null;
        var runtimeWiring1 = RuntimeWiring.newRuntimeWiring()
                .type(TypeRuntimeWiring.newTypeWiring("Foo").dataFetcher("foo", DF1))
                .type(TypeRuntimeWiring.newTypeWiring("Foo").dataFetcher("bar", DF2))
                .build();

        assertThat(runtimeWiring1.getDataFetchers().get("Foo").get("foo")).isEqualTo(DF1);
        assertThat(runtimeWiring1.getDataFetchers().get("Foo").get("bar")).isEqualTo(DF2);

        var e2 = failureOf(() -> RuntimeWiring.newRuntimeWiring()
                .type(TypeRuntimeWiring.newTypeWiring("Foo").typeResolver(TR1))
                .type(TypeRuntimeWiring.newTypeWiring("Foo").typeResolver(TR1)));
        assertThat(e2).isInstanceOf(StrictModeWiringException.class);
        assertThat(e2.getMessage()).isEqualTo("The type Foo already has a type resolver defined");

        var e3 = failureOf(() -> RuntimeWiring.newRuntimeWiring()
                .type(TypeRuntimeWiring.newTypeWiring("Foo").enumValues(EVP1))
                .type(TypeRuntimeWiring.newTypeWiring("Foo").enumValues(EVP1)));
        assertThat(e3).isInstanceOf(StrictModeWiringException.class);
        assertThat(e3.getMessage()).isEqualTo("The type Foo already has a enum provider defined");

        var e4 = failureOf(() -> RuntimeWiring.newRuntimeWiring()
                .scalar(Scalars.GraphQLString));
        assertThat(e4).isInstanceOf(StrictModeWiringException.class);
        assertThat(e4.getMessage()).isEqualTo("The scalar String is already defined");

        var e5 = failureOf(() -> TypeRuntimeWiring.newTypeWiring("Foo")
                .defaultDataFetcher(DF1)
                .defaultDataFetcher(DF2));
        assertThat(e5).isInstanceOf(StrictModeWiringException.class);
        assertThat(e5.getMessage()).isEqualTo("The type Foo has already has a default data fetcher defined");
    }

    @Test
    @DisplayName("strict mode, if set to off, won't stop certain redefinitions")
    public void case3567() {
        DataFetcher<Object> DF1 = env -> "x";
        DataFetcher<Object> DF2 = env -> "x";
        TypeResolver TR1 = env -> null;
        EnumValuesProvider EVP1 = name -> null;
        var runtimeWiring1 = RuntimeWiring.newRuntimeWiring()
                .strictMode(false)
                .type(TypeRuntimeWiring.newTypeWiring("Foo").dataFetcher("foo", DF1))
                .type(TypeRuntimeWiring.newTypeWiring("Foo").dataFetcher("foo", DF2))
                .build();

        assertThat(runtimeWiring1.getDataFetchers().get("Foo").get("foo")).isEqualTo(DF2);
        var runtimeWiring2 = RuntimeWiring.newRuntimeWiring()
                .strictMode(false)
                .type(TypeRuntimeWiring.newTypeWiring("Foo").typeResolver(TR1))
                .type(TypeRuntimeWiring.newTypeWiring("Foo").typeResolver(TR1))
                .build();

        assertThat(runtimeWiring2.getTypeResolvers().get("Foo")).isEqualTo(TR1);
        var runtimeWiring3 = RuntimeWiring.newRuntimeWiring()
                .strictMode(false)
                .type(TypeRuntimeWiring.newTypeWiring("Foo").enumValues(EVP1))
                .type(TypeRuntimeWiring.newTypeWiring("Foo").enumValues(EVP1))
                .build();

        assertThat(runtimeWiring3.getEnumValuesProviders().get("Foo")).isEqualTo(EVP1);
        var runtimeWiring4 = RuntimeWiring.newRuntimeWiring()
                .strictMode(false)
                .scalar(Scalars.GraphQLString)
                .build();

        assertThat(runtimeWiring4.getScalars().get("String")).isEqualTo(Scalars.GraphQLString);
        var typeRuntimeWiring = TypeRuntimeWiring.newTypeWiring("Foo")
                .strictMode(false)
                .defaultDataFetcher(DF1)
                .defaultDataFetcher(DF2)
                .build();

        assertThat(typeRuntimeWiring.getDefaultDataFetcher()).isEqualTo(DF2);
    }

    @Test
    @DisplayName("when strict mode on, do not allow default data fetcher redefinition")
    public void case3568() {
        DataFetcher<Object> DF1 = env -> "w";
        DataFetcher<Object> DEFAULT_DF = env -> "x";
        DataFetcher<Object> DEFAULT_DF2 = env -> "y";
        var runtimeWiring1 = RuntimeWiring.newRuntimeWiring()
                .type(TypeRuntimeWiring.newTypeWiring("Foo").defaultDataFetcher(DEFAULT_DF))
                .type(TypeRuntimeWiring.newTypeWiring("Foo").dataFetcher("foo", DF1))
                .build();

        assertThat(runtimeWiring1.getDefaultDataFetcherForType("Foo")).isEqualTo(DEFAULT_DF);

        var error = failureOf(() -> RuntimeWiring.newRuntimeWiring()
                .type(TypeRuntimeWiring.newTypeWiring("Foo").defaultDataFetcher(DEFAULT_DF))
                .type(TypeRuntimeWiring.newTypeWiring("Foo").defaultDataFetcher(DEFAULT_DF2))
                .build());
        assertThat(error).isInstanceOf(StrictModeWiringException.class);
        assertThat(error.getMessage()).isEqualTo("The type Foo already has a default data fetcher defined");
    }

    @Test
    @DisplayName("strict mode is on by default")
    public void case3997() {

        var e = failureOf(() -> TypeRuntimeWiring.newTypeWiring("Foo")
                .dataFetcher("foo", DF1)
                .dataFetcher("foo", DF2)
                .build());
        assertThat(e).isInstanceOf(StrictModeWiringException.class);
        assertThat(e.getMessage()).isEqualTo("The field foo already has a data fetcher defined");
    }

    @Test
    @DisplayName("strict mode can be turned off")
    public void case3998() {
        var typeRuntimeWiring = TypeRuntimeWiring.newTypeWiring("Foo")
                .strictMode(false)
                .dataFetcher("foo", DF1)
                .dataFetcher("foo", DF2)
                .build();

        assertThat(typeRuntimeWiring.getFieldDataFetchers().get("foo")).isEqualTo(DF2);
    }

    @Test
    @DisplayName("strict mode, on by default, works for maps of fields")
    public void case3999() {

        var e = failureOf(() -> TypeRuntimeWiring.newTypeWiring("Foo")
                .dataFetcher("foo", DF1)
                .dataFetchers(Map.of("foo", DF2))
                .build());
        assertThat(e).isInstanceOf(StrictModeWiringException.class);
        assertThat(e.getMessage()).isEqualTo("The field foo already has a data fetcher defined");
    }

    @Test
    @DisplayName("strict mode can be turned off and on JVM wide")
    public void case4000() {
        boolean original = TypeRuntimeWiring.getStrictModeJvmWide();
        assertThat(original).isTrue();
        try {
            TypeRuntimeWiring.setStrictModeJvmWide(false);
            assertThat(TypeRuntimeWiring.getStrictModeJvmWide()).isFalse();
            assertThat(defineDuplicateFetcher().getFieldDataFetchers()).containsEntry("foo", DF2);

            TypeRuntimeWiring.setStrictModeJvmWide(true);
            assertThat(TypeRuntimeWiring.getStrictModeJvmWide()).isTrue();
            assertThat(failureOf(SchemaRuntimeWiringContractTest::defineDuplicateFetcher))
                    .isInstanceOf(StrictModeWiringException.class)
                    .hasMessage("The field foo already has a data fetcher defined");
        } finally {
            TypeRuntimeWiring.setStrictModeJvmWide(original);
        }
    }

    private static TypeRuntimeWiring defineDuplicateFetcher() {
        return TypeRuntimeWiring.newTypeWiring("Foo").dataFetcher("foo", DF1).dataFetcher("foo", DF2).build();
    }

    private static @Nullable RuntimeException failureOf(Runnable action) {
        try {
            action.run();
            return null;
        } catch (RuntimeException failure) {
            return failure;
        }
    }
}
