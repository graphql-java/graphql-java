package graphql

import graphql.execution.ExecutionId
import graphql.execution.instrumentation.ExecuteObjectInstrumentationContext
import graphql.execution.instrumentation.ExecutionStrategyInstrumentationContext
import graphql.execution.instrumentation.FieldFetchingInstrumentationContext
import graphql.execution.instrumentation.Instrumentation
import graphql.execution.instrumentation.InstrumentationContext
import graphql.execution.instrumentation.InstrumentationState
import graphql.execution.instrumentation.SimpleInstrumentationContext
import graphql.execution.instrumentation.SimplePerformantInstrumentation
import graphql.execution.instrumentation.parameters.InstrumentationExecuteOperationParameters
import graphql.execution.instrumentation.parameters.InstrumentationExecutionStrategyParameters
import graphql.execution.instrumentation.parameters.InstrumentationFieldCompleteParameters
import graphql.execution.instrumentation.parameters.InstrumentationFieldFetchParameters
import graphql.execution.instrumentation.parameters.InstrumentationFieldParameters
import graphql.execution.preparsed.persisted.PersistedQuerySupport
import graphql.schema.DataFetcher
import graphql.schema.DataFetchingEnvironment
import org.dataloader.DataLoaderRegistry
import spock.lang.Specification

import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

import static org.awaitility.Awaitility.*

class ExecutionInputTest extends Specification {

    def query = "query { hello }"
    def registry = new DataLoaderRegistry()
    def root = "root"
    def variables = [key: "value"]

    def "build works"() {
        when:
        def executionInput = ExecutionInput.newExecutionInput().query(query)
                .dataLoaderRegistry(registry)
                .variables(variables)
                .root(root)
                .graphQLContext({ it.of(["a": "b"]) })
                .locale(Locale.GERMAN)
                .extensions([some: "map"])
                .build()
        then:
        executionInput.graphQLContext.get("a") == "b"
        executionInput.root == root
        executionInput.variables == variables
        executionInput.rawVariables.toMap() == variables
        executionInput.dataLoaderRegistry == registry
        executionInput.query == query
        executionInput.locale == Locale.GERMAN
        executionInput.extensions == [some: "map"]
        executionInput.toString() != null
    }

    def "single-map variable accessors accept empty and singleton lists"() {
        given:
        def input = ExecutionInput.newExecutionInput(query).variables(variableMaps).build()

        expect:
        input.getRawVariables().toMap() == expected
        input.getVariables() == expected

        where:
        variableMaps   | expected
        []             | [:]
        [[:]]          | [:]
        [[id: 1]]      | [id: 1]
        [[id: null]]   | [id: null]
    }

    def "single-map variable accessors reject multiple maps"() {
        given:
        def input = ExecutionInput.newExecutionInput(query).variables(variableMaps).build()

        when:
        input.getRawVariables()

        then:
        def rawVariablesError = thrown(AssertException)
        rawVariablesError.message.contains('requires at most one variable map')

        when:
        input.getVariables()

        then:
        def variablesError = thrown(AssertException)
        variablesError.message.contains('getVariablesList()')
        input.getVariablesList() == variableMaps

        where:
        variableMaps << [[[:], [:]], [[id: 1], [id: 2]], [[id: 1], [id: 2], [id: 3]]]
    }

    def "build without locale"() {
        when:
        def executionInput = ExecutionInput.newExecutionInput().query(query)
                .dataLoaderRegistry(registry)
                .variables(variables)
                .root(root)
                .graphQLContext({ it.of(["a": "b"]) })
                .locale(null)
                .extensions([some: "map"])
                .build()
        then:
        executionInput.locale == Locale.getDefault()
    }

    def "map context build works"() {
        when:
        def executionInput = ExecutionInput.newExecutionInput().query(query)
                .graphQLContext([a: "b"])
                .build()
        then:
        executionInput.graphQLContext.get("a") == "b"
    }

    def "legacy context is defaulted"() {
        // Retaining deprecated method tests for coverage
        when:
        def executionInput = ExecutionInput.newExecutionInput().query(query)
                .build()
        then:
        executionInput.context instanceof GraphQLContext // Retain deprecated for test coverage
        executionInput.getGraphQLContext() == executionInput.getContext() // Retain deprecated for test coverage
    }

    def "graphql context is defaulted"() {
        when:
        def executionInput = ExecutionInput.newExecutionInput().query(query)
                .build()
        then:
        executionInput.graphQLContext instanceof GraphQLContext
    }

    def "locale defaults to JVM default"() {
        when:
        def executionInput = ExecutionInput.newExecutionInput().query(query)
                .build()
        then:
        executionInput.getLocale() == Locale.getDefault()
    }

    def "transform works and copies values"() {
        when:
        def executionInputOld = ExecutionInput.newExecutionInput().query(query)
                .dataLoaderRegistry(registry)
                .variables(variables)
                .extensions([some: "map"])
                .root(root)
                .graphQLContext({ it.of(["a": "b"]) })
                .locale(Locale.GERMAN)
                .build()
        def graphQLContext = executionInputOld.getGraphQLContext()
        def executionInput = executionInputOld.transform({ bldg -> bldg.query("new query") })

        then:
        executionInput.graphQLContext == graphQLContext
        executionInput.root == root
        executionInput.variables == variables
        executionInput.dataLoaderRegistry == registry
        executionInput.locale == Locale.GERMAN
        executionInput.extensions == [some: "map"]
        executionInput.query == "new query"
    }

    def "transform works and sets variables"() {
        when:
        def executionInputOld = ExecutionInput.newExecutionInput().query(query)
                .dataLoaderRegistry(registry)
                .extensions([some: "map"])
                .root(root)
                .graphQLContext({ it.of(["a": "b"]) })
                .locale(Locale.GERMAN)
                .build()
        def graphQLContext = executionInputOld.getGraphQLContext()
        def executionInput = executionInputOld.transform({ bldg ->
            bldg
                    .query("new query")
                    .variables(variables)
        })

        then:
        executionInput.graphQLContext == graphQLContext
        executionInput.root == root
        executionInput.rawVariables.toMap() == variables
        executionInput.dataLoaderRegistry == registry
        executionInput.locale == Locale.GERMAN
        executionInput.extensions == [some: "map"]
        executionInput.query == "new query"
    }

    def "defaults query into builder as expected"() {
        when:
        def executionInput = ExecutionInput.newExecutionInput("{ q }")
                .locale(Locale.ENGLISH)
                .build()
        then:
        executionInput.query == "{ q }"
        executionInput.locale == Locale.ENGLISH
        executionInput.dataLoaderRegistry != null
        executionInput.variables == [:]
    }

    def "integration test so that values make it right into the data fetchers"() {

        def sdl = '''
            type Query {
                fetch : String
            }
        '''
        DataFetcher df = { DataFetchingEnvironment env ->
            return [
                    "locale"        : env.getLocale().getDisplayName(Locale.ENGLISH),
                    "executionId"   : env.getExecutionId().toString(),
                    "graphqlContext": env.getGraphQlContext().get("a")

            ]
        }
        def schema = TestUtil.schema(sdl, ["Query": ["fetch": df]])
        def graphQL = GraphQL.newGraphQL(schema).build()

        when:
        ExecutionInput executionInput = ExecutionInput.newExecutionInput()
                .query("{ fetch }")
                .locale(Locale.GERMAN)
                .executionId(ExecutionId.from("ID123"))
                .build()
        executionInput.getGraphQLContext().putAll([a: "b"])

        def er = graphQL.execute(executionInput)

        then:
        er.errors.isEmpty()
        er.data["fetch"] == "{locale=German, executionId=ID123, graphqlContext=b}"
    }

    def "can cancel the execution"() {
        def sdl = '''
            type Query {
                fetch1 : Inner
                fetch2 : Inner
            }
            
            type Inner {
                f : String
            }
                
        '''

        CountDownLatch fieldLatch = new CountDownLatch(1)

        DataFetcher df1Sec = { DataFetchingEnvironment env ->
            println("Entering DF1")
            return CompletableFuture.supplyAsync {
                println("DF1 async run")
                fieldLatch.await()
                Thread.sleep(1000)
                return [f: "x"]
            }
        }
        DataFetcher df10Sec = { DataFetchingEnvironment env ->
            println("Entering DF10")
            return CompletableFuture.supplyAsync {
                println("DF10 async run")
                fieldLatch.await()
                Thread.sleep(10000)
                return "x"
            }
        }

        def fetcherMap = ["Query": ["fetch1": df1Sec, "fetch2": df1Sec],
                          "Inner": ["f": df10Sec]
        ]
        def schema = TestUtil.schema(sdl, fetcherMap)
        def graphQL = GraphQL.newGraphQL(schema).build()

        when:
        ExecutionInput executionInput = ExecutionInput.newExecutionInput()
                .query("query q { fetch1 { f }  fetch2 { f } }")
                .build()

        def cf = graphQL.executeAsync(executionInput)

        Thread.sleep(250) // let it get into the field fetching say

        // lets cancel it
        println("cancelling")
        executionInput.cancel()

        // let the DFs run
        println("make the fields run")
        fieldLatch.countDown()

        println("and await for the overall CF to complete")
        await().atMost(Duration.ofSeconds(60)).until({ -> cf.isDone() })

        def er = cf.join()

        then:
        !er.errors.isEmpty()
        er.errors[0]["message"] == "Execution has been asked to be cancelled"
    }

    def "can cancel request at random times (#testName)"() {
        def sdl = '''
            type Query {
                fetch1 : Inner
                fetch2 : Inner
            }
            
            type Inner {
                inner : Inner
                f : String
            }
                
        '''

        when:

        CountDownLatch fetcherLatch = new CountDownLatch(1)

        DataFetcher df = { DataFetchingEnvironment env ->
            return CompletableFuture.supplyAsync {
                fetcherLatch.countDown()
                def delay = plusOrMinus(dfDelay)
                println("DF ${env.getExecutionStepInfo().getPath()} sleeping for $delay")
                Thread.sleep(delay)
                return [inner: [f: "x"], f: "x"]
            }
        }

        def fetcherMap = ["Query": ["fetch1": df, "fetch2": df],
                          "Inner": ["inner": df]
        ]
        def schema = TestUtil.schema(sdl, fetcherMap)
        def graphQL = GraphQL.newGraphQL(schema).build()

        ExecutionInput executionInput = ExecutionInput.newExecutionInput()
                .query("query q { fetch1 { inner { inner { inner { f }}}} fetch2 { inner { inner { inner { f }}}} }")
                .build()

        def cf = graphQL.executeAsync(executionInput)

        // wait for at least one fetcher to run
        fetcherLatch.await()

        // using a random number MAY make this test flaky - but so be it.  We want ot make sure that
        // if we cancel then we dont lock up.  We have deterministic tests for that so lets hav
        // some random ones
        //
        def randomCancel = plusOrMinus(dfDelay)
        Thread.sleep(randomCancel)

        // now make it cancel
        println("Cancelling after $randomCancel")
        executionInput.cancel()

        await().atMost(Duration.ofSeconds(10)).until({ -> cf.isDone() })

        def er = cf.join()

        then:
        !er.errors.isEmpty()
        er.errors[0]["message"] == "Execution has been asked to be cancelled"

        where:
        testName  | dfDelay
        "50 ms"   | plusOrMinus(50)
        "100 ms"  | plusOrMinus(100)
        "200 ms"  | plusOrMinus(200)
        "500 ms"  | plusOrMinus(500)
        "1000 ms" | plusOrMinus(1000)
    }

    def "uses persisted query marker when query is null"() {
        when:
        ExecutionInput.newExecutionInput().query(null).build()
        then:
        thrown(AssertException)
    }

    def "uses persisted query marker when query is null and extensions contains persistedQuery"() {
        when:
        def executionInput = ExecutionInput.newExecutionInput()
                .extensions([persistedQuery: "any"])
                .query(null)
                .build()
        then:
        executionInput.query == PersistedQuerySupport.PERSISTED_QUERY_MARKER
    }

    def "uses persisted query marker when query is empty and extensions contains persistedQuery"() {
        when:
        def executionInput = ExecutionInput.newExecutionInput()
                .extensions([persistedQuery: "any"])
                .query("")
                .build()
        then:
        executionInput.query == PersistedQuerySupport.PERSISTED_QUERY_MARKER
    }

    def "can cancel at specific places"() {
        def sdl = '''
            type Query {
                fetch1 : Inner
                fetch2 : Inner
            }
            
            type Inner {
                inner : Inner
                f : String
            }
                
        '''

        when:

        DataFetcher df = { DataFetchingEnvironment env ->
            return CompletableFuture.supplyAsync {
                return [inner: [f: "x"], f: "x"]
            }
        }

        def fetcherMap = ["Query": ["fetch1": df, "fetch2": df],
                          "Inner": ["inner": df]
        ]


        def queryText = "query q { fetch1 { inner { inner { inner { f }}}} fetch2 { inner { inner { inner { f }}}} }"
        ExecutionInput executionInput = ExecutionInput.newExecutionInput()
                .query(queryText)
                .build()

        Instrumentation instrumentation = new Instrumentation() {
            @Override
            ExecutionStrategyInstrumentationContext beginExecutionStrategy(InstrumentationExecutionStrategyParameters parameters, InstrumentationState state) {
                executionInput.cancel()
                return null
            }
        }
        def schema = TestUtil.schema(sdl, fetcherMap)
        def graphQL = GraphQL.newGraphQL(schema).instrumentation(instrumentation).build()


        def er = awaitAsync(graphQL, executionInput)

        then:
        !er.errors.isEmpty()
        er.errors[0]["message"] == "Execution has been asked to be cancelled"

        when:
        executionInput = ExecutionInput.newExecutionInput()
                .query(queryText)
                .build()

        instrumentation = new Instrumentation() {
            @Override
            InstrumentationContext<Object> beginFieldExecution(InstrumentationFieldParameters parameters, InstrumentationState state) {
                executionInput.cancel()
                return null
            }
        }
        schema = TestUtil.schema(sdl, fetcherMap)
        graphQL = GraphQL.newGraphQL(schema).instrumentation(instrumentation).build()

        er = awaitAsync(graphQL, executionInput)

        then:
        !er.errors.isEmpty()
        er.errors[0]["message"] == "Execution has been asked to be cancelled"

        when:
        executionInput = ExecutionInput.newExecutionInput()
                .query(queryText)
                .build()

        instrumentation = new Instrumentation() {

            @Override
            InstrumentationContext<Object> beginFieldCompletion(InstrumentationFieldCompleteParameters parameters, InstrumentationState state) {
                executionInput.cancel()
                return null
            }
        }
        schema = TestUtil.schema(sdl, fetcherMap)
        graphQL = GraphQL.newGraphQL(schema).instrumentation(instrumentation).build()

        er = awaitAsync(graphQL, executionInput)

        then:
        !er.errors.isEmpty()
        er.errors[0]["message"] == "Execution has been asked to be cancelled"

    }

    def "capturePartialResultsOnCancel configuration is accessible via unusualConfiguration"() {
        // Smoke test: verify the configuration API works correctly

        def sdl = '''
            type Query {
                field1 : String
                field2 : String
            }
        '''

        DataFetcher df = { DataFetchingEnvironment env -> "value" }

        def fetcherMap = ["Query": ["field1": df, "field2": df]]
        def schema = TestUtil.schema(sdl, fetcherMap)
        def graphQL = GraphQL.newGraphQL(schema).build()

        when: "capturePartialResultsOnCancel is enabled and execution completes normally"
        ExecutionInput executionInput = ExecutionInput.newExecutionInput()
                .query("{ field1 field2 }")
                .graphQLContext({ c ->
                    GraphQL.unusualConfiguration(c).cancellation().capturePartialResultsOnCancel(true)
                })
                .build()

        def er = graphQL.execute(executionInput)

        then: "normal results are returned unchanged"
        er.errors.isEmpty()
        er.data == [field1: "value", field2: "value"]

        when: "capturePartialResultsOnCancel is enabled but cancel is called before execution"
        ExecutionInput cancelledInput = ExecutionInput.newExecutionInput()
                .query("{ field1 field2 }")
                .graphQLContext({ c ->
                    GraphQL.unusualConfiguration(c).cancellation().capturePartialResultsOnCancel(true)
                })
                .build()
        cancelledInput.cancel()

        er = graphQL.execute(cancelledInput)

        then: "cancel error is returned"
        !er.errors.isEmpty()
        er.errors.any { it["message"].contains("Execution has been asked to be cancelled") }
    }

    def "capturePartialResultsOnCancel returns fast field value when slow field is cancelled"() {
        // The partial-results harvest happens at the fieldValuesFutures.await(graphQLContext) level.
        // FieldValueInfo.getFieldValueObject() for async object fields is a CompletableFuture<Map>.
        // When the slow object's CF hasn't completed yet and cancel fires, await(graphQLContext)
        // harvests the already-done fast CF and returns partial data.
        def sdl = '''
            type Query {
                fast : Inner
                slow : Inner
            }
            type Inner {
                value : String
            }
        '''

        CountDownLatch slowStarted = new CountDownLatch(1)
        CountDownLatch slowRelease = new CountDownLatch(1)

        DataFetcher fastInnerDf = { DataFetchingEnvironment env ->
            return CompletableFuture.completedFuture([value: "fast-value"])
        }

        DataFetcher slowInnerDf = { DataFetchingEnvironment env ->
            return CompletableFuture.supplyAsync {
                slowStarted.countDown()
                slowRelease.await()
                return [value: "slow-value"]
            }
        }

        DataFetcher innerValueDf = { DataFetchingEnvironment env ->
            return env.source["value"]
        }

        def fetcherMap = [
                "Query": ["fast": fastInnerDf, "slow": slowInnerDf],
                "Inner": ["value": innerValueDf]
        ]
        def schema = TestUtil.schema(sdl, fetcherMap)
        def graphQL = GraphQL.newGraphQL(schema).build()

        when:
        ExecutionInput executionInput = ExecutionInput.newExecutionInput()
                .query("{ fast { value } slow { value } }")
                .graphQLContext({ c ->
                    GraphQL.unusualConfiguration(c).cancellation().capturePartialResultsOnCancel(true)
                })
                .build()

        def cf = graphQL.executeAsync(executionInput)

        // wait for slow DF to have started; by this point fast has already completed
        slowStarted.await()

        // cancel while slow is still blocked; fast's fieldValue CF is already done
        executionInput.cancel()

        // unblock slow so it doesn't hang forever
        slowRelease.countDown()

        await().atMost(Duration.ofSeconds(10)).until({ -> cf.isDone() })
        def er = cf.join()

        then:
        !cf.isCompletedExceptionally()
        !er.errors.isEmpty()
        er.errors.any { it["message"].contains("Execution has been asked to be cancelled") }
        // fast field completed before cancel — its data should be present
        er.data != null
        er.data["fast"] != null
        er.data["fast"]["value"] == "fast-value"
        // slow field was cancelled — should be null
        er.data["slow"] == null
    }

    def "capturePartialResultsOnCancel completes when a field fails with the cancellation just before the partial-results harvest"() {
        // A fetch that has passed its cancellation check, but whose field is completed after cancel() marks the
        // execution cancelled, fails that field with an AbortExecutionException from executeObject. If that happens
        // before cancel() runs the object's partial-results harvest, the harvest finds the failed field. It must
        // treat it as cancelled rather than let the exception escape and leave the result incomplete forever.
        //
        // The latches put the fetch thread in that window. The fetch thread stops in the fetch instrumentation's
        // onCompleted, which runs after the cancellation check. This thread then calls cancel(). Its first
        // cancellation dependent releases the fetch thread and waits for the field to fail. CompletableFuture runs
        // that dependent before the engine's harvest because it was registered after it. The pending field keeps
        // the fields' allOf from completing, so only the harvest can complete the result.
        def lateFetched = new CountDownLatch(1)
        def cancelled = new CountDownLatch(1)
        def lateCompleted = new CountDownLatch(1)

        def instrumentation = new SimplePerformantInstrumentation() {
            @Override
            FieldFetchingInstrumentationContext beginFieldFetching(InstrumentationFieldFetchParameters parameters, InstrumentationState state) {
                if (parameters.getField().getName() != "late") {
                    return null
                }
                return new FieldFetchingInstrumentationContext() {
                    @Override
                    void onDispatched() {
                    }

                    @Override
                    void onCompleted(Object result, Throwable t) {
                        lateFetched.countDown()
                        cancelled.await(10, TimeUnit.SECONDS)
                    }
                }
            }
        }

        def sdl = '''
            type Query {
                fast : String
                late : Inner
                pending : String
            }
            type Inner {
                value : String
            }
        '''

        def lateResult = new CompletableFuture<Map>()
        def pendingResult = new CompletableFuture<String>()
        def fetcherMap = [
                "Query": [
                        "fast"   : { env -> "fast-value" } as DataFetcher,
                        "late"   : { env -> lateResult } as DataFetcher,
                        "pending": { env -> pendingResult } as DataFetcher,
                ],
                "Inner": ["value": { env -> env.source["value"] } as DataFetcher]
        ]
        def graphQL = GraphQL.newGraphQL(TestUtil.schema(sdl, fetcherMap)).instrumentation(instrumentation).build()

        when:
        ExecutionInput executionInput = ExecutionInput.newExecutionInput()
                .query("{ fast late { value } pending }")
                .graphQLContext({ c ->
                    GraphQL.unusualConfiguration(c).cancellation().capturePartialResultsOnCancel(true)
                })
                .build()

        def cf = graphQL.executeAsync(executionInput)
        def fetchThread = Thread.start {
            lateResult.complete([value: "late-value"])
            lateCompleted.countDown()
        }
        lateFetched.await(10, TimeUnit.SECONDS)
        executionInput.getCancellationFuture().thenRun({
            cancelled.countDown()
            lateCompleted.await(10, TimeUnit.SECONDS)
        })
        executionInput.cancel()
        fetchThread.join()

        await().atMost(Duration.ofSeconds(10)).until({ -> cf.isDone() })
        def er = cf.join()

        then:
        !cf.isCompletedExceptionally()
        er.errors.any { it["message"].contains("Execution has been asked to be cancelled") }
        er.data == [fast: "fast-value", late: null, pending: null]
    }

    def "without capturePartialResultsOnCancel only the cancel error is returned"() {
        def sdl = '''
            type Query {
                fast : String
                slow : String
            }
        '''

        CountDownLatch fastDone = new CountDownLatch(1)
        CountDownLatch slowLatch = new CountDownLatch(1)

        DataFetcher fastDf = { DataFetchingEnvironment env ->
            return CompletableFuture.supplyAsync {
                fastDone.countDown()
                return "fast-value"
            }
        }

        DataFetcher slowDf = { DataFetchingEnvironment env ->
            return CompletableFuture.supplyAsync {
                slowLatch.await()
                return "slow-value"
            }
        }

        def fetcherMap = ["Query": ["fast": fastDf, "slow": slowDf]]
        def schema = TestUtil.schema(sdl, fetcherMap)
        def graphQL = GraphQL.newGraphQL(schema).build()

        when:
        ExecutionInput executionInput = ExecutionInput.newExecutionInput()
                .query("{ fast slow }")
                .build()

        def cf = graphQL.executeAsync(executionInput)

        fastDone.await()
        executionInput.cancel()
        slowLatch.countDown()

        await().atMost(Duration.ofSeconds(10)).until({ -> cf.isDone() })
        def er = cf.join()

        then:
        !cf.isCompletedExceptionally()
        !er.errors.isEmpty()
        er.errors[0]["message"] == "Execution has been asked to be cancelled"
        // no partial data - old behaviour
        er.data == null
    }

    def "capturePartialResultsOnCancel returns partial data when nested object sub-field is cancelled"() {
        // This exercises the buildFieldValueMap lambda inside ExecutionStrategy.executeObject()
        // for a nested object type. The parent DF returns a map synchronously so the nested
        // object's executeObject starts immediately. Inside the nested executeObject, 'fast'
        // completes while 'slow' blocks. Cancellation fires at the await(cancelCF) inside
        // executeObject for the nested Parent type, triggering the partial-results branch in
        // buildFieldValueMap.
        def sdl = '''
            type Query {
                parent : Parent
            }
            type Parent {
                fast : String
                slow : String
            }
        '''

        CountDownLatch slowStarted = new CountDownLatch(1)
        CompletableFuture<String> slowResult = new CompletableFuture<>()

        DataFetcher parentDf = { DataFetchingEnvironment env -> [:] }
        DataFetcher fastDf = { DataFetchingEnvironment env -> "fast-value" }
        DataFetcher slowDf = { DataFetchingEnvironment env ->
            slowStarted.countDown()
            return slowResult
        }

        def fetcherMap = [
                "Query" : ["parent": parentDf],
                "Parent": ["fast": fastDf, "slow": slowDf]
        ]
        def schema = TestUtil.schema(sdl, fetcherMap)
        def graphQL = GraphQL.newGraphQL(schema).build()

        when:
        ExecutionInput executionInput = ExecutionInput.newExecutionInput()
                .query("{ parent { fast slow } }")
                .graphQLContext({ c ->
                    GraphQL.unusualConfiguration(c).cancellation().capturePartialResultsOnCancel(true)
                })
                .build()

        def cf = graphQL.executeAsync(executionInput)

        // wait for the slow DF to have been invoked — fast is already done synchronously
        slowStarted.await()
        // cancel while slow's CF is still pending; this completes the cancellation future
        // which races against the pending slowResult inside await(cancelCF)
        executionInput.cancel()

        await().atMost(Duration.ofSeconds(10)).until({ -> cf.isDone() })
        def er = cf.join()

        then:
        !cf.isCompletedExceptionally()
        !er.errors.isEmpty()
        er.errors.any { it["message"] == "Execution has been asked to be cancelled" }
        // The nested object's already-completed sub-field ('fast') is captured as partial data,
        // and the top-level value harvest waits for that cancellation-aware nested CF to settle
        // rather than discarding it as null. The still-pending 'slow' sub-field becomes null.
        er.data != null
        er.data["parent"] != null
        er.data["parent"]["fast"] == "fast-value"
        er.data["parent"]["slow"] == null

        cleanup:
        // release slow so any background threads can finish
        slowResult.complete("slow-value")
    }

    def "capturePartialResultsOnCancel returns partial data when a list element sub-field is cancelled"() {
        // A list of objects where one element has a fast sub-field (completed) and one element has a
        // slow sub-field (still pending on cancel). Without racing cancellation while awaiting the list
        // element values, one slow element would block the whole list and produce no partial data.
        // We expect the completed element to be captured and the pending one's field to be null.
        def sdl = '''
            type Query {
                items : [Item]
            }
            type Item {
                fast : String
                slow : String
            }
        '''

        // we depend on three sub-fields completing before we cancel: item0.fast, item0.slow, item1.fast
        CountDownLatch shouldCompleteDone = new CountDownLatch(3)
        CompletableFuture<String> slowResult = new CompletableFuture<>()

        DataFetcher itemsDf = { DataFetchingEnvironment env -> [[id: "0"], [id: "1"]] }
        DataFetcher fastDf = { DataFetchingEnvironment env ->
            return CompletableFuture.completedFuture("fast-value")
                    .whenComplete { r, t -> shouldCompleteDone.countDown() }
        }
        // element 0's slow completes immediately; element 1's slow stays pending until after cancel
        DataFetcher slowDf = { DataFetchingEnvironment env ->
            def id = (env.getSource() as Map)["id"]
            return id == "0"
                    ? CompletableFuture.completedFuture("slow-value-0").whenComplete { r, t -> shouldCompleteDone.countDown() }
                    : slowResult
        }

        def fetcherMap = [
                "Query": ["items": itemsDf],
                "Item" : ["fast": fastDf, "slow": slowDf]
        ]
        def schema = TestUtil.schema(sdl, fetcherMap)
        def graphQL = GraphQL.newGraphQL(schema).build()

        when:
        ExecutionInput executionInput = ExecutionInput.newExecutionInput()
                .query("{ items { fast slow } }")
                .graphQLContext({ c ->
                    GraphQL.unusualConfiguration(c).cancellation().capturePartialResultsOnCancel(true)
                })
                .build()

        def cf = graphQL.executeAsync(executionInput)

        // all the sub-fields we assert on are done; cancel while element 1's slow is still pending
        shouldCompleteDone.await()
        executionInput.cancel()

        await().atMost(Duration.ofSeconds(10)).until({ -> cf.isDone() })
        def er = cf.join()

        then:
        !cf.isCompletedExceptionally()
        !er.errors.isEmpty()
        er.errors.any { it["message"] == "Execution has been asked to be cancelled" }
        er.data != null
        er.data["items"] != null
        er.data["items"].size() == 2
        // both elements' fast sub-field completed
        er.data["items"][0]["fast"] == "fast-value"
        er.data["items"][1]["fast"] == "fast-value"
        // element 0's slow completed, element 1's slow was still pending -> null
        er.data["items"][0]["slow"] == "slow-value-0"
        er.data["items"][1]["slow"] == null

        cleanup:
        slowResult.complete("slow-value-1")
    }

    def "execute operation instrumentation completes when cancelled before the operation starts (capturePartialResults: #capturePartialResults)"() {
        // An instrumentation that arms a deadline in beginExecuteOperation relies on that context completing.
        // A cancel that lands before the root object executes makes the strategy throw synchronously.
        def sdl = '''
            type Query {
                field1 : String
            }
        '''
        DataFetcher df = { DataFetchingEnvironment env -> "value" }
        def schema = TestUtil.schema(sdl, ["Query": ["field1": df]])

        CompletableFuture<ExecutionResult> operationCompleted = new CompletableFuture<>()
        def instrumentation = new SimplePerformantInstrumentation() {
            @Override
            InstrumentationContext<ExecutionResult> beginExecuteOperation(InstrumentationExecuteOperationParameters parameters, InstrumentationState state) {
                parameters.getExecutionContext().getExecutionInput().cancel()
                return SimpleInstrumentationContext.whenCompleted({ result, throwable -> operationCompleted.complete(result) })
            }
        }
        def graphQL = GraphQL.newGraphQL(schema).instrumentation(instrumentation).build()

        ExecutionInput executionInput = ExecutionInput.newExecutionInput()
                .query("{ field1 }")
                .graphQLContext({ c ->
                    GraphQL.unusualConfiguration(c).cancellation().capturePartialResultsOnCancel(capturePartialResults)
                })
                .build()

        when:
        def er = graphQL.execute(executionInput)

        then:
        er.errors.any { it["message"].contains("Execution has been asked to be cancelled") }
        operationCompleted.isDone()

        where:
        capturePartialResults << [true, false]
    }

    def "without capturePartialResultsOnCancel a late cancel discards even fully gathered nested data"() {
        given:
        def sdl = '''
            type Query {
                outer : Inner
            }
            type Inner {
                value : String
            }
        '''
        def valueResult = new CompletableFuture<String>()
        DataFetcher outerDf = { DataFetchingEnvironment env -> [:] }
        DataFetcher valueDf = { DataFetchingEnvironment env -> valueResult }
        def schema = TestUtil.schema(sdl, ["Query": ["outer": outerDf], "Inner": ["value": valueDf]])
        def executionInput = ExecutionInput.newExecutionInput("{ outer { value } }").build()

        // Cancel after the nested values have been gathered, before the object result is assembled.
        def objectInstrumentation = Stub(ExecuteObjectInstrumentationContext) {
            onFieldValuesInfo(_) >> { executionInput.cancel() }
        }
        def instrumentation = Spy(SimplePerformantInstrumentation) {
            beginExecuteObject(_, _) >> objectInstrumentation
        }
        def graphQL = GraphQL.newGraphQL(schema).instrumentation(instrumentation).build()

        when:
        def cf = graphQL.executeAsync(executionInput)
        valueResult.complete("value")
        await().atMost(Duration.ofSeconds(10)).until({ -> cf.isDone() })
        def er = cf.join()

        then:
        !cf.isCompletedExceptionally()
        !er.errors.isEmpty()
        er.errors[0]["message"] == "Execution has been asked to be cancelled"
        er.data == null
    }

    private static ExecutionResult awaitAsync(GraphQL graphQL, ExecutionInput executionInput) {
        def cf = graphQL.executeAsync(executionInput)
        await().atMost(Duration.ofSeconds(10)).until({ -> cf.isDone() })
        return cf.join()
    }

    private static int plusOrMinus(int integer) {
        int half = (int) (integer / 2)
        def intVal = TestUtil.rand((integer - half), (integer + half))
        return intVal
    }
}
