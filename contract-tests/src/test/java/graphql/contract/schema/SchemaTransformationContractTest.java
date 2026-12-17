package graphql.contract.schema;

import graphql.Internal;
import graphql.Scalars;
import graphql.contract.helper.ContractFixture;
import graphql.contract.helper.SchemaNodeEditor;
import graphql.schema.GraphQLAppliedDirective;
import graphql.schema.GraphQLArgument;
import graphql.schema.GraphQLCodeRegistry;
import graphql.schema.GraphQLEnumType;
import graphql.schema.GraphQLNamedSchemaElement;
import graphql.schema.GraphQLObjectType;
import graphql.schema.GraphQLScalarType;
import graphql.schema.GraphQLSchema;
import graphql.schema.GraphQLSchemaElement;
import graphql.schema.GraphQLTypeVisitorStub;
import graphql.schema.SchemaTransformer;
import graphql.schema.idl.RuntimeWiring;
import graphql.schema.idl.SchemaGenerator;
import graphql.schema.idl.SchemaParser;
import graphql.schema.idl.SchemaPrinter;
import graphql.util.TraversalControl;
import graphql.util.TraverserContext;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import static graphql.schema.GraphQLFieldDefinition.newFieldDefinition;
import static graphql.schema.GraphQLObjectType.newObject;
import static graphql.schema.GraphQLSchema.newSchema;
import static graphql.schema.GraphQLTypeReference.typeRef;
import static graphql.util.TreeTransformerUtil.changeNode;
import static graphql.util.TreeTransformerUtil.deleteNode;
import static org.assertj.core.api.Assertions.assertThat;

@Internal
public class SchemaTransformationContractTest {
    private static final ContractFixture DOCUMENTS = ContractFixture.read(
            "/graphql/contract/schema/schema-transformation-documents.yaml");
    @Test
    @DisplayName("can change field in schema")
    public void case3416() {
        GraphQLSchema schema = schema(DOCUMENTS.text("case3416-schema"));
        schema.getQueryType();
        SchemaTransformer schemaTransformer = new SchemaTransformer();
        GraphQLSchema newSchema = schemaTransformer.transform(schema, new SchemaNodeEditor().field((node, context) ->
                node.getName().equals("bar") ? changeNode(context, node.transform(builder -> builder.name("barChanged"))) : TraversalControl.CONTINUE));

        assertThat(newSchema).isNotEqualTo(schema);
        assertThat((GraphQLObjectType.class.cast(newSchema.getType("Foo"))).getFieldDefinition("barChanged")).isNotNull();
    }

    @Test
    @DisplayName("can remove field in schema")
    public void case3417() {
        GraphQLSchema schema = schema(DOCUMENTS.text("case3417-schema"));
        schema.getQueryType();
        SchemaTransformer schemaTransformer = new SchemaTransformer();
        GraphQLSchema newSchema = schemaTransformer.transform(schema, new SchemaNodeEditor().field((node, context) ->
                node.getName().equals("baz") ? deleteNode(context) : TraversalControl.CONTINUE));

        assertThat(newSchema).isNotEqualTo(schema);
        assertThat((GraphQLObjectType.class.cast(newSchema.getType("Foo"))).getFieldDefinition("baz")).isNull();
    }

    @Test
    @DisplayName("can change schema with logical cycles")
    public void case3418() {
        GraphQLObjectType foo = newObject()
                .name("Foo")
                .field(newFieldDefinition()
                        .name("foo")
                        .type(typeRef("Foo"))
                        .build()
                ).build();
        GraphQLObjectType query = newObject()
                .name("Query")
                .field(newFieldDefinition()
                        .name("queryField")
                        .type(foo)
                        .build()
                ).build();
        GraphQLSchema schema = newSchema()
                .query(query).build();
        SchemaTransformer schemaTransformer = new SchemaTransformer();
        GraphQLSchema newSchema = schemaTransformer.transform(schema, new SchemaNodeEditor().field((node, context) ->
                node.getName().equals("foo") ? changeNode(context, node.transform(builder -> builder.name("fooChanged"))) : TraversalControl.CONTINUE));

        assertThat(newSchema).isNotEqualTo(schema);
        assertThat(newSchema.getTypeMap().size()).isEqualTo(schema.getTypeMap().size());
        assertThat((GraphQLObjectType.class.cast(newSchema.getType("Foo"))).getFieldDefinition("fooChanged")).isNotNull();
        assertThat((GraphQLObjectType.class.cast(newSchema.getType("Foo"))).getFieldDefinition("fooChanged").getType()).isEqualTo(newSchema.getType("Foo"));
    }

    @Test
    @DisplayName("transform with interface")
    public void case3419() {
        GraphQLSchema schema = schema(DOCUMENTS.text("case3419-schema"));
        schema.getQueryType();
        SchemaTransformer schemaTransformer = new SchemaTransformer();
        GraphQLSchema newSchema = schemaTransformer.transform(schema, new SchemaNodeEditor().field((node, context) ->
                node.getName().equals("baz") ? deleteNode(context) : TraversalControl.CONTINUE));

        assertThat(newSchema).isNotEqualTo(schema);
        assertThat((GraphQLObjectType.class.cast(newSchema.getType("FooImpl"))).getFieldDefinition("baz")).isNull();
    }

    @Test
    @DisplayName("elements having more than one parent")
    public void case3420() {
        GraphQLSchema schema = schema(DOCUMENTS.text("case3420-schema"));
        SchemaTransformer schemaTransformer = new SchemaTransformer();
        GraphQLSchema newSchema = schemaTransformer.transform(schema, new SchemaNodeEditor()
                .field((node, context) -> node.getName().equals("hello")
                        ? changeNode(context, node.transform(field -> field.name("helloChanged"))) : TraversalControl.CONTINUE)
                .object((node, context) -> renamedObject(node, context, Map.of("Parent", "ParentChanged", "SubChild", "SubChildChanged")))
                .reference((node, context) -> node.getName().equals("Parent")
                        ? changeNode(context, typeRef("ParentChanged")) : TraversalControl.CONTINUE));
        var printer = new SchemaPrinter(SchemaPrinter.Options.defaultOptions().includeDirectives(false));

        assertThat(printer.print(newSchema)).isEqualTo(DOCUMENTS.text("case3420-schema-2"));
        assertThat(newSchema).isNotEqualTo(schema);
        assertThat((GraphQLObjectType.class.cast(newSchema.getType("Child"))).getFieldDefinition("helloChanged")).isNotNull();
    }

    @Test
    @DisplayName("traverses all types")
    public void case3421() {
        GraphQLSchema schema = schema(DOCUMENTS.text("case3421-schema"));
        SchemaTransformer schemaTransformer = new SchemaTransformer();
        Set<String> visitedTypeNames = new LinkedHashSet<>();
        schemaTransformer.transform(schema, new SchemaNodeEditor()
                .object((node, context) -> recordName(visitedTypeNames, node))
                .input((node, context) -> recordName(visitedTypeNames, node)));

        assertThat(visitedTypeNames).containsAll(List.of("Foo", "FooUpdate", "FooEvent", "Bar", "Baz"));
    }

    @Test
    @DisplayName("type references are replaced again after transformation")
    public void case3424() {
        var query = newObject()
                .name("Query")
                .field(newFieldDefinition().name("account").type(typeRef("Account")).build())
                .build();
        var account = newObject()
                .name("Account")
                .field(newFieldDefinition().name("name").type(Scalars.GraphQLString).build())
                .field(newFieldDefinition().name("billingStatus").type(typeRef("BillingStatus")).build())
                .build();
        var billingStatus = newObject()
                .name("BillingStatus")
                .field(newFieldDefinition().name("id").type(Scalars.GraphQLString).build())
                .build();
        var schema = newSchema()
                .query(query)
                .additionalType(billingStatus)
                .additionalType(account)
                .build();
        SchemaTransformer schemaTransformer = new SchemaTransformer();
        GraphQLSchema newSchema = schemaTransformer.transform(schema, new SchemaNodeEditor().field((node, context) ->
                node.getName().equals("billingStatus") ? deleteNode(context) : TraversalControl.CONTINUE));

        assertThat(newSchema).isNotEqualTo(schema);
        assertThat((GraphQLObjectType.class.cast(newSchema.getType("Account"))).getFieldDefinition("billingStatus")).isNull();
        assertThat(newSchema.getType("Account")).isEqualTo((GraphQLObjectType.class.cast(newSchema.getType("Query"))).getFieldDefinition("account").getType());
    }

    @Test
    @DisplayName("test as reported in 1928 ")
    public void case3425() {
        var internalNoteHider = new SchemaNodeEditor().directive((node, context) -> {
            if (node.getName().equals("internalnote")) {
                deleteNode(context);
            }
            return TraversalControl.CONTINUE;
        });
        GraphQLSchema schema = schema(DOCUMENTS.text("case3425-schema"));
        var newSchema = SchemaTransformer.transformSchema(schema, internalNoteHider);

        assertThat(newSchema.getType("FooBar")).isNotNull();
        var printer = new SchemaPrinter(SchemaPrinter.Options.defaultOptions().includeDirectives(false));

        assertThat(printer.print(newSchema)).isEqualTo(DOCUMENTS.text("case3425-schema-2"));
    }

    @Test
    @DisplayName("test as reported in 1953 ")
    public void case3426() {
        var fieldChanger = new SchemaNodeEditor().field((node, context) -> {
            if (node.getName().equals("f")) {
                changeNode(context, node.transform(builder -> builder.type(Scalars.GraphQLInt)));
            }
            return TraversalControl.CONTINUE;
        });
        GraphQLSchema schema = schema(DOCUMENTS.text("case3426-schema"));
        var newSchema = SchemaTransformer.transformSchema(schema, fieldChanger);
        var printer = new SchemaPrinter(SchemaPrinter.Options.defaultOptions().includeDirectives(false));

        assertThat((GraphQLObjectType.class.cast(newSchema.getType("Foo"))).getFieldDefinition("f").getType()).isEqualTo(Scalars.GraphQLInt);
        assertThat(printer.print(newSchema)).isEqualTo(DOCUMENTS.text("case3426-schema-2"));
    }

    @Test
    @DisplayName("can change a schema element only")
    public void case3427() {
        var sdl = DOCUMENTS.text("case3427-schema");
        var schema = schema(sdl);
        var oldType = schema.getObjectType("Foo");
        GraphQLObjectType newType = GraphQLObjectType.class.cast(new SchemaTransformer().transform(oldType, new SchemaNodeEditor()
                .field((node, context) -> changeNode(context, node.transform(builder -> builder.name(node.getName().toUpperCase(Locale.ROOT)))))
                .object((node, context) -> changeNode(context, node.transform(builder -> builder.name(node.getName().toUpperCase(Locale.ROOT)))))));

        assertThat(newType.getName()).isEqualTo("FOO");
        assertThat(newType.getFieldDefinition("FOO")).isNotNull();
        assertThat(newType.getFieldDefinition("BAR")).isNotNull();
    }

    @Test
    @DisplayName("can handle self referencing type which require type references")
    public void case3428() {
        var sdl = DOCUMENTS.text("case3428-schema");
        var schema = schema(sdl);
        GraphQLSchema newSchema = new SchemaTransformer().transform(schema, new SchemaNodeEditor()
                .field((node, context) -> changeNode(context, node.transform(builder -> builder.name(node.getName().toUpperCase(Locale.ROOT)))))
                .object((node, context) -> node.getName().startsWith("__") ? TraversalControl.ABORT :
                        changeNode(context, node.transform(builder -> builder.name(node.getName().toUpperCase(Locale.ROOT))))));

        var queryType = newSchema.getObjectType("QUERY");
        var fooType = newSchema.getObjectType("FOO");
        var barType = newSchema.getObjectType("BAR");
        var enumType = GraphQLEnumType.class.cast(newSchema.getType("EnumType"));
        assertThat(queryType.getFieldDefinition("F").getType()).isSameAs(fooType);
        assertThat(fooType.getFieldDefinition("FOO").getType()).isSameAs(fooType);
        assertThat(fooType.getFieldDefinition("BAR").getType()).isSameAs(barType);
        assertThat(barType.getFieldDefinition("FOO").getType()).isSameAs(fooType);
        assertThat(barType.getFieldDefinition("ENUM").getType()).isSameAs(enumType);
        assertThat(enumType.getValue("e")).isNotNull();
    }

    @Test
    @DisplayName("cycle with type refs")
    public void case3429() {
        var field = newFieldDefinition()
                .name("foo")
                .type(typeRef("Foo"))
                .build();
        var query = newObject()
                .name("Query")
                .field(field)
                .build();
        var foo = newObject()
                .name("Foo")
                .field(newFieldDefinition().name("toChange").type(Scalars.GraphQLString))
                .field(newFieldDefinition().name("subFoo").type(typeRef("Foo")))
                .build();
        GraphQLSchema schema = newSchema().query(query).additionalType(foo).build();
        var fieldChanger = new SchemaNodeEditor().field((node, context) -> {
            if (node.getName().equals("toChange")) {
                changeNode(context, node.transform(builder -> builder.name("changed")));
            }
            return TraversalControl.CONTINUE;
        });
        var newSchema = SchemaTransformer.transformSchema(schema, fieldChanger);
        var newFoo = GraphQLObjectType.class.cast(newSchema.getQueryType().getFieldDefinition("foo").getType());

        assertThat(newFoo.getFieldDefinition("changed")).isNotNull();
    }

    @Test
    @DisplayName("delete type which is references twice")
    public void case3430() {
        var sdl = DOCUMENTS.text("case3430-schema");
        var schema = schema(sdl);
        GraphQLSchema newSchema = new SchemaTransformer().transform(schema, new SchemaNodeEditor().object((node, context) ->
                node.getName().equals("ToDel") ? deleteNode(context) : TraversalControl.CONTINUE));

        var printer = new SchemaPrinter(SchemaPrinter.Options.defaultOptions().includeDirectives(false));
        assertThat(printer.print(newSchema)).isEqualTo(DOCUMENTS.text("case3430-schema-2"));
    }

    @Test
    @DisplayName("if nothing changes in the schema transformer, we return the same object")
    public void case3431() {
        var schema = schema(DOCUMENTS.text("case3431-schema"));
        var fieldChanger = new GraphQLTypeVisitorStub();
        var newSchema = SchemaTransformer.transformSchema(schema, fieldChanger);

        assertThat(newSchema).isSameAs(schema);
    }

    @Test
    @DisplayName("__Field can be changed")
    public void case3432() {
        var schema = schema(DOCUMENTS.text("case3431-schema"));
        var fieldChanger = new SchemaNodeEditor().object((node, context) ->
                node.getName().equals("__Field") ? changeNode(context, node.transform(builder -> builder.name("__FieldChanged"))) : TraversalControl.CONTINUE);
        var newSchema = SchemaTransformer.transformSchema(schema, fieldChanger);

        var printer = new SchemaPrinter(SchemaPrinter.Options.defaultOptions().includeDirectives(false));
        assertThat(printer.print(newSchema)).isEqualTo(DOCUMENTS.text("case3432-schema"));
        assertThat(newSchema.getObjectType("__FieldChanged")).isNotNull();
        assertThat(newSchema.getObjectType("__Field")).isNull();
    }

    @Test
    @DisplayName("applied directive and applied args can be changed")
    public void case3433() {
        var schema = schema(DOCUMENTS.text("case3433-schema"));
        var visitor = new SchemaNodeEditor().appliedArgument((node, context) -> {
            if (context.getParentNode() instanceof GraphQLAppliedDirective directive
                    && directive.getName().equals("foo") && node.getName().equals("arg1")) {
                return changeNode(context, node.transform(builder -> builder.name("changedArg1")));
            }
            return TraversalControl.CONTINUE;
        });
        var newSchema = SchemaTransformer.transformSchema(schema, visitor);

        var printer = new SchemaPrinter(SchemaPrinter.Options.defaultOptions().includeDirectives(true));
        var newQueryType = newSchema.getObjectType("Query");
        assertThat(printer.print(newQueryType)).isEqualTo(DOCUMENTS.text("case3433-schema-2"));
    }

    @Test
    @DisplayName("can rename scalars")
    public void case3434() {
        var schema = schema(DOCUMENTS.text("case3434-schema"));
        var visitor = new SchemaNodeEditor().scalar((node, context) ->
                node.getName().equals("Foo") ? changeNode(context, node.transform(builder -> builder.name("Bar"))) : TraversalControl.CONTINUE);
        var newSchema = SchemaTransformer.transformSchema(schema, visitor);

        assertThat(newSchema.getType("Bar")).isInstanceOf(GraphQLScalarType.class);
        assertThat(newSchema.getType("Foo")).isNull();
        assertThat((GraphQLScalarType.class.cast(newSchema.getObjectType("Query").getFieldDefinition("field").getType())).getName()).isEqualTo("Bar");
    }

    @Test
    @DisplayName("rename scalars are changed in applied arguments")
    public void case3435() {
        var schema = schema(DOCUMENTS.text("case3435-schema"));
        var visitor = new SchemaNodeEditor().scalar((node, context) ->
                node.getName().equals("Foo") ? changeNode(context, node.transform(builder -> builder.name("Bar"))) : TraversalControl.CONTINUE);
        var newSchema = SchemaTransformer.transformSchema(schema, visitor);

        var fieldDef = newSchema.getObjectType("Query").getFieldDefinition("foo");
        var appliedDirective = fieldDef.getAppliedDirective("myDirective");
        var oldSkoolDirective = fieldDef.getDirective("myDirective");
        var argument = fieldDef.getArgument("fooArgOnField");
        var directiveDecl = newSchema.getDirective("myDirective");
        var directiveArgument = directiveDecl.getArgument("fooArgOnDirective");
        assertThat((GraphQLScalarType.class.cast(fieldDef.getType())).getName()).isEqualTo("Bar");
        assertThat((GraphQLScalarType.class.cast(argument.getType())).getName()).isEqualTo("Bar");
        assertThat((GraphQLScalarType.class.cast(directiveArgument.getType())).getName()).isEqualTo("Bar");
        assertThat((GraphQLScalarType.class.cast(oldSkoolDirective.getArgument("fooArgOnDirective").getType())).getName()).isEqualTo("Bar");
        assertThat(newSchema.getType("Bar")).isInstanceOf(GraphQLScalarType.class);
        assertThat((GraphQLScalarType.class.cast(appliedDirective.getArgument("fooArgOnDirective").getType())).getName()).isEqualTo("Bar");
        assertThat(newSchema.getType("Foo")).isNull();
    }

    @Test
    @DisplayName("has access to common variables")
    public void case3436() {
        var schema = schema(DOCUMENTS.text("case3436-schema"));
        var visitedSchema = new AtomicReference<GraphQLSchema>();
        var visitedCodeRegistry = new AtomicReference<GraphQLCodeRegistry.Builder>();
        var visitor = new SchemaNodeEditor().field((node, context) -> {
            visitedSchema.set(context.getVarFromParents(GraphQLSchema.class));
            visitedCodeRegistry.set(context.getVarFromParents(GraphQLCodeRegistry.Builder.class));
            return TraversalControl.CONTINUE;
        });
        SchemaTransformer.transformSchema(schema, visitor);

        assertThat(visitedSchema.get()).isSameAs(schema);
        assertThat(visitedCodeRegistry.get()).isInstanceOf(GraphQLCodeRegistry.Builder.class);
    }

    @Test
    @DisplayName("deprecation transformation correctly overrides existing deprecated directive reasons")
    public void case3437() {
        var schema = schema(DOCUMENTS.text("case3437-schema"));
        var typeVisitor = new SchemaNodeEditor()
                .field((node, context) -> changeNode(context, node.transform(builder -> builder.deprecate("NEW REASON"))))
                .inputField((node, context) -> changeNode(context, node.transform(builder -> builder.deprecate("NEW REASON"))));
        var newSchema = SchemaTransformer.transformSchema(schema, typeVisitor);

        var newQueryType = newSchema.getObjectType("QueryType");
        var newQueryTypePrinted = new SchemaPrinter().print(newQueryType);
        assertThat(newQueryTypePrinted).isEqualTo(DOCUMENTS.text("case3437-schema-2"));
        var newInterfaceType = newSchema.getType("InterfaceType");
        var newInterfaceTypePrinted = new SchemaPrinter().print(newInterfaceType);
        assertThat(newInterfaceTypePrinted).isEqualTo(DOCUMENTS.text("case3437-schema-3"));
        var newInputType = newSchema.getType("InputType");
        var newInputTypePrinted = new SchemaPrinter().print(newInputType);
        assertThat(newInputTypePrinted).isEqualTo(DOCUMENTS.text("case3437-schema-4"));
    }

    @Test
    @DisplayName("issue 4133 reproduction")
    public void case3438() {
        var sdl = DOCUMENTS.text("case3438-schema");
        var schema = schema(sdl);
        var visitor = new SchemaNodeEditor()
                .field((node, context) -> node.hasAppliedDirective("remove") ? deleteNode(context) : TraversalControl.CONTINUE)
                .object((node, context) -> node.getFields().stream().allMatch(field -> field.hasAppliedDirective("remove"))
                        ? deleteNode(context) : TraversalControl.CONTINUE);
        var newSchema = SchemaTransformer.transformSchemaWithDeletes(schema, visitor);
        var printer = new SchemaPrinter(SchemaPrinter.Options.defaultOptions().includeDirectives(false));
        var newSdl = printer.print(newSchema);

        assertThat(newSdl.trim()).isEqualTo(DOCUMENTS.text("case3438-schema-2").trim());
    }

    @Test
    @DisplayName("issue 4133 - circular references with deletes - fixed with transformSchemaWithDeletes")
    public void case3439() {
        var sdl = DOCUMENTS.text("case3439-schema");
        var schema = schema(sdl);
        var visitor = new SchemaNodeEditor()
                .field((node, context) -> node.hasAppliedDirective("remove") ? deleteNode(context) : TraversalControl.CONTINUE)
                .object((node, context) -> node.getFields().stream().allMatch(field -> field.hasAppliedDirective("remove"))
                        ? deleteNode(context) : TraversalControl.CONTINUE);
        var newSchema = SchemaTransformer.transformSchemaWithDeletes(schema, visitor);
        var printer = new SchemaPrinter(SchemaPrinter.Options.defaultOptions().includeDirectives(false));
        var newSdl = printer.print(newSchema);

        assertThat(newSdl.trim()).isEqualTo(DOCUMENTS.text("case3438-schema-2").trim());
    }

    @Test
    @DisplayName("indirect type references should have their children collected")
    public void case3440() {
        var bar = newObject()
                .name("Bar")
                .field(newFieldDefinition()
                        .name("id")
                        .type(Scalars.GraphQLID)
                        .build())
                .build();
        var foo = newObject()
                .name("Foo")
                .field(newFieldDefinition()
                        .name("bar")
                        .type(bar)
                        .build())
                .build();
        var query = newObject()
                .name("Query")
                .field(newFieldDefinition()
                        .name("foo1")
                        .type(typeRef("Foo"))
                        .build())
                .field(newFieldDefinition()
                        .name("foo2")
                        .type(foo)
                        .build())
                .build();
        var schema = newSchema()
                .query(query)
                .build();
        var visitor = new SchemaNodeEditor().field((node, context) ->
                node.getName().equals("foo2") ? deleteNode(context) : TraversalControl.CONTINUE);
        var newSchema = SchemaTransformer.transformSchemaWithDeletes(schema, visitor);

        assertThat((GraphQLObjectType.class.cast(newSchema.getType("Query"))).getFieldDefinition("foo2")).isNull();
        assertThat((GraphQLObjectType.class.cast(newSchema.getType("Query"))).getFieldDefinition("foo1")).isNotNull();
        assertThat(newSchema.getType("Foo")).isNotNull();
        assertThat(newSchema.getType("Bar")).isNotNull();
    }

    @Test
    @DisplayName("nested indirect type references requiring multiple traversals should have their children collected")
    public void case3441() {
        var leaf = newObject()
                .name("Leaf")
                .field(newFieldDefinition()
                        .name("value")
                        .type(Scalars.GraphQLString)
                        .build())
                .build();
        var level4 = newObject()
                .name("Level4")
                .field(newFieldDefinition()
                        .name("leaf")
                        .type(leaf)
                        .build())
                .build();
        var level3 = newObject()
                .name("Level3")
                .field(newFieldDefinition()
                        .name("level4")
                        .type(level4)
                        .build())
                .build();
        var level2 = newObject()
                .name("Level2")
                .field(newFieldDefinition()
                        .name("level3")
                        .type(typeRef("Level3"))
                        .build())
                .field(newFieldDefinition()
                        .name("level3Direct")
                        .type(level3)
                        .build())
                .build();
        var level1 = newObject()
                .name("Level1")
                .field(newFieldDefinition()
                        .name("level2")
                        .type(level2)
                        .build())
                .build();
        var query = newObject()
                .name("Query")
                .field(newFieldDefinition()
                        .name("level1Indirect")
                        .type(typeRef("Level1"))
                        .build())
                .field(newFieldDefinition()
                        .name("level1Direct")
                        .type(level1)
                        .build())
                .build();
        var schema = newSchema()
                .query(query)
                .build();
        var visitor = new SchemaNodeEditor().field((node, context) -> Set.of("level1Direct", "level3Direct").contains(node.getName())
                ? deleteNode(context) : TraversalControl.CONTINUE);
        var newSchema = SchemaTransformer.transformSchemaWithDeletes(schema, visitor);

        assertThat((GraphQLObjectType.class.cast(newSchema.getType("Query"))).getFieldDefinition("level1Direct")).isNull();
        assertThat((GraphQLObjectType.class.cast(newSchema.getType("Level2"))).getFieldDefinition("level3Direct")).isNull();
        assertThat((GraphQLObjectType.class.cast(newSchema.getType("Query"))).getFieldDefinition("level1Indirect")).isNotNull();
        assertThat((GraphQLObjectType.class.cast(newSchema.getType("Level2"))).getFieldDefinition("level3")).isNotNull();
        assertThat(newSchema.getType("Level1")).isNotNull();
        assertThat(newSchema.getType("Level2")).isNotNull();
        assertThat(newSchema.getType("Level3")).isNotNull();
        assertThat(newSchema.getType("Level4")).isNotNull();
        assertThat(newSchema.getType("Leaf")).isNotNull();
    }

    @Test
    @DisplayName("can modify a built-in directive via schema transformation")
    public void case3443() {
        GraphQLSchema schema = schema(DOCUMENTS.text("case3443-schema"));
        GraphQLSchema newSchema = SchemaTransformer.transformSchema(schema, new SchemaNodeEditor().directive((node, context) -> {
            if (!node.getName().equals("deprecated")) {
                return TraversalControl.CONTINUE;
            }
            var changed = node.transform(builder -> builder.argument(GraphQLArgument.newArgument()
                    .name("deletionDate").type(Scalars.GraphQLString)
                    .description("The date when this field will be removed")));
            return changeNode(context, changed);
        }));

        var deprecatedDirective = newSchema.getDirective("deprecated");
        assertThat(deprecatedDirective).isNotNull();
        assertThat(deprecatedDirective.getArguments().size()).isEqualTo(2);
        assertThat(deprecatedDirective.getArgument("reason")).isNotNull();
        assertThat(deprecatedDirective.getArgument("deletionDate")).isNotNull();
        assertThat(deprecatedDirective.getArgument("deletionDate").getType()).isEqualTo(Scalars.GraphQLString);
        assertThat(newSchema.getDirective("include").getArguments().size()).isEqualTo(1);
        assertThat(newSchema.getDirective("skip").getArguments().size()).isEqualTo(1);
        assertThat(newSchema.getDirective("include")).isNotNull();
        assertThat(newSchema.getDirective("skip")).isNotNull();
        assertThat(newSchema.getDirective("deprecated")).isNotNull();
        assertThat(newSchema.getDirective("specifiedBy")).isNotNull();
        assertThat(newSchema.getDirective("oneOf")).isNotNull();
        assertThat(newSchema.getDirective("defer")).isNotNull();
        assertThat(newSchema.getDirective("experimental_disableErrorPropagation")).isNotNull();
        assertThat(newSchema.getDirectives().size()).isEqualTo(schema.getDirectives().size());
    }

    private static TraversalControl recordName(Set<String> names, GraphQLNamedSchemaElement node) {
        names.add(node.getName());
        return TraversalControl.CONTINUE;
    }

    private static TraversalControl renamedObject(GraphQLObjectType node, TraverserContext<GraphQLSchemaElement> context,
                                                   Map<String, String> replacements) {
        var replacement = replacements.get(node.getName());
        return replacement == null ? TraversalControl.CONTINUE : changeNode(context, node.transform(builder -> builder.name(replacement)));
    }

    private static GraphQLSchema schema(String sdl) {
        return new SchemaGenerator().makeExecutableSchema(new SchemaParser().parse(sdl), RuntimeWiring.MOCKED_WIRING);
    }
}
