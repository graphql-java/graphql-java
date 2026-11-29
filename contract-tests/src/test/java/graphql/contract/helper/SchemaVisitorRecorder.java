package graphql.contract.helper;

import graphql.Internal;
import graphql.schema.GraphQLAppliedDirective;
import graphql.schema.GraphQLAppliedDirectiveArgument;
import graphql.schema.GraphQLArgument;
import graphql.schema.GraphQLDirective;
import graphql.schema.GraphQLEnumType;
import graphql.schema.GraphQLEnumValueDefinition;
import graphql.schema.GraphQLFieldDefinition;
import graphql.schema.GraphQLInputObjectField;
import graphql.schema.GraphQLInputObjectType;
import graphql.schema.GraphQLInterfaceType;
import graphql.schema.GraphQLObjectType;
import graphql.schema.GraphQLScalarType;
import graphql.schema.GraphQLSchema;
import graphql.schema.GraphQLSchemaElement;
import graphql.schema.GraphQLUnionType;
import graphql.schema.visitor.GraphQLSchemaTraversalControl;
import graphql.schema.visitor.GraphQLSchemaVisitor;
import org.jspecify.annotations.Nullable;

import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Internal
public final class SchemaVisitorRecorder implements GraphQLSchemaVisitor {
    private final Map<GraphQLSchemaElement, List<GraphQLSchemaElement>> paths = new IdentityHashMap<>();
    private final Map<String, GraphQLSchemaElement> types = new LinkedHashMap<>();
    private final Map<String, GraphQLSchemaElement> leaves = new LinkedHashMap<>();
    private @Nullable GraphQLSchema schema;

    public @Nullable GraphQLSchema getSchema() {
        return schema;
    }

    public Map<GraphQLSchemaElement, List<GraphQLSchemaElement>> getPaths() {
        return Map.copyOf(paths);
    }

    public Map<String, GraphQLSchemaElement> getTypes() {
        return Map.copyOf(types);
    }

    public Map<String, GraphQLSchemaElement> getLeaves() {
        return Map.copyOf(leaves);
    }

    @Override
    public GraphQLSchemaTraversalControl visitSchemaElement(GraphQLSchemaElement element, SchemaElementVisitorEnvironment environment) {
        this.schema = environment.getSchema();
        paths.put(element, environment.getLeadingElements());
        return environment.ok();
    }

    @Override
    public GraphQLSchemaTraversalControl visitFieldDefinition(GraphQLFieldDefinition fieldDefinition, FieldDefinitionVisitorEnvironment environment) {
        var key = environment.getContainer().getName() + "." + fieldDefinition.getName() + ":" + environment.getUnwrappedType().getName();
        leaves.put(key, fieldDefinition);
        return environment.ok();
    }

    @Override
    public GraphQLSchemaTraversalControl visitAppliedDirective(GraphQLAppliedDirective appliedDirective, AppliedDirectiveVisitorEnvironment environment) {
        var key = "@" + environment.getContainer().getName() + "." + appliedDirective.getName();
        leaves.put(key, appliedDirective);
        return environment.ok();
    }

    @Override
    public GraphQLSchemaTraversalControl visitAppliedDirectiveArgument(GraphQLAppliedDirectiveArgument appliedDirectiveArgument, AppliedDirectiveArgumentVisitorEnvironment environment) {
        var key = "@" + environment.getContainer().getName() + "." + appliedDirectiveArgument.getName() + ":" + environment.getUnwrappedType().getName();
        leaves.put(key, appliedDirectiveArgument);
        return environment.ok();
    }

    @Override
    public GraphQLSchemaTraversalControl visitArgument(GraphQLArgument argument, ArgumentVisitorEnvironment environment) {
        var key = environment.getContainer().getName() + "." + argument.getName() + ":" + environment.getUnwrappedType().getName();
        leaves.put(key, argument);
        return environment.ok();
    }

    @Override
    public GraphQLSchemaTraversalControl visitDirective(GraphQLDirective directive, DirectiveVisitorEnvironment environment) {
        leaves.put(directive.getName(), directive);
        return environment.ok();
    }

    @Override
    public GraphQLSchemaTraversalControl visitEnumType(GraphQLEnumType enumType, EnumTypeVisitorEnvironment environment) {
        types.put(enumType.getName(), enumType);
        return environment.ok();
    }

    @Override
    public GraphQLSchemaTraversalControl visitEnumValueDefinition(GraphQLEnumValueDefinition enumValueDefinition, EnumValueDefinitionVisitorEnvironment environment) {
        leaves.put(environment.getContainer().getName() + "." + enumValueDefinition.getName(), enumValueDefinition);
        return environment.ok();
    }

    @Override
    public GraphQLSchemaTraversalControl visitInputObjectField(GraphQLInputObjectField inputObjectField, InputObjectFieldVisitorEnvironment environment) {
        var key = environment.getContainer().getName() + "." + inputObjectField.getName() + ":" + environment.getUnwrappedType().getName();
        leaves.put(key, inputObjectField);
        return environment.ok();
    }

    @Override
    public GraphQLSchemaTraversalControl visitInputObjectType(GraphQLInputObjectType inputObjectType, InputObjectTypeVisitorEnvironment environment) {
        types.put(inputObjectType.getName(), inputObjectType);
        return environment.ok();
    }

    @Override
    public GraphQLSchemaTraversalControl visitInterfaceType(GraphQLInterfaceType interfaceType, InterfaceTypeVisitorEnvironment environment) {
        types.put(interfaceType.getName(), interfaceType);
        return environment.ok();
    }

    @Override
    public GraphQLSchemaTraversalControl visitScalarType(GraphQLScalarType scalarType, ScalarTypeVisitorEnvironment environment) {
        types.put(scalarType.getName(), scalarType);
        return environment.ok();
    }

    @Override
    public GraphQLSchemaTraversalControl visitUnionType(GraphQLUnionType unionType, UnionTypeVisitorEnvironment environment) {
        types.put(unionType.getName(), unionType);
        return environment.ok();
    }

    @Override
    public GraphQLSchemaTraversalControl visitObjectType(GraphQLObjectType objectType, ObjectVisitorEnvironment environment) {
        types.put(objectType.getName(), objectType);
        return environment.ok();
    }
}
