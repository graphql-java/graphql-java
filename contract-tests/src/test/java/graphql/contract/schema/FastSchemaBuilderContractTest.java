package graphql.contract.schema;

import graphql.AssertException;
import graphql.Internal;
import graphql.Scalars;
import graphql.contract.helper.ContractFixture;
import graphql.introspection.Introspection;
import graphql.introspection.Introspection.DirectiveLocation;
import graphql.language.EnumValue;
import graphql.schema.GraphQLAppliedDirective;
import graphql.schema.GraphQLAppliedDirectiveArgument;
import graphql.schema.GraphQLArgument;
import graphql.schema.GraphQLCodeRegistry;
import graphql.schema.GraphQLDirective;
import graphql.schema.GraphQLEnumType;
import graphql.schema.GraphQLInputObjectType;
import graphql.schema.GraphQLInterfaceType;
import graphql.schema.GraphQLList;
import graphql.schema.GraphQLNamedSchemaElement;
import graphql.schema.GraphQLNamedType;
import graphql.schema.GraphQLNonNull;
import graphql.schema.GraphQLObjectType;
import graphql.schema.GraphQLSchema;
import graphql.schema.GraphQLTypeReference;
import graphql.schema.GraphQLUnionType;
import graphql.schema.idl.FastSchemaGenerator;
import graphql.schema.idl.RuntimeWiring;
import graphql.schema.idl.SchemaGenerator;
import graphql.schema.idl.SchemaParser;
import graphql.schema.validation.InvalidSchemaException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static graphql.Scalars.GraphQLBoolean;
import static graphql.Scalars.GraphQLInt;
import static graphql.Scalars.GraphQLString;
import static graphql.schema.GraphQLArgument.newArgument;
import static graphql.schema.GraphQLDirective.newDirective;
import static graphql.schema.GraphQLEnumType.newEnum;
import static graphql.schema.GraphQLEnumValueDefinition.newEnumValueDefinition;
import static graphql.schema.GraphQLFieldDefinition.newFieldDefinition;
import static graphql.schema.GraphQLInputObjectField.newInputObjectField;
import static graphql.schema.GraphQLInputObjectType.newInputObject;
import static graphql.schema.GraphQLInterfaceType.newInterface;
import static graphql.schema.GraphQLObjectType.newObject;
import static graphql.schema.GraphQLScalarType.newScalar;
import static graphql.schema.GraphQLTypeReference.typeRef;
import static graphql.schema.GraphQLUnionType.newUnionType;
import static org.assertj.core.api.Assertions.assertThat;

@Internal
public class FastSchemaBuilderContractTest {
    private static final ContractFixture DOCUMENTS = ContractFixture.read(
            "/graphql/contract/schema/fast-schema-builder-documents.yaml");
    private static final Set<String> BUILT_IN_SCALARS = Set.of("String", "Int", "Float", "Boolean", "ID");
    private static final String[] CORE_DIRECTIVES = {"include", "skip", "deprecated", "specifiedBy"};

    @Test
    @DisplayName("additionalTypes contains all types except Query when only Query root exists")
    public void case3072() {
        var sdl = DOCUMENTS.text("case3072-schema");
        var schema = new FastSchemaGenerator().makeExecutableSchema(
            new SchemaParser().parse(sdl),
            RuntimeWiring.MOCKED_WIRING
        );

        var additionalTypeNames = Set.copyOf(names(schema.getAdditionalTypes()));
        assertThat(additionalTypeNames).doesNotContain("Query");
        assertThat(additionalTypeNames).contains("User");
    }

    @Test
    @DisplayName("additionalTypes excludes Query, Mutation, and Subscription root types")
    public void case3073() {
        var sdl = DOCUMENTS.text("case3073-schema");
        var schema = new FastSchemaGenerator().makeExecutableSchema(
            new SchemaParser().parse(sdl),
            RuntimeWiring.MOCKED_WIRING
        );

        var additionalTypeNames = Set.copyOf(names(schema.getAdditionalTypes()));
        assertThat(additionalTypeNames).doesNotContain("Query");
        assertThat(additionalTypeNames).doesNotContain("Mutation");
        assertThat(additionalTypeNames).doesNotContain("Subscription");
        assertThat(additionalTypeNames).contains("User");
    }

    @Test
    @DisplayName("additionalTypes includes types reachable from roots (unlike standard builder)")
    public void case3074() {
        var sdl = DOCUMENTS.text("case3074-schema");
        var schema = new FastSchemaGenerator().makeExecutableSchema(
            new SchemaParser().parse(sdl),
            RuntimeWiring.MOCKED_WIRING
        );

        var additionalTypeNames = Set.copyOf(names(schema.getAdditionalTypes()));
        assertThat(additionalTypeNames).contains("User");
        assertThat(additionalTypeNames).contains("Address");
        assertThat(additionalTypeNames).doesNotContain("Query");
    }

    @Test
    @DisplayName("additionalTypes includes interface implementations")
    public void case3075() {
        var sdl = DOCUMENTS.text("case3075-schema");
        var schema = new FastSchemaGenerator().makeExecutableSchema(
            new SchemaParser().parse(sdl),
            RuntimeWiring.MOCKED_WIRING
        );

        var additionalTypeNames = Set.copyOf(names(schema.getAdditionalTypes()));
        assertThat(additionalTypeNames).contains("Node");
        assertThat(additionalTypeNames).contains("User");
        assertThat(additionalTypeNames).doesNotContain("Query");
    }

    @Test
    @DisplayName("additionalTypes includes enum, input, and scalar types")
    public void case3076() {
        var sdl = DOCUMENTS.text("case3076-schema");
        var schema = new FastSchemaGenerator().makeExecutableSchema(
            new SchemaParser().parse(sdl),
            RuntimeWiring.MOCKED_WIRING
        );

        var additionalTypeNames = Set.copyOf(names(schema.getAdditionalTypes()));
        assertThat(additionalTypeNames).contains("Status");
        assertThat(additionalTypeNames).contains("SearchInput");
        assertThat(additionalTypeNames).doesNotContain("Query");
    }

    @Test
    @DisplayName("additionalTypes with custom root type names")
    public void case3077() {
        var sdl = DOCUMENTS.text("case3077-schema");
        var schema = new FastSchemaGenerator().makeExecutableSchema(
            new SchemaParser().parse(sdl),
            RuntimeWiring.MOCKED_WIRING
        );

        var additionalTypeNames = Set.copyOf(names(schema.getAdditionalTypes()));
        assertThat(additionalTypeNames).doesNotContain("MyQuery");
        assertThat(additionalTypeNames).doesNotContain("MyMutation");
        assertThat(additionalTypeNames).contains("Helper");
    }

    @Test
    @DisplayName("schema with all GraphQL type kinds matches between FastBuilder and standard builder")
    public void case3078() {
        var sdl = DOCUMENTS.text("case3078-schema");
        var dateTimeScalar = newScalar()
                .name("DateTime")
                .coercing(GraphQLString.getCoercing())
                .build();
        var statusEnum = newEnum()
                .name("Status")
                .value("ACTIVE")
                .value("INACTIVE")
                .value("PENDING")
                .build();
        var nodeInterface = newInterface()
                .name("Node")
                .field(newFieldDefinition()
                        .name("id")
                        .type(GraphQLNonNull.nonNull(Scalars.GraphQLID)))
                .build();
        var userInput = newInputObject()
                .name("UserInput")
                .field(newInputObjectField()
                        .name("name")
                        .type(GraphQLNonNull.nonNull(GraphQLString)))
                .field(newInputObjectField()
                        .name("status")
                        .type(typeRef("Status")))
                .build();
        var searchInput = newInputObject()
                .name("SearchInput")
                .field(newInputObjectField()
                        .name("query")
                        .type(GraphQLNonNull.nonNull(GraphQLString)))
                .field(newInputObjectField()
                        .name("limit")
                        .type(GraphQLInt))
                .build();
        var userType = newObject()
                .name("User")
                .withInterface(typeRef("Node"))
                .field(newFieldDefinition()
                        .name("id")
                        .type(GraphQLNonNull.nonNull(Scalars.GraphQLID)))
                .field(newFieldDefinition()
                        .name("name")
                        .type(GraphQLNonNull.nonNull(GraphQLString)))
                .field(newFieldDefinition()
                        .name("posts")
                        .type(GraphQLNonNull.nonNull(GraphQLList.list(GraphQLNonNull.nonNull(typeRef("Post"))))))
                .build();
        var postType = newObject()
                .name("Post")
                .withInterface(typeRef("Node"))
                .field(newFieldDefinition()
                        .name("id")
                        .type(GraphQLNonNull.nonNull(Scalars.GraphQLID)))
                .field(newFieldDefinition()
                        .name("title")
                        .type(GraphQLNonNull.nonNull(GraphQLString)))
                .field(newFieldDefinition()
                        .name("author")
                        .type(GraphQLNonNull.nonNull(typeRef("User"))))
                .build();
        var searchResultUnion = newUnionType()
                .name("SearchResult")
                .possibleType(typeRef("User"))
                .possibleType(typeRef("Post"))
                .build();
        var queryType = newObject()
                .name("Query")
                .field(newFieldDefinition()
                        .name("user")
                        .type(typeRef("User")))
                .field(newFieldDefinition()
                        .name("search")
                        .argument(newArgument()
                                .name("input")
                                .type(typeRef("SearchInput")))
                        .type(typeRef("SearchResult")))
                .field(newFieldDefinition()
                        .name("status")
                        .type(typeRef("Status")))
                .field(newFieldDefinition()
                        .name("timestamp")
                        .type(typeRef("DateTime")))
                .build();
        var mutationType = newObject()
                .name("Mutation")
                .field(newFieldDefinition()
                        .name("updateUser")
                        .argument(newArgument()
                                .name("input")
                                .type(typeRef("UserInput")))
                        .type(typeRef("User")))
                .build();
        var subscriptionType = newObject()
                .name("Subscription")
                .field(newFieldDefinition()
                        .name("userUpdated")
                        .type(typeRef("User")))
                .build();
        var codeRegistry = GraphQLCodeRegistry.newCodeRegistry()
                .typeResolver("Node", env -> null)
                .typeResolver("SearchResult", env -> null);
        var standardSchema = buildSchemaFromSDL(sdl);
        var fastSchema = buildSchemaWithFastBuilder(
                queryType,
                mutationType,
                subscriptionType,
                List.of(dateTimeScalar, statusEnum, nodeInterface, userInput, searchInput, userType, postType, searchResultUnion),
                List.of(),
                codeRegistry
        );

        assertSchemasEquivalent(fastSchema, standardSchema);
    }

    @Test
    @DisplayName("schema with circular type references matches between FastBuilder and standard builder")
    public void case3079() {
        var sdl = DOCUMENTS.text("case3079-schema");
        var personType = newObject()
                .name("Person")
                .field(newFieldDefinition()
                        .name("name")
                        .type(GraphQLNonNull.nonNull(GraphQLString)))
                .field(newFieldDefinition()
                        .name("friends")
                        .type(GraphQLNonNull.nonNull(GraphQLList.list(GraphQLNonNull.nonNull(typeRef("Person"))))))
                .field(newFieldDefinition()
                        .name("bestFriend")
                        .type(typeRef("Person")))
                .build();
        var queryType = newObject()
                .name("Query")
                .field(newFieldDefinition()
                        .name("person")
                        .type(typeRef("Person")))
                .build();
        var standardSchema = buildSchemaFromSDL(sdl);
        var fastSchema = buildSchemaWithFastBuilder(queryType, null, null, List.of(personType));

        assertSchemasEquivalent(fastSchema, standardSchema);
    }

    @Test
    @DisplayName("schema with deeply nested types matches between FastBuilder and standard builder")
    public void case3080() {
        var sdl = DOCUMENTS.text("case3080-schema");
        var level4Type = newObject()
                .name("Level4")
                .field(newFieldDefinition()
                        .name("value")
                        .type(GraphQLNonNull.nonNull(GraphQLString)))
                .field(newFieldDefinition()
                        .name("items")
                        .type(GraphQLNonNull.nonNull(GraphQLList.list(GraphQLNonNull.nonNull(typeRef("Level1"))))))
                .build();
        var level3Type = newObject()
                .name("Level3")
                .field(newFieldDefinition()
                        .name("value")
                        .type(GraphQLNonNull.nonNull(GraphQLString)))
                .field(newFieldDefinition()
                        .name("nested")
                        .type(typeRef("Level4")))
                .build();
        var level2Type = newObject()
                .name("Level2")
                .field(newFieldDefinition()
                        .name("value")
                        .type(GraphQLNonNull.nonNull(GraphQLString)))
                .field(newFieldDefinition()
                        .name("nested")
                        .type(typeRef("Level3")))
                .build();
        var level1Type = newObject()
                .name("Level1")
                .field(newFieldDefinition()
                        .name("value")
                        .type(GraphQLNonNull.nonNull(GraphQLString)))
                .field(newFieldDefinition()
                        .name("nested")
                        .type(typeRef("Level2")))
                .build();
        var queryType = newObject()
                .name("Query")
                .field(newFieldDefinition()
                        .name("data")
                        .type(typeRef("Level1")))
                .build();
        var standardSchema = buildSchemaFromSDL(sdl);
        var fastSchema = buildSchemaWithFastBuilder(
                queryType,
                null,
                null,
                List.of(level1Type, level2Type, level3Type, level4Type)
        );

        assertSchemasEquivalent(fastSchema, standardSchema);
    }

    @Test
    @DisplayName("schema with mutation and subscription types matches between FastBuilder and standard builder")
    public void case3081() {
        var sdl = DOCUMENTS.text("case3081-schema");
        var queryType = newObject()
                .name("Query")
                .field(newFieldDefinition()
                        .name("getValue")
                        .type(GraphQLString))
                .build();
        var mutationType = newObject()
                .name("Mutation")
                .field(newFieldDefinition()
                        .name("setValue")
                        .argument(newArgument()
                                .name("value")
                                .type(GraphQLNonNull.nonNull(GraphQLString)))
                        .type(GraphQLString))
                .field(newFieldDefinition()
                        .name("deleteValue")
                        .type(GraphQLBoolean))
                .build();
        var subscriptionType = newObject()
                .name("Subscription")
                .field(newFieldDefinition()
                        .name("valueChanged")
                        .type(GraphQLString))
                .field(newFieldDefinition()
                        .name("valueDeleted")
                        .type(GraphQLBoolean))
                .build();
        var standardSchema = buildSchemaFromSDL(sdl);
        var fastSchema = buildSchemaWithFastBuilder(queryType, mutationType, subscriptionType);

        assertSchemasEquivalent(fastSchema, standardSchema);
    }

    @Test
    @DisplayName("schema with custom directives matches between FastBuilder and standard builder")
    public void case3082() {
        var sdl = DOCUMENTS.text("case3082-schema");
        var roleEnum = newEnum()
                .name("Role")
                .value("ADMIN")
                .value("USER")
                .value("GUEST")
                .build();
        var authDirective = newDirective()
                .name("auth")
                .validLocation(DirectiveLocation.FIELD_DEFINITION)
                .argument(newArgument()
                        .name("requires")
                        .type(typeRef("Role"))
                        .defaultValueProgrammatic("ADMIN"))
                .build();
        var cacheDirective = newDirective()
                .name("cache")
                .validLocation(DirectiveLocation.FIELD_DEFINITION)
                .argument(newArgument()
                        .name("ttl")
                        .type(GraphQLNonNull.nonNull(GraphQLInt)))
                .build();
        var deprecatedDirective = newDirective()
                .name("deprecated")
                .validLocation(DirectiveLocation.FIELD_DEFINITION)
                .argument(newArgument()
                        .name("reason")
                        .type(GraphQLString)
                        .defaultValueProgrammatic("No longer supported"))
                .build();
        var queryType = newObject()
                .name("Query")
                .field(newFieldDefinition()
                        .name("publicField")
                        .type(GraphQLString))
                .field(newFieldDefinition()
                        .name("protectedField")
                        .type(GraphQLString))
                .field(newFieldDefinition()
                        .name("cachedField")
                        .type(GraphQLString))
                .build();
        var standardSchema = buildSchemaFromSDL(sdl);
        var fastSchema = buildSchemaWithFastBuilder(
                queryType,
                null,
                null,
                List.of(roleEnum),
                List.of(authDirective, cacheDirective, deprecatedDirective)
        );

        assertSchemasEquivalent(fastSchema, standardSchema);
        var fastAuth = fastSchema.getDirective("auth");
        var standardAuth = standardSchema.getDirective("auth");
        assertThat(fastAuth).isNotNull();
        assertThat(standardAuth).isNotNull();
        assertThat(fastAuth.getName()).isEqualTo(standardAuth.getName());
        assertThat(fastAuth.validLocations()).isEqualTo(standardAuth.validLocations());
        assertThat(fastAuth.getArgument("requires")).isNotNull();
        assertThat(standardAuth.getArgument("requires")).isNotNull();
        var fastCache = fastSchema.getDirective("cache");
        var standardCache = standardSchema.getDirective("cache");
        assertThat(fastCache).isNotNull();
        assertThat(standardCache).isNotNull();
        assertThat(fastCache.getName()).isEqualTo(standardCache.getName());
        assertThat(fastCache.getArgument("ttl")).isNotNull();
        assertThat(standardCache.getArgument("ttl")).isNotNull();
    }

    @Test
    @DisplayName("schema with applied directives on types matches between FastBuilder and standard builder")
    public void case3083() {
        var sdl = DOCUMENTS.text("case3083-schema");
        var entityDirective = newDirective()
                .name("entity")
                .validLocation(DirectiveLocation.OBJECT)
                .argument(newArgument()
                        .name("tableName")
                        .type(GraphQLNonNull.nonNull(GraphQLString)))
                .build();
        var deprecatedDirective = newDirective()
                .name("deprecated")
                .validLocations(DirectiveLocation.ENUM, DirectiveLocation.ENUM_VALUE)
                .argument(newArgument()
                        .name("reason")
                        .type(GraphQLString))
                .build();
        var userType = newObject()
                .name("User")
                .field(newFieldDefinition()
                        .name("id")
                        .type(GraphQLNonNull.nonNull(Scalars.GraphQLID)))
                .field(newFieldDefinition()
                        .name("name")
                        .type(GraphQLNonNull.nonNull(GraphQLString)))
                .build();
        var statusEnum = newEnum()
                .name("Status")
                .value("ACTIVE")
                .value("INACTIVE")
                .build();
        var queryType = newObject()
                .name("Query")
                .field(newFieldDefinition()
                        .name("user")
                        .type(typeRef("User")))
                .field(newFieldDefinition()
                        .name("status")
                        .type(typeRef("Status")))
                .build();
        var standardSchema = buildSchemaFromSDL(sdl);
        var fastSchema = buildSchemaWithFastBuilder(
                queryType,
                null,
                null,
                List.of(userType, statusEnum),
                List.of(entityDirective, deprecatedDirective)
        );

        assertSchemasEquivalent(fastSchema, standardSchema);
    }

    @Test
    @DisplayName("schema-level applied directives match between FastBuilder and standard builder")
    public void case3084() {
        var sdl = DOCUMENTS.text("case3084-schema");
        var linkDirective = newDirective()
                .name("link")
                .validLocation(DirectiveLocation.SCHEMA)
                .argument(newArgument()
                        .name("url")
                        .type(GraphQLNonNull.nonNull(GraphQLString)))
                .build();
        var queryType = newObject()
                .name("Query")
                .field(newFieldDefinition()
                        .name("value")
                        .type(GraphQLString))
                .build();
        var standardSchema = buildSchemaFromSDL(sdl);
        var fastSchema = buildSchemaWithFastBuilder(
                queryType,
                null,
                null,
                List.of(),
                List.of(linkDirective)
        );

        assertSchemasEquivalent(fastSchema, standardSchema);
    }

    @Test
    @DisplayName("built-in directives are present in both FastBuilder and standard builder schemas")
    public void case3085() {
        var sdl = DOCUMENTS.text("case3085-schema");
        var queryType = newObject()
                .name("Query")
                .field(newFieldDefinition()
                        .name("value")
                        .type(GraphQLString))
                .build();
        var standardSchema = buildSchemaFromSDL(sdl);
        var fastSchema = buildSchemaWithFastBuilder(queryType);

        assertSchemasEquivalent(fastSchema, standardSchema);
    }

    @Test
    @DisplayName("schema with directives on multiple locations matches between FastBuilder and standard builder")
    public void case3086() {
        var sdl = DOCUMENTS.text("case3086-schema");
        var metaDirective = newDirective()
                .name("meta")
                .validLocations(
                        DirectiveLocation.OBJECT,
                        DirectiveLocation.FIELD_DEFINITION,
                        DirectiveLocation.ARGUMENT_DEFINITION,
                        DirectiveLocation.INTERFACE,
                        DirectiveLocation.UNION,
                        DirectiveLocation.ENUM,
                        DirectiveLocation.INPUT_OBJECT,
                        DirectiveLocation.INPUT_FIELD_DEFINITION
                )
                .argument(newArgument()
                        .name("info")
                        .type(GraphQLNonNull.nonNull(GraphQLString)))
                .build();
        var nodeInterface = newInterface()
                .name("Node")
                .field(newFieldDefinition()
                        .name("id")
                        .type(GraphQLNonNull.nonNull(Scalars.GraphQLID)))
                .build();
        var userType = newObject()
                .name("User")
                .field(newFieldDefinition()
                        .name("name")
                        .type(GraphQLNonNull.nonNull(GraphQLString)))
                .build();
        var postType = newObject()
                .name("Post")
                .field(newFieldDefinition()
                        .name("title")
                        .type(GraphQLNonNull.nonNull(GraphQLString)))
                .build();
        var searchResultUnion = newUnionType()
                .name("SearchResult")
                .possibleType(typeRef("User"))
                .possibleType(typeRef("Post"))
                .build();
        var statusEnum = newEnum()
                .name("Status")
                .value("ACTIVE")
                .value("INACTIVE")
                .build();
        var userInput = newInputObject()
                .name("UserInput")
                .field(newInputObjectField()
                        .name("name")
                        .type(GraphQLNonNull.nonNull(GraphQLString)))
                .build();
        var queryType = newObject()
                .name("Query")
                .field(newFieldDefinition()
                        .name("search")
                        .argument(newArgument()
                                .name("query")
                                .type(GraphQLNonNull.nonNull(GraphQLString)))
                        .argument(newArgument()
                                .name("limit")
                                .type(GraphQLInt))
                        .type(typeRef("SearchResult")))
                .build();
        var codeRegistry = GraphQLCodeRegistry.newCodeRegistry()
                .typeResolver("Node", env -> null)
                .typeResolver("SearchResult", env -> null);
        var standardSchema = buildSchemaFromSDL(sdl);
        var fastSchema = buildSchemaWithFastBuilder(
                queryType,
                null,
                null,
                List.of(nodeInterface, userType, postType, searchResultUnion, statusEnum, userInput),
                List.of(metaDirective),
                codeRegistry
        );

        assertSchemasEquivalent(fastSchema, standardSchema);
        var fastMeta = fastSchema.getDirective("meta");
        var standardMeta = standardSchema.getDirective("meta");
        assertThat(fastMeta).isNotNull();
        assertThat(standardMeta).isNotNull();
        assertThat(fastMeta.getName()).isEqualTo(standardMeta.getName());
        assertThat(Set.copyOf(fastMeta.validLocations())).isEqualTo(Set.copyOf(standardMeta.validLocations()));
    }

    @Test
    @DisplayName("schema with repeatable directives matches between FastBuilder and standard builder")
    public void case3087() {
        var sdl = DOCUMENTS.text("case3087-schema");
        var tagDirective = newDirective()
                .name("tag")
                .repeatable(true)
                .validLocation(DirectiveLocation.FIELD_DEFINITION)
                .argument(newArgument()
                        .name("name")
                        .type(GraphQLNonNull.nonNull(GraphQLString)))
                .build();
        var queryType = newObject()
                .name("Query")
                .field(newFieldDefinition()
                        .name("value")
                        .type(GraphQLString))
                .build();
        var standardSchema = buildSchemaFromSDL(sdl);
        var fastSchema = buildSchemaWithFastBuilder(
                queryType,
                null,
                null,
                List.of(),
                List.of(tagDirective)
        );

        assertSchemasEquivalent(fastSchema, standardSchema);
        var fastTag = fastSchema.getDirective("tag");
        var standardTag = standardSchema.getDirective("tag");
        assertThat(fastTag.isRepeatable()).isEqualTo(standardTag.isRepeatable());
        assertThat(fastTag.isRepeatable()).isEqualTo(true);
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"3088", "3095", "3105", "3106", "3107"})
    public void case3088(String spockId) {
        var sdl = DOCUMENTS.text("case3085-schema");
        var queryType = newObject()
                .name("Query")
                .field(newFieldDefinition()
                        .name("value")
                        .type(GraphQLString))
                .build();
        var standardSchema = buildSchemaFromSDL(sdl);
        var fastSchema = buildSchemaWithFastBuilder(queryType);

        assertSchemasEquivalent(fastSchema, standardSchema);
    }

    @Test
    @DisplayName("single interface with multiple implementations - getImplementations matches in sorted order")
    public void case3089() {
        var sdl = DOCUMENTS.text("case3089-schema");
        var entityInterface = GraphQLInterfaceType.newInterface()
                .name("Entity")
                .field(newFieldDefinition()
                        .name("id")
                        .type(GraphQLString))
                .build();
        var zebraType = newObject()
                .name("Zebra")
                .withInterface(typeRef("Entity"))
                .field(newFieldDefinition()
                        .name("id")
                        .type(GraphQLString))
                .field(newFieldDefinition()
                        .name("stripes")
                        .type(GraphQLString))
                .build();
        var aardvarkType = newObject()
                .name("Aardvark")
                .withInterface(typeRef("Entity"))
                .field(newFieldDefinition()
                        .name("id")
                        .type(GraphQLString))
                .field(newFieldDefinition()
                        .name("tongue")
                        .type(GraphQLString))
                .build();
        var meerkatType = newObject()
                .name("Meerkat")
                .withInterface(typeRef("Entity"))
                .field(newFieldDefinition()
                        .name("id")
                        .type(GraphQLString))
                .field(newFieldDefinition()
                        .name("burrow")
                        .type(GraphQLString))
                .build();
        var queryType = newObject()
                .name("Query")
                .field(newFieldDefinition()
                        .name("entity")
                        .type(entityInterface))
                .build();
        var codeRegistry = GraphQLCodeRegistry.newCodeRegistry()
                .typeResolver("Entity", env -> null);
        var standardSchema = buildSchemaFromSDL(sdl);
        var fastSchema = buildSchemaWithFastBuilder(
                queryType,
                null,
                null,
                List.of(entityInterface, zebraType, aardvarkType, meerkatType),
                List.of(),
                codeRegistry
        );

        assertSchemasEquivalent(fastSchema, standardSchema);
        var fastImpls = names(fastSchema.getImplementations(GraphQLInterfaceType.class.cast(fastSchema.getType("Entity"))));
        var standardImpls = names(standardSchema.getImplementations(GraphQLInterfaceType.class.cast(standardSchema.getType("Entity"))));
        assertThat(fastImpls).isEqualTo(List.of("Aardvark", "Meerkat", "Zebra"));
        assertThat(fastImpls).isEqualTo(standardImpls);
    }

    @Test
    @DisplayName("multiple interfaces with overlapping implementations - all getImplementations match")
    public void case3090() {
        var sdl = DOCUMENTS.text("case3090-schema");
        var nodeInterface = GraphQLInterfaceType.newInterface()
                .name("Node")
                .field(newFieldDefinition()
                        .name("id")
                        .type(GraphQLString))
                .build();
        var namedInterface = GraphQLInterfaceType.newInterface()
                .name("Named")
                .field(newFieldDefinition()
                        .name("name")
                        .type(GraphQLString))
                .build();
        var userType = newObject()
                .name("User")
                .withInterface(typeRef("Node"))
                .withInterface(typeRef("Named"))
                .field(newFieldDefinition()
                        .name("id")
                        .type(GraphQLString))
                .field(newFieldDefinition()
                        .name("name")
                        .type(GraphQLString))
                .field(newFieldDefinition()
                        .name("email")
                        .type(GraphQLString))
                .build();
        var productType = newObject()
                .name("Product")
                .withInterface(typeRef("Node"))
                .withInterface(typeRef("Named"))
                .field(newFieldDefinition()
                        .name("id")
                        .type(GraphQLString))
                .field(newFieldDefinition()
                        .name("name")
                        .type(GraphQLString))
                .field(newFieldDefinition()
                        .name("price")
                        .type(Scalars.GraphQLFloat))
                .build();
        var commentType = newObject()
                .name("Comment")
                .withInterface(typeRef("Node"))
                .field(newFieldDefinition()
                        .name("id")
                        .type(GraphQLString))
                .field(newFieldDefinition()
                        .name("text")
                        .type(GraphQLString))
                .build();
        var queryType = newObject()
                .name("Query")
                .field(newFieldDefinition()
                        .name("node")
                        .type(nodeInterface))
                .field(newFieldDefinition()
                        .name("named")
                        .type(namedInterface))
                .build();
        var codeRegistry = GraphQLCodeRegistry.newCodeRegistry()
                .typeResolver("Node", env -> null)
                .typeResolver("Named", env -> null);
        var standardSchema = buildSchemaFromSDL(sdl);
        var fastSchema = buildSchemaWithFastBuilder(
                queryType,
                null,
                null,
                List.of(nodeInterface, namedInterface, userType, productType, commentType),
                List.of(),
                codeRegistry
        );

        assertSchemasEquivalent(fastSchema, standardSchema);
        var fastNodeImpls = names(fastSchema.getImplementations(GraphQLInterfaceType.class.cast(fastSchema.getType("Node"))));
        var standardNodeImpls = names(standardSchema.getImplementations(GraphQLInterfaceType.class.cast(standardSchema.getType("Node"))));
        assertThat(fastNodeImpls).isEqualTo(List.of("Comment", "Product", "User"));
        assertThat(fastNodeImpls).isEqualTo(standardNodeImpls);
        var fastNamedImpls = names(fastSchema.getImplementations(GraphQLInterfaceType.class.cast(fastSchema.getType("Named"))));
        var standardNamedImpls = names(standardSchema.getImplementations(GraphQLInterfaceType.class.cast(standardSchema.getType("Named"))));
        assertThat(fastNamedImpls).isEqualTo(List.of("Product", "User"));
        assertThat(fastNamedImpls).isEqualTo(standardNamedImpls);
    }

    @Test
    @DisplayName("interface extending interface - getImplementations matches for both interfaces")
    public void case3091() {
        var sdl = DOCUMENTS.text("case3091-schema");
        var nodeInterface = GraphQLInterfaceType.newInterface()
                .name("Node")
                .field(newFieldDefinition()
                        .name("id")
                        .type(GraphQLString))
                .build();
        var namedNodeInterface = GraphQLInterfaceType.newInterface()
                .name("NamedNode")
                .withInterface(typeRef("Node"))
                .field(newFieldDefinition()
                        .name("id")
                        .type(GraphQLString))
                .field(newFieldDefinition()
                        .name("name")
                        .type(GraphQLString))
                .build();
        var personType = newObject()
                .name("Person")
                .withInterface(typeRef("NamedNode"))
                .withInterface(typeRef("Node"))
                .field(newFieldDefinition()
                        .name("id")
                        .type(GraphQLString))
                .field(newFieldDefinition()
                        .name("name")
                        .type(GraphQLString))
                .field(newFieldDefinition()
                        .name("age")
                        .type(Scalars.GraphQLInt))
                .build();
        var organizationType = newObject()
                .name("Organization")
                .withInterface(typeRef("NamedNode"))
                .withInterface(typeRef("Node"))
                .field(newFieldDefinition()
                        .name("id")
                        .type(GraphQLString))
                .field(newFieldDefinition()
                        .name("name")
                        .type(GraphQLString))
                .field(newFieldDefinition()
                        .name("address")
                        .type(GraphQLString))
                .build();
        var documentType = newObject()
                .name("Document")
                .withInterface(typeRef("Node"))
                .field(newFieldDefinition()
                        .name("id")
                        .type(GraphQLString))
                .field(newFieldDefinition()
                        .name("title")
                        .type(GraphQLString))
                .build();
        var queryType = newObject()
                .name("Query")
                .field(newFieldDefinition()
                        .name("node")
                        .type(nodeInterface))
                .field(newFieldDefinition()
                        .name("namedNode")
                        .type(namedNodeInterface))
                .build();
        var codeRegistry = GraphQLCodeRegistry.newCodeRegistry()
                .typeResolver("Node", env -> null)
                .typeResolver("NamedNode", env -> null);
        var standardSchema = buildSchemaFromSDL(sdl);
        var fastSchema = buildSchemaWithFastBuilder(
                queryType,
                null,
                null,
                List.of(nodeInterface, namedNodeInterface, personType, organizationType, documentType),
                List.of(),
                codeRegistry
        );

        assertSchemasEquivalent(fastSchema, standardSchema);
        var fastNodeImpls = names(fastSchema.getImplementations(GraphQLInterfaceType.class.cast(fastSchema.getType("Node"))));
        var standardNodeImpls = names(standardSchema.getImplementations(GraphQLInterfaceType.class.cast(standardSchema.getType("Node"))));
        assertThat(fastNodeImpls).isEqualTo(List.of("Document", "Organization", "Person"));
        assertThat(fastNodeImpls).isEqualTo(standardNodeImpls);
        var fastNamedNodeImpls = names(fastSchema.getImplementations(GraphQLInterfaceType.class.cast(fastSchema.getType("NamedNode"))));
        var standardNamedNodeImpls = names(standardSchema.getImplementations(GraphQLInterfaceType.class.cast(standardSchema.getType("NamedNode"))));
        assertThat(fastNamedNodeImpls).isEqualTo(List.of("Organization", "Person"));
        assertThat(fastNamedNodeImpls).isEqualTo(standardNamedNodeImpls);
    }

    @Test
    @DisplayName("object implementing multiple interfaces - tracked correctly in all interfaces")
    public void case3092() {
        var sdl = DOCUMENTS.text("case3092-schema");
        var entityInterface = GraphQLInterfaceType.newInterface()
                .name("Entity")
                .field(newFieldDefinition()
                        .name("id")
                        .type(GraphQLString))
                .build();
        var timestampedInterface = GraphQLInterfaceType.newInterface()
                .name("Timestamped")
                .field(newFieldDefinition()
                        .name("createdAt")
                        .type(GraphQLString))
                .field(newFieldDefinition()
                        .name("updatedAt")
                        .type(GraphQLString))
                .build();
        var versionedInterface = GraphQLInterfaceType.newInterface()
                .name("Versioned")
                .field(newFieldDefinition()
                        .name("version")
                        .type(Scalars.GraphQLInt))
                .build();
        var articleType = newObject()
                .name("Article")
                .withInterface(typeRef("Entity"))
                .withInterface(typeRef("Timestamped"))
                .withInterface(typeRef("Versioned"))
                .field(newFieldDefinition()
                        .name("id")
                        .type(GraphQLString))
                .field(newFieldDefinition()
                        .name("createdAt")
                        .type(GraphQLString))
                .field(newFieldDefinition()
                        .name("updatedAt")
                        .type(GraphQLString))
                .field(newFieldDefinition()
                        .name("version")
                        .type(Scalars.GraphQLInt))
                .field(newFieldDefinition()
                        .name("title")
                        .type(GraphQLString))
                .build();
        var basicEntityType = newObject()
                .name("BasicEntity")
                .withInterface(typeRef("Entity"))
                .field(newFieldDefinition()
                        .name("id")
                        .type(GraphQLString))
                .build();
        var queryType = newObject()
                .name("Query")
                .field(newFieldDefinition()
                        .name("entity")
                        .type(entityInterface))
                .field(newFieldDefinition()
                        .name("timestamped")
                        .type(timestampedInterface))
                .field(newFieldDefinition()
                        .name("versioned")
                        .type(versionedInterface))
                .build();
        var codeRegistry = GraphQLCodeRegistry.newCodeRegistry()
                .typeResolver("Entity", env -> null)
                .typeResolver("Timestamped", env -> null)
                .typeResolver("Versioned", env -> null);
        var standardSchema = buildSchemaFromSDL(sdl);
        var fastSchema = buildSchemaWithFastBuilder(
                queryType,
                null,
                null,
                List.of(entityInterface, timestampedInterface, versionedInterface, articleType, basicEntityType),
                List.of(),
                codeRegistry
        );

        assertSchemasEquivalent(fastSchema, standardSchema);
        var fastEntityImpls = names(fastSchema.getImplementations(GraphQLInterfaceType.class.cast(fastSchema.getType("Entity"))));
        var standardEntityImpls = names(standardSchema.getImplementations(GraphQLInterfaceType.class.cast(standardSchema.getType("Entity"))));
        assertThat(fastEntityImpls).isEqualTo(List.of("Article", "BasicEntity"));
        assertThat(fastEntityImpls).isEqualTo(standardEntityImpls);
        var fastTimestampedImpls = names(fastSchema.getImplementations(GraphQLInterfaceType.class.cast(fastSchema.getType("Timestamped"))));
        var standardTimestampedImpls = names(standardSchema.getImplementations(GraphQLInterfaceType.class.cast(standardSchema.getType("Timestamped"))));
        assertThat(fastTimestampedImpls).isEqualTo(List.of("Article"));
        assertThat(fastTimestampedImpls).isEqualTo(standardTimestampedImpls);
        var fastVersionedImpls = names(fastSchema.getImplementations(GraphQLInterfaceType.class.cast(fastSchema.getType("Versioned"))));
        var standardVersionedImpls = names(standardSchema.getImplementations(GraphQLInterfaceType.class.cast(standardSchema.getType("Versioned"))));
        assertThat(fastVersionedImpls).isEqualTo(List.of("Article"));
        assertThat(fastVersionedImpls).isEqualTo(standardVersionedImpls);
    }

    @Test
    @DisplayName("many implementations of single interface - alphabetical sort order preserved")
    public void case3093() {
        var sdl = DOCUMENTS.text("case3093-schema");
        var animalInterface = GraphQLInterfaceType.newInterface()
                .name("Animal")
                .field(newFieldDefinition()
                        .name("name")
                        .type(GraphQLString))
                .build();
        var zebraType = newObject()
                .name("Zebra")
                .withInterface(typeRef("Animal"))
                .field(newFieldDefinition()
                        .name("name")
                        .type(GraphQLString))
                .build();
        var yakType = newObject()
                .name("Yak")
                .withInterface(typeRef("Animal"))
                .field(newFieldDefinition()
                        .name("name")
                        .type(GraphQLString))
                .build();
        var wolfType = newObject()
                .name("Wolf")
                .withInterface(typeRef("Animal"))
                .field(newFieldDefinition()
                        .name("name")
                        .type(GraphQLString))
                .build();
        var elephantType = newObject()
                .name("Elephant")
                .withInterface(typeRef("Animal"))
                .field(newFieldDefinition()
                        .name("name")
                        .type(GraphQLString))
                .build();
        var dogType = newObject()
                .name("Dog")
                .withInterface(typeRef("Animal"))
                .field(newFieldDefinition()
                        .name("name")
                        .type(GraphQLString))
                .build();
        var catType = newObject()
                .name("Cat")
                .withInterface(typeRef("Animal"))
                .field(newFieldDefinition()
                        .name("name")
                        .type(GraphQLString))
                .build();
        var bearType = newObject()
                .name("Bear")
                .withInterface(typeRef("Animal"))
                .field(newFieldDefinition()
                        .name("name")
                        .type(GraphQLString))
                .build();
        var aardvarkType = newObject()
                .name("Aardvark")
                .withInterface(typeRef("Animal"))
                .field(newFieldDefinition()
                        .name("name")
                        .type(GraphQLString))
                .build();
        var queryType = newObject()
                .name("Query")
                .field(newFieldDefinition()
                        .name("animal")
                        .type(animalInterface))
                .build();
        var codeRegistry = GraphQLCodeRegistry.newCodeRegistry()
                .typeResolver("Animal", env -> null);
        var standardSchema = buildSchemaFromSDL(sdl);
        var fastSchema = buildSchemaWithFastBuilder(
                queryType,
                null,
                null,
                List.of(animalInterface, zebraType, yakType, wolfType, elephantType, dogType, catType, bearType, aardvarkType),
                List.of(),
                codeRegistry
        );

        assertSchemasEquivalent(fastSchema, standardSchema);
        var fastImpls = names(fastSchema.getImplementations(GraphQLInterfaceType.class.cast(fastSchema.getType("Animal"))));
        var standardImpls = names(standardSchema.getImplementations(GraphQLInterfaceType.class.cast(standardSchema.getType("Animal"))));
        assertThat(fastImpls).isEqualTo(List.of("Aardvark", "Bear", "Cat", "Dog", "Elephant", "Wolf", "Yak", "Zebra"));
        assertThat(fastImpls).isEqualTo(standardImpls);
    }

    @Test
    @DisplayName("interface with no implementations - empty list matches")
    public void case3094() {
        var sdl = DOCUMENTS.text("case3094-schema");
        var unusedInterface = GraphQLInterfaceType.newInterface()
                .name("Unused")
                .field(newFieldDefinition()
                        .name("id")
                        .type(GraphQLString))
                .build();
        var queryType = newObject()
                .name("Query")
                .field(newFieldDefinition()
                        .name("unused")
                        .type(unusedInterface))
                .field(newFieldDefinition()
                        .name("value")
                        .type(GraphQLString))
                .build();
        var codeRegistry = GraphQLCodeRegistry.newCodeRegistry()
                .typeResolver("Unused", env -> null);
        var standardSchema = buildSchemaFromSDL(sdl);
        var fastSchema = buildSchemaWithFastBuilder(
                queryType,
                null,
                null,
                List.of(unusedInterface),
                List.of(),
                codeRegistry
        );

        assertSchemasEquivalent(fastSchema, standardSchema);
        var fastImpls = fastSchema.getImplementations(GraphQLInterfaceType.class.cast(fastSchema.getType("Unused")));
        var standardImpls = standardSchema.getImplementations(GraphQLInterfaceType.class.cast(standardSchema.getType("Unused")));
        assertThat(fastImpls).isEmpty();
        assertThat(standardImpls).isEmpty();
        assertThat(names(fastImpls)).isEqualTo(names(standardImpls));
    }

    @Test
    @DisplayName("scalar type schema matches standard builder")
    public void case3096() {
        var sdl = DOCUMENTS.text("case3096-schema");
        var customScalar = newScalar()
                .name("CustomScalar")
                .coercing(GraphQLString.getCoercing())
                .build();
        var queryType = newObject()
                .name("Query")
                .field(newFieldDefinition()
                        .name("value")
                        .type(customScalar))
                .build();
        var standardSchema = buildSchemaFromSDL(sdl);
        var fastSchema = buildSchemaWithFastBuilder(queryType, null, null, List.of(customScalar));

        assertSchemasEquivalent(fastSchema, standardSchema);
    }

    @Test
    @DisplayName("enum type schema matches standard builder")
    public void case3097() {
        var sdl = DOCUMENTS.text("case3097-schema");
        var statusEnum = newEnum()
                .name("Status")
                .value("ACTIVE")
                .value("INACTIVE")
                .build();
        var queryType = newObject()
                .name("Query")
                .field(newFieldDefinition()
                        .name("status")
                        .type(statusEnum))
                .build();
        var standardSchema = buildSchemaFromSDL(sdl);
        var fastSchema = buildSchemaWithFastBuilder(queryType, null, null, List.of(statusEnum));

        assertSchemasEquivalent(fastSchema, standardSchema);
    }

    @Test
    @DisplayName("built-in directives are added automatically in both builders")
    public void case3098() {
        var sdl = DOCUMENTS.text("case3085-schema");
        var queryType = newObject()
                .name("Query")
                .field(newFieldDefinition()
                        .name("value")
                        .type(GraphQLString))
                .build();
        var standardSchema = buildSchemaFromSDL(sdl);
        var fastSchema = buildSchemaWithFastBuilder(queryType);

        assertSchemasEquivalent(fastSchema, standardSchema);
    }

    @Test
    @DisplayName("mutation and subscription types work correctly in both builders")
    public void case3099() {
        var sdl = DOCUMENTS.text("case3099-schema");
        var queryType = newObject()
                .name("Query")
                .field(newFieldDefinition()
                        .name("value")
                        .type(GraphQLString))
                .build();
        var mutationType = newObject()
                .name("Mutation")
                .field(newFieldDefinition()
                        .name("setValue")
                        .argument(GraphQLArgument.newArgument()
                                .name("input")
                                .type(GraphQLString))
                        .type(GraphQLString))
                .build();
        var subscriptionType = newObject()
                .name("Subscription")
                .field(newFieldDefinition()
                        .name("valueChanged")
                        .type(GraphQLString))
                .build();
        var standardSchema = buildSchemaFromSDL(sdl);
        var fastSchema = buildSchemaWithFastBuilder(queryType, mutationType, subscriptionType);

        assertThat(fastSchema.isSupportingMutations()).isTrue();
        assertThat(standardSchema.isSupportingMutations()).isTrue();
        assertThat(fastSchema.isSupportingSubscriptions()).isTrue();
        assertThat(standardSchema.isSupportingSubscriptions()).isTrue();
        assertSchemasEquivalent(fastSchema, standardSchema);
    }

    @Test
    @DisplayName("schema with only query type works correctly in both builders")
    public void case3100() {
        var sdl = DOCUMENTS.text("case3085-schema");
        var queryType = newObject()
                .name("Query")
                .field(newFieldDefinition()
                        .name("value")
                        .type(GraphQLString))
                .build();
        var standardSchema = buildSchemaFromSDL(sdl);
        var fastSchema = buildSchemaWithFastBuilder(queryType, null, null);

        assertThat(fastSchema.isSupportingMutations()).isFalse();
        assertThat(standardSchema.isSupportingMutations()).isFalse();
        assertThat(fastSchema.isSupportingSubscriptions()).isFalse();
        assertThat(standardSchema.isSupportingSubscriptions()).isFalse();
        assertSchemasEquivalent(fastSchema, standardSchema);
    }

    @Test
    @DisplayName("schema description is preserved in both builders")
    public void case3101() {
        var schemaDescription = "Test schema description";
        var sdl = DOCUMENTS.text("case3101-schema").formatted(schemaDescription);
        var queryType = newObject()
                .name("Query")
                .field(newFieldDefinition()
                        .name("value")
                        .type(GraphQLString))
                .build();
        var standardSchema = buildSchemaFromSDL(sdl);
        var fastSchema = new GraphQLSchema.FastBuilder(
                GraphQLCodeRegistry.newCodeRegistry(), queryType, null, null)
                .description(schemaDescription)
                .build();

        assertThat(fastSchema.getDescription()).isEqualTo(schemaDescription);
        assertThat(standardSchema.getDescription()).isEqualTo(schemaDescription);
        assertSchemasEquivalent(fastSchema, standardSchema);
    }

    @Test
    @DisplayName("schema with mutation but no subscription works correctly")
    public void case3102() {
        var sdl = DOCUMENTS.text("case3102-schema");
        var queryType = newObject()
                .name("Query")
                .field(newFieldDefinition()
                        .name("value")
                        .type(GraphQLString))
                .build();
        var mutationType = newObject()
                .name("Mutation")
                .field(newFieldDefinition()
                        .name("setValue")
                        .argument(GraphQLArgument.newArgument()
                                .name("input")
                                .type(GraphQLString))
                        .type(GraphQLString))
                .build();
        var standardSchema = buildSchemaFromSDL(sdl);
        var fastSchema = buildSchemaWithFastBuilder(queryType, mutationType, null);

        assertThat(fastSchema.isSupportingMutations()).isTrue();
        assertThat(standardSchema.isSupportingMutations()).isTrue();
        assertThat(fastSchema.isSupportingSubscriptions()).isFalse();
        assertThat(standardSchema.isSupportingSubscriptions()).isFalse();
        assertSchemasEquivalent(fastSchema, standardSchema);
    }

    @Test
    @DisplayName("schema with multiple scalar types matches standard builder")
    public void case3103() {
        var sdl = DOCUMENTS.text("case3103-schema");
        var scalar1 = newScalar()
                .name("Scalar1")
                .coercing(GraphQLString.getCoercing())
                .build();
        var scalar2 = newScalar()
                .name("Scalar2")
                .coercing(GraphQLString.getCoercing())
                .build();
        var queryType = newObject()
                .name("Query")
                .field(newFieldDefinition()
                        .name("value1")
                        .type(scalar1))
                .field(newFieldDefinition()
                        .name("value2")
                        .type(scalar2))
                .build();
        var standardSchema = buildSchemaFromSDL(sdl);
        var fastSchema = buildSchemaWithFastBuilder(queryType, null, null, List.of(scalar1, scalar2));

        assertSchemasEquivalent(fastSchema, standardSchema);
        assertThat(fastSchema.getType("Scalar1")).isNotNull();
        assertThat(fastSchema.getType("Scalar2")).isNotNull();
        assertThat(standardSchema.getType("Scalar1")).isNotNull();
        assertThat(standardSchema.getType("Scalar2")).isNotNull();
    }

    @Test
    @DisplayName("schema with multiple enum types matches standard builder")
    public void case3104() {
        var sdl = DOCUMENTS.text("case3104-schema");
        var statusEnum = newEnum()
                .name("Status")
                .value("ACTIVE")
                .value("INACTIVE")
                .build();
        var roleEnum = newEnum()
                .name("Role")
                .value("ADMIN")
                .value("USER")
                .build();
        var queryType = newObject()
                .name("Query")
                .field(newFieldDefinition()
                        .name("status")
                        .type(statusEnum))
                .field(newFieldDefinition()
                        .name("role")
                        .type(roleEnum))
                .build();
        var standardSchema = buildSchemaFromSDL(sdl);
        var fastSchema = buildSchemaWithFastBuilder(queryType, null, null, List.of(statusEnum, roleEnum));

        assertSchemasEquivalent(fastSchema, standardSchema);
        assertThat(fastSchema.getType("Status")).isInstanceOf(GraphQLEnumType.class);
        assertThat(fastSchema.getType("Role")).isInstanceOf(GraphQLEnumType.class);
        assertThat(standardSchema.getType("Status")).isInstanceOf(GraphQLEnumType.class);
        assertThat(standardSchema.getType("Role")).isInstanceOf(GraphQLEnumType.class);
    }

    @Test
    @DisplayName("object type with type reference field resolves correctly")
    public void case3108() {
        var sdl = DOCUMENTS.text("case3108-schema");
        var personType = newObject()
                .name("Person")
                .field(newFieldDefinition()
                        .name("name")
                        .type(GraphQLString))
                .build();
        var queryType = newObject()
                .name("Query")
                .field(newFieldDefinition()
                        .name("person")
                        .type(typeRef("Person")))
                .build();
        var standardSchema = buildSchemaFromSDL(sdl);
        var fastSchema = buildSchemaWithFastBuilder(queryType, null, null, List.of(personType));

        assertSchemasEquivalent(fastSchema, standardSchema);
        var queryField = fastSchema.getQueryType().getFieldDefinition("person");
        assertThat(queryField.getType()).isEqualTo(personType);
    }

    @Test
    @DisplayName("object type with NonNull wrapped type reference resolves correctly")
    public void case3109() {
        var sdl = DOCUMENTS.text("case3109-schema");
        var itemType = newObject()
                .name("Item")
                .field(newFieldDefinition()
                        .name("id")
                        .type(GraphQLString))
                .build();
        var queryType = newObject()
                .name("Query")
                .field(newFieldDefinition()
                        .name("item")
                        .type(GraphQLNonNull.nonNull(typeRef("Item"))))
                .build();
        var standardSchema = buildSchemaFromSDL(sdl);
        var fastSchema = buildSchemaWithFastBuilder(queryType, null, null, List.of(itemType));

        assertSchemasEquivalent(fastSchema, standardSchema);
        var queryField = fastSchema.getQueryType().getFieldDefinition("item");
        var fieldType = queryField.getType();
        assertThat(fieldType).isInstanceOf(GraphQLNonNull.class);
        assertThat(((GraphQLNonNull) fieldType).getWrappedType()).isEqualTo(itemType);
    }

    @Test
    @DisplayName("object type with List wrapped type reference resolves correctly")
    public void case3110() {
        var sdl = DOCUMENTS.text("case3110-schema");
        var userType = newObject()
                .name("User")
                .field(newFieldDefinition()
                        .name("name")
                        .type(GraphQLString))
                .build();
        var queryType = newObject()
                .name("Query")
                .field(newFieldDefinition()
                        .name("users")
                        .type(GraphQLList.list(typeRef("User"))))
                .build();
        var standardSchema = buildSchemaFromSDL(sdl);
        var fastSchema = buildSchemaWithFastBuilder(queryType, null, null, List.of(userType));

        assertSchemasEquivalent(fastSchema, standardSchema);
        var queryField = fastSchema.getQueryType().getFieldDefinition("users");
        var fieldType = queryField.getType();
        assertThat(fieldType).isInstanceOf(GraphQLList.class);
        assertThat(((GraphQLList) fieldType).getWrappedType()).isEqualTo(userType);
    }

    @Test
    @DisplayName("object type field argument with type reference resolves correctly")
    public void case3111() {
        var sdl = DOCUMENTS.text("case3111-schema");
        var filterInput = newInputObject()
                .name("FilterInput")
                .field(newInputObjectField()
                        .name("status")
                        .type(GraphQLString))
                .build();
        var resultType = newObject()
                .name("Result")
                .field(newFieldDefinition()
                        .name("value")
                        .type(GraphQLString))
                .build();
        var queryType = newObject()
                .name("Query")
                .field(newFieldDefinition()
                        .name("search")
                        .argument(newArgument()
                                .name("filter")
                                .type(typeRef("FilterInput")))
                        .type(resultType))
                .build();
        var standardSchema = buildSchemaFromSDL(sdl);
        var fastSchema = buildSchemaWithFastBuilder(queryType, null, null, List.of(filterInput, resultType));

        assertSchemasEquivalent(fastSchema, standardSchema);
        var searchField = fastSchema.getQueryType().getFieldDefinition("search");
        assertThat(searchField.getArgument("filter").getType()).isEqualTo(filterInput);
    }

    @Test
    @DisplayName("interface type with type reference field resolves correctly")
    public void case3112() {
        var sdl = DOCUMENTS.text("case3112-schema");
        var userType = newObject()
                .name("User")
                .field(newFieldDefinition()
                        .name("name")
                        .type(GraphQLString))
                .build();
        var nodeInterface = GraphQLInterfaceType.newInterface()
                .name("Node")
                .field(newFieldDefinition()
                        .name("owner")
                        .type(typeRef("User")))
                .build();
        var queryType = newObject()
                .name("Query")
                .field(newFieldDefinition()
                        .name("node")
                        .type(nodeInterface))
                .build();
        var codeRegistry = GraphQLCodeRegistry.newCodeRegistry()
                .typeResolver("Node", env -> null);
        var standardSchema = buildSchemaFromSDL(sdl);
        var fastSchema = buildSchemaWithFastBuilder(queryType, null, null, List.of(nodeInterface, userType), List.of(), codeRegistry);

        assertSchemasEquivalent(fastSchema, standardSchema);
        var resolvedInterface = GraphQLInterfaceType.class.cast(fastSchema.getType("Node"));
        assertThat(resolvedInterface.getFieldDefinition("owner").getType()).isEqualTo(userType);
    }

    @Test
    @DisplayName("interface field argument with type reference resolves correctly")
    public void case3113() {
        var sdl = DOCUMENTS.text("case3113-schema");
        var filterInput = newInputObject()
                .name("FilterInput")
                .field(newInputObjectField()
                        .name("active")
                        .type(Scalars.GraphQLBoolean))
                .build();
        var searchableInterface = GraphQLInterfaceType.newInterface()
                .name("Searchable")
                .field(newFieldDefinition()
                        .name("search")
                        .argument(newArgument()
                                .name("filter")
                                .type(typeRef("FilterInput")))
                        .type(GraphQLString))
                .build();
        var queryType = newObject()
                .name("Query")
                .field(newFieldDefinition()
                        .name("searchable")
                        .type(searchableInterface))
                .build();
        var codeRegistry = GraphQLCodeRegistry.newCodeRegistry()
                .typeResolver("Searchable", env -> null);
        var standardSchema = buildSchemaFromSDL(sdl);
        var fastSchema = buildSchemaWithFastBuilder(queryType, null, null, List.of(searchableInterface, filterInput), List.of(), codeRegistry);

        assertSchemasEquivalent(fastSchema, standardSchema);
        var resolvedInterface = GraphQLInterfaceType.class.cast(fastSchema.getType("Searchable"));
        assertThat(resolvedInterface.getFieldDefinition("search").getArgument("filter").getType()).isEqualTo(filterInput);
    }

    @Test
    @DisplayName("union type with type reference members resolves correctly")
    public void case3114() {
        var sdl = DOCUMENTS.text("case3114-schema");
        var catType = newObject()
                .name("Cat")
                .field(newFieldDefinition()
                        .name("meow")
                        .type(GraphQLString))
                .build();
        var dogType = newObject()
                .name("Dog")
                .field(newFieldDefinition()
                        .name("bark")
                        .type(GraphQLString))
                .build();
        var petUnion = GraphQLUnionType.newUnionType()
                .name("Pet")
                .possibleType(typeRef("Cat"))
                .possibleType(typeRef("Dog"))
                .build();
        var queryType = newObject()
                .name("Query")
                .field(newFieldDefinition()
                        .name("pet")
                        .type(petUnion))
                .build();
        var codeRegistry = GraphQLCodeRegistry.newCodeRegistry()
                .typeResolver("Pet", env -> null);
        var standardSchema = buildSchemaFromSDL(sdl);
        var fastSchema = buildSchemaWithFastBuilder(queryType, null, null, List.of(catType, dogType, petUnion), List.of(), codeRegistry);

        assertSchemasEquivalent(fastSchema, standardSchema);
        var resolvedPet = GraphQLUnionType.class.cast(fastSchema.getType("Pet"));
        assertThat(Set.copyOf(names(resolvedPet.getTypes()))).isEqualTo(Set.copyOf(List.of("Cat", "Dog")));
        assertThat(resolvedPet.getTypes().get(0)).isIn(List.of(catType, dogType));
        assertThat(resolvedPet.getTypes().get(1)).isIn(List.of(catType, dogType));
    }

    @Test
    @DisplayName("input object with type reference field resolves correctly")
    public void case3115() {
        var sdl = DOCUMENTS.text("case3115-schema");
        var dateTimeScalar = newScalar()
                .name("DateTime")
                .coercing(GraphQLString.getCoercing())
                .build();
        var eventInput = newInputObject()
                .name("EventInput")
                .field(newInputObjectField()
                        .name("name")
                        .type(GraphQLString))
                .field(newInputObjectField()
                        .name("startDate")
                        .type(typeRef("DateTime")))
                .build();
        var queryType = newObject()
                .name("Query")
                .field(newFieldDefinition()
                        .name("createEvent")
                        .argument(newArgument()
                                .name("input")
                                .type(eventInput))
                        .type(GraphQLString))
                .build();
        var standardSchema = buildSchemaFromSDL(sdl);
        var fastSchema = buildSchemaWithFastBuilder(queryType, null, null, List.of(dateTimeScalar, eventInput));

        assertSchemasEquivalent(fastSchema, standardSchema);
        var resolvedInput = GraphQLInputObjectType.class.cast(fastSchema.getType("EventInput"));
        assertThat(resolvedInput.getField("startDate").getType()).isEqualTo(dateTimeScalar);
    }

    @Test
    @DisplayName("input object with nested input object type reference resolves correctly")
    public void case3116() {
        var sdl = DOCUMENTS.text("case3116-schema");
        var addressInput = newInputObject()
                .name("AddressInput")
                .field(newInputObjectField()
                        .name("street")
                        .type(GraphQLString))
                .field(newInputObjectField()
                        .name("city")
                        .type(GraphQLString))
                .build();
        var userInput = newInputObject()
                .name("UserInput")
                .field(newInputObjectField()
                        .name("name")
                        .type(GraphQLString))
                .field(newInputObjectField()
                        .name("address")
                        .type(typeRef("AddressInput")))
                .build();
        var queryType = newObject()
                .name("Query")
                .field(newFieldDefinition()
                        .name("createUser")
                        .argument(newArgument()
                                .name("input")
                                .type(userInput))
                        .type(GraphQLString))
                .build();
        var standardSchema = buildSchemaFromSDL(sdl);
        var fastSchema = buildSchemaWithFastBuilder(queryType, null, null, List.of(addressInput, userInput));

        assertSchemasEquivalent(fastSchema, standardSchema);
        var resolvedUser = GraphQLInputObjectType.class.cast(fastSchema.getType("UserInput"));
        assertThat(resolvedUser.getField("address").getType()).isEqualTo(addressInput);
    }

    @Test
    @DisplayName("directive argument with type reference resolves correctly")
    public void case3117() {
        var sdl = DOCUMENTS.text("case3117-schema");
        var customScalar = newScalar()
                .name("Foo")
                .coercing(GraphQLString.getCoercing())
                .build();
        var directive = newDirective()
                .name("bar")
                .validLocation(Introspection.DirectiveLocation.FIELD)
                .argument(newArgument()
                        .name("arg")
                        .type(typeRef("Foo")))
                .build();
        var queryType = newObject()
                .name("Query")
                .field(newFieldDefinition()
                        .name("value")
                        .type(GraphQLString))
                .build();
        var standardSchema = buildSchemaFromSDL(sdl);
        var fastSchema = buildSchemaWithFastBuilder(queryType, null, null, List.of(customScalar), List.of(directive));

        assertSchemasEquivalent(fastSchema, standardSchema);
        var resolvedDirective = fastSchema.getDirective("bar");
        assertThat(resolvedDirective).isNotNull();
        assertThat(resolvedDirective.getArgument("arg").getType()).isEqualTo(customScalar);
    }

    @Test
    @DisplayName("directive argument with enum type reference resolves correctly")
    public void case3118() {
        var sdl = DOCUMENTS.text("case3118-schema");
        var levelEnum = newEnum()
                .name("LogLevel")
                .value("DEBUG")
                .value("INFO")
                .value("WARN")
                .value("ERROR")
                .build();
        var directive = newDirective()
                .name("log")
                .validLocation(Introspection.DirectiveLocation.FIELD)
                .argument(newArgument()
                        .name("level")
                        .type(typeRef("LogLevel")))
                .build();
        var queryType = newObject()
                .name("Query")
                .field(newFieldDefinition()
                        .name("value")
                        .type(GraphQLString))
                .build();
        var standardSchema = buildSchemaFromSDL(sdl);
        var fastSchema = buildSchemaWithFastBuilder(queryType, null, null, List.of(levelEnum), List.of(directive));

        assertSchemasEquivalent(fastSchema, standardSchema);
        var resolvedDirective = fastSchema.getDirective("log");
        assertThat(resolvedDirective.getArgument("level").getType()).isEqualTo(levelEnum);
    }

    @Test
    @DisplayName("directive argument with input object type reference resolves correctly")
    public void case3119() {
        var sdl = DOCUMENTS.text("case3119-schema");
        var configInput = newInputObject()
                .name("ConfigInput")
                .field(newInputObjectField()
                        .name("enabled")
                        .type(Scalars.GraphQLBoolean))
                .build();
        var directive = newDirective()
                .name("config")
                .validLocation(Introspection.DirectiveLocation.FIELD)
                .argument(newArgument()
                        .name("settings")
                        .type(typeRef("ConfigInput")))
                .build();
        var queryType = newObject()
                .name("Query")
                .field(newFieldDefinition()
                        .name("value")
                        .type(GraphQLString))
                .build();
        var standardSchema = buildSchemaFromSDL(sdl);
        var fastSchema = buildSchemaWithFastBuilder(queryType, null, null, List.of(configInput), List.of(directive));

        assertSchemasEquivalent(fastSchema, standardSchema);
        var resolvedDirective = fastSchema.getDirective("config");
        assertThat(resolvedDirective.getArgument("settings").getType()).isEqualTo(configInput);
    }

    @Test
    @DisplayName("schema applied directive with type reference argument resolves correctly")
    public void case3120() {
        var sdl = DOCUMENTS.text("case3120-schema");
        var directive = newDirective()
                .name("config")
                .validLocation(Introspection.DirectiveLocation.SCHEMA)
                .argument(newArgument()
                        .name("value")
                        .type(GraphQLString))
                .build();
        var appliedDirective = GraphQLAppliedDirective.newDirective()
                .name("config")
                .argument(GraphQLAppliedDirectiveArgument.newArgument()
                        .name("value")
                        .type(GraphQLString)
                        .valueProgrammatic("test"))
                .build();
        var queryType = newObject()
                .name("Query")
                .field(newFieldDefinition()
                        .name("value")
                        .type(GraphQLString))
                .build();
        var builder = new GraphQLSchema.FastBuilder(
                GraphQLCodeRegistry.newCodeRegistry(), queryType, null, null)
                .additionalDirective(directive)
                .withSchemaAppliedDirective(appliedDirective);
        var standardSchema = buildSchemaFromSDL(sdl);
        var fastSchema = builder.build();

        assertSchemasEquivalent(fastSchema, standardSchema);
        var resolved = fastSchema.getSchemaAppliedDirective("config");
        assertThat(resolved.getArgument("value").getType()).isEqualTo(GraphQLString);
    }

    @Test
    @DisplayName("type applied directive with type reference argument resolves correctly")
    public void case3121() {
        var sdl = DOCUMENTS.text("case3121-schema");
        var directive = newDirective()
                .name("myDir")
                .validLocation(Introspection.DirectiveLocation.ENUM)
                .argument(newArgument()
                        .name("arg")
                        .type(GraphQLString))
                .build();
        var appliedDirective = GraphQLAppliedDirective.newDirective()
                .name("myDir")
                .argument(GraphQLAppliedDirectiveArgument.newArgument()
                        .name("arg")
                        .type(GraphQLString)
                        .valueProgrammatic("value"))
                .build();
        var enumType = newEnum()
                .name("Status")
                .value("ACTIVE")
                .withAppliedDirective(appliedDirective)
                .build();
        var queryType = newObject()
                .name("Query")
                .field(newFieldDefinition()
                        .name("status")
                        .type(enumType))
                .build();
        var standardSchema = buildSchemaFromSDL(sdl);
        var fastSchema = buildSchemaWithFastBuilder(queryType, null, null, List.of(enumType), List.of(directive));

        assertSchemasEquivalent(fastSchema, standardSchema);
        var resolvedEnum = GraphQLEnumType.class.cast(fastSchema.getType("Status"));
        var resolvedApplied = resolvedEnum.getAppliedDirective("myDir");
        assertThat(resolvedApplied.getArgument("arg").getType()).isEqualTo(GraphQLString);
    }

    @Test
    @DisplayName("field applied directive with type reference argument resolves correctly")
    public void case3122() {
        var sdl = DOCUMENTS.text("case3122-schema");
        var directive = newDirective()
                .name("fieldMeta")
                .validLocation(Introspection.DirectiveLocation.FIELD_DEFINITION)
                .argument(newArgument()
                        .name("info")
                        .type(GraphQLString))
                .build();
        var appliedDirective = GraphQLAppliedDirective.newDirective()
                .name("fieldMeta")
                .argument(GraphQLAppliedDirectiveArgument.newArgument()
                        .name("info")
                        .type(GraphQLString)
                        .valueProgrammatic("metadata"))
                .build();
        var queryType = newObject()
                .name("Query")
                .field(newFieldDefinition()
                        .name("value")
                        .type(GraphQLString)
                        .withAppliedDirective(appliedDirective))
                .build();
        var standardSchema = buildSchemaFromSDL(sdl);
        var fastSchema = buildSchemaWithFastBuilder(queryType, null, null, List.of(), List.of(directive));

        assertSchemasEquivalent(fastSchema, standardSchema);
        var field = fastSchema.getQueryType().getFieldDefinition("value");
        var resolvedApplied = field.getAppliedDirective("fieldMeta");
        assertThat(resolvedApplied.getArgument("info").getType()).isEqualTo(GraphQLString);
    }

    @Test
    @DisplayName("nested type references with NonNull and List resolve correctly")
    public void case3123() {
        var sdl = DOCUMENTS.text("case3123-schema");
        var innerType = newObject()
                .name("Inner")
                .field(newFieldDefinition()
                        .name("value")
                        .type(GraphQLString))
                .build();
        var outerType = newObject()
                .name("Outer")
                .field(newFieldDefinition()
                        .name("inner")
                        .type(GraphQLNonNull.nonNull(GraphQLList.list(GraphQLNonNull.nonNull(typeRef("Inner"))))))
                .build();
        var queryType = newObject()
                .name("Query")
                .field(newFieldDefinition()
                        .name("outer")
                        .type(outerType))
                .build();
        var standardSchema = buildSchemaFromSDL(sdl);
        var fastSchema = buildSchemaWithFastBuilder(queryType, null, null, List.of(innerType, outerType));

        assertSchemasEquivalent(fastSchema, standardSchema);
        var resolvedOuter = GraphQLObjectType.class.cast(fastSchema.getType("Outer"));
        var fieldType = resolvedOuter.getFieldDefinition("inner").getType();
        assertThat(fieldType).isInstanceOf(GraphQLNonNull.class);
        var listType = ((GraphQLNonNull) fieldType).getWrappedType();
        assertThat(listType).isInstanceOf(GraphQLList.class);
        var itemType = ((GraphQLList) listType).getWrappedType();
        assertThat(itemType).isInstanceOf(GraphQLNonNull.class);
        assertThat(((GraphQLNonNull) itemType).getWrappedType()).isEqualTo(innerType);
    }

    @Test
    @DisplayName("circular type reference resolves correctly")
    public void case3124() {
        var sdl = DOCUMENTS.text("case3124-schema");
        var personType = newObject()
                .name("Person")
                .field(newFieldDefinition()
                        .name("name")
                        .type(GraphQLString))
                .field(newFieldDefinition()
                        .name("friend")
                        .type(typeRef("Person")))
                .build();
        var queryType = newObject()
                .name("Query")
                .field(newFieldDefinition()
                        .name("person")
                        .type(personType))
                .build();
        var standardSchema = buildSchemaFromSDL(sdl);
        var fastSchema = buildSchemaWithFastBuilder(queryType, null, null, List.of(personType));

        assertSchemasEquivalent(fastSchema, standardSchema);
        var resolvedPerson = GraphQLObjectType.class.cast(fastSchema.getType("Person"));
        assertThat(resolvedPerson.getFieldDefinition("friend").getType()).isEqualTo(personType);
    }

    @Test
    @DisplayName("complex schema with multiple type references resolves correctly")
    public void case3125() {
        var sdl = DOCUMENTS.text("case3125-schema");
        var nodeInterface = GraphQLInterfaceType.newInterface()
                .name("Node")
                .field(newFieldDefinition()
                        .name("id")
                        .type(GraphQLString))
                .build();
        var filterInput = newInputObject()
                .name("FilterInput")
                .field(newInputObjectField()
                        .name("active")
                        .type(Scalars.GraphQLBoolean))
                .build();
        var userType = newObject()
                .name("User")
                .withInterface(typeRef("Node"))
                .field(newFieldDefinition()
                        .name("id")
                        .type(GraphQLString))
                .field(newFieldDefinition()
                        .name("name")
                        .type(GraphQLString))
                .build();
        var postType = newObject()
                .name("Post")
                .withInterface(typeRef("Node"))
                .field(newFieldDefinition()
                        .name("id")
                        .type(GraphQLString))
                .field(newFieldDefinition()
                        .name("title")
                        .type(GraphQLString))
                .field(newFieldDefinition()
                        .name("author")
                        .type(typeRef("User")))
                .build();
        var searchResultUnion = GraphQLUnionType.newUnionType()
                .name("SearchResult")
                .possibleType(typeRef("User"))
                .possibleType(typeRef("Post"))
                .build();
        var queryType = newObject()
                .name("Query")
                .field(newFieldDefinition()
                        .name("node")
                        .argument(newArgument()
                                .name("id")
                                .type(GraphQLString))
                        .type(nodeInterface))
                .field(newFieldDefinition()
                        .name("search")
                        .argument(newArgument()
                                .name("filter")
                                .type(typeRef("FilterInput")))
                        .type(GraphQLList.list(typeRef("SearchResult"))))
                .build();
        var codeRegistry = GraphQLCodeRegistry.newCodeRegistry()
                .typeResolver("Node", env -> null)
                .typeResolver("SearchResult", env -> null);
        var standardSchema = buildSchemaFromSDL(sdl);
        var fastSchema = buildSchemaWithFastBuilder(
                queryType, null, null,
                List.of(nodeInterface, filterInput, userType, postType, searchResultUnion),
                List.of(), codeRegistry);

        assertSchemasEquivalent(fastSchema, standardSchema);
        var resolvedUser = GraphQLObjectType.class.cast(fastSchema.getType("User"));
        assertThat(resolvedUser.getInterfaces().get(0)).isEqualTo(nodeInterface);
        var resolvedPost = GraphQLObjectType.class.cast(fastSchema.getType("Post"));
        assertThat(resolvedPost.getFieldDefinition("author").getType()).isEqualTo(userType);
        var resolvedUnion = GraphQLUnionType.class.cast(fastSchema.getType("SearchResult"));
        assertThat(resolvedUnion.getTypes()).anyMatch(it -> it.getName().equals("User"));
        assertThat(resolvedUnion.getTypes()).anyMatch(it -> it.getName().equals("Post"));
        var searchField = fastSchema.getQueryType().getFieldDefinition("search");
        assertThat(searchField.getArgument("filter").getType()).isEqualTo(filterInput);
        var searchReturnType = GraphQLList.class.cast(searchField.getType());
        assertThat(searchReturnType.getWrappedType()).isEqualTo(searchResultUnion);
    }

    @Test
    @DisplayName("typeMap is sorted by name regardless of insertion order")
    public void case3127() {
        var queryType = newObject()
                .name("Query")
                .field(newFieldDefinition().name("value").type(GraphQLString))
                .build();
        var scalars = List.of("Zebra", "Mango", "Apple").stream().map(name -> newScalar().name(name).coercing(GraphQLString.getCoercing()).build()).toList();
        var schema = new GraphQLSchema.FastBuilder(GraphQLCodeRegistry.newCodeRegistry(), queryType, null, null)
                .addTypes(scalars)
                .build();

        var names = List.copyOf(schema.getTypeMap().keySet());
        assertThat(names).isEqualTo(names.stream().sorted().toList());
        assertThat(names(schema.getAdditionalTypes())).isEqualTo(names(schema.getAdditionalTypes()).stream().sorted().toList());
    }

    @Test
    @DisplayName("built-in directives come before additional directives, matching standard Builder")
    public void case3128() {
        var queryType = newObject()
                .name("Query")
                .field(newFieldDefinition().name("value").type(GraphQLString))
                .build();
        var custom = newDirective().name("custom").validLocation(Introspection.DirectiveLocation.FIELD_DEFINITION).build();
        var fastSchema = new GraphQLSchema.FastBuilder(GraphQLCodeRegistry.newCodeRegistry(), queryType, null, null)
                .additionalDirective(custom)
                .build();
        var standardSchema = GraphQLSchema.newSchema()
                .query(queryType)
                .additionalDirective(custom)
                .build();

        assertThat(names(fastSchema.getDirectives())).isEqualTo(names(standardSchema.getDirectives()));
        assertThat(last(names(fastSchema.getDirectives()))).isEqualTo("custom");
    }

    @Test
    @DisplayName("same type instance can be added multiple times")
    public void case3129() {
        var scalar = newScalar()
                .name("MyScalar")
                .coercing(GraphQLString.getCoercing())
                .build();
        var queryType = newObject()
                .name("Query")
                .field(newFieldDefinition()
                        .name("value")
                        .type(scalar))
                .build();
        var codeRegistry = GraphQLCodeRegistry.newCodeRegistry();
        var schema = new GraphQLSchema.FastBuilder(codeRegistry, queryType, null, null)
                .addType(scalar)
                .addType(scalar)
                .build();

        assertThat(schema.getType("MyScalar")).isNotNull();
    }

    @Test
    @DisplayName("query type is required")
    public void case3130() {
        RuntimeException thrown = null;
        try {
            new GraphQLSchema.FastBuilder(GraphQLCodeRegistry.newCodeRegistry(), null, null, null);
        } catch (RuntimeException failure) {
            thrown = failure;
        }
        assertThat(thrown).isInstanceOf(AssertException.class);
    }

    @Test
    @DisplayName("code registry builder is required")
    public void case3131() {
        var queryType = newObject()
                .name("Query")
                .field(newFieldDefinition()
                        .name("value")
                        .type(GraphQLString))
                .build();
        RuntimeException thrown = null;
        try {
            new GraphQLSchema.FastBuilder(null, queryType, null, null);
        } catch (RuntimeException failure) {
            thrown = failure;
        }
        assertThat(thrown).isInstanceOf(AssertException.class);
    }

    @Test
    @DisplayName("additionalTypes accepts collection")
    public void case3132() {
        var scalar1 = newScalar()
                .name("Scalar1")
                .coercing(GraphQLString.getCoercing())
                .build();
        var scalar2 = newScalar()
                .name("Scalar2")
                .coercing(GraphQLString.getCoercing())
                .build();
        var queryType = newObject()
                .name("Query")
                .field(newFieldDefinition()
                        .name("value")
                        .type(GraphQLString))
                .build();
        var codeRegistry = GraphQLCodeRegistry.newCodeRegistry();
        var schema = new GraphQLSchema.FastBuilder(codeRegistry, queryType, null, null)
                .addTypes(List.of(scalar1, scalar2))
                .build();

        assertThat(schema.getType("Scalar1")).isNotNull();
        assertThat(schema.getType("Scalar2")).isNotNull();
    }

    @Test
    @DisplayName("directive with type reference argument resolves correctly")
    public void case3133() {
        var customScalar = newScalar()
                .name("Foo")
                .coercing(GraphQLString.getCoercing())
                .build();
        var directive = newDirective()
                .name("bar")
                .validLocation(Introspection.DirectiveLocation.FIELD)
                .argument(newArgument()
                        .name("arg")
                        .type(typeRef("Foo")))
                .build();
        var queryType = newObject()
                .name("Query")
                .field(newFieldDefinition()
                        .name("value")
                        .type(customScalar))
                .build();
        var schema = new GraphQLSchema.FastBuilder(
                GraphQLCodeRegistry.newCodeRegistry(), queryType, null, null)
                .addType(customScalar)
                .additionalDirective(directive)
                .build();

        var resolvedDirective = schema.getDirective("bar");
        assertThat(resolvedDirective).isNotNull();
        assertThat(resolvedDirective.getArgument("arg").getType()).isEqualTo(customScalar);
    }

    @Test
    @DisplayName("directive with NonNull wrapped type reference resolves correctly")
    public void case3134() {
        var customScalar = newScalar()
                .name("MyScalar")
                .coercing(GraphQLString.getCoercing())
                .build();
        var directive = newDirective()
                .name("myDirective")
                .validLocation(Introspection.DirectiveLocation.FIELD)
                .argument(newArgument()
                        .name("arg")
                        .type(GraphQLNonNull.nonNull(typeRef("MyScalar"))))
                .build();
        var queryType = newObject()
                .name("Query")
                .field(newFieldDefinition()
                        .name("value")
                        .type(GraphQLString))
                .build();
        var schema = new GraphQLSchema.FastBuilder(
                GraphQLCodeRegistry.newCodeRegistry(), queryType, null, null)
                .addType(customScalar)
                .additionalDirective(directive)
                .build();

        var resolvedDirective = schema.getDirective("myDirective");
        var argType = resolvedDirective.getArgument("arg").getType();
        assertThat(argType).isInstanceOf(GraphQLNonNull.class);
        assertThat(((GraphQLNonNull) argType).getWrappedType()).isEqualTo(customScalar);
    }

    @Test
    @DisplayName("directive with List wrapped type reference resolves correctly")
    public void case3135() {
        var customScalar = newScalar()
                .name("ListScalar")
                .coercing(GraphQLString.getCoercing())
                .build();
        var directive = newDirective()
                .name("listDirective")
                .validLocation(Introspection.DirectiveLocation.FIELD)
                .argument(newArgument()
                        .name("args")
                        .type(GraphQLList.list(typeRef("ListScalar"))))
                .build();
        var queryType = newObject()
                .name("Query")
                .field(newFieldDefinition()
                        .name("value")
                        .type(GraphQLString))
                .build();
        var schema = new GraphQLSchema.FastBuilder(
                GraphQLCodeRegistry.newCodeRegistry(), queryType, null, null)
                .addType(customScalar)
                .additionalDirective(directive)
                .build();

        var resolvedDirective = schema.getDirective("listDirective");
        var argType = resolvedDirective.getArgument("args").getType();
        assertThat(argType).isInstanceOf(GraphQLList.class);
        assertThat(((GraphQLList) argType).getWrappedType()).isEqualTo(customScalar);
    }

    @Test
    @DisplayName("same directive instance can be added multiple times")
    public void case3138() {
        var directive = newDirective()
                .name("myDir")
                .validLocation(Introspection.DirectiveLocation.FIELD)
                .build();
        var queryType = newObject()
                .name("Query")
                .field(newFieldDefinition()
                        .name("value")
                        .type(GraphQLString))
                .build();
        var schema = new GraphQLSchema.FastBuilder(
                GraphQLCodeRegistry.newCodeRegistry(), queryType, null, null)
                .additionalDirective(directive)
                .additionalDirective(directive)
                .build();

        assertThat(schema.getDirective("myDir")).isNotNull();
    }

    @Test
    @DisplayName("additionalDirectives accepts collection")
    public void case3139() {
        var directive1 = newDirective()
                .name("dir1")
                .validLocation(Introspection.DirectiveLocation.FIELD)
                .build();
        var directive2 = newDirective()
                .name("dir2")
                .validLocation(Introspection.DirectiveLocation.OBJECT)
                .build();
        var queryType = newObject()
                .name("Query")
                .field(newFieldDefinition()
                        .name("value")
                        .type(GraphQLString))
                .build();
        var schema = new GraphQLSchema.FastBuilder(
                GraphQLCodeRegistry.newCodeRegistry(), queryType, null, null)
                .additionalDirectives(List.of(directive1, directive2))
                .build();

        assertThat(schema.getDirective("dir1")).isNotNull();
        assertThat(schema.getDirective("dir2")).isNotNull();
    }

    @Test
    @DisplayName("directive argument with concrete type (no type reference) works")
    public void case3140() {
        var directive = newDirective()
                .name("withString")
                .validLocation(Introspection.DirectiveLocation.FIELD)
                .argument(newArgument()
                        .name("msg")
                        .type(GraphQLString))
                .build();
        var queryType = newObject()
                .name("Query")
                .field(newFieldDefinition()
                        .name("value")
                        .type(GraphQLString))
                .build();
        var schema = new GraphQLSchema.FastBuilder(
                GraphQLCodeRegistry.newCodeRegistry(), queryType, null, null)
                .additionalDirective(directive)
                .build();

        var resolvedDirective = schema.getDirective("withString");
        assertThat(resolvedDirective.getArgument("msg").getType()).isEqualTo(GraphQLString);
    }

    @Test
    @DisplayName("enum type can be added to schema")
    public void case3141() {
        var statusEnum = newEnum()
                .name("Status")
                .value("ACTIVE")
                .value("INACTIVE")
                .value("PENDING")
                .build();
        var queryType = newObject()
                .name("Query")
                .field(newFieldDefinition()
                        .name("status")
                        .type(statusEnum))
                .build();
        var schema = new GraphQLSchema.FastBuilder(
                GraphQLCodeRegistry.newCodeRegistry(), queryType, null, null)
                .addType(statusEnum)
                .build();

        var resolvedEnum = schema.getType("Status");
        assertThat(resolvedEnum).isInstanceOf(GraphQLEnumType.class);
        assertThat((GraphQLEnumType.class.cast(resolvedEnum)).getValues().size()).isEqualTo(3);
        assertThat((GraphQLEnumType.class.cast(resolvedEnum)).getValue("ACTIVE")).isNotNull();
        assertThat((GraphQLEnumType.class.cast(resolvedEnum)).getValue("INACTIVE")).isNotNull();
        assertThat((GraphQLEnumType.class.cast(resolvedEnum)).getValue("PENDING")).isNotNull();
    }

    @Test
    @DisplayName("directive argument with enum type reference resolves correctly")
    public void case3142() {
        var levelEnum = newEnum()
                .name("LogLevel")
                .value("DEBUG")
                .value("INFO")
                .value("WARN")
                .value("ERROR")
                .build();
        var directive = newDirective()
                .name("log")
                .validLocation(Introspection.DirectiveLocation.FIELD)
                .argument(newArgument()
                        .name("level")
                        .type(typeRef("LogLevel")))
                .build();
        var queryType = newObject()
                .name("Query")
                .field(newFieldDefinition()
                        .name("value")
                        .type(GraphQLString))
                .build();
        var schema = new GraphQLSchema.FastBuilder(
                GraphQLCodeRegistry.newCodeRegistry(), queryType, null, null)
                .addType(levelEnum)
                .additionalDirective(directive)
                .build();

        var resolvedDirective = schema.getDirective("log");
        assertThat(resolvedDirective.getArgument("level").getType()).isEqualTo(levelEnum);
    }

    @Test
    @DisplayName("input object type can be added to schema")
    public void case3143() {
        var inputType = newInputObject()
                .name("CreateUserInput")
                .field(newInputObjectField()
                        .name("name")
                        .type(GraphQLString))
                .field(newInputObjectField()
                        .name("email")
                        .type(GraphQLString))
                .build();
        var queryType = newObject()
                .name("Query")
                .field(newFieldDefinition()
                        .name("createUser")
                        .argument(newArgument()
                                .name("input")
                                .type(inputType))
                        .type(GraphQLString))
                .build();
        var schema = new GraphQLSchema.FastBuilder(
                GraphQLCodeRegistry.newCodeRegistry(), queryType, null, null)
                .addType(inputType)
                .build();

        var resolvedInput = schema.getType("CreateUserInput");
        assertThat(resolvedInput).isInstanceOf(GraphQLInputObjectType.class);
        assertThat((GraphQLInputObjectType.class.cast(resolvedInput)).getField("name")).isNotNull();
        assertThat((GraphQLInputObjectType.class.cast(resolvedInput)).getField("email")).isNotNull();
    }

    @Test
    @DisplayName("input object type with type reference field resolves correctly")
    public void case3144() {
        var customScalar = newScalar()
                .name("DateTime")
                .coercing(GraphQLString.getCoercing())
                .build();
        var inputType = newInputObject()
                .name("EventInput")
                .field(newInputObjectField()
                        .name("name")
                        .type(GraphQLString))
                .field(newInputObjectField()
                        .name("startDate")
                        .type(typeRef("DateTime")))
                .build();
        var queryType = newObject()
                .name("Query")
                .field(newFieldDefinition()
                        .name("createEvent")
                        .argument(newArgument()
                                .name("input")
                                .type(inputType))
                        .type(GraphQLString))
                .build();
        var schema = new GraphQLSchema.FastBuilder(
                GraphQLCodeRegistry.newCodeRegistry(), queryType, null, null)
                .addType(customScalar)
                .addType(inputType)
                .build();

        var resolvedInput = GraphQLInputObjectType.class.cast(schema.getType("EventInput"));
        assertThat(resolvedInput.getField("startDate").getType()).isEqualTo(customScalar);
    }

    @Test
    @DisplayName("input object type with nested input object type reference resolves correctly")
    public void case3145() {
        var addressInput = newInputObject()
                .name("AddressInput")
                .field(newInputObjectField()
                        .name("street")
                        .type(GraphQLString))
                .field(newInputObjectField()
                        .name("city")
                        .type(GraphQLString))
                .build();
        var userInput = newInputObject()
                .name("UserInput")
                .field(newInputObjectField()
                        .name("name")
                        .type(GraphQLString))
                .field(newInputObjectField()
                        .name("address")
                        .type(typeRef("AddressInput")))
                .build();
        var queryType = newObject()
                .name("Query")
                .field(newFieldDefinition()
                        .name("createUser")
                        .argument(newArgument()
                                .name("input")
                                .type(userInput))
                        .type(GraphQLString))
                .build();
        var schema = new GraphQLSchema.FastBuilder(
                GraphQLCodeRegistry.newCodeRegistry(), queryType, null, null)
                .addType(addressInput)
                .addType(userInput)
                .build();

        var resolvedUser = GraphQLInputObjectType.class.cast(schema.getType("UserInput"));
        assertThat(resolvedUser.getField("address").getType()).isEqualTo(addressInput);
    }

    @Test
    @DisplayName("input object type with NonNull wrapped type reference resolves correctly")
    public void case3146() {
        var statusEnum = newEnum()
                .name("Status")
                .value("ACTIVE")
                .value("INACTIVE")
                .build();
        var inputType = newInputObject()
                .name("UpdateInput")
                .field(newInputObjectField()
                        .name("status")
                        .type(GraphQLNonNull.nonNull(typeRef("Status"))))
                .build();
        var queryType = newObject()
                .name("Query")
                .field(newFieldDefinition()
                        .name("update")
                        .argument(newArgument()
                                .name("input")
                                .type(inputType))
                        .type(GraphQLString))
                .build();
        var schema = new GraphQLSchema.FastBuilder(
                GraphQLCodeRegistry.newCodeRegistry(), queryType, null, null)
                .addType(statusEnum)
                .addType(inputType)
                .build();

        var resolvedInput = GraphQLInputObjectType.class.cast(schema.getType("UpdateInput"));
        var fieldType = resolvedInput.getField("status").getType();
        assertThat(fieldType).isInstanceOf(GraphQLNonNull.class);
        assertThat(((GraphQLNonNull) fieldType).getWrappedType()).isEqualTo(statusEnum);
    }

    @Test
    @DisplayName("input object type with List wrapped type reference resolves correctly")
    public void case3147() {
        var tagScalar = newScalar()
                .name("Tag")
                .coercing(GraphQLString.getCoercing())
                .build();
        var inputType = newInputObject()
                .name("PostInput")
                .field(newInputObjectField()
                        .name("title")
                        .type(GraphQLString))
                .field(newInputObjectField()
                        .name("tags")
                        .type(GraphQLList.list(typeRef("Tag"))))
                .build();
        var queryType = newObject()
                .name("Query")
                .field(newFieldDefinition()
                        .name("createPost")
                        .argument(newArgument()
                                .name("input")
                                .type(inputType))
                        .type(GraphQLString))
                .build();
        var schema = new GraphQLSchema.FastBuilder(
                GraphQLCodeRegistry.newCodeRegistry(), queryType, null, null)
                .addType(tagScalar)
                .addType(inputType)
                .build();

        var resolvedInput = GraphQLInputObjectType.class.cast(schema.getType("PostInput"));
        var fieldType = resolvedInput.getField("tags").getType();
        assertThat(fieldType).isInstanceOf(GraphQLList.class);
        assertThat(((GraphQLList) fieldType).getWrappedType()).isEqualTo(tagScalar);
    }

    @Test
    @DisplayName("directive argument can reference input object type")
    public void case3148() {
        var configInput = newInputObject()
                .name("ConfigInput")
                .field(newInputObjectField()
                        .name("enabled")
                        .type(Scalars.GraphQLBoolean))
                .build();
        var directive = newDirective()
                .name("config")
                .validLocation(Introspection.DirectiveLocation.FIELD)
                .argument(newArgument()
                        .name("settings")
                        .type(typeRef("ConfigInput")))
                .build();
        var queryType = newObject()
                .name("Query")
                .field(newFieldDefinition()
                        .name("value")
                        .type(GraphQLString))
                .build();
        var schema = new GraphQLSchema.FastBuilder(
                GraphQLCodeRegistry.newCodeRegistry(), queryType, null, null)
                .addType(configInput)
                .additionalDirective(directive)
                .build();

        var resolvedDirective = schema.getDirective("config");
        assertThat(resolvedDirective.getArgument("settings").getType()).isEqualTo(configInput);
    }

    @Test
    @DisplayName("schema applied directive with type reference argument resolves correctly")
    public void case3149() {
        var configScalar = newScalar()
                .name("ConfigValue")
                .coercing(GraphQLString.getCoercing())
                .build();
        var directive = newDirective()
                .name("config")
                .validLocation(Introspection.DirectiveLocation.SCHEMA)
                .argument(newArgument()
                        .name("value")
                        .type(configScalar))
                .build();
        var appliedDirective = GraphQLAppliedDirective.newDirective()
                .name("config")
                .argument(GraphQLAppliedDirectiveArgument.newArgument()
                        .name("value")
                        .type(typeRef("ConfigValue"))
                        .valueProgrammatic("test"))
                .build();
        var queryType = newObject()
                .name("Query")
                .field(newFieldDefinition()
                        .name("value")
                        .type(GraphQLString))
                .build();
        var schema = new GraphQLSchema.FastBuilder(
                GraphQLCodeRegistry.newCodeRegistry(), queryType, null, null)
                .addType(configScalar)
                .additionalDirective(directive)
                .withSchemaAppliedDirective(appliedDirective)
                .build();

        var resolved = schema.getSchemaAppliedDirective("config");
        assertThat(resolved.getArgument("value").getType()).isEqualTo(configScalar);
    }

    @Test
    @DisplayName("type with applied directive argument type reference resolves correctly")
    public void case3150() {
        var customScalar = newScalar()
                .name("MyScalar")
                .coercing(GraphQLString.getCoercing())
                .build();
        var directive = newDirective()
                .name("myDir")
                .validLocation(Introspection.DirectiveLocation.ENUM)
                .argument(newArgument()
                        .name("arg")
                        .type(customScalar))
                .build();
        var appliedDirective = GraphQLAppliedDirective.newDirective()
                .name("myDir")
                .argument(GraphQLAppliedDirectiveArgument.newArgument()
                        .name("arg")
                        .type(typeRef("MyScalar"))
                        .valueProgrammatic("value"))
                .build();
        var enumType = newEnum()
                .name("Status")
                .value("ACTIVE")
                .withAppliedDirective(appliedDirective)
                .build();
        var queryType = newObject()
                .name("Query")
                .field(newFieldDefinition()
                        .name("status")
                        .type(enumType))
                .build();
        var schema = new GraphQLSchema.FastBuilder(
                GraphQLCodeRegistry.newCodeRegistry(), queryType, null, null)
                .addType(customScalar)
                .addType(enumType)
                .additionalDirective(directive)
                .build();

        var resolvedEnum = GraphQLEnumType.class.cast(schema.getType("Status"));
        var resolvedApplied = resolvedEnum.getAppliedDirective("myDir");
        assertThat(resolvedApplied.getArgument("arg").getType()).isEqualTo(customScalar);
    }

    @Test
    @DisplayName("input object field with applied directive type reference resolves correctly")
    public void case3151() {
        var customScalar = newScalar()
                .name("FieldMeta")
                .coercing(GraphQLString.getCoercing())
                .build();
        var directive = newDirective()
                .name("meta")
                .validLocation(Introspection.DirectiveLocation.INPUT_FIELD_DEFINITION)
                .argument(newArgument()
                        .name("data")
                        .type(customScalar))
                .build();
        var appliedDirective = GraphQLAppliedDirective.newDirective()
                .name("meta")
                .argument(GraphQLAppliedDirectiveArgument.newArgument()
                        .name("data")
                        .type(typeRef("FieldMeta"))
                        .valueProgrammatic("metadata"))
                .build();
        var inputType = newInputObject()
                .name("MyInput")
                .field(newInputObjectField()
                        .name("field1")
                        .type(GraphQLString)
                        .withAppliedDirective(appliedDirective))
                .build();
        var queryType = newObject()
                .name("Query")
                .field(newFieldDefinition()
                        .name("query")
                        .argument(newArgument()
                                .name("input")
                                .type(inputType))
                        .type(GraphQLString))
                .build();
        var schema = new GraphQLSchema.FastBuilder(
                GraphQLCodeRegistry.newCodeRegistry(), queryType, null, null)
                .addType(customScalar)
                .addType(inputType)
                .additionalDirective(directive)
                .build();

        var resolvedInput = GraphQLInputObjectType.class.cast(schema.getType("MyInput"));
        var field = resolvedInput.getField("field1");
        var resolvedApplied = field.getAppliedDirective("meta");
        assertThat(resolvedApplied.getArgument("data").getType()).isEqualTo(customScalar);
    }

    @Test
    @DisplayName("multiple schema applied directives work correctly")
    public void case3152() {
        var queryType = newObject()
                .name("Query")
                .field(newFieldDefinition()
                        .name("value")
                        .type(GraphQLString))
                .build();
        var applied1 = GraphQLAppliedDirective.newDirective()
                .name("dir1")
                .build();
        var applied2 = GraphQLAppliedDirective.newDirective()
                .name("dir2")
                .build();
        var schema = new GraphQLSchema.FastBuilder(
                GraphQLCodeRegistry.newCodeRegistry(), queryType, null, null)
                .withSchemaAppliedDirectives(List.of(applied1, applied2))
                .build();

        assertThat(schema.getSchemaAppliedDirective("dir1")).isNotNull();
        assertThat(schema.getSchemaAppliedDirective("dir2")).isNotNull();
    }

    @Test
    @DisplayName("batch schema applied directives with type reference arguments resolve correctly")
    public void case3153() {
        var configScalar = newScalar()
                .name("ConfigValue")
                .coercing(GraphQLString.getCoercing())
                .build();
        var directive = newDirective()
                .name("config")
                .validLocation(Introspection.DirectiveLocation.SCHEMA)
                .argument(newArgument()
                        .name("value")
                        .type(configScalar))
                .build();
        var applied1 = GraphQLAppliedDirective.newDirective()
                .name("config")
                .argument(GraphQLAppliedDirectiveArgument.newArgument()
                        .name("value")
                        .type(typeRef("ConfigValue"))
                        .valueProgrammatic("test1"))
                .build();
        var applied2 = GraphQLAppliedDirective.newDirective()
                .name("config")
                .argument(GraphQLAppliedDirectiveArgument.newArgument()
                        .name("value")
                        .type(typeRef("ConfigValue"))
                        .valueProgrammatic("test2"))
                .build();
        var queryType = newObject()
                .name("Query")
                .field(newFieldDefinition()
                        .name("value")
                        .type(GraphQLString))
                .build();
        var schema = new GraphQLSchema.FastBuilder(
                GraphQLCodeRegistry.newCodeRegistry(), queryType, null, null)
                .addType(configScalar)
                .additionalDirective(directive)
                .withSchemaAppliedDirectives(List.of(applied1, applied2))
                .build();

        var resolvedDirectives = schema.getSchemaAppliedDirectives("config");
        assertThat(resolvedDirectives.size()).isEqualTo(2);
        assertThat(resolvedDirectives).allMatch(it -> it.getArgument("value").getType() == configScalar);
    }

    @Test
    @DisplayName("object type field with type reference resolves correctly")
    public void case3154() {
        var personType = newObject()
                .name("Person")
                .field(newFieldDefinition()
                        .name("name")
                        .type(GraphQLString))
                .build();
        var queryType = newObject()
                .name("Query")
                .field(newFieldDefinition()
                        .name("person")
                        .type(typeRef("Person")))
                .build();
        var schema = new GraphQLSchema.FastBuilder(
                GraphQLCodeRegistry.newCodeRegistry(), queryType, null, null)
                .addType(personType)
                .build();

        var queryField = schema.getQueryType().getFieldDefinition("person");
        assertThat(queryField.getType()).isEqualTo(personType);
    }

    @Test
    @DisplayName("object type field with NonNull wrapped type reference resolves correctly")
    public void case3155() {
        var itemType = newObject()
                .name("Item")
                .field(newFieldDefinition()
                        .name("id")
                        .type(GraphQLString))
                .build();
        var queryType = newObject()
                .name("Query")
                .field(newFieldDefinition()
                        .name("item")
                        .type(GraphQLNonNull.nonNull(typeRef("Item"))))
                .build();
        var schema = new GraphQLSchema.FastBuilder(
                GraphQLCodeRegistry.newCodeRegistry(), queryType, null, null)
                .addType(itemType)
                .build();

        var queryField = schema.getQueryType().getFieldDefinition("item");
        var fieldType = queryField.getType();
        assertThat(fieldType).isInstanceOf(GraphQLNonNull.class);
        assertThat(((GraphQLNonNull) fieldType).getWrappedType()).isEqualTo(itemType);
    }

    @Test
    @DisplayName("object type field with List wrapped type reference resolves correctly")
    public void case3156() {
        var userType = newObject()
                .name("User")
                .field(newFieldDefinition()
                        .name("name")
                        .type(GraphQLString))
                .build();
        var queryType = newObject()
                .name("Query")
                .field(newFieldDefinition()
                        .name("users")
                        .type(GraphQLList.list(typeRef("User"))))
                .build();
        var schema = new GraphQLSchema.FastBuilder(
                GraphQLCodeRegistry.newCodeRegistry(), queryType, null, null)
                .addType(userType)
                .build();

        var queryField = schema.getQueryType().getFieldDefinition("users");
        var fieldType = queryField.getType();
        assertThat(fieldType).isInstanceOf(GraphQLList.class);
        assertThat(((GraphQLList) fieldType).getWrappedType()).isEqualTo(userType);
    }

    @Test
    @DisplayName("object type implementing interface with type reference resolves correctly")
    public void case3157() {
        var nodeInterface = GraphQLInterfaceType.newInterface()
                .name("Node")
                .field(newFieldDefinition()
                        .name("id")
                        .type(GraphQLString))
                .build();
        var postType = newObject()
                .name("Post")
                .withInterface(typeRef("Node"))
                .field(newFieldDefinition()
                        .name("id")
                        .type(GraphQLString))
                .field(newFieldDefinition()
                        .name("title")
                        .type(GraphQLString))
                .build();
        var queryType = newObject()
                .name("Query")
                .field(newFieldDefinition()
                        .name("post")
                        .type(postType))
                .build();
        var codeRegistry = GraphQLCodeRegistry.newCodeRegistry()
                .typeResolver("Node", env -> null);
        var schema = new GraphQLSchema.FastBuilder(
                codeRegistry, queryType, null, null)
                .addType(nodeInterface)
                .addType(postType)
                .build();

        var resolvedPost = GraphQLObjectType.class.cast(schema.getType("Post"));
        assertThat(resolvedPost.getInterfaces().size()).isEqualTo(1);
        assertThat(resolvedPost.getInterfaces().get(0)).isEqualTo(nodeInterface);
    }

    @Test
    @DisplayName("interface to implementations map is built correctly")
    public void case3158() {
        var entityInterface = GraphQLInterfaceType.newInterface()
                .name("Entity")
                .field(newFieldDefinition()
                        .name("id")
                        .type(GraphQLString))
                .build();
        var userType = newObject()
                .name("User")
                .withInterface(entityInterface)
                .field(newFieldDefinition()
                        .name("id")
                        .type(GraphQLString))
                .field(newFieldDefinition()
                        .name("name")
                        .type(GraphQLString))
                .build();
        var productType = newObject()
                .name("Product")
                .withInterface(entityInterface)
                .field(newFieldDefinition()
                        .name("id")
                        .type(GraphQLString))
                .field(newFieldDefinition()
                        .name("price")
                        .type(GraphQLString))
                .build();
        var queryType = newObject()
                .name("Query")
                .field(newFieldDefinition()
                        .name("entity")
                        .type(entityInterface))
                .build();
        var codeRegistry = GraphQLCodeRegistry.newCodeRegistry()
                .typeResolver("Entity", env -> null);
        var schema = new GraphQLSchema.FastBuilder(
                codeRegistry, queryType, null, null)
                .addType(entityInterface)
                .addType(userType)
                .addType(productType)
                .build();

        var implementations = schema.getImplementations(entityInterface);
        assertThat(implementations.size()).isEqualTo(2);
        assertThat(implementations).anyMatch(it -> it.getName().equals("User"));
        assertThat(implementations).anyMatch(it -> it.getName().equals("Product"));
    }

    @Test
    @DisplayName("object type field argument with type reference resolves correctly")
    public void case3159() {
        var filterInput = newInputObject()
                .name("FilterInput")
                .field(newInputObjectField()
                        .name("status")
                        .type(GraphQLString))
                .build();
        var resultType = newObject()
                .name("Result")
                .field(newFieldDefinition()
                        .name("value")
                        .type(GraphQLString))
                .build();
        var queryType = newObject()
                .name("Query")
                .field(newFieldDefinition()
                        .name("search")
                        .argument(newArgument()
                                .name("filter")
                                .type(typeRef("FilterInput")))
                        .type(resultType))
                .build();
        var schema = new GraphQLSchema.FastBuilder(
                GraphQLCodeRegistry.newCodeRegistry(), queryType, null, null)
                .addType(filterInput)
                .addType(resultType)
                .build();

        var searchField = schema.getQueryType().getFieldDefinition("search");
        assertThat(searchField.getArgument("filter").getType()).isEqualTo(filterInput);
    }

    @Test
    @DisplayName("object type field with applied directive type reference resolves correctly")
    public void case3160() {
        var metaScalar = newScalar()
                .name("FieldMetadata")
                .coercing(GraphQLString.getCoercing())
                .build();
        var directive = newDirective()
                .name("fieldMeta")
                .validLocation(Introspection.DirectiveLocation.FIELD_DEFINITION)
                .argument(newArgument()
                        .name("info")
                        .type(metaScalar))
                .build();
        var appliedDirective = GraphQLAppliedDirective.newDirective()
                .name("fieldMeta")
                .argument(GraphQLAppliedDirectiveArgument.newArgument()
                        .name("info")
                        .type(typeRef("FieldMetadata"))
                        .valueProgrammatic("metadata"))
                .build();
        var queryType = newObject()
                .name("Query")
                .field(newFieldDefinition()
                        .name("value")
                        .type(GraphQLString)
                        .withAppliedDirective(appliedDirective))
                .build();
        var schema = new GraphQLSchema.FastBuilder(
                GraphQLCodeRegistry.newCodeRegistry(), queryType, null, null)
                .addType(metaScalar)
                .additionalDirective(directive)
                .build();

        var field = schema.getQueryType().getFieldDefinition("value");
        var resolvedApplied = field.getAppliedDirective("fieldMeta");
        assertThat(resolvedApplied.getArgument("info").getType()).isEqualTo(metaScalar);
    }

    @Test
    @DisplayName("interface type can be added to schema")
    public void case3163() {
        var nodeInterface = GraphQLInterfaceType.newInterface()
                .name("Node")
                .field(newFieldDefinition()
                        .name("id")
                        .type(GraphQLString))
                .build();
        var queryType = newObject()
                .name("Query")
                .field(newFieldDefinition()
                        .name("node")
                        .type(nodeInterface))
                .build();
        var codeRegistry = GraphQLCodeRegistry.newCodeRegistry()
                .typeResolver("Node", env -> null);
        var schema = new GraphQLSchema.FastBuilder(codeRegistry, queryType, null, null)
                .addType(nodeInterface)
                .build();

        var resolvedInterface = schema.getType("Node");
        assertThat(resolvedInterface).isInstanceOf(GraphQLInterfaceType.class);
        assertThat((GraphQLInterfaceType.class.cast(resolvedInterface)).getFieldDefinition("id")).isNotNull();
    }

    @Test
    @DisplayName("interface type field with type reference resolves correctly")
    public void case3164() {
        var userType = newObject()
                .name("User")
                .field(newFieldDefinition()
                        .name("name")
                        .type(GraphQLString))
                .build();
        var nodeInterface = GraphQLInterfaceType.newInterface()
                .name("Node")
                .field(newFieldDefinition()
                        .name("owner")
                        .type(typeRef("User")))
                .build();
        var queryType = newObject()
                .name("Query")
                .field(newFieldDefinition()
                        .name("node")
                        .type(nodeInterface))
                .build();
        var codeRegistry = GraphQLCodeRegistry.newCodeRegistry()
                .typeResolver("Node", env -> null);
        var schema = new GraphQLSchema.FastBuilder(codeRegistry, queryType, null, null)
                .addType(nodeInterface)
                .addType(userType)
                .build();

        var resolvedInterface = GraphQLInterfaceType.class.cast(schema.getType("Node"));
        assertThat(resolvedInterface.getFieldDefinition("owner").getType()).isEqualTo(userType);
    }

    @Test
    @DisplayName("interface extending interface via type reference resolves correctly")
    public void case3165() {
        var nodeInterface = GraphQLInterfaceType.newInterface()
                .name("Node")
                .field(newFieldDefinition()
                        .name("id")
                        .type(GraphQLString))
                .build();
        var namedNodeInterface = GraphQLInterfaceType.newInterface()
                .name("NamedNode")
                .field(newFieldDefinition()
                        .name("id")
                        .type(GraphQLString))
                .field(newFieldDefinition()
                        .name("name")
                        .type(GraphQLString))
                .withInterface(typeRef("Node"))
                .build();
        var queryType = newObject()
                .name("Query")
                .field(newFieldDefinition()
                        .name("node")
                        .type(nodeInterface))
                .build();
        var codeRegistry = GraphQLCodeRegistry.newCodeRegistry()
                .typeResolver("Node", env -> null)
                .typeResolver("NamedNode", env -> null);
        var schema = new GraphQLSchema.FastBuilder(codeRegistry, queryType, null, null)
                .addType(nodeInterface)
                .addType(namedNodeInterface)
                .build();

        var resolvedNamedNode = GraphQLInterfaceType.class.cast(schema.getType("NamedNode"));
        assertThat(resolvedNamedNode.getInterfaces().size()).isEqualTo(1);
        assertThat(resolvedNamedNode.getInterfaces().get(0)).isEqualTo(nodeInterface);
    }

    @Test
    @DisplayName("interface type resolver from interface is wired to code registry")
    public void case3166() {
        var nodeInterface = GraphQLInterfaceType.newInterface()
                .name("Node")
                .field(newFieldDefinition()
                        .name("id")
                        .type(GraphQLString))
                .typeResolver(env -> null)
                .build();
        var queryType = newObject()
                .name("Query")
                .field(newFieldDefinition()
                        .name("node")
                        .type(nodeInterface))
                .build();
        var codeRegistry = GraphQLCodeRegistry.newCodeRegistry();
        var schema = new GraphQLSchema.FastBuilder(codeRegistry, queryType, null, null)
                .addType(nodeInterface)
                .build();

        var resolvedInterface = GraphQLInterfaceType.class.cast(schema.getType("Node"));
        assertThat(schema.getCodeRegistry().getTypeResolver(resolvedInterface)).isNotNull();
    }

    @Test
    @DisplayName("interface field argument with type reference resolves correctly")
    public void case3167() {
        var filterInput = newInputObject()
                .name("FilterInput")
                .field(newInputObjectField()
                        .name("active")
                        .type(Scalars.GraphQLBoolean))
                .build();
        var searchableInterface = GraphQLInterfaceType.newInterface()
                .name("Searchable")
                .field(newFieldDefinition()
                        .name("search")
                        .argument(newArgument()
                                .name("filter")
                                .type(typeRef("FilterInput")))
                        .type(GraphQLString))
                .build();
        var queryType = newObject()
                .name("Query")
                .field(newFieldDefinition()
                        .name("searchable")
                        .type(searchableInterface))
                .build();
        var codeRegistry = GraphQLCodeRegistry.newCodeRegistry()
                .typeResolver("Searchable", env -> null);
        var schema = new GraphQLSchema.FastBuilder(codeRegistry, queryType, null, null)
                .addType(searchableInterface)
                .addType(filterInput)
                .build();

        var resolvedInterface = GraphQLInterfaceType.class.cast(schema.getType("Searchable"));
        assertThat(resolvedInterface.getFieldDefinition("search").getArgument("filter").getType()).isEqualTo(filterInput);
    }

    @Test
    @DisplayName("interface field with applied directive type reference resolves correctly")
    public void case3169() {
        var metaScalar = newScalar()
                .name("InterfaceMetadata")
                .coercing(GraphQLString.getCoercing())
                .build();
        var directive = newDirective()
                .name("interfaceMeta")
                .validLocation(Introspection.DirectiveLocation.FIELD_DEFINITION)
                .argument(newArgument()
                        .name("info")
                        .type(metaScalar))
                .build();
        var appliedDirective = GraphQLAppliedDirective.newDirective()
                .name("interfaceMeta")
                .argument(GraphQLAppliedDirectiveArgument.newArgument()
                        .name("info")
                        .type(typeRef("InterfaceMetadata"))
                        .valueProgrammatic("metadata"))
                .build();
        var nodeInterface = GraphQLInterfaceType.newInterface()
                .name("Node")
                .field(newFieldDefinition()
                        .name("id")
                        .type(GraphQLString)
                        .withAppliedDirective(appliedDirective))
                .build();
        var queryType = newObject()
                .name("Query")
                .field(newFieldDefinition()
                        .name("node")
                        .type(nodeInterface))
                .build();
        var codeRegistry = GraphQLCodeRegistry.newCodeRegistry()
                .typeResolver("Node", env -> null);
        var schema = new GraphQLSchema.FastBuilder(codeRegistry, queryType, null, null)
                .addType(metaScalar)
                .addType(nodeInterface)
                .additionalDirective(directive)
                .build();

        var resolvedInterface = GraphQLInterfaceType.class.cast(schema.getType("Node"));
        var field = resolvedInterface.getFieldDefinition("id");
        var resolvedApplied = field.getAppliedDirective("interfaceMeta");
        assertThat(resolvedApplied.getArgument("info").getType()).isEqualTo(metaScalar);
    }

    @Test
    @DisplayName("union type can be added to schema")
    public void case3170() {
        var catType = newObject()
                .name("Cat")
                .field(newFieldDefinition()
                        .name("meow")
                        .type(GraphQLString))
                .build();
        var dogType = newObject()
                .name("Dog")
                .field(newFieldDefinition()
                        .name("bark")
                        .type(GraphQLString))
                .build();
        var petUnion = GraphQLUnionType.newUnionType()
                .name("Pet")
                .possibleType(catType)
                .possibleType(dogType)
                .build();
        var queryType = newObject()
                .name("Query")
                .field(newFieldDefinition()
                        .name("pet")
                        .type(petUnion))
                .build();
        var codeRegistry = GraphQLCodeRegistry.newCodeRegistry()
                .typeResolver("Pet", env -> null);
        var schema = new GraphQLSchema.FastBuilder(codeRegistry, queryType, null, null)
                .addType(catType)
                .addType(dogType)
                .addType(petUnion)
                .build();

        var resolvedUnion = schema.getType("Pet");
        assertThat(resolvedUnion).isInstanceOf(GraphQLUnionType.class);
        assertThat((GraphQLUnionType.class.cast(resolvedUnion)).getTypes().size()).isEqualTo(2);
    }

    @Test
    @DisplayName("union type with type reference members resolves correctly")
    public void case3171() {
        var catType = newObject()
                .name("Cat")
                .field(newFieldDefinition()
                        .name("meow")
                        .type(GraphQLString))
                .build();
        var dogType = newObject()
                .name("Dog")
                .field(newFieldDefinition()
                        .name("bark")
                        .type(GraphQLString))
                .build();
        var petUnion = GraphQLUnionType.newUnionType()
                .name("Pet")
                .possibleType(typeRef("Cat"))
                .possibleType(typeRef("Dog"))
                .build();
        var queryType = newObject()
                .name("Query")
                .field(newFieldDefinition()
                        .name("pet")
                        .type(petUnion))
                .build();
        var codeRegistry = GraphQLCodeRegistry.newCodeRegistry()
                .typeResolver("Pet", env -> null);
        var schema = new GraphQLSchema.FastBuilder(codeRegistry, queryType, null, null)
                .addType(catType)
                .addType(dogType)
                .addType(petUnion)
                .build();

        var resolvedPet = GraphQLUnionType.class.cast(schema.getType("Pet"));
        assertThat(Set.copyOf(names(resolvedPet.getTypes()))).isEqualTo(Set.copyOf(List.of("Cat", "Dog")));
        assertThat(resolvedPet.getTypes().get(0)).isIn(List.of(catType, dogType));
        assertThat(resolvedPet.getTypes().get(1)).isIn(List.of(catType, dogType));
    }

    @Test
    @DisplayName("union type resolver from union is wired to code registry")
    public void case3172() {
        var catType = newObject()
                .name("Cat")
                .field(newFieldDefinition()
                        .name("meow")
                        .type(GraphQLString))
                .build();
        var petUnion = GraphQLUnionType.newUnionType()
                .name("Pet")
                .possibleType(catType)
                .typeResolver(env -> null)
                .build();
        var queryType = newObject()
                .name("Query")
                .field(newFieldDefinition()
                        .name("pet")
                        .type(petUnion))
                .build();
        var codeRegistry = GraphQLCodeRegistry.newCodeRegistry();
        var schema = new GraphQLSchema.FastBuilder(codeRegistry, queryType, null, null)
                .addType(catType)
                .addType(petUnion)
                .build();

        var resolvedUnion = GraphQLUnionType.class.cast(schema.getType("Pet"));
        assertThat(schema.getCodeRegistry().getTypeResolver(resolvedUnion)).isNotNull();
    }

    @Test
    @DisplayName("union without type resolver throws error")
    public void case3173() {
        var catType = newObject()
                .name("Cat")
                .field(newFieldDefinition()
                        .name("meow")
                        .type(GraphQLString))
                .build();
        var petUnion = GraphQLUnionType.newUnionType()
                .name("Pet")
                .possibleType(catType)
                .build();
        var queryType = newObject()
                .name("Query")
                .field(newFieldDefinition()
                        .name("pet")
                        .type(petUnion))
                .build();
        RuntimeException e = null;
        try {
            new GraphQLSchema.FastBuilder(
                GraphQLCodeRegistry.newCodeRegistry(), queryType, null, null)
                .addType(catType)
                .addType(petUnion)
                .build();
        } catch (RuntimeException failure) {
            e = failure;
        }
        assertThat(e).isInstanceOf(AssertException.class);
        assertThat(e.getMessage()).contains("MUST provide a type resolver");
        assertThat(e.getMessage()).contains("Pet");
    }

    @Test
    @DisplayName("union with applied directive type reference resolves correctly")
    public void case3175() {
        var metaScalar = newScalar()
                .name("UnionMetadata")
                .coercing(GraphQLString.getCoercing())
                .build();
        var directive = newDirective()
                .name("unionMeta")
                .validLocation(Introspection.DirectiveLocation.UNION)
                .argument(newArgument()
                        .name("info")
                        .type(metaScalar))
                .build();
        var appliedDirective = GraphQLAppliedDirective.newDirective()
                .name("unionMeta")
                .argument(GraphQLAppliedDirectiveArgument.newArgument()
                        .name("info")
                        .type(typeRef("UnionMetadata"))
                        .valueProgrammatic("metadata"))
                .build();
        var catType = newObject()
                .name("Cat")
                .field(newFieldDefinition()
                        .name("meow")
                        .type(GraphQLString))
                .build();
        var petUnion = GraphQLUnionType.newUnionType()
                .name("Pet")
                .possibleType(catType)
                .withAppliedDirective(appliedDirective)
                .build();
        var queryType = newObject()
                .name("Query")
                .field(newFieldDefinition()
                        .name("pet")
                        .type(petUnion))
                .build();
        var codeRegistry = GraphQLCodeRegistry.newCodeRegistry()
                .typeResolver("Pet", env -> null);
        var schema = new GraphQLSchema.FastBuilder(codeRegistry, queryType, null, null)
                .addType(metaScalar)
                .addType(catType)
                .addType(petUnion)
                .additionalDirective(directive)
                .build();

        var resolvedUnion = GraphQLUnionType.class.cast(schema.getType("Pet"));
        var resolvedApplied = resolvedUnion.getAppliedDirective("unionMeta");
        assertThat(resolvedApplied.getArgument("info").getType()).isEqualTo(metaScalar);
    }

    @Test
    @DisplayName("interface without type resolver throws error")
    public void case3176() {
        var nodeInterface = GraphQLInterfaceType.newInterface()
                .name("Node")
                .field(newFieldDefinition()
                        .name("id")
                        .type(GraphQLString))
                .build();
        var queryType = newObject()
                .name("Query")
                .field(newFieldDefinition()
                        .name("node")
                        .type(nodeInterface))
                .build();
        RuntimeException e = null;
        try {
            new GraphQLSchema.FastBuilder(
                GraphQLCodeRegistry.newCodeRegistry(), queryType, null, null)
                .addType(nodeInterface)
                .build();
        } catch (RuntimeException failure) {
            e = failure;
        }
        assertThat(e).isInstanceOf(AssertException.class);
        assertThat(e.getMessage()).contains("MUST provide a type resolver");
        assertThat(e.getMessage()).contains("Node");
    }

    @Test
    @DisplayName("withValidation(false) still requires type resolvers")
    public void case3177() {
        var nodeInterface = GraphQLInterfaceType.newInterface()
                .name("Node")
                .field(newFieldDefinition()
                        .name("id")
                        .type(GraphQLString))
                .build();
        var queryType = newObject()
                .name("Query")
                .field(newFieldDefinition()
                        .name("node")
                        .type(nodeInterface))
                .build();
        RuntimeException e = null;
        try {
            new GraphQLSchema.FastBuilder(
                GraphQLCodeRegistry.newCodeRegistry(), queryType, null, null)
                .addType(nodeInterface)
                .withValidation(false)
                .build();
        } catch (RuntimeException failure) {
            e = failure;
        }
        assertThat(e).isInstanceOf(AssertException.class);
        assertThat(e.getMessage()).contains("MUST provide a type resolver");
    }

    @Test
    @DisplayName("circular type reference resolves correctly")
    public void case3179() {
        var personType = newObject()
                .name("Person")
                .field(newFieldDefinition()
                        .name("name")
                        .type(GraphQLString))
                .field(newFieldDefinition()
                        .name("friend")
                        .type(typeRef("Person")))
                .build();
        var queryType = newObject()
                .name("Query")
                .field(newFieldDefinition()
                        .name("person")
                        .type(personType))
                .build();
        var schema = new GraphQLSchema.FastBuilder(
                GraphQLCodeRegistry.newCodeRegistry(), queryType, null, null)
                .addType(personType)
                .build();

        var resolvedPerson = GraphQLObjectType.class.cast(schema.getType("Person"));
        assertThat(resolvedPerson.getFieldDefinition("friend").getType()).isEqualTo(personType);
    }

    @Test
    @DisplayName("deeply nested type reference resolves correctly")
    public void case3180() {
        var innerType = newObject()
                .name("Inner")
                .field(newFieldDefinition()
                        .name("value")
                        .type(GraphQLString))
                .build();
        var outerType = newObject()
                .name("Outer")
                .field(newFieldDefinition()
                        .name("inner")
                        .type(GraphQLNonNull.nonNull(GraphQLList.list(GraphQLNonNull.nonNull(typeRef("Inner"))))))
                .build();
        var queryType = newObject()
                .name("Query")
                .field(newFieldDefinition()
                        .name("outer")
                        .type(outerType))
                .build();
        var schema = new GraphQLSchema.FastBuilder(
                GraphQLCodeRegistry.newCodeRegistry(), queryType, null, null)
                .addType(innerType)
                .addType(outerType)
                .build();

        var resolvedOuter = GraphQLObjectType.class.cast(schema.getType("Outer"));
        var fieldType = resolvedOuter.getFieldDefinition("inner").getType();
        assertThat(fieldType).isInstanceOf(GraphQLNonNull.class);
        var listType = ((GraphQLNonNull) fieldType).getWrappedType();
        assertThat(listType).isInstanceOf(GraphQLList.class);
        var itemType = ((GraphQLList) listType).getWrappedType();
        assertThat(itemType).isInstanceOf(GraphQLNonNull.class);
        assertThat(((GraphQLNonNull) itemType).getWrappedType()).isEqualTo(innerType);
    }

    @Test
    @DisplayName("complex schema builds correctly")
    public void case3181() {
        var nodeInterface = GraphQLInterfaceType.newInterface()
                .name("Node")
                .field(newFieldDefinition()
                        .name("id")
                        .type(GraphQLString))
                .build();
        var filterInput = newInputObject()
                .name("FilterInput")
                .field(newInputObjectField()
                        .name("active")
                        .type(Scalars.GraphQLBoolean))
                .build();
        var userType = newObject()
                .name("User")
                .withInterface(typeRef("Node"))
                .field(newFieldDefinition()
                        .name("id")
                        .type(GraphQLString))
                .field(newFieldDefinition()
                        .name("name")
                        .type(GraphQLString))
                .build();
        var postType = newObject()
                .name("Post")
                .withInterface(typeRef("Node"))
                .field(newFieldDefinition()
                        .name("id")
                        .type(GraphQLString))
                .field(newFieldDefinition()
                        .name("title")
                        .type(GraphQLString))
                .field(newFieldDefinition()
                        .name("author")
                        .type(typeRef("User")))
                .build();
        var searchResultUnion = GraphQLUnionType.newUnionType()
                .name("SearchResult")
                .possibleType(typeRef("User"))
                .possibleType(typeRef("Post"))
                .build();
        var queryType = newObject()
                .name("Query")
                .field(newFieldDefinition()
                        .name("node")
                        .argument(newArgument()
                                .name("id")
                                .type(GraphQLString))
                        .type(nodeInterface))
                .field(newFieldDefinition()
                        .name("search")
                        .argument(newArgument()
                                .name("filter")
                                .type(typeRef("FilterInput")))
                        .type(GraphQLList.list(typeRef("SearchResult"))))
                .build();
        var codeRegistry = GraphQLCodeRegistry.newCodeRegistry()
                .typeResolver("Node", env -> null)
                .typeResolver("SearchResult", env -> null);
        var schema = new GraphQLSchema.FastBuilder(codeRegistry, queryType, null, null)
                .addType(nodeInterface)
                .addType(filterInput)
                .addType(userType)
                .addType(postType)
                .addType(searchResultUnion)
                .build();

        assertThat(schema.getType("Node")).isInstanceOf(GraphQLInterfaceType.class);
        assertThat(schema.getType("FilterInput")).isInstanceOf(GraphQLInputObjectType.class);
        assertThat(schema.getType("User")).isInstanceOf(GraphQLObjectType.class);
        assertThat(schema.getType("Post")).isInstanceOf(GraphQLObjectType.class);
        assertThat(schema.getType("SearchResult")).isInstanceOf(GraphQLUnionType.class);
        assertThat(schema.getImplementations(GraphQLInterfaceType.class.cast(nodeInterface)).size()).isEqualTo(2);
        assertThat(schema.getImplementations(GraphQLInterfaceType.class.cast(nodeInterface))).anyMatch(it -> it.getName().equals("User"));
        assertThat(schema.getImplementations(GraphQLInterfaceType.class.cast(nodeInterface))).anyMatch(it -> it.getName().equals("Post"));
        var resolvedUser = GraphQLObjectType.class.cast(schema.getType("User"));
        assertThat(resolvedUser.getInterfaces().get(0)).isEqualTo(nodeInterface);
        var resolvedPost = GraphQLObjectType.class.cast(schema.getType("Post"));
        assertThat(resolvedPost.getFieldDefinition("author").getType()).isEqualTo(userType);
        var resolvedUnion = GraphQLUnionType.class.cast(schema.getType("SearchResult"));
        assertThat(resolvedUnion.getTypes()).anyMatch(it -> it.getName().equals("User"));
        assertThat(resolvedUnion.getTypes()).anyMatch(it -> it.getName().equals("Post"));
        var searchField = schema.getQueryType().getFieldDefinition("search");
        assertThat(searchField.getArgument("filter").getType()).isEqualTo(filterInput);
    }

    @Test
    @DisplayName("applied directive on directive definition argument with type-ref enum arg resolves correctly")
    public void case3182() {
        var colorEnum = newEnum()
                .name("Color")
                .value("RED")
                .value("GREEN")
                .build();
        var annotateDirective = newDirective()
                .name("annotate")
                .validLocation(Introspection.DirectiveLocation.ARGUMENT_DEFINITION)
                .argument(newArgument()
                        .name("color")
                        .type(typeRef("Color")))
                .build();
        var appliedAnnotate = GraphQLAppliedDirective.newDirective()
                .name("annotate")
                .argument(GraphQLAppliedDirectiveArgument.newArgument()
                        .name("color")
                        .type(typeRef("Color"))
                        .valueLiteral(new EnumValue("GREEN"))
                        .build())
                .build();
        var mainDirective = newDirective()
                .name("main")
                .validLocation(Introspection.DirectiveLocation.FIELD_DEFINITION)
                .argument(newArgument()
                        .name("arg")
                        .type(GraphQLString)
                        .withAppliedDirective(appliedAnnotate))
                .build();
        var queryType = newObject()
                .name("Query")
                .field(newFieldDefinition()
                        .name("field")
                        .type(GraphQLString))
                .build();
        var schema = new GraphQLSchema.FastBuilder(
                GraphQLCodeRegistry.newCodeRegistry(), queryType, null, null)
                .addType(colorEnum)
                .additionalDirective(annotateDirective)
                .additionalDirective(mainDirective)
                .withValidation(true)
                .build();

        assertThat(schema).isNotNull();
        var resolvedMain = schema.getDirective("main");
        var mainArg = resolvedMain.getArgument("arg");
        var resolvedApplied = mainArg.getAppliedDirective("annotate");
        assertThat(resolvedApplied).isNotNull();
        assertThat(resolvedApplied.getArgument("color").getType()).isNotInstanceOf(GraphQLTypeReference.class);
        assertThat(resolvedApplied.getArgument("color").getType()).isEqualTo(colorEnum);
    }

    @Test
    @DisplayName("applied directive on object type field argument with type-ref enum arg resolves correctly")
    public void case3183() {
        var statusEnum = newEnum()
                .name("Status")
                .value("ACTIVE")
                .value("INACTIVE")
                .build();
        var metaDirective = newDirective()
                .name("meta")
                .validLocation(Introspection.DirectiveLocation.ARGUMENT_DEFINITION)
                .argument(newArgument()
                        .name("status")
                        .type(typeRef("Status")))
                .build();
        var appliedMeta = GraphQLAppliedDirective.newDirective()
                .name("meta")
                .argument(GraphQLAppliedDirectiveArgument.newArgument()
                        .name("status")
                        .type(typeRef("Status"))
                        .valueLiteral(new EnumValue("ACTIVE"))
                        .build())
                .build();
        var queryType = newObject()
                .name("Query")
                .field(newFieldDefinition()
                        .name("field")
                        .type(GraphQLString)
                        .argument(newArgument()
                                .name("arg")
                                .type(GraphQLString)
                                .withAppliedDirective(appliedMeta)))
                .build();
        var schema = new GraphQLSchema.FastBuilder(
                GraphQLCodeRegistry.newCodeRegistry(), queryType, null, null)
                .addType(statusEnum)
                .additionalDirective(metaDirective)
                .withValidation(true)
                .build();

        assertThat(schema).isNotNull();
        var fieldArg = schema.getQueryType().getFieldDefinition("field").getArgument("arg");
        var resolvedApplied = fieldArg.getAppliedDirective("meta");
        assertThat(resolvedApplied).isNotNull();
        assertThat(resolvedApplied.getArgument("status").getType()).isNotInstanceOf(GraphQLTypeReference.class);
        assertThat(resolvedApplied.getArgument("status").getType()).isEqualTo(statusEnum);
    }

    @Test
    @DisplayName("applied directive on interface field argument with type-ref enum arg resolves correctly")
    public void case3184() {
        var statusEnum = newEnum()
                .name("Status")
                .value("ACTIVE")
                .value("INACTIVE")
                .build();
        var metaDirective = newDirective()
                .name("meta")
                .validLocation(Introspection.DirectiveLocation.ARGUMENT_DEFINITION)
                .argument(newArgument()
                        .name("status")
                        .type(typeRef("Status")))
                .build();
        var appliedMeta = GraphQLAppliedDirective.newDirective()
                .name("meta")
                .argument(GraphQLAppliedDirectiveArgument.newArgument()
                        .name("status")
                        .type(typeRef("Status"))
                        .valueLiteral(new EnumValue("ACTIVE"))
                        .build())
                .build();
        var nodeInterface = GraphQLInterfaceType.newInterface()
                .name("Node")
                .typeResolver(environment -> null)
                .field(newFieldDefinition()
                        .name("find")
                        .type(GraphQLString)
                        .argument(newArgument()
                                .name("filter")
                                .type(GraphQLString)
                                .withAppliedDirective(appliedMeta)))
                .build();
        var queryType = newObject()
                .name("Query")
                .field(newFieldDefinition()
                        .name("node")
                        .type(typeRef("Node")))
                .build();
        var schema = new GraphQLSchema.FastBuilder(
                GraphQLCodeRegistry.newCodeRegistry(), queryType, null, null)
                .addType(statusEnum)
                .addType(nodeInterface)
                .additionalDirective(metaDirective)
                .withValidation(true)
                .build();

        assertThat(schema).isNotNull();
        var iface = GraphQLInterfaceType.class.cast(schema.getType("Node"));
        var fieldArg = iface.getFieldDefinition("find").getArgument("filter");
        var resolvedApplied = fieldArg.getAppliedDirective("meta");
        assertThat(resolvedApplied).isNotNull();
        assertThat(resolvedApplied.getArgument("status").getType()).isNotInstanceOf(GraphQLTypeReference.class);
        assertThat(resolvedApplied.getArgument("status").getType()).isEqualTo(statusEnum);
    }

    @Test
    @DisplayName("applied directive on enum value with type-ref enum arg resolves correctly")
    public void case3185() {
        var colorEnum = newEnum()
                .name("Color")
                .value("RED")
                .value("GREEN")
                .build();
        var metaDirective = newDirective()
                .name("meta")
                .validLocation(Introspection.DirectiveLocation.ENUM_VALUE)
                .argument(newArgument()
                        .name("color")
                        .type(typeRef("Color")))
                .build();
        var appliedMeta = GraphQLAppliedDirective.newDirective()
                .name("meta")
                .argument(GraphQLAppliedDirectiveArgument.newArgument()
                        .name("color")
                        .type(typeRef("Color"))
                        .valueLiteral(new EnumValue("GREEN"))
                        .build())
                .build();
        var statusEnum = newEnum()
                .name("Status")
                .value(newEnumValueDefinition()
                        .name("ACTIVE")
                        .value("ACTIVE")
                        .withAppliedDirective(appliedMeta)
                        .build())
                .value("INACTIVE")
                .build();
        var queryType = newObject()
                .name("Query")
                .field(newFieldDefinition()
                        .name("field")
                        .type(GraphQLString))
                .build();
        var schema = new GraphQLSchema.FastBuilder(
                GraphQLCodeRegistry.newCodeRegistry(), queryType, null, null)
                .addType(statusEnum)
                .addType(colorEnum)
                .additionalDirective(metaDirective)
                .withValidation(true)
                .build();

        assertThat(schema).isNotNull();
        var resolvedStatus = GraphQLEnumType.class.cast(schema.getType("Status"));
        var activeValue = resolvedStatus.getValue("ACTIVE");
        var resolvedApplied = activeValue.getAppliedDirective("meta");
        assertThat(resolvedApplied).isNotNull();
        assertThat(resolvedApplied.getArgument("color").getType()).isNotInstanceOf(GraphQLTypeReference.class);
        assertThat(resolvedApplied.getArgument("color").getType()).isEqualTo(colorEnum);
    }

    @Test
    @DisplayName("applied directive on directive definition with type-ref enum arg resolves correctly")
    public void case3186() {
        var colorEnum = newEnum()
                .name("Color")
                .value("RED")
                .value("GREEN")
                .build();
        var metaDirective = newDirective()
                .name("meta")
                .validLocation(Introspection.DirectiveLocation.DIRECTIVE_DEFINITION)
                .argument(newArgument()
                        .name("color")
                        .type(typeRef("Color")))
                .build();
        var appliedMeta = GraphQLAppliedDirective.newDirective()
                .name("meta")
                .argument(GraphQLAppliedDirectiveArgument.newArgument()
                        .name("color")
                        .type(typeRef("Color"))
                        .valueLiteral(new EnumValue("GREEN"))
                        .build())
                .build();
        var targetDirective = newDirective()
                .name("target")
                .validLocation(Introspection.DirectiveLocation.FIELD_DEFINITION)
                .withAppliedDirective(appliedMeta)
                .build();
        var queryType = newObject()
                .name("Query")
                .field(newFieldDefinition()
                        .name("field")
                        .type(GraphQLString))
                .build();
        var schema = new GraphQLSchema.FastBuilder(
                GraphQLCodeRegistry.newCodeRegistry(), queryType, null, null)
                .addType(colorEnum)
                .additionalDirective(metaDirective)
                .additionalDirective(targetDirective)
                .withValidation(true)
                .build();

        assertThat(schema).isNotNull();
        var resolvedTarget = schema.getDirective("target");
        var resolvedApplied = resolvedTarget.getAppliedDirective("meta");
        assertThat(resolvedApplied).isNotNull();
        assertThat(resolvedApplied.getArgument("color").getType()).isNotInstanceOf(GraphQLTypeReference.class);
        assertThat(resolvedApplied.getArgument("color").getType()).isEqualTo(colorEnum);
    }

    @Test
    @DisplayName("legacy directive on directive definition with type-ref enum arg resolves correctly")
    public void case3187() {
        var colorEnum = newEnum()
                .name("Color")
                .value("RED")
                .value("GREEN")
                .build();
        var legacyMeta = newDirective()
                .name("meta")
                .validLocation(Introspection.DirectiveLocation.DIRECTIVE_DEFINITION)
                .argument(newArgument()
                        .name("color")
                        .type(typeRef("Color"))
                        .valueLiteral(new EnumValue("GREEN")))
                .build();
        var targetDirective = newDirective()
                .name("target")
                .validLocation(Introspection.DirectiveLocation.FIELD_DEFINITION)
                .withDirective(legacyMeta)
                .build();
        var queryType = newObject()
                .name("Query")
                .field(newFieldDefinition()
                        .name("field")
                        .type(GraphQLString))
                .build();
        var schema = new GraphQLSchema.FastBuilder(
                GraphQLCodeRegistry.newCodeRegistry(), queryType, null, null)
                .addType(colorEnum)
                .additionalDirective(targetDirective)
                .build();

        assertThat(schema).isNotNull();
        var resolvedTarget = schema.getDirective("target");
        var resolvedLegacy = resolvedTarget.getDirective("meta");
        assertThat(resolvedLegacy).isNotNull();
        assertThat(resolvedLegacy.getArgument("color").getType()).isNotInstanceOf(GraphQLTypeReference.class);
        assertThat(resolvedLegacy.getArgument("color").getType()).isEqualTo(colorEnum);
    }

    @Test
    @DisplayName("legacy directive on object type with type-ref enum arg resolves correctly")
    public void case3188() {
        var colorEnum = newEnum()
                .name("Color")
                .value("RED")
                .value("GREEN")
                .build();
        var legacyMeta = newDirective()
                .name("meta")
                .validLocation(Introspection.DirectiveLocation.OBJECT)
                .argument(newArgument()
                        .name("color")
                        .type(typeRef("Color"))
                        .valueLiteral(new EnumValue("GREEN")))
                .build();
        var queryType = newObject()
                .name("Query")
                .withDirective(legacyMeta)
                .field(newFieldDefinition()
                        .name("field")
                        .type(GraphQLString))
                .build();
        var schema = new GraphQLSchema.FastBuilder(
                GraphQLCodeRegistry.newCodeRegistry(), queryType, null, null)
                .addType(colorEnum)
                .build();

        assertThat(schema).isNotNull();
        var resolvedLegacy = schema.getQueryType().getDirective("meta");
        assertThat(resolvedLegacy).isNotNull();
        assertThat(resolvedLegacy.getArgument("color").getType()).isNotInstanceOf(GraphQLTypeReference.class);
        assertThat(resolvedLegacy.getArgument("color").getType()).isEqualTo(colorEnum);
    }

    private static GraphQLSchema buildSchemaFromSDL(String sdl) {
        return new SchemaGenerator().makeExecutableSchema(new SchemaParser().parse(sdl), RuntimeWiring.MOCKED_WIRING);
    }

    private static GraphQLSchema buildSchemaWithFastBuilder(GraphQLObjectType query) {
        return buildSchemaWithFastBuilder(query, null, null, List.of(), List.of(), GraphQLCodeRegistry.newCodeRegistry());
    }

    private static GraphQLSchema buildSchemaWithFastBuilder(GraphQLObjectType query, GraphQLObjectType mutation,
                                                            GraphQLObjectType subscription) {
        return buildSchemaWithFastBuilder(query, mutation, subscription, List.of());
    }

    private static GraphQLSchema buildSchemaWithFastBuilder(GraphQLObjectType query, GraphQLObjectType mutation,
                                                            GraphQLObjectType subscription, List<GraphQLNamedType> types) {
        return buildSchemaWithFastBuilder(query, mutation, subscription, types, List.of(), GraphQLCodeRegistry.newCodeRegistry());
    }

    private static GraphQLSchema buildSchemaWithFastBuilder(GraphQLObjectType query, GraphQLObjectType mutation,
                                                            GraphQLObjectType subscription, List<GraphQLNamedType> types,
                                                            List<GraphQLDirective> directives) {
        return buildSchemaWithFastBuilder(query, mutation, subscription, types, directives, GraphQLCodeRegistry.newCodeRegistry());
    }

    private static GraphQLSchema buildSchemaWithFastBuilder(GraphQLObjectType query, GraphQLObjectType mutation,
                                                            GraphQLObjectType subscription, List<GraphQLNamedType> types,
                                                            List<GraphQLDirective> directives, GraphQLCodeRegistry.Builder registry) {
        return new GraphQLSchema.FastBuilder(registry, query, mutation, subscription)
                .addTypes(types).additionalDirectives(directives).build();
    }

    private static List<String> names(Collection<? extends GraphQLNamedSchemaElement> elements) {
        return elements.stream().map(GraphQLNamedSchemaElement::getName).toList();
    }

    private static <T> T last(List<T> values) {
        return values.get(values.size() - 1);
    }

    private static Set<String> customTypes(GraphQLSchema schema) {
        return schema.getTypeMap().keySet().stream()
                .filter(name -> !name.startsWith("__") && !BUILT_IN_SCALARS.contains(name))
                .collect(Collectors.toSet());
    }

    private static String name(GraphQLNamedSchemaElement element) {
        return element == null ? null : element.getName();
    }

    private static void assertSchemasEquivalent(GraphQLSchema fast, GraphQLSchema standard) {
        assertThat(customTypes(fast)).isEqualTo(customTypes(standard));
        fast.getAllTypesAsList().stream().filter(GraphQLInterfaceType.class::isInstance)
                .map(GraphQLInterfaceType.class::cast).filter(type -> !type.getName().startsWith("__"))
                .forEach(type -> assertThat(names(fast.getImplementations(type)))
                        .containsExactlyElementsOf(names(standard.getImplementations(type))));
        assertThat(names(fast.getDirectives())).contains(CORE_DIRECTIVES).isSubsetOf(names(standard.getDirectives()));
        assertThat(names(standard.getDirectives())).contains(CORE_DIRECTIVES);
        assertThat(name(fast.getQueryType())).isEqualTo(name(standard.getQueryType()));
        assertThat(name(fast.getMutationType())).isEqualTo(name(standard.getMutationType()));
        assertThat(name(fast.getSubscriptionType())).isEqualTo(name(standard.getSubscriptionType()));
    }
}
