package graphql.execution;

import graphql.Internal;
import graphql.collect.ImmutableMapWithNullValues;
import graphql.introspection.Introspection;
import graphql.language.Argument;
import graphql.language.VariableReference;
import graphql.schema.DataFetcher;
import graphql.schema.GraphQLArgument;
import graphql.schema.GraphQLCodeRegistry;
import graphql.schema.GraphQLEnumType;
import graphql.schema.GraphQLFieldDefinition;
import graphql.schema.GraphQLObjectType;
import graphql.schema.GraphQLType;
import graphql.schema.GraphQLTypeUtil;
import graphql.schema.PropertyDataFetcherHelper;
import graphql.schema.PropertyReader;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.Set;

/**
 * Everything about a selected field of an object type that is the same for every object.
 */
@Internal
@NullMarked
final class PlannedField {

    private final ExecutionPlan executionPlan;
    final MergedField mergedField;
    final String resultKey;
    final GraphQLFieldDefinition definition;
    final PlannedType type;
    final boolean hasArguments;
    // immutable, so it does not have to be volatile
    private @Nullable PreparedArguments preparedArguments;
    /** whether later objects of the same type are going to use this instance */
    final boolean isKept;
    /** the data fetcher, or null if its factory has to be asked on each fetch */
    final @Nullable DataFetcher<?> dataFetcher;
    /** reads the property when that is all the data fetcher does */
    final @Nullable PropertyReader propertyReader;
    /** the property that is read, or null like the reader */
    final @Nullable String propertyName;
    /** the value of {@code __typename} */
    final @Nullable String typeName;
    /** if the value is just taken from the source object or is the {@code __typename}, whatever the arguments are */
    final boolean isPlainRead;
    // the return type the way it is printed, which only tracing asks for
    private @Nullable String printedType;
    /** the selections below this field, or null for a leaf */
    final ExecutionPlan.@Nullable SelectionPlansOfField subSelections;

    /**
     * @param isKept whether later objects of the same type are going to use this instance
     */
    PlannedField(ExecutionPlan executionPlan, GraphQLCodeRegistry codeRegistry, GraphQLObjectType parentType, MergedField mergedField, GraphQLFieldDefinition definition, boolean isKept) {
        this.executionPlan = executionPlan;
        this.mergedField = mergedField;
        this.resultKey = mergedField.getResultKey();
        this.definition = definition;
        this.type = new PlannedType(definition.getType());
        this.hasArguments = !definition.getArguments().isEmpty();
        this.isKept = isKept;
        this.dataFetcher = codeRegistry.getConstantDataFetcher(parentType.getName(), definition.getName(), definition);
        this.propertyReader = dataFetcher == null ? null : PropertyDataFetcherHelper.newPropertyReader(dataFetcher, definition);
        this.propertyName = propertyReader == null ? null : propertyReader.getPropertyName();
        this.typeName = dataFetcher == Introspection.TypeNameMetaFieldDefDataFetcher ? parentType.getName() : null;
        this.isPlainRead = !hasArguments && (propertyReader != null || typeName != null);
        this.subSelections = type.isComposite() ? executionPlan.plansOf(mergedField) : null;
    }

    boolean isLeaf() {
        return type.kind == PlannedType.Kind.SCALAR || type.kind == PlannedType.Kind.ENUM;
    }

    String getPrintedType() {
        String printedType = this.printedType;
        if (printedType == null) {
            this.printedType = printedType = GraphQLTypeUtil.simplePrint(definition.getType());
        }
        return printedType;
    }

    /**
     * Not before the field is fetched, since that takes time and memory, and a document may have many fields that are never reached.
     */
    PreparedArguments getPreparedArguments(GraphQLCodeRegistry codeRegistry) {
        PreparedArguments arguments = preparedArguments;
        return arguments != null ? arguments : prepareArguments(codeRegistry);
    }

    private synchronized PreparedArguments prepareArguments(GraphQLCodeRegistry codeRegistry) {
        PreparedArguments arguments = preparedArguments;
        if (arguments == null) {
            arguments = PreparedArguments.prepare(codeRegistry, definition.getArguments(), mergedField.getArguments());
            if (isKept) {
                executionPlan.addSize(arguments);
            }
            preparedArguments = arguments;
        }
        return arguments;
    }
}
