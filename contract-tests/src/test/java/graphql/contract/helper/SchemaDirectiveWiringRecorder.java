package graphql.contract.helper;

import graphql.Internal;
import graphql.language.NamedNode;
import graphql.schema.GraphQLArgument;
import graphql.schema.GraphQLDirectiveContainer;
import graphql.schema.GraphQLEnumType;
import graphql.schema.GraphQLEnumValueDefinition;
import graphql.schema.GraphQLFieldDefinition;
import graphql.schema.GraphQLInputObjectField;
import graphql.schema.GraphQLInputObjectType;
import graphql.schema.GraphQLInterfaceType;
import graphql.schema.GraphQLObjectType;
import graphql.schema.GraphQLScalarType;
import graphql.schema.GraphQLTypeUtil;
import graphql.schema.GraphQLUnionType;
import graphql.schema.idl.SchemaDirectiveWiring;
import graphql.schema.idl.SchemaDirectiveWiringEnvironment;
import org.jspecify.annotations.Nullable;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Internal
public final class SchemaDirectiveWiringRecorder implements SchemaDirectiveWiring {
    private final Map<String, String> targets = new LinkedHashMap<>();
    private final Map<String, List<String>> runtimeParents = new LinkedHashMap<>();
    private final Map<String, List<String>> astParents = new LinkedHashMap<>();
    private final Map<String, String> fields = new LinkedHashMap<>();
    private final Map<String, String> containers = new LinkedHashMap<>();

    public Set<String> visited() {
        return Set.copyOf(targets.keySet());
    }

    public @Nullable String target(String element) {
        return targets.get(element);
    }

    public @Nullable List<String> runtimeParents(String element) {
        return runtimeParents.get(element);
    }

    public @Nullable List<String> astParents(String element) {
        return astParents.get(element);
    }

    public @Nullable String field(String element) {
        return fields.get(element);
    }

    public @Nullable String container(String element) {
        return containers.get(element);
    }

    private <T extends GraphQLDirectiveContainer> T record(SchemaDirectiveWiringEnvironment<T> environment) {
        var element = environment.getElement();
        var name = element.getName();
        var appliedDirective = environment.getAppliedDirective();
        targets.put(name, appliedDirective.getArgument("target").getValue());
        runtimeParents.put(name, environment.getElementParentTree().toList().stream().map(GraphQLTypeUtil::simplePrint).toList());
        astParents.put(name, environment.getNodeParentTree().toList().stream().map(NamedNode::getName).toList());
        var field = environment.getFieldDefinition();
        fields.put(name, field == null ? null : field.getName());
        var container = environment.getFieldsContainer();
        containers.put(name, container == null ? null : container.getName());
        return element;
    }

    @Override
    public GraphQLFieldDefinition onField(SchemaDirectiveWiringEnvironment<GraphQLFieldDefinition> environment) {
        return record(environment);
    }

    @Override
    public GraphQLArgument onArgument(SchemaDirectiveWiringEnvironment<GraphQLArgument> environment) {
        return record(environment);
    }

    @Override
    public GraphQLObjectType onObject(SchemaDirectiveWiringEnvironment<GraphQLObjectType> environment) {
        return record(environment);
    }

    @Override
    public GraphQLInterfaceType onInterface(SchemaDirectiveWiringEnvironment<GraphQLInterfaceType> environment) {
        return record(environment);
    }

    @Override
    public GraphQLUnionType onUnion(SchemaDirectiveWiringEnvironment<GraphQLUnionType> environment) {
        return record(environment);
    }

    @Override
    public GraphQLEnumType onEnum(SchemaDirectiveWiringEnvironment<GraphQLEnumType> environment) {
        return record(environment);
    }

    @Override
    public GraphQLEnumValueDefinition onEnumValue(SchemaDirectiveWiringEnvironment<GraphQLEnumValueDefinition> environment) {
        return record(environment);
    }

    @Override
    public GraphQLScalarType onScalar(SchemaDirectiveWiringEnvironment<GraphQLScalarType> environment) {
        return record(environment);
    }

    @Override
    public GraphQLInputObjectType onInputObjectType(SchemaDirectiveWiringEnvironment<GraphQLInputObjectType> environment) {
        return record(environment);
    }

    @Override
    public GraphQLInputObjectField onInputObjectField(SchemaDirectiveWiringEnvironment<GraphQLInputObjectField> environment) {
        return record(environment);
    }
}
