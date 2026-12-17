package graphql.contract.execution;

import graphql.ExecutionInput;
import graphql.ExecutionResult;
import graphql.ExperimentalApi;
import graphql.GraphQL;
import graphql.GraphQLContext;
import graphql.Internal;
import graphql.contract.helper.ContractFixture;
import graphql.contract.helper.ContractSchema;
import graphql.execution.instrumentation.dataloader.DataLoaderDispatchingContextKeys;
import graphql.parser.ParserOptions;
import graphql.schema.FieldCoordinates;
import graphql.schema.GraphQLObjectType;
import graphql.schema.GraphQLSchema;
import graphql.schema.SingletonPropertyDataFetcher;
import graphql.schema.idl.RuntimeWiring;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.stream.IntStream;

import static graphql.Scalars.GraphQLString;
import static graphql.contract.helper.ContractAssertions.assertSuccessfulData;
import static org.assertj.core.api.Assertions.assertThat;

@Internal
public class EngineConfigurationContractTest {
    private static final ContractFixture DOCUMENTS = ContractFixture.read(
            "/graphql/contract/execution/engine-configuration-documents.yaml");
    private static final String QUERY = DOCUMENTS.text("query");
    private static final Map<String, Object> DATA = Map.of("value", "present");

    @Test
    public void configuredParserOptionsAreVisibleThroughTheConfigurationApi() {
        var configuration = GraphQL.unusualConfiguration();
        ParserOptions previous = configuration.parsing().getDefaultParserOptions();
        ParserOptions options = previous.transform(builder -> builder.maxRuleDepth(99));
        GraphQL graphQL = graphQL();

        try {
            configuration.parsing().setDefaultParserOptions(options);
            ExecutionResult result = graphQL.execute(request(configuration.parsing().getDefaultParserOptions()));

            assertSuccessfulData(result, DATA);
            assertThat(configuration.parsing().getDefaultParserOptions().getMaxRuleDepth()).isEqualTo(99);
        } finally {
            configuration.parsing().setDefaultParserOptions(previous);
        }
    }

    @Test
    public void parserAndPropertySettingsRetainTheSameConfigurationObject() {
        var configuration = GraphQL.unusualConfiguration();
        ParserOptions previous = configuration.parsing().getDefaultParserOptions();
        ParserOptions options = previous.transform(builder -> builder.maxRuleDepth(99));
        boolean originalCacheSetting = configuration.propertyDataFetching().setUseNegativeCache(true);
        GraphQL graphQL = graphQL();

        try {
            var propertyConfig = configuration.parsing().setDefaultParserOptions(options).then().propertyDataFetching();
            boolean previouslyEnabled = propertyConfig.setUseNegativeCache(false);
            ExecutionResult result = graphQL.execute(request(propertyConfig.then().parsing().getDefaultParserOptions()));

            assertSuccessfulData(result, DATA);
            assertThat(previouslyEnabled).isTrue();
            assertThat(propertyConfig.then()).isSameAs(configuration);
            assertThat(propertyConfig.then().parsing().getDefaultParserOptions()).isSameAs(options);
            assertThat(propertyConfig.setUseNegativeCache(true)).isFalse();
        } finally {
            configuration.propertyDataFetching().setUseNegativeCache(originalCacheSetting);
            configuration.parsing().setDefaultParserOptions(previous);
        }
    }

    @Test
    public void settingThePropertyCacheReturnsItsPreviousValue() {
        var config = GraphQL.unusualConfiguration().propertyDataFetching();
        boolean originalCacheSetting = config.setUseNegativeCache(true);
        GraphQL graphQL = graphQL();

        try {
            assertThat(config.setUseNegativeCache(false)).isTrue();
            assertThat(config.setUseNegativeCache(false)).isFalse();
            ExecutionResult result = graphQL.execute(input -> input.query(QUERY).root(DATA));

            assertSuccessfulData(result, DATA);
            assertThat(config.setUseNegativeCache(true)).isFalse();
        } finally {
            config.setUseNegativeCache(originalCacheSetting);
        }
    }

    @Test
    public void incrementalSupportUsesTheValueSetOnContextAndBuilder() {
        GraphQL graphQL = ContractSchema.graphQLBuilder(DOCUMENTS.text("incremental-support-uses-the-value-set-on-context-and-builder-schema"), RuntimeWiring.newRuntimeWiring()
                .type("Query", type -> type.dataFetcher("flag", environment -> GraphQL.unusualConfiguration(environment.getGraphQlContext())
                        .incrementalSupport().isIncrementalSupportEnabled())).build()).build();

        for (boolean enabled : new boolean[]{true, false}) {
            GraphQLContext.Builder builder = GraphQLContext.newContext();
            GraphQLContext context = GraphQLContext.newContext().build();
            var builderConfig = GraphQL.unusualConfiguration(builder).incrementalSupport().enableIncrementalSupport(enabled);
            var contextConfig = GraphQL.unusualConfiguration(context).incrementalSupport().enableIncrementalSupport(enabled);

            ExecutionResult fromBuilder = graphQL.execute(input -> input.query(DOCUMENTS.text("incremental-support-uses-the-value-set-on-context-and-builder-query")).graphQLContext(ctx -> ctx.of(builder.build())));
            ExecutionResult fromContext = graphQL.execute(input -> input.query(DOCUMENTS.text("incremental-support-uses-the-value-set-on-context-and-builder-query")).graphQLContext(ctx -> ctx.of(context)));

            assertSuccessfulData(fromBuilder, Map.of("flag", enabled));
            assertSuccessfulData(fromContext, Map.of("flag", enabled));
            assertThat(builder.build().<Boolean>get(ExperimentalApi.ENABLE_INCREMENTAL_SUPPORT)).isEqualTo(enabled);
            assertThat(context.<Boolean>get(ExperimentalApi.ENABLE_INCREMENTAL_SUPPORT)).isEqualTo(enabled);
            assertThat(builderConfig.isIncrementalSupportEnabled()).isEqualTo(enabled);
            assertThat(contextConfig.isIncrementalSupportEnabled()).isEqualTo(enabled);
        }
    }

    @Test
    public void loaderChainingUsesTheValueSetOnContextAndBuilder() {
        GraphQL graphQL = chainingGraphQL();
        GraphQLContext.Builder builder = GraphQLContext.newContext();
        GraphQLContext context = GraphQLContext.newContext().build();
        var builderConfig = GraphQL.unusualConfiguration(builder).dataloaderConfig().enableDataLoaderChaining(true);
        var contextConfig = GraphQL.unusualConfiguration(context).dataloaderConfig().enableDataLoaderChaining(true);

        ExecutionResult fromBuilder = graphQL.execute(input -> input.query(DOCUMENTS.text("loader-chaining-uses-the-value-set-on-context-and-builder-query")).graphQLContext(ctx -> ctx.of(builder.build())));
        ExecutionResult fromContext = graphQL.execute(input -> input.query(DOCUMENTS.text("loader-chaining-uses-the-value-set-on-context-and-builder-query")).graphQLContext(ctx -> ctx.of(context)));

        assertSuccessfulData(fromBuilder, Map.of("chaining", true));
        assertSuccessfulData(fromContext, Map.of("chaining", true));
        assertThat(builder.build().<Boolean>get(DataLoaderDispatchingContextKeys.ENABLE_DATA_LOADER_CHAINING)).isTrue();
        assertThat(context.<Boolean>get(DataLoaderDispatchingContextKeys.ENABLE_DATA_LOADER_CHAINING)).isTrue();
        assertThat(builderConfig.isDataLoaderChainingEnabled()).isTrue();
        assertThat(contextConfig.isDataLoaderChainingEnabled()).isTrue();
    }

    @Test
    public void loaderChainingCanBeEnabledBeforeAndAfterBuildingTheInput() {
        GraphQL graphQL = chainingGraphQL();
        ExecutionInput.Builder builder = ExecutionInput.newExecutionInput(DOCUMENTS.text("loader-chaining-uses-the-value-set-on-context-and-builder-query"));
        GraphQL.unusualConfiguration(builder).dataloaderConfig().enableDataLoaderChaining(true);
        ExecutionInput built = ExecutionInput.newExecutionInput(DOCUMENTS.text("loader-chaining-uses-the-value-set-on-context-and-builder-query")).build();
        GraphQL.unusualConfiguration(built).dataloaderConfig().enableDataLoaderChaining(true);

        ExecutionResult fromBuilder = graphQL.execute(builder);
        ExecutionResult fromInput = graphQL.execute(built);

        assertSuccessfulData(fromBuilder, Map.of("chaining", true));
        assertSuccessfulData(fromInput, Map.of("chaining", true));
    }

    @Test
    public void largeSchemasReuseOneDefaultPropertyFetcherForAllFields() {
        GraphQLObjectType.Builder root = GraphQLObjectType.newObject().name("Query");
        int fieldCount = 100_000;
        IntStream.range(0, fieldCount).forEach(index -> root.field(field -> field.name("f" + index).type(GraphQLString)));
        GraphQLSchema schema = GraphQLSchema.newSchema().query(root).build();
        GraphQL graphQL = GraphQL.newGraphQL(schema).build();
        Map<String, Object> data = Map.of("f0", "first", "f99999", "last");

        ExecutionResult result = graphQL.execute(input -> input.query(DOCUMENTS.text("large-schemas-reuse-one-default-property-fetcher-for-all-fields-query")).root(data));

        assertSuccessfulData(result, data);
        var registry = schema.getCodeRegistry();
        assertThat(schema.getQueryType().getFieldDefinitions()).hasSize(fieldCount).allSatisfy(field ->
                assertThat(registry.getDataFetcher(FieldCoordinates.coordinates("Query", field.getName()), field))
                        .isSameAs(SingletonPropertyDataFetcher.singleton()));
    }

    private static GraphQL graphQL() {
        return ContractSchema.graphQLBuilder(DOCUMENTS.text("graph-ql-schema"), RuntimeWiring.newRuntimeWiring().build()).build();
    }

    private static ExecutionInput request(ParserOptions options) {
        return ExecutionInput.newExecutionInput(QUERY).root(DATA)
                .graphQLContext(context -> context.put(ParserOptions.class, options)).build();
    }

    private static GraphQL chainingGraphQL() {
        return ContractSchema.graphQLBuilder(DOCUMENTS.text("chaining-graph-ql-schema"), RuntimeWiring.newRuntimeWiring()
                .type("Query", type -> type.dataFetcher("chaining", environment ->
                        GraphQL.unusualConfiguration(environment.getGraphQlContext()).dataloaderConfig().isDataLoaderChainingEnabled()))
                .build()).build();
    }
}
