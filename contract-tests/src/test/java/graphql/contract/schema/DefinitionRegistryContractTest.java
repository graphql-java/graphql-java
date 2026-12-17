package graphql.contract.schema;

import graphql.GraphQLError;
import graphql.Internal;
import graphql.contract.helper.ContractFixture;
import graphql.language.AstPrinter;
import graphql.language.DirectiveDefinition;
import graphql.language.EnumTypeDefinition;
import graphql.language.EnumTypeExtensionDefinition;
import graphql.language.ImplementingTypeDefinition;
import graphql.language.InputObjectTypeDefinition;
import graphql.language.InputObjectTypeExtensionDefinition;
import graphql.language.InterfaceTypeDefinition;
import graphql.language.InterfaceTypeExtensionDefinition;
import graphql.language.SDLNamedDefinition;
import graphql.language.ObjectTypeDefinition;
import graphql.language.ObjectTypeExtensionDefinition;
import graphql.language.SDLDefinition;
import graphql.language.ScalarTypeDefinition;
import graphql.language.ScalarTypeExtensionDefinition;
import graphql.language.SchemaDefinition;
import graphql.language.TypeDefinition;
import graphql.language.TypeName;
import graphql.language.UnionTypeDefinition;
import graphql.language.UnionTypeExtensionDefinition;
import graphql.parser.MultiSourceReader;
import graphql.parser.Parser;
import graphql.schema.GraphQLNamedSchemaElement;
import graphql.schema.GraphQLTypeUtil;
import graphql.schema.idl.RuntimeWiring;
import graphql.schema.idl.SchemaGenerator;
import graphql.schema.idl.SchemaParser;
import graphql.schema.idl.TypeDefinitionRegistry;
import graphql.schema.idl.errors.SchemaProblem;
import graphql.schema.idl.errors.SchemaRedefinitionError;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

@Internal
public class DefinitionRegistryContractTest {
    private static final ContractFixture DOCUMENTS = ContractFixture.read(
            "/graphql/contract/schema/definition-registry-documents.yaml");
    private static final String COMMON_TYPES = DOCUMENTS.text("common-types");
    private static final String IMPLEMENTATIONS = DOCUMENTS.text("implementations");
    private static final String EXTENSIONS = DOCUMENTS.text("extensions");
    private static final String ANIMALS = DOCUMENTS.text("animals");
    private static final String SERIALIZABLE_SCHEMA = DOCUMENTS.text("serializable-schema");

    @Test
    public void builtInScalarsAreAvailableInAnEmptyRegistry() {
        TypeDefinitionRegistry registry = new TypeDefinitionRegistry();

        assertThat(registry.scalars()).containsKeys("Int", "Float", "String", "Boolean", "ID");
    }

    @Test
    public void rejectsASecondSchemaDefinition() {
        var registry = new TypeDefinitionRegistry();
        var first = registry.add(SchemaDefinition.newSchemaDefinition().build());
        var second = registry.add(SchemaDefinition.newSchemaDefinition().build());

        assertThat(first).isEmpty();
        assertThat(second.orElse(null)).isInstanceOf(SchemaRedefinitionError.class);
    }

    @Test
    public void mergingKeepsAnExistingSchemaDefinition() {
        var first = parse(DOCUMENTS.text("merging-keeps-an-existing-schema-definition-schema"));
        var definition = first.schemaDefinition().orElse(null);
        var merged = first.merge(parse(DOCUMENTS.text("merging-keeps-an-existing-schema-definition-schema-2")));

        assertThat(definition).isNotNull();
        assertThat(merged.schemaDefinition().orElse(null)).isSameAs(definition);
        assertThat(merged.types()).containsKey("Post");
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("conflictingRegistries")
    public void reportsRedefinitionsOnMerge(String scenario, String left, String right, String expected) {
        var first = parse(left);
        var second = parse(right);
        var failure = mergeFailure(first, second);

        assertThat(failure).isNotNull();
        assertThat(failure.getErrors()).isNotEmpty();
        GraphQLError error = failure.getErrors().get(0);
        if (expected.isEmpty()) {
            assertThat(error).isInstanceOf(SchemaRedefinitionError.class);
            return;
        }
        assertThat(error.getMessage()).contains(expected);
    }

    private static Stream<Arguments> conflictingRegistries() {
        return Stream.of(
                Arguments.of("schema", DOCUMENTS.text("conflicting-registries-schema"), DOCUMENTS.text("conflicting-registries-schema-2"), ""),
                Arguments.of("object", DOCUMENTS.text("conflicting-registries-schema-3"), DOCUMENTS.text("merging-keeps-an-existing-schema-definition-schema-2"), "tried to redefine existing 'Post'"),
                Arguments.of("scalar", DOCUMENTS.text("conflicting-registries-schema-4"), DOCUMENTS.text("conflicting-registries-schema-5"), "tried to redefine existing 'Url'"),
                Arguments.of("directive", DOCUMENTS.text("conflicting-registries-schema-6"),
                        DOCUMENTS.text("conflicting-registries-schema-7"),
                        "tried to redefine existing directive 'example'"));
    }

    private static @Nullable SchemaProblem mergeFailure(TypeDefinitionRegistry first, TypeDefinitionRegistry second) {
        try {
            first.merge(second);
            return null;
        } catch (SchemaProblem failure) {
            return failure;
        }
    }

    @Test
    public void mergesDefinitionsAndKeepsBothExtensions() {
        var registry = parse(DOCUMENTS.text("merges-definitions-and-keeps-both-extensions-schema")).merge(parse(DOCUMENTS.text("merges-definitions-and-keeps-both-extensions-schema-2")));

        assertThat(registry.getTypeOrNull("Post").getChildren()).hasSize(3);
        assertThat(registry.getTypeOrNull("Author").getChildren()).hasSize(4);
        assertThat(registry.objectTypeExtensions().get("Post")).hasSize(2);
        assertThat(registry.getDirectiveDefinitions()).containsKeys("example", "anotherExample");
    }

    @Test
    public void recognizesOnlyInterfacesAndUnionsAsAbstractTypes() {
        var registry = parse(COMMON_TYPES);

        assertThat(registry.isInterfaceOrUnion(name("Interface"))).isTrue();
        assertThat(registry.isInterfaceOrUnion(name("Union"))).isTrue();
        assertThat(registry.isInterfaceOrUnion(name("Type"))).isFalse();
        assertThat(registry.isInterfaceOrUnion(name("Scalar"))).isFalse();
    }

    @Test
    public void distinguishesObjectTypesAndInterfacesFromOtherDefinitions() {
        var registry = parse(COMMON_TYPES);

        assertThat(registry.isObjectTypeOrInterface(name("Type"))).isTrue();
        assertThat(registry.isObjectTypeOrInterface(name("Interface"))).isTrue();
        assertThat(registry.isObjectTypeOrInterface(name("Union"))).isFalse();
        assertThat(registry.isObjectTypeOrInterface(name("Scalar"))).isFalse();
    }

    @Test
    public void detectsObjectTypeDefinitions() {
        var registry = parse(COMMON_TYPES);

        assertThat(registry.isObjectType(name("Type"))).isTrue();
        assertThat(registry.isObjectType(name("Interface"))).isFalse();
        assertThat(registry.isObjectType(name("Union"))).isFalse();
        assertThat(registry.isObjectType(name("Scalar"))).isFalse();
    }

    @Test
    public void selectsObjectDefinitionsInDeclarationOrder() {
        var registry = parse(COMMON_TYPES);

        assertThat(registry.getTypes(ObjectTypeDefinition.class)).extracting(ObjectTypeDefinition::getName)
                .containsExactly("Type", "Type2", "Type3");
    }

    @Test
    public void selectsObjectDefinitionsByName() {
        var registry = parse(COMMON_TYPES);

        assertThat(registry.getTypesMap(ObjectTypeDefinition.class)).containsOnlyKeys("Type", "Type2", "Type3");
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"mutable", "immutable"})
    public void returnsObjectsAndInterfacesThatImplementAnInterface(String storage) {
        var registry = registry(IMPLEMENTATIONS, storage);
        var parent = registry.getTypeOrNull("Interface", InterfaceTypeDefinition.class);

        assertThat(registry.getAllImplementationsOf(parent)).extracting(ImplementingTypeDefinition::getName)
                .containsExactly("Type1", "Type2", "Type3", "Type5");
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"mutable", "immutable"})
    public void includesInterfaceImplementationsFromExtensions(String storage) {
        var registry = registry(EXTENSIONS, storage);

        assertThat(registry.isPossibleType(name("Pet"), name("Dog"))).isTrue();
        assertThat(registry.isPossibleType(name("Pet"), name("WorkingPet"))).isTrue();
        assertThat(registry.isPossibleType(name("Pet"), name("Cat"))).isFalse();
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"mutable", "immutable"})
    public void includesUnionMembershipFromExtensions(String storage) {
        var registry = registry(EXTENSIONS, storage);

        assertThat(registry.isPossibleType(name("Pets"), name("Cat"))).isTrue();
        assertThat(registry.isPossibleType(name("Pets"), name("Dog"))).isTrue();
        assertThat(registry.isPossibleType(name("Pets"), name("WorkingPet"))).isFalse();
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"mutable", "immutable"})
    public void recognizesWrappedSubtypesFromExtensions(String storage) {
        var registry = registry(EXTENSIONS, storage);

        subtype(registry, "Dog!", "Pet", true);
        subtype(registry, "[Dog]", "[Pet]", true);
        subtype(registry, "[[Dog]!]", "[[Pet]!]", true);
        subtype(registry, "Cat", "Pet", false);
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"mutable", "immutable"})
    public void findsImplementationsAddedByExtensions(String storage) {
        var registry = registry(EXTENSIONS, storage);
        var pet = registry.getTypeOrNull("Pet", InterfaceTypeDefinition.class);

        assertThat(registry.getAllImplementationsOf(pet)).extracting(ImplementingTypeDefinition::getName)
                .containsExactly("WorkingPet", "Dog");
        assertThat(registry.getImplementationsOf(pet)).extracting(ObjectTypeDefinition::getName).containsExactly("Dog");
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"mutable", "immutable"})
    public void resolvesPossibleTypesForAbstractDefinitions(String storage) {
        var registry = registry(ANIMALS, storage);

        possibleTypes(registry, "Mammal", List.of("Canine", "Dog", "Cat"), List.of("Turtle"));
        possibleTypes(registry, "Reptile", List.of("Turtle"), List.of("Dog", "Cat"));
        possibleTypes(registry, "Animal", List.of("Canine", "Dog", "Cat", "Turtle"), List.of());
        possibleTypes(registry, "Platypus", List.of("Duck", "Turtle"), List.of("Dog", "Cat"));
    }

    private static void possibleTypes(TypeDefinitionRegistry registry, String abstractType, List<String> accepted, List<String> rejected) {
        assertThat(accepted).allSatisfy(member -> assertThat(registry.isPossibleType(name(abstractType), name(member))).isTrue());
        assertThat(rejected).allSatisfy(member -> assertThat(registry.isPossibleType(name(abstractType), name(member))).isFalse());
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"mutable", "immutable"})
    public void appliesListAndNullabilityRulesToSubtypes(String storage) {
        var registry = registry(ANIMALS, storage);
        String[][] accepted = {
                {"Mammal", "Mammal"}, {"Canine", "Animal"}, {"Canine", "Mammal"}, {"Canine", "Canine"},
                {"Dog", "Animal"}, {"Dog", "Mammal"}, {"Dog", "Canine"}, {"Turtle", "Animal"}, {"Dog!", "Mammal"},
                {"[Mammal]", "[Mammal]"}, {"[Canine]", "[Mammal]"}, {"[Canine]", "[Animal]"},
                {"[[Dog]!]", "[[Mammal]!]"}, {"[[Canine]!]", "[[Mammal]!]"},
                {"[Mammal!]", "[Mammal!]"}, {"[Mammal!]", "[Mammal]"}
        };
        String[][] rejected = {
                {"Turtle", "Mammal"}, {"Dog", "Mammal!"}, {"[Mammal]", "Mammal"}, {"[[Turtle]!]", "[[Mammal]!]"},
                {"[Mammal]", "[Mammal!]"}, {"[[Mammal]]", "[Mammal]"}, {"[Mammal]", "[[Mammal]]"}, {"[Mammal]!", "[Mammal!]!"}
        };

        for (String[] pair : accepted) {
            subtype(registry, pair[0], pair[1], true);
        }
        for (String[] pair : rejected) {
            subtype(registry, pair[0], pair[1], false);
        }
    }

    private static void subtype(TypeDefinitionRegistry registry, String subtype, String supertype, boolean expected) {
        assertThat(registry.isSubTypeOf(Parser.parseType(subtype), Parser.parseType(supertype)))
                .as("%s subtype of %s", subtype, supertype).isEqualTo(expected);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("removableTypeDefinitions")
    public void removesNamedTypeDefinitions(String kind, TypeDefinition<?> definition) {
        var registry = new TypeDefinitionRegistry();
        registry.add(definition);

        registry.remove(definition);

        assertThat(registry.getTypeOrNull(definition.getName())).isNull();
    }

    private static Stream<Arguments> removableTypeDefinitions() {
        return Stream.of(
                Arguments.of("object", ObjectTypeDefinition.newObjectTypeDefinition().name("foo").build()),
                Arguments.of("interface", InterfaceTypeDefinition.newInterfaceTypeDefinition().name("foo").build()),
                Arguments.of("union", UnionTypeDefinition.newUnionTypeDefinition().name("foo").build()),
                Arguments.of("enum", EnumTypeDefinition.newEnumTypeDefinition().name("foo").build()),
                Arguments.of("scalar", ScalarTypeDefinition.newScalarTypeDefinition().name("foo").build()),
                Arguments.of("input", InputObjectTypeDefinition.newInputObjectDefinition().name("foo").build()));
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource({"single unkeyed, false, false", "multiple unkeyed, false, true",
            "single keyed, true, false", "multiple keyed, true, true"})
    public void removesDirectiveDefinitions(String mode, boolean keyed, boolean multiple) {
        var registry = new TypeDefinitionRegistry();
        var first = DirectiveDefinition.newDirectiveDefinition().name("foo").build();
        var second = DirectiveDefinition.newDirectiveDefinition().name("bar").build();
        registry.add(first);
        if (multiple) {
            registry.add(second);
        }

        remove(registry, first.getName(), first, keyed);

        assertThat(registry.getDirectiveDefinitions()).doesNotContainKey("foo");
        if (multiple) {
            assertThat(registry.getDirectiveDefinitions()).containsEntry("bar", second);
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("extensionRemovalCases")
    public void removesTypeExtensions(String scenario, String kind, boolean keyed, boolean multiple) {
        var registry = new TypeDefinitionRegistry();
        var first = extension(kind, "foo");
        var second = extension(kind, "bar");
        registry.add(first);
        if (multiple) {
            registry.add(second);
        }

        remove(registry, "foo", first, keyed);

        var remaining = extensions(registry, kind);
        assertThat(remaining).doesNotContainKey("foo");
        if (multiple) {
            assertThat(remaining).containsOnlyKeys("bar");
            assertThat(remaining.get("bar")).isEqualTo(List.of(second));
        }
    }

    private static Stream<Arguments> extensionRemovalCases() {
        return Stream.of("object", "interface", "union", "enum", "scalar", "input")
                .flatMap(kind -> Stream.of(
                        Arguments.of(kind + " single unkeyed", kind, false, false),
                        Arguments.of(kind + " multiple unkeyed", kind, false, true),
                        Arguments.of(kind + " single keyed", kind, true, false),
                        Arguments.of(kind + " multiple keyed", kind, true, true)));
    }

    private static void remove(TypeDefinitionRegistry registry, String name, SDLDefinition<?> definition, boolean keyed) {
        if (keyed) {
            registry.remove(name, definition);
            return;
        }
        registry.remove(definition);
    }

    private static SDLDefinition<?> extension(String kind, String name) {
        return switch (kind) {
            case "object" -> ObjectTypeExtensionDefinition.newObjectTypeExtensionDefinition().name(name).build();
            case "interface" -> InterfaceTypeExtensionDefinition.newInterfaceTypeExtensionDefinition().name(name).build();
            case "union" -> UnionTypeExtensionDefinition.newUnionTypeExtensionDefinition().name(name).build();
            case "enum" -> EnumTypeExtensionDefinition.newEnumTypeExtensionDefinition().name(name).build();
            case "scalar" -> ScalarTypeExtensionDefinition.newScalarTypeExtensionDefinition().name(name).build();
            case "input" -> InputObjectTypeExtensionDefinition.newInputObjectTypeExtensionDefinition().name(name).build();
            default -> throw new IllegalArgumentException(kind);
        };
    }

    private static Map<String, ? extends List<? extends SDLDefinition<?>>> extensions(TypeDefinitionRegistry registry, String kind) {
        return switch (kind) {
            case "object" -> registry.objectTypeExtensions();
            case "interface" -> registry.interfaceTypeExtensions();
            case "union" -> registry.unionTypeExtensions();
            case "enum" -> registry.enumTypeExtensions();
            case "scalar" -> registry.scalarTypeExtensions();
            case "input" -> registry.inputObjectTypeExtensions();
            default -> throw new IllegalArgumentException(kind);
        };
    }

    @Test
    public void removesTheSchemaDefinition() {
        var definition = SchemaDefinition.newSchemaDefinition().build();
        var registry = new TypeDefinitionRegistry();
        registry.add(definition);

        registry.remove(definition);

        assertThat(registry.schemaDefinition()).isEmpty();
    }

    @Test
    public void addsAllDistinctDefinitions() {
        var registry = new TypeDefinitionRegistry();

        var failure = registry.addAll(List.of(object("foo"), object("bar")));

        assertThat(failure).isEmpty();
        assertThat(registry.types()).containsOnlyKeys("foo", "bar");
    }

    @Test
    public void addAllReportsTheFirstConflictingDefinition() {
        var registry = new TypeDefinitionRegistry();

        var failure = registry.addAll(List.of(object("foo"), object("bar"), object("bar"), object("foo")));

        assertThat(failure.orElseThrow().getMessage()).contains("tried to redefine existing 'bar' type");
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"Q", "FieldType", "FieldTypeImpl", "UnionType", "Foo", "Bar"})
    public void serializesMutableSchemaRegistries(String typeName) throws IOException, ClassNotFoundException {
        var original = parse(SERIALIZABLE_SCHEMA);

        var copy = roundTrip(original);

        assertSameDefinition(original, copy, typeName);
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"Q", "FieldType", "FieldTypeImpl", "UnionType", "Foo", "Bar"})
    public void serializesImmutableSchemaRegistries(String typeName) throws IOException, ClassNotFoundException {
        var original = parse(immutableSchema()).readOnly();

        var copy = roundTrip(original).readOnly();

        assertSameDefinition(original, copy, typeName);
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"Q", "FieldType", "FieldTypeImpl", "UnionType", "Foo", "Bar"})
    public void immutableRegistriesRetainDefinitionIdentity(String typeName) {
        var original = parse(immutableSchema());

        var copy = original.readOnly();

        assertSameEntries(original.types(), copy.types());
        assertSameDefinition(original, copy, typeName);
    }

    @Test
    public void immutableRegistriesRetainAllExtensionCollections() {
        var original = parse(immutableSchema() + DOCUMENTS.text("immutable-registries-retain-all-extension-collections-schema"));

        var copy = original.readOnly();

        assertSameEntries(original.types(), copy.types());
        assertSameEntries(original.objectTypeExtensions(), copy.objectTypeExtensions());
        assertSameEntries(original.inputObjectTypeExtensions(), copy.inputObjectTypeExtensions());
        assertSameEntries(original.interfaceTypeExtensions(), copy.interfaceTypeExtensions());
        assertSameEntries(original.unionTypeExtensions(), copy.unionTypeExtensions());
        assertSameEntries(original.scalarTypeExtensions(), copy.scalarTypeExtensions());
    }

    @Test
    public void readOnlyReturnsTheSameImmutableRegistry() {
        var original = parse(immutableSchema());

        var first = original.readOnly();
        var second = first.readOnly();

        assertThat(first).isNotSameAs(original);
        assertThat(second).isSameAs(first);
    }

    @Test
    public void immutableRegistriesRejectAllMutationEntryPoints() {
        var mutable = parse(immutableSchema());
        var immutable = mutable.readOnly();
        var definition = mutable.getTypeOrNull("Q");

        assertThat(mutationFailure(() -> immutable.merge(mutable))).isInstanceOf(UnsupportedOperationException.class);
        assertThat(mutationFailure(() -> immutable.addAll(List.of()))).isInstanceOf(UnsupportedOperationException.class);
        assertThat(mutationFailure(() -> immutable.add(definition))).isInstanceOf(UnsupportedOperationException.class);
        assertThat(mutationFailure(() -> immutable.remove(definition))).isInstanceOf(UnsupportedOperationException.class);
        assertThat(mutationFailure(() -> immutable.remove("key", definition))).isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    public void immutableRegistryIndexesDirectImplementations() {
        String sdl = immutableSchema() + DOCUMENTS.text("immutable-registry-indexes-direct-implementations-schema");
        StringBuilder populated = new StringBuilder(sdl);
        IntStream.range(0, 10).forEach(i -> populated.append(DOCUMENTS.text("immutable-registry-indexes-direct-implementations-schema-2").formatted(i)));
        IntStream.range(0, 5).forEach(i -> populated.append(DOCUMENTS.text("immutable-registry-indexes-direct-implementations-schema-3").formatted(i)));
        var registry = parse(populated.toString()).readOnly();

        var parent = registry.getTypeOrNull("IType", InterfaceTypeDefinition.class);
        var derived = registry.getTypeOrNull("DerivedIType", InterfaceTypeDefinition.class);

        assertThat(registry.getAllImplementationsOf(parent)).hasSize(11).extracting(ImplementingTypeDefinition::getName)
                .allMatch(name -> name.startsWith("OT") || name.equals("DerivedIType"));
        assertThat(registry.getImplementationsOf(parent)).hasSize(10).extracting(ObjectTypeDefinition::getName)
                .allMatch(name -> name.startsWith("OT"));
        assertThat(registry.getAllImplementationsOf(derived)).hasSize(5).extracting(ImplementingTypeDefinition::getName)
                .allMatch(name -> name.startsWith("DT"));
        assertThat(registry.getImplementationsOf(derived)).hasSize(5).extracting(ObjectTypeDefinition::getName)
                .allMatch(name -> name.startsWith("DT"));
    }

    @Test
    public void mergesNewDefinitionsAtTheEndOfSourceParseOrder() {
        var registry = parse(SERIALIZABLE_SCHEMA + DOCUMENTS.text("merges-new-definitions-at-the-end-of-source-parse-order-schema"));
        var before = registry.getParseOrder();
        assertThat(before.getInOrder().get("")).hasSize(9).startsWith(registry.schemaDefinition().orElseThrow());
        assertThat(before.getInNameOrder().get("")).extracting(SDLNamedDefinition::getName)
                .containsExactly("Q", "FieldType", "FieldTypeImpl", "UnionType", "Foo", "Bar", "FooScalar", "FooDirective");

        registry.merge(parse(DOCUMENTS.text("merges-new-definitions-at-the-end-of-source-parse-order-schema-2")));

        var after = registry.getParseOrder();
        assertThat(after.getInOrder().get("")).hasSize(11).extracting(Object::getClass)
                .startsWith(SchemaDefinition.class, ObjectTypeDefinition.class, InterfaceTypeDefinition.class)
                .endsWith(ObjectTypeDefinition.class, InterfaceTypeDefinition.class);
        assertThat(after.getInNameOrder().get("")).extracting(SDLNamedDefinition::getName)
                .containsExactly("Q", "FieldType", "FieldTypeImpl", "UnionType", "Foo", "Bar", "FooScalar", "FooDirective", "Extra", "ExtraInterface");
    }

    @Test
    public void preservesDefinitionOrderSeparatelyForEachSource() {
        var input = MultiSourceReader.newMultiSourceReader()
                .string(DOCUMENTS.text("preserves-definition-order-separately-for-each-source-schema"), "source1")
                .string(DOCUMENTS.text("preserves-definition-order-separately-for-each-source-schema-2"), "source2")
                .string(DOCUMENTS.text("preserves-definition-order-separately-for-each-source-schema-3"), null).build();

        var registry = new SchemaParser().parse(input);

        var inOrder = registry.getParseOrder().getInNameOrder();
        assertThat(inOrder).containsOnlyKeys("source1", "source2", "");
        assertThat(inOrder.get("source1")).extracting(SDLNamedDefinition::getName).containsExactly("Query", "FooScalar");
        assertThat(inOrder.get("source2")).extracting(SDLNamedDefinition::getName).containsExactly("IType", "QType");
        assertThat(inOrder.get("")).extracting(SDLNamedDefinition::getName).containsExactly("FooDirective");
    }

    @Test
    public void schemaElementComparatorFollowsTheSourcesParseOrder() {
        var input = MultiSourceReader.newMultiSourceReader()
                .string(DOCUMENTS.text("schema-element-comparator-follows-the-sources-parse-order-schema"), "source1")
                .string(DOCUMENTS.text("schema-element-comparator-follows-the-sources-parse-order-schema-2"), "source2")
                .string(DOCUMENTS.text("schema-element-comparator-follows-the-sources-parse-order-schema-3"), null)
                .build();
        var registry = new SchemaParser().parse(input);

        var schema = new SchemaGenerator().makeExecutableSchema(registry, RuntimeWiring.MOCKED_WIRING);
        var ordered = new ArrayList<>(schema.getAllElementsAsList().stream().filter(GraphQLTypeUtil.isSystemElement().negate()).toList());
        ordered.sort(registry.getParseOrder().getElementComparator());

        assertThat(ordered).extracting(GraphQLNamedSchemaElement::getName)
                .containsExactly("Query", "BInput", "AInput", "FooScalar", "QType", "XType", "AType", "FooDirective");
    }

    private static String immutableSchema() {
        return SERIALIZABLE_SCHEMA + DOCUMENTS.text("immutable-schema-schema");
    }

    private static TypeDefinitionRegistry parse(String sdl) {
        return new SchemaParser().parse(sdl);
    }

    private static TypeDefinitionRegistry registry(String sdl, String storage) {
        var mutable = parse(sdl);
        return storage.equals("immutable") ? mutable.readOnly() : mutable;
    }

    private static TypeName name(String value) {
        return new TypeName(value);
    }

    private static ObjectTypeDefinition object(String name) {
        return ObjectTypeDefinition.newObjectTypeDefinition().name(name).build();
    }

    private static void assertSameDefinition(TypeDefinitionRegistry from, TypeDefinitionRegistry to, String name) {
        var original = from.getTypeOrNull(name);
        var actual = to.getTypeOrNull(name);
        assertThat(actual).isNotNull();
        assertThat(actual.isEqualTo(original)).isTrue();
        assertThat(AstPrinter.printAst(actual)).isEqualTo(AstPrinter.printAst(original));
    }

    private static void assertSameEntries(Map<String, ?> from, Map<String, ?> to) {
        assertThat(from).isNotEmpty();
        assertThat(to.keySet()).containsExactlyElementsOf(from.keySet());
        from.forEach((name, definition) -> assertThat(to.get(name)).isSameAs(definition));
    }

    private static TypeDefinitionRegistry roundTrip(TypeDefinitionRegistry registry) throws IOException, ClassNotFoundException {
        var bytes = new ByteArrayOutputStream();
        try (var output = new ObjectOutputStream(bytes)) {
            output.writeObject(registry);
        }
        try (var input = new ObjectInputStream(new ByteArrayInputStream(bytes.toByteArray()))) {
            return (TypeDefinitionRegistry) input.readObject();
        }
    }

    private static @Nullable RuntimeException mutationFailure(Runnable mutation) {
        try {
            mutation.run();
            return null;
        } catch (RuntimeException failure) {
            return failure;
        }
    }
}
