package graphql.execution.incremental

import graphql.ExecutionInput
import graphql.GraphQL
import graphql.incremental.DelayedIncrementalPartialResult
import graphql.incremental.IncrementalExecutionResult
import graphql.execution.pubsub.CapturingSubscriber
import graphql.schema.DataFetcher
import graphql.schema.GraphQLSchema
import graphql.schema.idl.RuntimeWiring
import graphql.schema.idl.SchemaGenerator
import graphql.schema.idl.SchemaParser
import org.awaitility.Awaitility
import org.dataloader.BatchLoader
import org.dataloader.DataLoaderFactory
import org.dataloader.DataLoaderRegistry
import org.reactivestreams.Publisher
import spock.lang.Specification

import java.time.Duration
import java.util.concurrent.CompletableFuture

import static graphql.ExperimentalApi.ENABLE_INCREMENTAL_SUPPORT
import static graphql.schema.idl.RuntimeWiring.newRuntimeWiring

class RepeatedDeferredFieldTest extends Specification {

    private static GraphQL buildGraphQL() {
        def sdl = "type Query { b: B }  type B { c: String }"

        DataFetcher bFetcher = { env ->
            CompletableFuture.supplyAsync {
                Thread.sleep(50)
                return [marker: "B"]
            }
        }
        // c loads through a DataLoader
        DataFetcher cFetcher = { env -> env.getDataLoader("cLoader").load("c-key") }

        RuntimeWiring wiring = newRuntimeWiring()
                .type("Query", { it.dataFetcher("b", bFetcher) })
                .type("B", { it.dataFetcher("c", cFetcher) })
                .build()

        GraphQLSchema schema = new SchemaGenerator()
                .makeExecutableSchema(new SchemaParser().parse(sdl), wiring)
        return GraphQL.newGraphQL(schema).build()
    }

    private static DataLoaderRegistry buildRegistry() {
        BatchLoader<String, String> cBatch = { keys -> CompletableFuture.completedFuture(keys.collect { "c-value" }) }
        def registry = new DataLoaderRegistry()
        registry.register("cLoader", DataLoaderFactory.newDataLoader(cBatch))
        return registry
    }

    def "a @defer fragment that selects the same DataLoader-backed field twice still completes"() {
        given:
        def graphQL = buildGraphQL()
        def query = '{ ... @defer(label: "first") { b { c } b { c } } }'

        when:
        def ei = ExecutionInput.newExecutionInput()
                .query(query)
                .dataLoaderRegistry(buildRegistry())
                .graphQLContext([(ENABLE_INCREMENTAL_SUPPORT): true])
                .build()
        IncrementalExecutionResult result = graphQL.execute(ei)

        Publisher<DelayedIncrementalPartialResult> stream = result.incrementalItemPublisher
        def subscriber = new CapturingSubscriber<DelayedIncrementalPartialResult>()
        stream.subscribe(subscriber)

        // On the buggy code the deferred fragment never completes, so the stream never finishes.
        Awaitility.await().atMost(Duration.ofSeconds(10)).untilTrue(subscriber.isDone())

        then:
        subscriber.throwable == null
        def events = subscriber.events.collect { it.toSpecification() }
        // exactly one incremental payload for the "first" label, carrying b.c
        events.size() == 1
        events[0].incremental[0].label == "first"
        events[0].incremental[0].data == [b: [c: "c-value"]]
        events[0].hasNext == false
    }
}
