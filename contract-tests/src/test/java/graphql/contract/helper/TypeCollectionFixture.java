package graphql.contract.helper;

import graphql.Internal;
import graphql.schema.GraphQLAppliedDirective;
import graphql.schema.GraphQLAppliedDirectiveArgument;
import graphql.schema.GraphQLArgument;
import graphql.schema.GraphQLCodeRegistry;
import graphql.schema.GraphQLDirective;
import graphql.schema.GraphQLEnumType;
import graphql.schema.GraphQLFieldDefinition;
import graphql.schema.GraphQLInputObjectType;
import graphql.schema.GraphQLInterfaceType;
import graphql.schema.GraphQLObjectType;
import graphql.schema.GraphQLScalarType;
import graphql.schema.GraphQLSchema;
import graphql.schema.GraphQLTypeReference;
import graphql.schema.GraphQLUnionType;
import graphql.schema.TypeResolverProxy;

import java.util.Arrays;
import java.util.HashSet;

import static graphql.Scalars.GraphQLBoolean;
import static graphql.Scalars.GraphQLString;
import static graphql.introspection.Introspection.DirectiveLocation;
import static graphql.schema.GraphQLArgument.newArgument;
import static graphql.schema.GraphQLDirective.newDirective;
import static graphql.schema.GraphQLEnumType.newEnum;
import static graphql.schema.GraphQLEnumValueDefinition.newEnumValueDefinition;
import static graphql.schema.GraphQLFieldDefinition.newFieldDefinition;
import static graphql.schema.GraphQLInputObjectField.newInputObjectField;
import static graphql.schema.GraphQLInputObjectType.newInputObject;
import static graphql.schema.GraphQLInterfaceType.newInterface;
import static graphql.schema.GraphQLObjectType.newObject;
import static graphql.schema.GraphQLUnionType.newUnionType;

@Internal
public final class TypeCollectionFixture {

    private TypeCollectionFixture() {
    }

    private static final GraphQLInterfaceType NamedType = newInterface().name("Named")
            .field(newFieldDefinition().name("name").type(GraphQLString)).build();
    private static final GraphQLObjectType DogType = newObject().name("Dog").withInterface(NamedType)
            .field(newFieldDefinition().name("name").type(GraphQLString))
            .field(newFieldDefinition().name("barks").type(GraphQLBoolean)).build();
    private static final GraphQLObjectType CatType = newObject().name("Cat").withInterface(NamedType)
            .field(newFieldDefinition().name("name").type(GraphQLString))
            .field(newFieldDefinition().name("meows").type(GraphQLBoolean)).build();

    private static final GraphQLScalarType OnOff;

    private static final GraphQLDirective serialisedToDirective;

    static {
        serialisedToDirective = newDirective()
                .name("serializeTo")
                .validLocation(DirectiveLocation.SCALAR)
                .argument(newArgument()
                        .name("type")
                        .type(GraphQLTypeReference.typeRef(GraphQLBoolean.getName())))
                .build();

        OnOff = GraphQLScalarType.newScalar()
                .name("OnOff")
                .coercing(GraphQLBoolean.getCoercing())
                .withDirective(serialisedToDirective)
                .build();
    }

    public static final GraphQLScalarType UNION_DIRECTIVE_INPUT = OnOff.transform(builder -> builder.name("Union_Directive_Input"));
    public static final GraphQLScalarType INPUT_OBJECT_DIRECTIVE_INPUT = OnOff.transform(builder -> builder.name("Input_Object_Directive_Input"));
    public static final GraphQLScalarType OBJECT_DIRECTIVE_INPUT = OnOff.transform(builder -> builder.name("Object_Directive_Input"));
    public static final GraphQLScalarType FIELD_DEF_DIRECTIVE_INPUT = OnOff.transform(builder -> builder.name("Field_Def_Directive_Input"));
    public static final GraphQLScalarType ARGUMENT_DIRECTIVE_INPUT = OnOff.transform(builder -> builder.name("Argument_Directive_Input"));
    public static final GraphQLScalarType INPUT_FIELD_DEF_DIRECTIVE_INPUT = OnOff.transform(builder -> builder.name("Input_Field_Def_Directive_Input"));
    public static final GraphQLScalarType INTERFACE_DIRECTIVE_INPUT = OnOff.transform(builder -> builder.name("Interface_Directive_Input"));
    public static final GraphQLScalarType ENUM_DIRECTIVE_INPUT = OnOff.transform(builder -> builder.name("Enum_Directive_Input"));
    public static final GraphQLScalarType ENUM_VALUE_DIRECTIVE_INPUT = OnOff.transform(builder -> builder.name("Enum_Value_Directive_Input"));
    public static final GraphQLScalarType QUERY_DIRECTIVE_INPUT = OnOff.transform(builder -> builder.name("Query_Directive_Input"));

    private static final GraphQLEnumType HairStyle;
    private static final GraphQLDirective enumDirective;
    private static final GraphQLDirective enumValueDirective;


    static {

        enumDirective = newDirective()
                .name("enumDirective")
                .validLocation(DirectiveLocation.ENUM)
                .argument(newArgument()
                        .name("enabled")
                        .type(GraphQLTypeReference.typeRef(OnOff.getName())))
                .argument(newArgument()
                        .name("input")
                        .type(ENUM_DIRECTIVE_INPUT))
                .build();

        enumValueDirective = newDirective()
                .name("enumValueDirective")
                .validLocation(DirectiveLocation.ENUM_VALUE)
                .argument(newArgument()
                        .name("enabled")
                        .type(GraphQLTypeReference.typeRef(OnOff.getName())))
                .argument(newArgument()
                        .name("input")
                        .type(ENUM_VALUE_DIRECTIVE_INPUT))
                .build();

        HairStyle = newEnum()
                .name("HairStyle")
                .withDirective(enumDirective)
                .value(newEnumValueDefinition()
                        .name("Short")
                        .value("Short")
                        .withDirective(enumValueDirective)
                        .build())
                .value(newEnumValueDefinition()
                        .name("Long")
                        .value("Long")
                        .build())
                .build();
    }

    private static final GraphQLUnionType PetType;
    private static final GraphQLDirective unionDirective;

    static {
        unionDirective = newDirective()
                .name("unionDirective")
                .validLocation(DirectiveLocation.UNION)
                .argument(newArgument()
                        .name("enabled")
                        .type(GraphQLTypeReference.typeRef(OnOff.getName())))
                .argument(newArgument()
                        .name("input")
                        .type(UNION_DIRECTIVE_INPUT))
                .build();

        PetType = newUnionType()
                .name("Pet")
                .possibleType(GraphQLTypeReference.typeRef(CatType.getName()))
                .possibleType(GraphQLTypeReference.typeRef(DogType.getName()))
                .withDirective(unionDirective)
                .build();
    }

    private static final GraphQLInterfaceType Addressable;
    private static final GraphQLDirective interfaceDirective;

    static {

        interfaceDirective = newDirective()
                .name("interfaceDirective")
                .validLocation(DirectiveLocation.INTERFACE)
                .argument(newArgument()
                        .name("enabled")
                        .type(GraphQLTypeReference.typeRef(OnOff.getName())))
                .argument(newArgument()
                        .name("input")
                        .type(INTERFACE_DIRECTIVE_INPUT))
                .build();

        Addressable = GraphQLInterfaceType.newInterface()
                .name("Addressable")
                .field(GraphQLFieldDefinition.newFieldDefinition()
                        .name("address")
                        .type(GraphQLString))
                .withDirective(interfaceDirective)
                .build();
    }

    private static final GraphQLInputObjectType PersonInputType;
    private static final GraphQLDirective inputObjectDirective;
    private static final GraphQLDirective inputFieldDefDirective;

    static {
        inputObjectDirective = newDirective()
                .name("inputObjectDirective")
                .validLocation(DirectiveLocation.INPUT_OBJECT)
                .argument(newArgument()
                        .name("enabled")
                        .type(GraphQLTypeReference.typeRef(OnOff.getName())))
                .argument(newArgument()
                        .name("input")
                        .type(INPUT_OBJECT_DIRECTIVE_INPUT))
                .build();

        inputFieldDefDirective = newDirective()
                .name("inputFieldDefDirective")
                .validLocation(DirectiveLocation.INPUT_FIELD_DEFINITION)
                .argument(newArgument()
                        .name("enabled")
                        .type(GraphQLTypeReference.typeRef(OnOff.getName())))
                .argument(newArgument()
                        .name("input")
                        .type(INPUT_FIELD_DEF_DIRECTIVE_INPUT))
                .build();


        PersonInputType = newInputObject()
                .name("Person_Input")
                .field(newInputObjectField()
                        .name("name")
                        .type(GraphQLString)
                        .withDirective(inputFieldDefDirective))
                .withDirective(inputObjectDirective)
                .build();
    }

    private static final GraphQLObjectType PersonType;
    private static final GraphQLDirective objectDirective;

    static {
        objectDirective = newDirective()
                .name("objectDirective")
                .validLocation(DirectiveLocation.OBJECT)
                .argument(newArgument()
                        .name("enabled")
                        .type(GraphQLTypeReference.typeRef(OnOff.getName())))
                .argument(newArgument()
                        .name("input")
                        .type(OBJECT_DIRECTIVE_INPUT))
                .build();

        PersonType = newObject()
                .name("Person")
                .field(newFieldDefinition()
                        .name("name")
                        .type(GraphQLString))
                .field(newFieldDefinition()
                        .name("address")
                        .type(GraphQLString))
                .field(newFieldDefinition()
                        .name("pet")
                        .type(GraphQLTypeReference.typeRef(PetType.getName())))
                .field(newFieldDefinition()
                        .name("hairStyle")
                        .type(GraphQLTypeReference.typeRef(HairStyle.getName())))
                .withInterface(GraphQLTypeReference.typeRef(NamedType.getName()))
                .withInterface(Addressable)
                .withDirective(objectDirective)
                .build();
    }

    private static final GraphQLFieldDefinition exists;
    private static final GraphQLDirective fieldDefDirective;
    private static final GraphQLDirective argumentDirective;

    static {
        fieldDefDirective = newDirective()
                .name("fieldDefDirective")
                .validLocation(DirectiveLocation.FIELD_DEFINITION)
                .argument(newArgument()
                        .name("enabled")
                        .type(GraphQLTypeReference.typeRef(OnOff.getName())))
                .argument(newArgument()
                        .name("input")
                        .type(FIELD_DEF_DIRECTIVE_INPUT))
                .build();

        argumentDirective = newDirective()
                .name("argumentDirective")
                .validLocation(DirectiveLocation.ARGUMENT_DEFINITION)
                .argument(newArgument()
                        .name("enabled")
                        .type(GraphQLTypeReference.typeRef(OnOff.getName())))
                .argument(newArgument()
                        .name("input")
                        .type(ARGUMENT_DIRECTIVE_INPUT))
                .build();


        exists = newFieldDefinition()
                .name("exists")
                .type(GraphQLBoolean)
                .argument(newArgument()
                        .name("person")
                        .type(GraphQLTypeReference.typeRef("Person_Input"))
                        .withDirective(argumentDirective))
                .withDirective(fieldDefDirective)
                .build();
    }

    private static final GraphQLFieldDefinition find = newFieldDefinition()
            .name("find")
            .type(GraphQLTypeReference.typeRef("Person"))
            .argument(newArgument()
                    .name("name")
                    .type(GraphQLString))
            .build();

    private static final GraphQLObjectType PersonService = newObject()
            .name("PersonService")
            .field(exists)
            .field(find)
            .build();

    public static final GraphQLDirective CACHE = newDirective()
            .name("cache")
            .validLocations(DirectiveLocation.QUERY)
            .argument(newArgument()
                    .name("enabled")
                    .type(GraphQLTypeReference.typeRef(OnOff.getName())))
            .argument(GraphQLArgument.newArgument()
                    .name("input")
                    .type(QUERY_DIRECTIVE_INPUT))
            .build();

    private static final GraphQLAppliedDirective cacheApplied = GraphQLAppliedDirective.newDirective()
            .name("cache")
            .argument(GraphQLAppliedDirectiveArgument.newArgument()
                    .name("enabled")
                    .type(GraphQLTypeReference.typeRef(OnOff.getName()))
                    .valueProgrammatic("On"))
            .build();

    private static final GraphQLCodeRegistry codeRegistry = GraphQLCodeRegistry.newCodeRegistry()
            .typeResolver("Pet", new TypeResolverProxy())
            .typeResolver("Addressable", new TypeResolverProxy())
            .typeResolver("Named", environment -> environment.getSchema().getObjectType("Cat"))
            .build();

    public static final GraphQLSchema SCHEMA_WITH_REFERENCES = GraphQLSchema.newSchema()
            .query(PersonService)
            .additionalTypes(new HashSet<>(Arrays.asList(PersonType, PersonInputType, PetType, CatType, DogType, NamedType, HairStyle, OnOff)))
            .additionalDirective(CACHE)
            .additionalDirective(fieldDefDirective)
            .additionalDirective(argumentDirective)
            .additionalDirective(inputObjectDirective)
            .additionalDirective(inputFieldDefDirective)
            .additionalDirective(serialisedToDirective)
            .additionalDirective(objectDirective)
            .additionalDirective(unionDirective)
            .additionalDirective(enumDirective)
            .additionalDirective(enumValueDirective)
            .additionalDirective(interfaceDirective)
            .codeRegistry(codeRegistry)
            .withSchemaAppliedDirectives(cacheApplied)
            .build();
}
