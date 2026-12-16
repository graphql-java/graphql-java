package graphql.execution

import graphql.ExecutionInput
import graphql.ExperimentalApi
import graphql.GraphQL
import graphql.GraphQLUnusualConfiguration
import graphql.Scalars
import graphql.TestUtil
import graphql.execution.conditional.ConditionalNodeDecision
import graphql.execution.instrumentation.ChainedInstrumentation
import graphql.execution.instrumentation.ExecuteObjectInstrumentationContext
import graphql.execution.instrumentation.FieldFetchingInstrumentationContext
import graphql.execution.instrumentation.Instrumentation
import graphql.execution.instrumentation.InstrumentationContext
import graphql.execution.instrumentation.InstrumentationState
import graphql.execution.instrumentation.SimplePerformantInstrumentation
import graphql.execution.instrumentation.parameters.InstrumentationExecuteOperationParameters
import graphql.execution.instrumentation.parameters.InstrumentationExecutionStrategyParameters
import graphql.execution.instrumentation.parameters.InstrumentationFieldFetchParameters
import graphql.execution.instrumentation.parameters.InstrumentationFieldParameters
import graphql.execution.instrumentation.tracing.TracingInstrumentation
import graphql.execution.preparsed.PreparsedDocumentEntry
import graphql.execution.preparsed.PreparsedDocumentProvider
import graphql.execution.values.InputInterceptor
import graphql.incremental.IncrementalExecutionResult
import graphql.language.Document
import graphql.language.Field
import graphql.language.OperationDefinition
import graphql.language.SelectionSet
import graphql.schema.DataFetcher
import graphql.schema.DataFetchingEnvironment
import graphql.schema.GraphQLArgument
import graphql.schema.GraphQLCodeRegistry
import graphql.schema.GraphQLObjectType
import graphql.schema.GraphQLSchema
import graphql.schema.idl.RuntimeWiring
import spock.lang.Specification

import java.lang.ref.WeakReference
import java.util.concurrent.CompletableFuture
import java.util.concurrent.atomic.AtomicReference

import static graphql.schema.FieldCoordinates.coordinates

class PlannedExecutionTest extends Specification {

    static final SDL = '''
        type Query { users(first: Int = 2): [User] later: User! }
        type User { id: ID! friend: User kind: Kind }
        enum Kind { ADMIN GUEST }
    '''

    static class ContextCapture extends SimplePerformantInstrumentation {
        ExecutionContext executionContext

        @Override
        InstrumentationContext<graphql.ExecutionResult> beginExecuteOperation(InstrumentationExecuteOperationParameters parameters, InstrumentationState state) {
            executionContext = parameters.executionContext
            return super.beginExecuteOperation(parameters, state)
        }
    }

    static class FieldObserver extends SimplePerformantInstrumentation {
        @Override
        InstrumentationContext<Object> beginFieldExecution(InstrumentationFieldParameters parameters, InstrumentationState state) {
            return super.beginFieldExecution(parameters, state)
        }
    }

    static class FetchObserver extends SimplePerformantInstrumentation {
        List<String> seen = []

        @Override
        FieldFetchingInstrumentationContext beginFieldFetching(InstrumentationFieldFetchParameters parameters, InstrumentationState state) {
            def path = parameters.executionStepInfo.path.toString()
            seen << "begin $path".toString()
            return new FieldFetchingInstrumentationContext() {
                @Override
                void onDispatched() {
                    seen << "dispatched $path".toString()
                }

                @Override
                void onFetchedValue(Object value) {
                    seen << "fetched $path".toString()
                }

                @Override
                void onExceptionHandled(DataFetcherResult<Object> result) {
                    seen << "handled $path ${result.errors.size()}".toString()
                }

                @Override
                void onCompleted(Object result, Throwable failure) {
                    seen << "completed $path $result ${failure?.message}".toString()
                }
            }
        }

        @Override
        DataFetcher<?> instrumentDataFetcher(DataFetcher<?> dataFetcher, InstrumentationFieldFetchParameters parameters, InstrumentationState state) {
            return parameters.field.name == "kind" ? { env -> "GUEST" } as DataFetcher : dataFetcher
        }
    }

    def schema = TestUtil.schema(SDL, [Query: [
            users: { env -> (0..<env.getArgument("first")).collect { [id: "u$it", kind: "ADMIN", friend: [id: "f$it"]] } } as DataFetcher,
            later: { env -> CompletableFuture.supplyAsync { [id: null] } } as DataFetcher
    ]])

    private PlannedExecution planFor(ExecutionStrategy strategy, Instrumentation other = SimplePerformantInstrumentation.INSTANCE, Map context = [:]) {
        def capture = new ContextCapture()
        GraphQL.newGraphQL(schema)
                .queryExecutionStrategy(strategy)
                .instrumentation(new ChainedInstrumentation([capture, other]))
                .build()
                .execute(ExecutionInput.newExecutionInput("{ users { id } }").graphQLContext(context))
        def executionContext = capture.executionContext
        def fields = executionContext.executionPlan.collectRootFields(executionContext, schema.queryType, executionContext.operationDefinition.selectionSet)
        def parameters = ExecutionStrategyParameters.newParameters()
                .executionStepInfo(ExecutionStepInfo.newExecutionStepInfo().type(schema.queryType).path(ResultPath.rootPath()))
                .fields(fields)
                .nonNullFieldValidator(new NonNullableFieldValidator(executionContext))
                .build()
        return PlannedExecution.of(strategy, executionContext, parameters)
    }

    def "is used only if nobody can notice"() {
        expect:
        planFor(new AsyncExecutionStrategy()) != null
        planFor(new AsyncExecutionStrategy() {}) == null
        planFor(new AsyncExecutionStrategy(), new FieldObserver()) == null
        planFor(new AsyncExecutionStrategy(), new FetchObserver()) != null
        planFor(new AsyncExecutionStrategy(), SimplePerformantInstrumentation.INSTANCE, [(ConditionalNodeDecision.class): { true } as ConditionalNodeDecision]) == null
    }

    def "a null is reported to the validator of the parameters, whatever the context of the strategy is"() {
        given:
        def asked = []
        def contexts = []
        def delegate = new AsyncExecutionStrategy()
        def hasOwnValidator = custom
        def strategy = new ExecutionStrategy() {
            @Override
            CompletableFuture<graphql.ExecutionResult> execute(ExecutionContext context, ExecutionStrategyParameters parameters) {
                def own = context.transform { it.queryStrategy(delegate) }
                contexts.addAll([context, own])
                def validator = new NonNullableFieldValidator(own) {
                    @Override
                    <T> T validate(ExecutionStrategyParameters at, T result) {
                        asked << at.path.toString()
                        return super.validate(at, result)
                    }
                }
                return delegate.execute(own, hasOwnValidator ? parameters.transform { it.nonNullFieldValidator(validator) } : parameters)
            }
        }
        def nulls = TestUtil.schema(SDL, [Query: [users: { env -> [[id: null]] } as DataFetcher]])

        when:
        def result = GraphQL.newGraphQL(nulls).queryExecutionStrategy(strategy).build().execute("{ users { id } }")

        then:
        result.data == [users: [null]]
        contexts.collect { it.errors.size() } == errors
        result.errors.size() == errors[1]
        asked == askedFor

        where:
        custom || errors | askedFor
        false  || [1, 0] | []
        true   || [0, 1] | ["/users", "/users[0]/id"]
    }

    def "a request that is cancelled before an object without fields ends like any other"() {
        given:
        def callbacks = []
        def input = ExecutionInput.newExecutionInput("{ later @skip(if: true) { id } }").build()
        def cancelling = new SimplePerformantInstrumentation() {
            @Override
            InstrumentationContext<graphql.ExecutionResult> beginExecuteOperation(InstrumentationExecuteOperationParameters parameters, InstrumentationState state) {
                input.cancel()
                return new InstrumentationContext<graphql.ExecutionResult>() {
                    @Override
                    void onDispatched() {
                        callbacks << "dispatched"
                    }

                    @Override
                    void onCompleted(graphql.ExecutionResult result, Throwable failure) {
                        callbacks << "completed"
                    }
                }
            }
        }

        when:
        def result = GraphQL.newGraphQL(schema).instrumentation(cancelling).build().execute(input)

        then:
        result.errors*.message == ["Execution has been asked to be cancelled"]
        callbacks == []
    }

    def "sub fields are collected once per type and shared"() {
        when:
        def capture = new ContextCapture()
        def result = GraphQL.newGraphQL(schema).instrumentation(capture).build().execute("{ users(first: 3) { id kind friend { id } } }")
        def plan = capture.executionContext.executionPlan
        def users = plan.collectRootFields(capture.executionContext, schema.queryType, capture.executionContext.operationDefinition.selectionSet).getSubField("users")
        def userType = schema.getObjectType("User")

        then:
        result.errors.isEmpty()
        result.data.users == (0..2).collect { [id: "u$it", kind: "ADMIN", friend: [id: "f$it"]] }
        OwnSelectionSet.planOf(plan.collectSubFields(capture.executionContext, users, userType)).is(OwnSelectionSet.planOf(plan.collectSubFields(capture.executionContext, users, userType)))
    }

    def "fields that an instrumentation replaces are replaced for one object only"() {
        given:
        def replacing = new SimplePerformantInstrumentation() {
            @Override
            ExecuteObjectInstrumentationContext beginExecuteObject(InstrumentationExecutionStrategyParameters parameters, InstrumentationState state) {
                def strategyParameters = parameters.executionStrategyParameters
                if (strategyParameters.path.toString() == "/users[0]") {
                    def kind = MergedField.newMergedField(Field.newField("kind").alias("id").build()).build()
                    strategyParameters.fields.subFields.replaceAll { key, field -> key == "id" ? kind : field }
                    assert strategyParameters.fields.getSubField("id").is(kind)
                    assert strategyParameters.fields.subFieldsList[0].is(kind)
                }
                return null
            }
        }

        when:
        def result = GraphQL.newGraphQL(schema).instrumentation(replacing).build().execute("{ users(first: 3) { id kind } }")

        then:
        result.data.users == [[id: "ADMIN", kind: "ADMIN"], [id: "u1", kind: "ADMIN"], [id: "u2", kind: "ADMIN"]]
    }

    def "partial results can be asked for after the request has started"() {
        given:
        def slow = new CompletableFuture<Object>()
        def partial = TestUtil.schema("type Query { a: Int o: Item l: [Item] } type Item { id: Int slow: Int }", [
                Query: [a: { env -> 1 } as DataFetcher, o: { env -> [id: 7] } as DataFetcher, l: { env -> [[id: 8]] } as DataFetcher],
                Item : [slow: { env -> slow } as DataFetcher]
        ])
        def input = ExecutionInput.newExecutionInput("{ a o { id slow } l { id slow } }").build()

        when:
        def future = GraphQL.newGraphQL(partial).build().executeAsync(input)
        if (asked) {
            GraphQL.unusualConfiguration(input.graphQLContext).cancellation().capturePartialResultsOnCancel(true)
        }
        input.cancel()
        slow.complete(3)

        then:
        future.join().data == data
        !future.join().errors.isEmpty()

        where:
        asked || data
        true  || [a: 1, o: [id: 7, slow: null], l: [[id: 8, slow: null]]]
        false || null
    }

    def "incremental support that a data fetcher turns on applies to the objects from there on"() {
        given:
        def deferring = TestUtil.schema("type Query { o: Item } type Item { id: Int o: Item }", [
                Query: [o: { env -> [:] } as DataFetcher],
                Item : [o : { env -> [:] } as DataFetcher,
                        id: { env -> env.graphQlContext.put(ExperimentalApi.ENABLE_INCREMENTAL_SUPPORT, true); 7 } as DataFetcher]
        ])

        when:
        def result = GraphQL.newGraphQL(deferring).build().execute("{ o { id o { ... @defer { id } } } }")

        then:
        result instanceof IncrementalExecutionResult
        result.data == [o: [id: 7, o: [:]]]
    }

    def "a null in a non null field below an asynchronous field makes the nearest nullable parent null"() {
        when:
        def result = GraphQL.newGraphQL(schema).build().execute("{ users { id } later { id } }")

        then:
        result.data == null
        result.errors.collect { it.path } == [["later", "id"]]
        result.errors[0].message.contains("The field at path '/later/id' was declared as a non null type")
        result.errors[0].message.endsWith("The non-nullable type is 'ID' within parent type 'User'")
    }

    def "an instrumentation can watch the fetching of fields and replace data fetchers"() {
        given:
        def observer = new FetchObserver()
        def failing = TestUtil.schema(SDL, [Query: [
                users: { env -> throw new IllegalStateException("no users") } as DataFetcher,
                later: { env -> CompletableFuture.completedFuture([id: "x", kind: "ADMIN"]) } as DataFetcher
        ]])

        when:
        def result = GraphQL.newGraphQL(failing).instrumentation(observer).build().execute("{ users { id } later { id kind } }")

        then:
        result.data == [users: null, later: [id: "x", kind: "GUEST"]]
        result.errors*.path == [["users"]]
        observer.seen == [
                "begin /users", "dispatched /users", "fetched /users", "handled /users 1", "completed /users null no users",
                "begin /later", "dispatched /later", "fetched /later", "completed /later [id:x, kind:ADMIN] null",
                "begin /later/id", "dispatched /later/id", "fetched /later/id", "completed /later/id x null",
                "begin /later/kind", "dispatched /later/kind", "fetched /later/kind", "completed /later/kind GUEST null",
        ]
    }

    def "another request with the same context can ask for partial results while an object is executed"() {
        given:
        GraphQL graphQL = null
        ExecutionInput input = null
        def slow = new CompletableFuture<String>()
        def schema = TestUtil.schema("type Query { item: Item } type Item { sub: String slow: String list: [String] item: Item }", [
                Query: [item: { env -> [list: ["a"], item: [list: ["b"]]] } as DataFetcher],
                Item : [slow: { env -> slow } as DataFetcher,
                        sub : { env ->
                            env.graphQlContext.put(GraphQLUnusualConfiguration.CancellationConfig.CAPTURE_PARTIAL_RESULTS_ON_CANCEL, true)
                            graphQL.execute(input.transform({ it.query("{ __typename }") })).data.toString()
                        } as DataFetcher]
        ])
        graphQL = GraphQL.newGraphQL(schema).build()
        input = ExecutionInput.newExecutionInput("{ item { early: slow sub list item { slow list } } }").build()

        when:
        def future = graphQL.executeAsync(input)
        def waits = !future.isDone()
        input.cancel()

        then:
        waits
        future.isDone()
        future.join().data == [item: [early: null, sub: "[__typename:Query]", list: ["a"], item: [slow: null, list: ["b"]]]]
        future.join().errors*.message.unique() == ["Execution has been asked to be cancelled"]

        when: "the fields that nobody waits for any more arrive"
        def before = future.join().toSpecification().toString()
        slow.complete("late")

        then:
        future.join().toSpecification().toString() == before
    }

    def "data fetchers see how many nodes there are so far"() {
        given:
        def count = { env -> env.graphQlContext.get(ResultNodesInfo.RESULT_NODES_INFO).resultNodesCount } as DataFetcher
        def counting = TestUtil.schema("type Query { a: Int b: Int items: [Item] c: Int } type Item { d: Int e: Int }", [
                Query: [a: count, b: count, c: count, items: { env -> [[:], [:]] } as DataFetcher],
                Item : [d: count, e: count]
        ])

        when:
        def result = GraphQL.newGraphQL(counting).build().execute("{ a b items { d e } c }")

        then:
        result.data == [a: 1, b: 2, items: [[d: 5, e: 6], [d: 8, e: 9]], c: 10]
    }

    def "a data fetcher can limit the nodes from there on"() {
        given:
        def limiting = TestUtil.schema("type Query { a: Int limit: [Int] b: Int }", [Query: [
                a    : { env -> 1 } as DataFetcher,
                b    : { env -> 2 } as DataFetcher,
                limit: { env -> env.graphQlContext.put(ResultNodesInfo.MAX_RESULT_NODES, max); [1, 2] } as DataFetcher
        ]])

        when:
        def input = ExecutionInput.newExecutionInput("{ a limit b }").build()
        def result = GraphQL.newGraphQL(limiting).build().execute(input)

        then:
        result.data == data
        input.graphQLContext.get(ResultNodesInfo.RESULT_NODES_INFO).maxResultNodesExceeded == exceeded

        where:
        max || data                           | exceeded
        3   || [a: 1, limit: null, b: null]   | true
        4   || [a: 1, limit: [1, 2], b: null] | true
        5   || [a: 1, limit: [1, 2], b: 2]    | false
    }

    def "arguments with variables are coerced once per request"() {
        given:
        def seen = []
        def withArguments = TestUtil.schema("type Query { items: [Item] } type Item { value(x: Int): Int }", [
                Query: [items: { env -> [[:], [:]] } as DataFetcher],
                Item : [value: { env -> seen << env.arguments; env.getArgument("x") } as DataFetcher]
        ])
        def graphQL = GraphQL.newGraphQL(withArguments).build()

        when:
        def results = [1, 2].collect { x ->
            graphQL.execute(ExecutionInput.newExecutionInput('query($x: Int) { items { value(x: $x) } }').variables([x: x]))
        }

        then:
        results*.data == [[items: [[value: 1], [value: 1]]], [items: [[value: 2], [value: 2]]]]
        seen == [[x: 1], [x: 1], [x: 2], [x: 2]]
    }

    def "nodes counted by several threads add up"() {
        given:
        def info = new ResultNodesInfo()
        def others = (1..3).collect { Thread.start { 10_000.times { info.countUnlimitedNode() } } }

        when:
        10_000.times { info.countUnlimitedNode() }
        others*.join()

        then:
        info.resultNodesCount == 40_000
        info.incrementAndGetResultNodesCount() == 40_001
    }

    static class Row {
        int number
        Object name
        Closure onRead

        Object getName() {
            onRead?.call()
            if (name instanceof Exception) {
                throw name
            }
            return name
        }

        Object getPlace(DataFetchingEnvironment environment) {
            return environment.executionStepInfo.path.toString() + " in " + environment.executionStepInfo.parent.path
        }
    }

    private static rows(List<?> rows, String fields = "number name after: number", Map context = [:], Instrumentation instrumentation = SimplePerformantInstrumentation.INSTANCE, String nameType = "String") {
        def plain = TestUtil.schema("type Query { rows: [Row] } type Row { number: Int name: $nameType place: String }", [Query: [rows: { env -> rows } as DataFetcher]])
        def input = ExecutionInput.newExecutionInput("{ rows { $fields } }").graphQLContext(context).build()
        rows.findAll { it instanceof Row && it.onRead }.each { it.onRead = it.onRead.curry(input) }
        return GraphQL.newGraphQL(plain).instrumentation(instrumentation).build().execute(input)
    }

    def "a value that needs more than reading it does not disturb the fields and objects around it"() {
        when:
        def result = rows([new Row(number: 1, name: "a"), new Row(number: 2, name: name), [number: 3, name: "c"]])

        then:
        result.data == [rows: [[number: 1, name: "a", after: 1], [number: 2, name: value, after: 2], [number: 3, name: "c", after: 3]]]
        result.data.rows.every { it.getClass() == LinkedHashMap && it.keySet() as List == ["number", "name", "after"] }
        result.errors*.path == errors

        where:
        name                                                                    || value | errors
        null                                                                    || null  | []
        12                                                                      || "12"  | []
        Optional.of("x")                                                        || "x"   | []
        CompletableFuture.completedFuture("x")                                  || "x"   | []
        CompletableFuture.supplyAsync { "x" }                                   || "x"   | []
        DataFetcherResult.newResult().data("x").build()                         || "x"   | []
        new IllegalStateException("no name")                                    || null  | [["rows", 1, "name"]]
        CompletableFuture.failedFuture(new IllegalStateException("no name"))    || null  | [["rows", 1, "name"]]
    }

    def "a value that is not allowed makes only its own object null"() {
        when:
        def result = rows([new Row(number: 1, name: 1), new Row(number: 2, name: name), new Row(number: 3, name: 3)], "number name", [:], SimplePerformantInstrumentation.INSTANCE, "Int!")

        then:
        result.data == [rows: [[number: 1, name: 1], null, [number: 3, name: 3]]]
        result.errors*.path.unique() == [["rows", 1, "name"]]

        where:
        name << [null, "not a number"]
    }

    def "a getter can change the settings of the request"() {
        when:
        def result = rows([new Row(number: 1, name: "a", onRead: change), new Row(number: 2, name: "b")])

        then:
        result.data == data

        where:
        [change, data] << [
                [{ input -> input.graphQLContext.put(ResultNodesInfo.MAX_RESULT_NODES, 7) },
                 [rows: [[number: 1, name: "a", after: 1], [number: 2, name: null, after: null]]]],
                [{ input -> input.graphQLContext.put(ConditionalNodeDecision.class, { false } as ConditionalNodeDecision) },
                 [rows: [[number: 1, name: "a", after: 1], [:]]]],
                [{ input -> input.cancel() },
                 null],
        ]
    }

    def "a getter gets the environment of its own field"() {
        expect:
        rows([new Row(), new Row()], "place other: place").data == [rows: (0..1).collect {
            [place: "/rows[$it]/place in /rows[$it]".toString(), other: "/rows[$it]/other in /rows[$it]".toString()]
        }]
    }

    def "tracing gives the same however the fields are executed"() {
        given:
        def values = [new Row(number: 1, name: "a"), new Row(number: 2, name: CompletableFuture.completedFuture("b")), [number: 3], new Row(number: 4, name: new IllegalStateException("no name"))]
        def options = TracingInstrumentation.Options.newOptions().includeTrivialDataFetchers(trivial)
        def withoutTimes = { result -> result.extensions.tracing.execution.resolvers.collect { it.findAll { key, value -> !(key in ["startOffset", "duration"]) } } }

        when:
        def direct = rows(values, "number name", [:], new TracingInstrumentation(options))
        def general = rows(values, "number name", [:], new TracingInstrumentation(options) {})

        then:
        direct.data == general.data
        withoutTimes(direct) == withoutTimes(general)
        withoutTimes(direct).size() == count
        withoutTimes(direct).last() == last
        direct.extensions.tracing.execution.resolvers.every { it.keySet() as List == ["path", "parentType", "returnType", "fieldName", "startOffset", "duration"] }

        where:
        trivial || count | last
        true    || 9     | [path: ["rows", 3, "name"], parentType: "Row", returnType: "String", fieldName: "name"]
        false   || 1     | [path: ["rows"], parentType: "Query", returnType: "[Row]", fieldName: "rows"]
    }

    def "a future that comes out of the unboxer is waited for"() {
        given:
        def boxing = TestUtil.schema("type Query { value: String item: Item items: [Item] } type Item { id: ID }", [Query: [
                value: { env -> new AtomicReference(future) } as DataFetcher,
                item : { env -> Optional.of(future) } as DataFetcher,
                items: { env -> DataFetcherResult.newResult().data([new AtomicReference([id: 1])]).build() } as DataFetcher
        ]])
        def graphQL = GraphQL.newGraphQL(boxing)
                .instrumentation(instrumentation)
                .valueUnboxer({ it instanceof AtomicReference ? it.get() : DefaultValueUnboxer.unboxValue(it) } as ValueUnboxer)
                .build()

        when:
        def result = graphQL.executeAsync(ExecutionInput.newExecutionInput("{ $field }"))
        def doneBefore = result.isDone()
        future.complete(value)

        then:
        doneBefore == done
        result.join().errors.isEmpty()
        result.join().data == data

        where:
        [[field, value, data], done, instrumentation] << [
                [["value", "v", [value: "v"]], ["item { id }", [id: 1], [item: [id: "1"]]]],
                [true, false],
                [SimplePerformantInstrumentation.INSTANCE, new FetchObserver(), new FieldObserver()]
        ].combinations()
        future = done ? CompletableFuture.completedFuture(value) : new CompletableFuture<Object>()
    }

    def "a failed future that comes out of the unboxer fails the request, since the field was fetched"() {
        given:
        def handled = 0
        def failing = TestUtil.schema("type Query { value: String }", [Query: [value: { env -> Optional.of(CompletableFuture.failedFuture(new IllegalStateException("late"))) } as DataFetcher]])
        def graphQL = GraphQL.newGraphQL(failing)
                .instrumentation(instrumentation)
                .defaultDataFetcherExceptionHandler({ handled++; new SimpleDataFetcherExceptionHandler().handleException(it) } as DataFetcherExceptionHandler)
                .build()

        when:
        graphQL.execute("{ value }")

        then:
        def e = thrown(IllegalStateException)
        e.message == "late"
        handled == 0

        where:
        instrumentation << [SimplePerformantInstrumentation.INSTANCE, new FieldObserver()]
    }

    def "arguments are settled before the data fetcher runs"() {
        given:
        def plus100 = { value, type, context, locale -> value instanceof Integer ? value + 100 : value } as InputInterceptor
        def gate = new CompletableFuture<Object>()
        def argument = GraphQLArgument.newArgument().name("n").type(Scalars.GraphQLInt).defaultValueProgrammatic(1)
        def query = GraphQLObjectType.newObject().name("Query")
                .field { it.name("own").type(Scalars.GraphQLInt).argument(argument) }
                .field { it.name("waits").type(Scalars.GraphQLInt).argument(argument) }
                .field { it.name("after").type(Scalars.GraphQLInt).argument(argument) }
        def registry = GraphQLCodeRegistry.newCodeRegistry()
                .dataFetcher(coordinates("Query", "own"), { env -> env.graphQlContext.put(InputInterceptor, plus100); env.getArgument("n") } as DataFetcher)
                .dataFetcher(coordinates("Query", "waits"), { env -> gate.thenApply { env.getArgument("n") } } as DataFetcher)
                .dataFetcher(coordinates("Query", "after"), { env -> env.getArgument("n") } as DataFetcher)
        def graphQL = GraphQL.newGraphQL(GraphQLSchema.newSchema().query(query).codeRegistry(registry.build()).build()).build()

        when:
        def result = graphQL.executeAsync(ExecutionInput.newExecutionInput("{ waits own after }"))
        gate.complete(1)

        then:
        result.join().data == [waits: 1, own: 1, after: 101]
    }

    def "objects nested as deeply as before fit on the stack"() {
        given:
        def self = [id: "x"]
        self.friend = self
        def depth = 400
        def nested = Field.newField("id").build()
        depth.times { nested = Field.newField("friend").selectionSet(SelectionSet.newSelectionSet().selection(nested).build()).build() }
        def operation = OperationDefinition.newOperationDefinition().operation(OperationDefinition.Operation.QUERY)
                .selectionSet(SelectionSet.newSelectionSet().selection(Field.newField("later").selectionSet(SelectionSet.newSelectionSet().selection(nested).build()).build()).build()).build()
        def entry = new PreparsedDocumentEntry(Document.newDocument().definition(operation).build())
        def deep = TestUtil.schema(SDL, [Query: [later: { env -> self } as DataFetcher]])
        def graphQL = GraphQL.newGraphQL(deep).preparsedDocumentProvider({ input, parse -> CompletableFuture.completedFuture(entry) } as PreparsedDocumentProvider).build()
        def outcome = new CompletableFuture<Object>()

        when:
        def thread = new Thread(null, {
            try {
                outcome.complete(graphQL.execute("deep").errors)
            } catch (Throwable e) {
                outcome.completeExceptionally(e)
            }
        }, "small stack", 1 << 20)
        thread.start()

        then:
        outcome.join() == []
    }

    /**
     * In a method of its own so that nothing else refers to the response.
     */
    private static List<WeakReference<?>> executeAndKeep(String part, boolean later, List<Object> kept) {
        def responses = Collections.synchronizedList([])
        def wrap = { value -> later ? CompletableFuture.supplyAsync { value } : value }
        def wiring = RuntimeWiring.newRuntimeWiring()
                .type("Query") { it.dataFetcher("items", { env -> [1, 2] }) }
                .type("Named") { it.typeResolver({ env -> kept << env; env.schema.getObjectType("Item") }) }
                .type("Item") {
                    it.dataFetcher("next", { env -> env.source == 3 ? null : wrap(3) })
                    it.dataFetcher("name", { env ->
                        kept << (part == "step info" ? env.executionStepInfo : env)
                        def name = new String("name")
                        responses << new WeakReference(name)
                        return wrap(name)
                    })
                }
        def keeping = TestUtil.schema("type Query { items: [Item] } interface Named { name: String } type Item implements Named { name: String next: Named }", wiring)
        def data = GraphQL.newGraphQL(keeping).build().execute("{ items { name next { name ... on Item { next { name } } } } }").data
        return responses + [data, data.items, data.items[1], data.items[1].next].collect { new WeakReference(it) }
    }

    def "what a data fetcher keeps does not lead to the response"() {
        given:
        def kept = Collections.synchronizedList([])
        def responses = executeAndKeep(part, later, kept)

        when:
        for (int i = 0; i < 50 && responses.any { it.get() != null }; i++) {
            System.gc()
            Thread.sleep(20)
        }

        then:
        kept.size() == 6
        responses.size() == 8
        responses.count { it.get() != null } == 0

        where:
        part          | later
        "environment" | false
        "step info"   | false
        "environment" | true
    }
}
