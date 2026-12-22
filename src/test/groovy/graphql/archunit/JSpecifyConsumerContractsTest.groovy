package graphql.archunit

import graphql.ExecutionInput
import graphql.ExecutionResult
import graphql.GraphQL
import graphql.ParseAndValidate
import graphql.ParseAndValidateResult
import graphql.TestUtil
import graphql.TypeResolutionEnvironment
import graphql.analysis.FieldComplexityEnvironment
import graphql.analysis.QueryComplexityCalculator
import graphql.analysis.QueryTraverser
import graphql.analysis.QueryVisitorFieldArgumentEnvironment
import graphql.analysis.QueryVisitorFieldArgumentValueEnvironment
import graphql.analysis.QueryVisitorFieldEnvironment
import graphql.analysis.QueryVisitorStub
import graphql.execution.CoercedVariables
import graphql.execution.ExecutionStepInfo
import graphql.execution.RawVariables
import graphql.execution.instrumentation.ChainedInstrumentation
import graphql.execution.instrumentation.DocumentAndVariables
import graphql.execution.instrumentation.InstrumentationContext
import graphql.execution.instrumentation.InstrumentationState
import graphql.execution.instrumentation.SimplePerformantInstrumentation
import graphql.execution.instrumentation.fieldvalidation.FieldAndArguments
import graphql.execution.instrumentation.fieldvalidation.FieldValidation
import graphql.execution.instrumentation.fieldvalidation.FieldValidationInstrumentation
import graphql.execution.instrumentation.parameters.InstrumentationExecutionParameters
import graphql.extensions.ExtensionsBuilder
import graphql.incremental.StreamPayload
import graphql.language.OperationDefinition
import graphql.normalized.ExecutableNormalizedField
import graphql.normalized.ExecutableNormalizedOperationFactory
import graphql.normalized.ExecutableNormalizedOperationToAstCompiler
import graphql.normalized.VariablePredicate
import graphql.parser.Parser
import graphql.schema.DataFetcher
import graphql.schema.DataFetcherFactories
import graphql.schema.DelegatingDataFetchingEnvironment
import graphql.schema.GraphQLObjectType
import graphql.schema.SelectedField
import graphql.schema.TypeResolver
import graphql.schema.idl.RuntimeWiring
import graphql.util.TraversalControl
import org.jspecify.annotations.Nullable
import spock.lang.Specification
import spock.lang.TempDir

import java.lang.reflect.AnnotatedParameterizedType
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import java.util.function.BiFunction

class JSpecifyConsumerContractsTest extends Specification {
    @TempDir
    Path temporaryDirectory

    def "nullable API usages compile with NullAway: #fixture"() {
        when:
        def result = compileConsumer(fixture)

        then:
        assert result.exitCode == 0: result.output

        where:
        fixture << ['NullableApiUsage', 'NullableExecutionStrategyUsage', 'NullableNormalizedUsage']
    }

    def "NullAway rejects dereferencing absent arguments, traversal state and deleted roots"() {
        when:
        def result = compileConsumer('UnsafeApiUsage')

        then:
        result.exitCode != 0
        result.output.count('error: [NullAway]') == 6
        result.output.contains('getArgumentOrDefault')
        result.output.contains('depthFirst')
        result.output.contains('transform')
        result.output.contains('getSharedContextData')
        result.output.contains('getCurrentAccumulate')
        result.output.contains('getNewAccumulate')
    }

    def "NullAway rejects dereferencing nullable SPI results"() {
        when:
        def result = compileConsumer('UnsafeSpiUsage')

        then:
        result.exitCode != 0
        result.output.count('error: [NullAway]') == 6
    }

    // Check the published type-use annotations as well as consumer compilation.
    def "mapper accepts and returns nullable values"() {
        when:
        def method = DataFetcherFactories.getMethod('wrapDataFetcher', DataFetcher, BiFunction)
        def callback = method.annotatedParameterTypes[1] as AnnotatedParameterizedType

        then:
        !callback.annotatedActualTypeArguments[0].isAnnotationPresent(Nullable)
        callback.annotatedActualTypeArguments[1].isAnnotationPresent(Nullable)
        callback.annotatedActualTypeArguments[2].isAnnotationPresent(Nullable)
    }

    def "map contracts preserve nullable values for #owner.simpleName.#methodName"() {
        when:
        def type = owner.getMethod(methodName).annotatedReturnType as AnnotatedParameterizedType

        then:
        type.annotatedActualTypeArguments[1].isAnnotationPresent(Nullable)

        where:
        owner                                                               | methodName
        ExtensionsBuilder                                                   | 'buildExtensions'
        DelegatingDataFetchingEnvironment                                   | 'getArguments'
        DelegatingDataFetchingEnvironment                                   | 'getVariables'
        ExecutionStepInfo                                                   | 'getArguments'
        SelectedField                                                       | 'getArguments'
        ExecutableNormalizedField                                           | 'getResolvedArguments'
        ExecutableNormalizedOperationToAstCompiler.CompilerResult           | 'getVariables'
        FieldComplexityEnvironment                                          | 'getArguments'
        QueryVisitorFieldEnvironment                                        | 'getArguments'
        QueryVisitorFieldArgumentEnvironment                                | 'getVariables'
        QueryVisitorFieldArgumentValueEnvironment                           | 'getVariables'
        RawVariables                                                        | 'toMap'
        ExecutionInput                                                      | 'getVariables'
        InstrumentationExecutionParameters                                  | 'getVariables'
        DocumentAndVariables                                                | 'getVariables'
        ParseAndValidateResult                                              | 'getVariables'
        TypeResolutionEnvironment                                           | 'getArguments'
        FieldAndArguments                                                   | 'getArgumentValuesByName'
    }

    def "RawVariables constructor and factory accept nullable map values"() {
        when:
        def ctorParam = RawVariables.getConstructor(Map).annotatedParameterTypes[0] as AnnotatedParameterizedType
        def factoryParam = RawVariables.getMethod('of', Map).annotatedParameterTypes[0] as AnnotatedParameterizedType

        then:
        ctorParam.annotatedActualTypeArguments[1].isAnnotationPresent(Nullable)
        factoryParam.annotatedActualTypeArguments[1].isAnnotationPresent(Nullable)
    }

    def "argument and variable maps preserve explicit null values at runtime"() {
        given:
        def sdl = '''
            type Query {
                parent(a: String, b: String): Child
            }
            type Child {
                leaf(c: String): String
            }
        '''
        def query = 'query($v: String) { parent(a: null, b: $v) { leaf(c: null) } }'
        def variables = [v: null]
        def document = Parser.parse(query)
        Map<String, Object> stepArgs = null
        Map<String, Object> selectedArgs = null

        def schema = TestUtil.schema(sdl, [
                Query: [
                        parent: { env ->
                            stepArgs = env.executionStepInfo.arguments
                            selectedArgs = env.selectionSet.getFields('leaf').first().arguments
                            [:]
                        } as DataFetcher
                ]
        ])

        when:
        def execResult = GraphQL.newGraphQL(schema).build().execute(
                ExecutionInput.newExecutionInput(query).variables(variables).build()
        )
        def normalizedOp = ExecutableNormalizedOperationFactory.createExecutableNormalizedOperationWithRawVariables(
                schema, document, null, RawVariables.of(variables)
        )
        def normalizedParent = normalizedOp.topLevelFields.first()
        def compiled = ExecutableNormalizedOperationToAstCompiler.compileToDocument(
                schema, OperationDefinition.Operation.QUERY, null, normalizedOp.topLevelFields,
                { enf, argName, normalizedInputValue -> true } as VariablePredicate
        )

        Map<String, Object> visitorFieldArgs = null
        Map<String, Object> visitorArgVars = null
        Map<String, Object> visitorArgValueVars = null
        QueryTraverser.newQueryTraverser()
                .schema(schema)
                .document(document)
                .coercedVariables(CoercedVariables.of(variables))
                .build()
                .visitPreOrder(new QueryVisitorStub() {
                    @Override
                    void visitField(QueryVisitorFieldEnvironment env) {
                        if (env.field.name == 'parent') {
                            visitorFieldArgs = env.arguments
                        }
                    }

                    @Override
                    TraversalControl visitArgument(QueryVisitorFieldArgumentEnvironment env) {
                        if (env.argument.name == 'b') {
                            visitorArgVars = env.variables
                        }
                        TraversalControl.CONTINUE
                    }

                    @Override
                    TraversalControl visitArgumentValue(QueryVisitorFieldArgumentValueEnvironment env) {
                        if (env.graphQLArgument.name == 'b') {
                            visitorArgValueVars = env.variables
                        }
                        TraversalControl.CONTINUE
                    }
                })

        Map<String, Object> complexityArgs = null
        QueryComplexityCalculator.newCalculator()
                .schema(schema)
                .document(document)
                .variables(CoercedVariables.of(variables))
                .fieldComplexityCalculator { env, childComplexity ->
                    if (env.field.name == 'parent') {
                        complexityArgs = env.arguments
                    }
                    1 + childComplexity
                }
                .build()
                .calculate()

        then:
        execResult.errors.isEmpty()
        stepArgs.containsKey('a') && stepArgs['a'] == null
        stepArgs.containsKey('b') && stepArgs['b'] == null
        selectedArgs.containsKey('c') && selectedArgs['c'] == null
        normalizedParent.resolvedArguments.containsKey('a') && normalizedParent.resolvedArguments['a'] == null
        normalizedParent.resolvedArguments.containsKey('b') && normalizedParent.resolvedArguments['b'] == null
        compiled.variables.size() >= 2
        compiled.variables.values().every { it == null }
        visitorFieldArgs.containsKey('a') && visitorFieldArgs['a'] == null
        visitorFieldArgs.containsKey('b') && visitorFieldArgs['b'] == null
        visitorArgVars.containsKey('v') && visitorArgVars['v'] == null
        visitorArgValueVars.containsKey('v') && visitorArgValueVars['v'] == null
        complexityArgs.containsKey('a') && complexityArgs['a'] == null
        complexityArgs.containsKey('b') && complexityArgs['b'] == null
    }

    def "execution, parse, type resolution, and field validation maps preserve explicit null values at runtime"() {
        given:
        def sdl = '''
            type Query {
                node(a: String, b: String): Node
            }
            interface Node {
                id: ID
            }
            type Item implements Node {
                id: ID
            }
        '''
        def query = 'query($v: String) { node(a: null, b: $v) { id } }'
        def variables = [v: null]
        Map<String, Object> typeResolverArgs = null
        Map<String, Object> instrumentationVars = null
        Map<String, Object> docAndVars = null
        Map<String, Object> fieldValidationArgs = null

        def wiring = RuntimeWiring.newRuntimeWiring()
                .type('Query', { it.dataFetcher('node', { [id: '1'] } as DataFetcher) })
                .type('Node', {
                    it.typeResolver({ TypeResolutionEnvironment env ->
                        typeResolverArgs = env.arguments
                        env.schema.getObjectType('Item') as GraphQLObjectType
                    } as TypeResolver)
                })
                .build()
        def schema = TestUtil.schema(sdl, wiring)
        def executionInput = ExecutionInput.newExecutionInput(query).variables(variables).build()

        def captureInstrumentation = new SimplePerformantInstrumentation() {
            @Override
            InstrumentationContext<ExecutionResult> beginExecution(InstrumentationExecutionParameters parameters, InstrumentationState state) {
                instrumentationVars = parameters.variables
                super.beginExecution(parameters, state)
            }

            @Override
            DocumentAndVariables instrumentDocumentAndVariables(DocumentAndVariables documentAndVariables, InstrumentationExecutionParameters parameters, InstrumentationState state) {
                docAndVars = documentAndVariables.variables
                documentAndVariables
            }
        }
        def fieldValidationInstrumentation = new FieldValidationInstrumentation({ env ->
            fieldValidationArgs = env.fields.find { it.field.name == 'node' }.argumentValuesByName
            []
        } as FieldValidation)

        when:
        def rawVars = RawVariables.of(variables)
        def parseResult = ParseAndValidate.parseAndValidate(schema, executionInput)
        def execResult = GraphQL.newGraphQL(schema)
                .instrumentation(new ChainedInstrumentation([captureInstrumentation, fieldValidationInstrumentation]))
                .build()
                .execute(executionInput)

        then:
        execResult.errors.isEmpty()
        rawVars.toMap().containsKey('v') && rawVars.toMap()['v'] == null
        executionInput.variables.containsKey('v') && executionInput.variables['v'] == null
        parseResult.variables.containsKey('v') && parseResult.variables['v'] == null
        parseResult.documentAndVariables.variables.containsKey('v') && parseResult.documentAndVariables.variables['v'] == null
        instrumentationVars.containsKey('v') && instrumentationVars['v'] == null
        docAndVars.containsKey('v') && docAndVars['v'] == null
        typeResolverArgs.containsKey('a') && typeResolverArgs['a'] == null
        typeResolverArgs.containsKey('b') && typeResolverArgs['b'] == null
        fieldValidationArgs.containsKey('a') && fieldValidationArgs['a'] == null
        fieldValidationArgs.containsKey('b') && fieldValidationArgs['b'] == null
    }

    def "stream list and its elements are independently nullable"() {
        when:
        def type = StreamPayload.getMethod('getItems').annotatedReturnType as AnnotatedParameterizedType

        then:
        type.isAnnotationPresent(Nullable)
        type.annotatedActualTypeArguments[0].isAnnotationPresent(Nullable)
    }

    private Map compileConsumer(String name) {
        def source = temporaryDirectory.resolve(name + '.java')
        getClass().getResourceAsStream('/graphql/archunit/nullability/' + name + '.java').withCloseable {
            Files.copy(it, source)
        }
        def output = temporaryDirectory.resolve(name + '.log')
        def command = [System.getProperty('nullability.javac')]
        command.addAll(compilerModuleOptions())
        command.addAll([
                '--release', '17', '-d', temporaryDirectory.toString(),
                '-classpath', System.getProperty('nullability.classpath'),
                '-processorpath', System.getProperty('nullability.processorpath'),
                '-XDcompilePolicy=simple', '--should-stop=ifError=FLOW',
                '-Xplugin:ErrorProne -XepDisableAllChecks -Xep:NullAway:ERROR -XepOpt:NullAway:OnlyNullMarked=true -XepOpt:NullAway:JSpecifyMode=true',
                source.toString()
        ])
        def process = new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(output.toFile()).start()
        def completed = process.waitFor(30, TimeUnit.SECONDS)
        if (!completed) {
            process.destroyForcibly()
        }
        assert completed: 'Consumer compilation timed out'
        [exitCode: process.exitValue(), output: Files.readString(output)]
    }

    private static List<String> compilerModuleOptions() {
        def packages = ['api', 'file', 'main', 'model', 'parser', 'processing', 'tree', 'util', 'code', 'comp']
        packages.collect { '-J--add-exports=jdk.compiler/com.sun.tools.javac.' + it + '=ALL-UNNAMED' } + [
                '-J--add-opens=jdk.compiler/com.sun.tools.javac.code=ALL-UNNAMED',
                '-J--add-opens=jdk.compiler/com.sun.tools.javac.comp=ALL-UNNAMED'
        ]
    }
}
