package graphql.validation;

import com.google.common.collect.Sets;
import graphql.Assert;
import graphql.Directives;
import graphql.ExperimentalApi;
import graphql.Internal;
import graphql.execution.CoercedVariables;
import graphql.execution.FieldCollector;
import graphql.execution.FieldCollectorParameters;
import graphql.execution.MergedField;
import graphql.execution.MergedSelectionSet;
import graphql.execution.TypeFromAST;
import graphql.execution.ValuesResolver;
import graphql.i18n.I18nMsg;
import graphql.introspection.Introspection;
import graphql.introspection.Introspection.DirectiveLocation;
import graphql.language.Argument;
import graphql.language.ArrayValue;
import graphql.language.AstComparator;
import graphql.language.BooleanValue;
import graphql.language.Definition;
import graphql.language.Directive;
import graphql.language.DirectiveDefinition;
import graphql.language.Document;
import graphql.language.Field;
import graphql.language.FragmentDefinition;
import graphql.language.FragmentSpread;
import graphql.language.InlineFragment;
import graphql.language.Node;
import graphql.language.NodeUtil;
import graphql.language.NullValue;
import graphql.language.ObjectField;
import graphql.language.ObjectValue;
import graphql.language.OperationDefinition;
import graphql.language.SchemaDefinition;
import graphql.language.Selection;
import graphql.language.SelectionSet;
import graphql.language.SourceLocation;
import graphql.language.StringValue;
import graphql.language.TypeDefinition;
import graphql.language.TypeName;
import graphql.language.Value;
import graphql.language.VariableDefinition;
import graphql.language.VariableReference;
import graphql.schema.GraphQLArgument;
import graphql.schema.GraphQLCompositeType;
import graphql.schema.GraphQLDirective;
import graphql.schema.GraphQLFieldDefinition;
import graphql.schema.GraphQLFieldsContainer;
import graphql.schema.GraphQLInputObjectField;
import graphql.schema.GraphQLInputObjectType;
import graphql.schema.GraphQLInputType;
import graphql.schema.GraphQLInterfaceType;
import graphql.schema.GraphQLNamedType;
import graphql.schema.GraphQLObjectType;
import graphql.schema.GraphQLOutputType;
import graphql.schema.GraphQLSchema;
import graphql.schema.GraphQLType;
import graphql.schema.GraphQLTypeUtil;
import graphql.schema.GraphQLUnionType;
import graphql.schema.GraphQLUnmodifiedType;
import graphql.schema.InputValueWithState;
import graphql.schema.visibility.DefaultGraphqlFieldVisibility;
import graphql.schema.visibility.GraphqlFieldVisibility;
import graphql.util.SelectionSetTraversalFrame;
import graphql.util.StringKit;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Deque;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Predicate;

import static graphql.Assert.assertNotNull;
import static graphql.schema.GraphQLTypeUtil.isEnum;
import static graphql.schema.GraphQLTypeUtil.isInput;
import static graphql.schema.GraphQLTypeUtil.isLeaf;
import static graphql.schema.GraphQLTypeUtil.isList;
import static graphql.schema.GraphQLTypeUtil.isNonNull;
import static graphql.schema.GraphQLTypeUtil.isNotWrapped;
import static graphql.schema.GraphQLTypeUtil.isNullable;
import static graphql.schema.GraphQLTypeUtil.isScalar;
import static graphql.schema.GraphQLTypeUtil.simplePrint;
import static graphql.schema.GraphQLTypeUtil.unwrapAll;
import static graphql.schema.GraphQLTypeUtil.unwrapNonNull;
import static graphql.schema.GraphQLTypeUtil.unwrapOne;

import static graphql.validation.ValidationError.newValidationError;
import static graphql.validation.ValidationErrorType.BadValueForDefaultArg;
import static graphql.validation.ValidationErrorType.DuplicateArgumentNames;
import static graphql.validation.ValidationErrorType.DuplicateDirectiveName;
import static graphql.validation.ValidationErrorType.DuplicateFragmentName;
import static graphql.validation.ValidationErrorType.DuplicateIncrementalLabel;
import static graphql.validation.ValidationErrorType.DuplicateOperationName;
import static graphql.validation.ValidationErrorType.DuplicateVariableName;
import static graphql.validation.ValidationErrorType.FieldUndefined;
import static graphql.validation.ValidationErrorType.FieldsConflict;
import static graphql.validation.ValidationErrorType.FragmentCycle;
import static graphql.validation.ValidationErrorType.FragmentTypeConditionInvalid;
import static graphql.validation.ValidationErrorType.InlineFragmentTypeConditionInvalid;
import static graphql.validation.ValidationErrorType.InvalidFragmentType;
import static graphql.validation.ValidationErrorType.LoneAnonymousOperationViolation;
import static graphql.validation.ValidationErrorType.MisplacedDirective;
import static graphql.validation.ValidationErrorType.MissingDirectiveArgument;
import static graphql.validation.ValidationErrorType.MissingFieldArgument;
import static graphql.validation.ValidationErrorType.NonExecutableDefinition;
import static graphql.validation.ValidationErrorType.NonInputTypeOnVariable;
import static graphql.validation.ValidationErrorType.NullValueForNonNullArgument;
import static graphql.validation.ValidationErrorType.SubselectionNotAllowed;
import static graphql.validation.ValidationErrorType.SubselectionRequired;
import static graphql.validation.ValidationErrorType.SubscriptionIntrospectionRootField;
import static graphql.validation.ValidationErrorType.SubscriptionMultipleRootFields;
import static graphql.validation.ValidationErrorType.UndefinedFragment;
import static graphql.validation.ValidationErrorType.UndefinedVariable;
import static graphql.validation.ValidationErrorType.UnknownArgument;
import static graphql.validation.ValidationErrorType.UnknownDirective;
import static graphql.validation.ValidationErrorType.UnknownOperation;
import static graphql.validation.ValidationErrorType.UnknownType;
import static graphql.validation.ValidationErrorType.UnusedFragment;
import static graphql.validation.ValidationErrorType.UnusedVariable;
import static graphql.validation.ValidationErrorType.VariableNotAllowed;
import static graphql.validation.ValidationErrorType.VariableTypeMismatch;
import static graphql.validation.ValidationErrorType.WrongType;
import static java.lang.System.arraycopy;
import static graphql.language.OperationDefinition.Operation.SUBSCRIPTION;
import static graphql.validation.ValidationErrorType.UniqueObjectFieldName;

/**
 * Validates the document and its operations with one iterative traversal.
 * Document-level rules visit each AST node once. Operation-scoped rules also follow
 * fragment spreads, visiting each referenced fragment once per operation. Repeated
 * spreads contribute cached complexity without repeating the operation-scoped checks.
 * Fragment visits finish before the spreading node's children, preserving validation
 * order and ancestor paths without nesting Java calls for fragment references.
 */
@Internal
@NullMarked
@SuppressWarnings("rawtypes")
public class OperationValidator {
    private static final OperationValidationRule[] VALIDATION_RULES = OperationValidationRule.values();

    // --- Infrastructure ---
    private final ValidationContext validationContext;
    private final ValidationErrorCollector errorCollector;
    private final ValidationUtil validationUtil;

    // --- Traversal context ---
    /**
     * The type whose fields are being selected, or null if it is unknown or no selection set has been entered.
     */
    private @Nullable GraphQLCompositeType parentType;
    /**
     * The innermost field being visited, or null if it is unknown or no field has been entered.
     */
    private @Nullable GraphQLFieldDefinition fieldDefinition;
    private @Nullable GraphQLDirective directiveDefinition;
    private boolean inVariableDefinitionDirective;
    private final List<String> queryPath = new ArrayList<>();
    private SelectionSetFrame frame = new SelectionSetFrame(null);

    /**
     * The operation currently being processed, including during fragment retraversal.
     */
    private @Nullable OperationDefinition currentOperation;
    /**
     * Counts operations, so that each can tell which fragments it has visited already.
     */
    private int operationNumber;
    /**
     * Number of active fragment expansions; 0 means primary document traversal.
     */
    private int fragmentRetraversalDepth = 0;
    /**
     * Counts what operation-scoped rules look at: directives, variables and fragments that contain them.
     */
    private int operationScopedNodes;
    /**
     * The fragment definitions by name. If a name is repeated, the last one counts.
     */
    private final Map<String, ValidatedFragment> fragments;

    private final GraphqlFieldVisibility fieldVisibility;
    /**
     * The answers of a field visibility that is not the default one. It is code of the application and can be slow, while several
     * checks need the same field, and some meet it many times. Field names are interned, so they are compared by identity.
     */
    private final Map<GraphQLFieldsContainer, Map<String, @Nullable GraphQLFieldDefinition>> visibleFields;

    // --- State: NoFragmentCycles ---
    private Set<String> fragmentsWithCycleErrors = Collections.emptySet();

    // --- State: NoUnusedFragments ---
    /**
     * The fragments spread by the operation or fragment definition being visited.
     */
    private List<String> spreadsInCurrentDefinition = Collections.emptyList();
    private final Map<String, List<String>> spreadsInFragment;
    private List<String> spreadsInOperations = Collections.emptyList();

    // --- State: NoUndefinedVariables, NoUnusedVariables, VariableTypesMatch ---
    /**
     * The variables of the current operation that have been visited, by name. If a name is repeated, the last one counts.
     */
    private Map<String, ValidatedVariable> variables = Collections.emptyMap();
    /**
     * Variables that were not defined when they were used. A definition can still follow if a variable directive used them.
     */
    private @Nullable Set<String> undefinedVariables;
    private final VariablesTypesMatcher variablesTypesMatcher = new VariablesTypesMatcher();

    // --- State: OverlappingFieldsCanBeMerged ---
    private final @Nullable MergedFieldsPreCheck mergedFieldsPreCheck;
    private final Set<Set<Field>> conflictsReported = new HashSet<>(0);
    private @Nullable Deque<SelectionSetTraversalFrame<GraphQLType>> fieldCollectionFrames;

    // --- State: LoneAnonymousOperation ---
    private boolean hasAnonymousOp = false;
    private int loneAnon_count = 0;

    // --- State: UniqueOperationNames ---
    private final Set<String> operationNames = new HashSet<>();

    // --- State: UniqueFragmentNames ---
    private final Set<String> fragmentNames;

    // --- State: DeferDirectiveLabel ---
    private @Nullable Set<String> checkedDeferLabels;

    private final QueryComplexityLimits complexityLimits;
    private final boolean generalMergedLimitsEnabled;

    private final int maxFieldOccurrences;
    private long fieldOccurrences;
    // Changes when a traversal encounters a cycle or missing fragment, whose total is incomplete.
    private int incompleteFragmentOccurrences;

    // --- State: Merged selections and complexity limits ---
    // Caches merge-check progress and merged child selections for the whole document.
    // All FieldAndType entries in a key set have the same response name
    // (the alias if present, otherwise the field name).
    // FieldAndType is identified only by the AST node.
    // Child selections depend on the document and schema, not the current operation.
    // They are grouped by response name and shared between merge-validation traversals.
    // Leaf-only sets share an empty map.
    // Example: `fields { a: name } fields { b: name }` uses the two `fields` AST nodes as the key
    // and caches their combined children under response names `a` and `b`, both selecting `name`.
    private final Map<Set<FieldAndType>, FieldValidationState<FieldAndType>> fieldValidationStates = new HashMap<>();

    // Caches merged field count, relative field depth and restricted coordinates for each common-parent validation set.
    // These are sets of fields checked together for matching field names and arguments.
    // Example: `fields { name } fields { description }` on __Type caches a count of 3 merged fields,
    // a relative depth of 2, and one occurrence of the restricted coordinate __Type.fields.
    // Its 4 expanded field occurrences are counted separately by fieldOccurrences.
    // Cached summaries contribute again at each response position where the set occurs.
    // Keys are the shared validation states for those sets, avoiding repeated hashing of their AST nodes.
    // A present key with a null value marks counting in progress, preventing recursion through fragment cycles.
    // This cache is scoped to one operation and is null when neither general nor Good Faith limits are active.
    private @Nullable Map<FieldValidationState<FieldAndType>, @Nullable MergedFieldComplexityCounts> mergedFieldCounts;
    private boolean introspectionQueryDetected = false;
    // The operations before this definition have been checked by validateOverlappingFieldsCanBeMerged.
    private int nextMergedDefinition;
    private int mergedOperations;

    /**
     * One bit for each enabled rule.
     */
    private final long enabledRules;

    public OperationValidator(ValidationContext validationContext, ValidationErrorCollector errorCollector, Predicate<OperationValidationRule> rulePredicate) {
        this.validationContext = validationContext;
        this.errorCollector = errorCollector;
        this.validationUtil = new ValidationUtil();
        this.enabledRules = enabledRules(rulePredicate);
        this.complexityLimits = validationContext.getQueryComplexityLimits();
        this.generalMergedLimitsEnabled = complexityLimits.getMaxMergedFieldCount() != Integer.MAX_VALUE
                || complexityLimits.getMaxDepth() != Integer.MAX_VALUE;
        this.maxFieldOccurrences = complexityLimits.getMaxFieldOccurrences();
        this.fragments = findFragments(validationContext);
        this.fieldVisibility = validationContext.getSchema().getCodeRegistry().getFieldVisibility();
        this.visibleFields = fieldVisibility == DefaultGraphqlFieldVisibility.DEFAULT_FIELD_VISIBILITY ? Collections.emptyMap() : new IdentityHashMap<>();
        this.spreadsInFragment = fragments.isEmpty() ? Collections.emptyMap() : new HashMap<>();
        this.fragmentNames = fragments.isEmpty() ? Collections.emptySet() : new HashSet<>();
        boolean checkMerging = isRuleEnabled(OperationValidationRule.OVERLAPPING_FIELDS_CAN_BE_MERGED);
        this.mergedFieldsPreCheck = generalMergedLimitsEnabled || checkMerging || complexityLimits.isIntrospectionLimitsEnabled()
                ? new MergedFieldsPreCheck(this, validationContext.getDocument(), validationContext.getSchema(), complexityLimits, checkMerging) : null;
    }

    private static Map<String, ValidatedFragment> findFragments(ValidationContext validationContext) {
        Map<String, ValidatedFragment> result = Collections.emptyMap();
        for (Definition<?> definition : validationContext.getDocument().getDefinitions()) {
            if (definition instanceof FragmentDefinition) {
                FragmentDefinition fragment = (FragmentDefinition) definition;
                GraphQLType type = validationContext.getSchema().getType(fragment.getTypeCondition().getName());
                result = result.isEmpty() ? new HashMap<>() : result;
                result.put(fragment.getName(), new ValidatedFragment(fragment, type));
            }
        }
        return result;
    }

    @Nullable ValidatedFragment getFragment(String name) {
        return fragments.get(name);
    }

    public void validate() {
        if (!fragments.isEmpty() && isRuleEnabled(OperationValidationRule.NO_FRAGMENT_CYCLES)) {
            findFragmentCycles(findFragmentSpreads());
        }
        Document document = validationContext.getDocument();
        checkDocument(document);
        for (Definition<?> definition : document.getDefinitions()) {
            if (definition instanceof OperationDefinition) {
                visitOperationDefinition((OperationDefinition) definition);
            } else if (definition instanceof FragmentDefinition) {
                visitFragmentDefinition((FragmentDefinition) definition);
            } else {
                visitOtherChildren(definition);
            }
        }
        documentFinished();
    }

    private void visitOperationDefinition(OperationDefinition operationDefinition) {
        checkOperationDefinition(operationDefinition);
        for (VariableDefinition variableDefinition : operationDefinition.getVariableDefinitions()) {
            visitVariableDefinition(variableDefinition);
        }
        visitDirectives(operationDefinition.getDirectives(), operationDefinition);
        SelectionSetFrame outermost = frame;
        enterSelectionSet(operationDefinition.getSelectionSet(), getOperationType(operationDefinition), false);
        visitSelectionSets(outermost);
        leaveOperationDefinition(operationDefinition);
    }

    /**
     * Visits a fragment where it is defined. Operations visit it again through spreads.
     */
    private void visitFragmentDefinition(FragmentDefinition fragmentDefinition) {
        TypeName typeCondition = fragmentDefinition.getTypeCondition();
        enterName(fragmentDefinition.getName());
        checkFragmentDefinition(fragmentDefinition);
        checkTypeName(typeCondition);
        visitDirectives(fragmentDefinition.getDirectives(), fragmentDefinition);
        SelectionSetFrame outermost = frame;
        enterSelectionSet(fragmentDefinition.getSelectionSet(), validationContext.getSchema().getType(typeCondition.getName()), true);
        visitSelectionSets(outermost);
        if (isRuleEnabled(OperationValidationRule.NO_UNUSED_FRAGMENTS)) {
            spreadsInFragment.put(fragmentDefinition.getName(), spreadsInCurrentDefinition);
        }
    }

    private void visitVariableDefinition(VariableDefinition variableDefinition) {
        GraphQLType type = TypeFromAST.getTypeFromAST(validationContext.getSchema(), variableDefinition.getType());
        GraphQLInputType inputType = type instanceof GraphQLInputType ? (GraphQLInputType) type : null;
        checkVariableDefinition(variableDefinition, type, inputType);
        checkTypeName(validationUtil.getUnmodifiedType(variableDefinition.getType()));
        if (variableDefinition.getDefaultValue() != null) {
            visitValue(variableDefinition.getDefaultValue(), inputType, null);
        }
        inVariableDefinitionDirective = true;
        visitDirectives(variableDefinition.getDirectives(), variableDefinition);
        inVariableDefinitionDirective = false;
    }

    /**
     * Executable documents should not have other definitions, but the names, directives and values in them are checked.
     */
    private void visitOther(Node<?> node, Node<?> parent) {
        if (node instanceof TypeName) {
            checkTypeName((TypeName) node);
        } else if (node instanceof Directive) {
            visitDirective((Directive) node, parent);
        } else if (node instanceof Value) {
            visitValue((Value<?>) node, null, null);
        } else {
            visitOtherChildren(node);
        }
    }

    private void visitOtherChildren(Node<?> node) {
        for (Node<?> child : node.getChildren()) {
            if (child != null) {
                visitOther(child, node);
            }
        }
    }

    private void enterSelectionSet(SelectionSet selectionSet, @Nullable GraphQLType ownerType, boolean named) {
        GraphQLUnmodifiedType unwrappedType = ownerType == null ? null : unwrapAll(ownerType);
        SelectionSetFrame inner = frame.inner();
        inner.selections = selectionSet.getSelections();
        inner.nextSelection = 0;
        inner.named = named;
        inner.outerParentType = parentType;
        inner.outerFieldDefinition = fieldDefinition;
        inner.spread = null;
        parentType = unwrappedType instanceof GraphQLCompositeType ? (GraphQLCompositeType) unwrappedType : null;
        frame = inner;
    }

    /**
     * Visits the selections of all frames inside the given one. Fragments are entered where they are spread, without nesting
     * Java calls, because documents can chain any number of them.
     */
    private void visitSelectionSets(SelectionSetFrame outermost) {
        while (frame != outermost) {
            SelectionSetFrame current = frame;
            if (current.nextSelection == current.selections.size()) {
                leaveSelectionSet(current);
                continue;
            }
            Selection<?> selection = current.selections.get(current.nextSelection++);
            if (selection instanceof Field) {
                visitField((Field) selection);
            } else if (selection instanceof InlineFragment) {
                visitInlineFragment((InlineFragment) selection);
            } else {
                visitFragmentSpread((FragmentSpread) selection);
            }
        }
    }

    private void leaveSelectionSet(SelectionSetFrame current) {
        frame = assertNotNull(current.outer);
        parentType = current.outerParentType;
        fieldDefinition = current.outerFieldDefinition;
        if (current.named) {
            leaveName();
        }
        FragmentSpread spread = current.spread;
        if (spread != null) {
            finishFragment(current);
            visitDirectives(spread.getDirectives(), spread);
        }
    }

    private void visitField(Field field) {
        SelectionSet selectionSet = field.getSelectionSet();
        if (selectionSet == null && !shouldRunDocumentLevelRules() && field.getArguments().isEmpty() && field.getDirectives().isEmpty()) {
            countField();
            return;
        }
        GraphQLFieldDefinition outerFieldDefinition = fieldDefinition;
        fieldDefinition = parentType == null ? null : getFieldDefinition(parentType, field.getName());
        enterName(field.getName());
        checkField(field);
        for (Argument argument : field.getArguments()) {
            visitArgument(argument);
        }
        visitDirectives(field.getDirectives(), field);
        if (selectionSet != null) {
            enterSelectionSet(selectionSet, fieldDefinition == null ? null : fieldDefinition.getType(), true);
            frame.outerFieldDefinition = outerFieldDefinition;
            return;
        }
        leaveName();
        fieldDefinition = outerFieldDefinition;
    }

    private void visitInlineFragment(InlineFragment inlineFragment) {
        checkInlineFragment(inlineFragment);
        TypeName typeCondition = inlineFragment.getTypeCondition();
        if (typeCondition != null) {
            checkTypeName(typeCondition);
        }
        visitDirectives(inlineFragment.getDirectives(), inlineFragment);
        GraphQLType type = typeCondition == null ? parentType : validationContext.getSchema().getType(typeCondition.getName());
        enterSelectionSet(inlineFragment.getSelectionSet(), type, false);
    }

    private void visitFragmentSpread(FragmentSpread fragmentSpread) {
        checkFragmentSpread(fragmentSpread);
        if (currentOperation == null || !enterFragment(fragmentSpread)) {
            visitDirectives(fragmentSpread.getDirectives(), fragmentSpread);
        }
    }

    /**
     * Starts to visit the fragment as part of the current operation, unless there is nothing left to find out.
     *
     * @return true if the fragment has been entered. The directives of the spread are visited after it.
     */
    private boolean enterFragment(FragmentSpread fragmentSpread) {
        ValidatedFragment fragment = fragments.get(fragmentSpread.getName());
        if (fragment == null) {
            incompleteFragmentOccurrences++;
            return false;
        }
        if (fragment.visitedInOperation == operationNumber) {
            addRepeatedFragmentOccurrences(fragment);
            return false;
        }
        fragment.visitedInOperation = operationNumber;
        if (fragment.onlyFields && fieldOccurrences + fragment.fieldOccurrences <= maxFieldOccurrences) {
            // an earlier operation has visited it, and the variables of this one make no difference
            fieldOccurrences += fragment.fieldOccurrences;
            return false;
        }
        FragmentDefinition definition = fragment.definition;
        int operationScopedNodesBefore = operationScopedNodes;
        fragmentRetraversalDepth++;
        enterName(definition.getName());
        visitDirectives(definition.getDirectives(), definition);
        enterSelectionSet(definition.getSelectionSet(), fragment.type, true);
        frame.spread = fragmentSpread;
        frame.fragment = fragment;
        frame.fieldOccurrencesBefore = fieldOccurrences;
        frame.incompleteOccurrencesBefore = incompleteFragmentOccurrences;
        frame.operationScopedNodesBefore = operationScopedNodesBefore;
        return true;
    }

    private void finishFragment(SelectionSetFrame current) {
        fragmentRetraversalDepth--;
        if (current.incompleteOccurrencesBefore != incompleteFragmentOccurrences) {
            return;
        }
        ValidatedFragment fragment = assertNotNull(current.fragment);
        if (fragment.fieldOccurrences == ValidatedFragment.UNKNOWN_OCCURRENCES) {
            fragment.fieldOccurrences = fieldOccurrences - current.fieldOccurrencesBefore;
        }
        fragment.onlyFields = current.operationScopedNodesBefore == operationScopedNodes;
    }

    private void visitDirectives(List<Directive> directives, Node<?> container) {
        for (int i = 0; i < directives.size(); i++) {
            visitDirective(directives.get(i), container);
        }
    }

    private void visitDirective(Directive directive, Node<?> container) {
        operationScopedNodes++;
        directiveDefinition = validationContext.getSchema().getDirective(directive.getName());
        checkDirective(directive, container);
        for (Argument argument : directive.getArguments()) {
            visitArgument(argument);
        }
        directiveDefinition = null;
    }

    private void visitArgument(Argument argument) {
        Value<?> value = argument.getValue();
        if (!shouldRunDocumentLevelRules() && !(value instanceof VariableReference) && !hasChildren(value)) {
            return;
        }
        GraphQLArgument argumentDefinition = getArgumentDefinition(argument.getName());
        checkArgument(argument, argumentDefinition);
        visitValue(value,
                argumentDefinition == null ? null : argumentDefinition.getType(),
                argumentDefinition == null ? null : argumentDefinition.getArgumentDefaultValue());
    }

    private static boolean hasChildren(Value<?> value) {
        return value instanceof ObjectValue || value instanceof ArrayValue;
    }

    /**
     * @param inputType    the type of the position the value is in, or null if it is unknown
     * @param defaultValue the default value of that position, or null if it cannot have one
     */
    private void visitValue(Value<?> value, @Nullable GraphQLInputType inputType, @Nullable InputValueWithState defaultValue) {
        if (value instanceof VariableReference) {
            checkVariable((VariableReference) value, inputType, defaultValue);
        } else if (hasChildren(value)) {
            visitNestedValues(value, inputType);
        }
    }

    /**
     * Visits a list or input object and everything in it, parents first and without nesting Java calls.
     */
    private void visitNestedValues(Value<?> outermost, @Nullable GraphQLInputType outermostType) {
        // alternates nodes and the types of their positions
        List<@Nullable Object> pending = new ArrayList<>();
        pending.add(outermost);
        pending.add(outermostType);
        while (!pending.isEmpty()) {
            GraphQLInputType inputType = (GraphQLInputType) pending.remove(pending.size() - 1);
            Object node = pending.remove(pending.size() - 1);
            if (node instanceof ArrayValue) {
                addPending(pending, ((ArrayValue) node).getValues(), getElementType(inputType));
            } else if (node instanceof ObjectValue) {
                checkObjectValue((ObjectValue) node);
                addPending(pending, ((ObjectValue) node).getObjectFields(), inputType);
            } else if (node instanceof ObjectField) {
                ObjectField objectField = (ObjectField) node;
                Value<?> value = objectField.getValue();
                GraphQLInputObjectField inputField = getInputField(inputType, objectField.getName());
                GraphQLInputType fieldType = inputField == null ? null : inputField.getType();
                if (hasChildren(value)) {
                    pending.add(value);
                    pending.add(fieldType);
                } else {
                    visitValue(value, fieldType, inputField == null ? null : inputField.getInputFieldDefaultValue());
                }
            } else if (node instanceof VariableReference) {
                visitValue((VariableReference) node, inputType, null);
            }
        }
    }

    private static void addPending(List<@Nullable Object> pending, List<? extends Node> nodes, @Nullable GraphQLInputType inputType) {
        for (int i = nodes.size() - 1; i >= 0; i--) {
            pending.add(nodes.get(i));
            pending.add(inputType);
        }
    }

    private static @Nullable GraphQLInputType getElementType(@Nullable GraphQLInputType inputType) {
        GraphQLType nullableType = inputType == null ? null : unwrapNonNull(inputType);
        return nullableType != null && isList(nullableType) ? (GraphQLInputType) unwrapOne(nullableType) : null;
    }

    private @Nullable GraphQLInputObjectField getInputField(@Nullable GraphQLInputType inputType, String name) {
        GraphQLUnmodifiedType unwrappedType = inputType == null ? null : unwrapAll(inputType);
        if (!(unwrappedType instanceof GraphQLInputObjectType)) {
            return null;
        }
        return validationContext.getSchema().getCodeRegistry().getFieldVisibility().getFieldDefinition((GraphQLInputObjectType) unwrappedType, name);
    }

    private static long enabledRules(Predicate<OperationValidationRule> predicate) {
        long enabled = 0;
        for (OperationValidationRule rule : VALIDATION_RULES) {
            if (predicate.test(rule)) {
                enabled |= 1L << rule.ordinal();
            }
        }
        return enabled;
    }

    private boolean isRuleEnabled(OperationValidationRule rule) {
        return (enabledRules & 1L << rule.ordinal()) != 0;
    }

    private @Nullable GraphQLObjectType getOperationType(
            OperationDefinition operationDefinition) {
        if (operationDefinition.getOperation() == OperationDefinition.Operation.QUERY) {
            return validationContext.getSchema().getQueryType();
        }
        if (operationDefinition.getOperation() == OperationDefinition.Operation.MUTATION) {
            return validationContext.getSchema().getMutationType();
        }
        Assert.assertTrue(
                OperationDefinition.Operation.SUBSCRIPTION.equals(
                        operationDefinition.getOperation()));
        return validationContext.getSchema().getSubscriptionType();
    }

    @Nullable GraphQLFieldDefinition getFieldDefinition(GraphQLCompositeType compositeType, String fieldName) {
        if (fieldName.startsWith("__")) {
            GraphQLFieldDefinition introspectionField = getIntrospectionField(compositeType, fieldName);
            if (introspectionField != null) {
                return introspectionField;
            }
        }
        if (compositeType instanceof GraphQLFieldsContainer) {
            return getVisibleField((GraphQLFieldsContainer) compositeType, fieldName);
        }
        return null;
    }

    private @Nullable GraphQLFieldDefinition getVisibleField(GraphQLFieldsContainer container, String fieldName) {
        if (fieldVisibility == DefaultGraphqlFieldVisibility.DEFAULT_FIELD_VISIBILITY) {
            return container.getFieldDefinition(fieldName);
        }
        Map<String, @Nullable GraphQLFieldDefinition> known = visibleFields.computeIfAbsent(container, key -> new IdentityHashMap<>(4));
        GraphQLFieldDefinition definition = known.get(fieldName);
        if (definition == null && !known.containsKey(fieldName)) {
            definition = fieldVisibility.getFieldDefinition(container, fieldName);
            known.put(fieldName, definition);
        }
        return definition;
    }

    private @Nullable GraphQLFieldDefinition getIntrospectionField(GraphQLCompositeType compositeType, String fieldName) {
        GraphQLSchema schema = validationContext.getSchema();
        if (schema.getQueryType().equals(compositeType)) {
            if (fieldName.equals(schema.getIntrospectionSchemaFieldDefinition().getName())) {
                return schema.getIntrospectionSchemaFieldDefinition();
            }
            if (fieldName.equals(schema.getIntrospectionTypeFieldDefinition().getName())) {
                return schema.getIntrospectionTypeFieldDefinition();
            }
        }
        boolean isTypename = fieldName.equals(schema.getIntrospectionTypenameFieldDefinition().getName());
        return isTypename ? schema.getIntrospectionTypenameFieldDefinition() : null;
    }

    private @Nullable GraphQLArgument getArgumentDefinition(String name) {
        if (directiveDefinition != null) {
            return directiveDefinition.getArgument(name);
        }
        return fieldDefinition == null ? null : fieldDefinition.getArgument(name);
    }

    private void enterName(String name) {
        queryPath.add(name);
    }

    private void leaveName() {
        queryPath.remove(queryPath.size() - 1);
    }

    /**
     * Returns true when document-level rules should run.
     *
     * <p>Document-level rules validate each AST node exactly once during the primary
     * document traversal. They do NOT re-run when fragments are traversed through
     * spreads, which prevents duplicate validation errors.
     *
     * <p>Examples: {@code FieldsOnCorrectType}, {@code UniqueFragmentNames},
     * {@code ScalarLeaves}, {@code KnownDirectives}.
     *
     * @return true if {@code fragmentRetraversalDepth == 0} (primary traversal)
     */
    private boolean shouldRunDocumentLevelRules() {
        return fragmentRetraversalDepth == 0;
    }

    /**
     * Returns true when operation-scoped rules should run.
     *
     * <p>Operation-scoped rules must follow fragment spreads to see the complete
     * picture of an operation. They track state across all code paths, including
     * fragments referenced by the operation.
     *
     * <p>Examples: {@code NoUndefinedVariables}, {@code NoUnusedVariables},
     * {@code VariableTypesMatch}, {@code DeferDirectiveOnRootLevel}.
     *
     * @return true if currently processing within an operation scope
     */
    private boolean shouldRunOperationScopedRules() {
        return currentOperation != null;
    }

    private void addError(ValidationErrorType validationErrorType, Collection<? extends Node<?>> locations, String description) {
        List<SourceLocation> locationList = new ArrayList<>();
        for (Node<?> node : locations) {
            SourceLocation sourceLocation = node.getSourceLocation();
            if (sourceLocation != null) {
                locationList.add(sourceLocation);
            }
        }
        addError(newValidationError()
                .validationErrorType(validationErrorType)
                .sourceLocations(locationList)
                .description(description));
    }

    private void addError(ValidationErrorType validationErrorType, @Nullable SourceLocation location, String description) {
        addError(newValidationError()
                .validationErrorType(validationErrorType)
                .sourceLocation(location)
                .description(description));
    }

    private void addError(ValidationError.Builder validationError) {
        errorCollector.addError(validationError.queryPath(getQueryPath()).build());
    }

    private @Nullable List<String> getQueryPath() {
        if (queryPath.isEmpty()) {
            return null;
        }
        return new ArrayList<>(queryPath);
    }

    private String i18n(ValidationErrorType validationErrorType, I18nMsg i18nMsg) {
        return i18n(validationErrorType, i18nMsg.getMsgKey(), i18nMsg.getMsgArguments());
    }

    private String i18n(ValidationErrorType validationErrorType, String msgKey, Object... msgArgs) {
        Object[] params = new Object[msgArgs.length + 1];
        params[0] = mkTypeAndPath(validationErrorType);
        arraycopy(msgArgs, 0, params, 1, msgArgs.length);
        return validationContext.i18n(msgKey, params);
    }

    private String mkTypeAndPath(ValidationErrorType validationErrorType) {
        List<String> queryPath = getQueryPath();
        StringBuilder sb = new StringBuilder();
        sb.append(validationErrorType);
        if (queryPath != null) {
            sb.append("@[").append(String.join("/", queryPath)).append("]");
        }
        return sb.toString();
    }

    private boolean isExperimentalApiKeyEnabled(String key) {
        Object value = validationContext.getGraphQLContext().get(key);
        return value instanceof Boolean && (Boolean) value;
    }

    private void checkDocument(Document document) {
        if (isRuleEnabled(OperationValidationRule.EXECUTABLE_DEFINITIONS)) {
            validateExecutableDefinitions(document);
        }
    }

    private void checkArgument(Argument argument, @Nullable GraphQLArgument argumentDefinition) {
        if (shouldRunDocumentLevelRules()) {
            if (argumentDefinition != null && isRuleEnabled(OperationValidationRule.ARGUMENTS_OF_CORRECT_TYPE)) {
                validateArgumentsOfCorrectType(argument, argumentDefinition);
            }
            if (argumentDefinition == null && isRuleEnabled(OperationValidationRule.KNOWN_ARGUMENT_NAMES)) {
                validateKnownArgumentNames(argument);
            }
        }
    }

    private void checkTypeName(TypeName typeName) {
        if (shouldRunDocumentLevelRules()) {
            if (isRuleEnabled(OperationValidationRule.KNOWN_TYPE_NAMES)) {
                validateKnownTypeNames(typeName);
            }
        }
    }

    private void checkVariableDefinition(VariableDefinition variableDefinition, @Nullable GraphQLType type, @Nullable GraphQLInputType inputType) {
        if (isRuleEnabled(OperationValidationRule.VARIABLE_DEFAULT_VALUES_OF_CORRECT_TYPE)) {
            validateVariableDefaultValuesOfCorrectType(variableDefinition, inputType);
        }
        if (isRuleEnabled(OperationValidationRule.VARIABLES_ARE_INPUT_TYPES)) {
            validateVariablesAreInputTypes(variableDefinition);
        }
        String name = variableDefinition.getName();
        ValidatedVariable previous = variables.get(name);
        boolean used = (previous != null && previous.used) || (undefinedVariables != null && undefinedVariables.contains(name));
        variables.put(name, new ValidatedVariable(variableDefinition, type, used));
    }

    private void countField() {
        if (maxFieldOccurrences != Integer.MAX_VALUE && currentOperation != null) {
            addFieldOccurrences(1);
        }
    }

    private void checkField(Field field) {
        countField();
        if (shouldRunDocumentLevelRules()) {
            if (isRuleEnabled(OperationValidationRule.FIELDS_ON_CORRECT_TYPE)) {
                validateFieldsOnCorrectType(field);
            }
            if (isRuleEnabled(OperationValidationRule.SCALAR_LEAVES)) {
                validateScalarLeaves(field);
            }
            if (isRuleEnabled(OperationValidationRule.PROVIDED_NON_NULL_ARGUMENTS)) {
                validateProvidedNonNullArguments_field(field);
            }
            if (isRuleEnabled(OperationValidationRule.UNIQUE_ARGUMENT_NAMES)) {
                validateUniqueArgumentNames_field(field);
            }
            if (isRuleEnabled(OperationValidationRule.UNIQUE_DIRECTIVE_NAMES_PER_LOCATION)) {
                validateUniqueDirectiveNamesPerLocation(field, field.getDirectives());
            }
        }
    }

    private void checkInlineFragment(InlineFragment inlineFragment) {
        if (shouldRunDocumentLevelRules()) {
            if (isRuleEnabled(OperationValidationRule.FRAGMENTS_ON_COMPOSITE_TYPE)) {
                validateFragmentsOnCompositeType_inline(inlineFragment);
            }
            if (isRuleEnabled(OperationValidationRule.POSSIBLE_FRAGMENT_SPREADS)) {
                validatePossibleFragmentSpreads_inline(inlineFragment);
            }
            if (isRuleEnabled(OperationValidationRule.UNIQUE_DIRECTIVE_NAMES_PER_LOCATION)) {
                validateUniqueDirectiveNamesPerLocation(inlineFragment, inlineFragment.getDirectives());
            }
        }
    }

    private void checkDirective(Directive directive, Node<?> container) {
        if (shouldRunDocumentLevelRules()) {
            if (isRuleEnabled(OperationValidationRule.KNOWN_DIRECTIVES)) {
                validateKnownDirectives(directive, container);
            }
            if (isRuleEnabled(OperationValidationRule.PROVIDED_NON_NULL_ARGUMENTS)) {
                validateProvidedNonNullArguments_directive(directive);
            }
            if (isRuleEnabled(OperationValidationRule.UNIQUE_ARGUMENT_NAMES)) {
                validateUniqueArgumentNames_directive(directive);
            }
            if (isRuleEnabled(OperationValidationRule.DEFER_DIRECTIVE_LABEL)) {
                validateDeferDirectiveLabel(directive);
            }
        }
        if (shouldRunOperationScopedRules()) {
            if (isRuleEnabled(OperationValidationRule.DEFER_DIRECTIVE_ON_ROOT_LEVEL)) {
                validateDeferDirectiveOnRootLevel(directive);
            }
            if (isRuleEnabled(OperationValidationRule.DEFER_DIRECTIVE_ON_VALID_OPERATION)) {
                validateDeferDirectiveOnValidOperation(directive);
            }
        }
    }

    private void checkFragmentSpread(FragmentSpread node) {
        if (shouldRunDocumentLevelRules()) {
            if (isRuleEnabled(OperationValidationRule.KNOWN_FRAGMENT_NAMES)) {
                validateKnownFragmentNames(node);
            }
            if (isRuleEnabled(OperationValidationRule.POSSIBLE_FRAGMENT_SPREADS)) {
                validatePossibleFragmentSpreads_spread(node);
            }
            if (isRuleEnabled(OperationValidationRule.NO_UNUSED_FRAGMENTS)) {
                spreadsInCurrentDefinition = spreadsInCurrentDefinition.isEmpty() ? new ArrayList<>() : spreadsInCurrentDefinition;
                spreadsInCurrentDefinition.add(node.getName());
            }
            if (isRuleEnabled(OperationValidationRule.UNIQUE_DIRECTIVE_NAMES_PER_LOCATION)) {
                validateUniqueDirectiveNamesPerLocation(node, node.getDirectives());
            }
        }
    }

    private void addFieldOccurrences(long occurrences) {
        fieldOccurrences += occurrences;
        if (fieldOccurrences > maxFieldOccurrences) {
            throw new QueryComplexityLimitsExceeded(ValidationErrorType.MaxQueryFieldOccurrencesExceeded,
                    maxFieldOccurrences, fieldOccurrences);
        }
    }

    private void addRepeatedFragmentOccurrences(ValidatedFragment fragment) {
        if (!fragment.onlyFields) {
            operationScopedNodes++;
        }
        if (maxFieldOccurrences == Integer.MAX_VALUE) {
            return;
        }
        if (fragment.fieldOccurrences == ValidatedFragment.UNKNOWN_OCCURRENCES) {
            incompleteFragmentOccurrences++;
            return;
        }
        addFieldOccurrences(fragment.fieldOccurrences);
    }

    private void checkFragmentDefinition(FragmentDefinition fragmentDefinition) {
        if (shouldRunDocumentLevelRules()) {
            if (isRuleEnabled(OperationValidationRule.FRAGMENTS_ON_COMPOSITE_TYPE)) {
                validateFragmentsOnCompositeType_definition(fragmentDefinition);
            }
            if (isRuleEnabled(OperationValidationRule.NO_FRAGMENT_CYCLES)) {
                validateNoFragmentCycles(fragmentDefinition);
            }
            spreadsInCurrentDefinition = Collections.emptyList();
            if (isRuleEnabled(OperationValidationRule.UNIQUE_FRAGMENT_NAMES)) {
                validateUniqueFragmentNames(fragmentDefinition);
            }
            if (isRuleEnabled(OperationValidationRule.UNIQUE_DIRECTIVE_NAMES_PER_LOCATION)) {
                validateUniqueDirectiveNamesPerLocation(fragmentDefinition, fragmentDefinition.getDirectives());
            }
        }
    }

    private void checkOperationDefinition(OperationDefinition operationDefinition) {
        currentOperation = operationDefinition;
        operationNumber++;
        fieldOccurrences = 0;

        if (mergedFieldsPreCheck != null && !mergedFieldsPreCheck.passes(operationDefinition.getSelectionSet(), getOperationType(operationDefinition))) {
            validateOverlappingFieldsCanBeMerged();
        }
        if (isRuleEnabled(OperationValidationRule.LONE_ANONYMOUS_OPERATION)) {
            validateLoneAnonymousOperation(operationDefinition);
        }
        if (isRuleEnabled(OperationValidationRule.UNIQUE_OPERATION_NAMES)) {
            validateUniqueOperationNames(operationDefinition);
        }
        if (isRuleEnabled(OperationValidationRule.UNIQUE_VARIABLE_NAMES)) {
            validateUniqueVariableNames(operationDefinition);
        }
        if (isRuleEnabled(OperationValidationRule.SUBSCRIPTION_UNIQUE_ROOT_FIELD)) {
            validateSubscriptionUniqueRootField(operationDefinition);
        }
        if (isRuleEnabled(OperationValidationRule.UNIQUE_DIRECTIVE_NAMES_PER_LOCATION)) {
            validateUniqueDirectiveNamesPerLocation(operationDefinition, operationDefinition.getDirectives());
        }
        if (isRuleEnabled(OperationValidationRule.KNOWN_OPERATION_TYPES)) {
            validateKnownOperationTypes(operationDefinition);
        }
        spreadsInCurrentDefinition = Collections.emptyList();
        variables = operationDefinition.getVariableDefinitions().isEmpty() ? Collections.emptyMap() : new HashMap<>();
        undefinedVariables = null;
    }

    private void checkVariable(VariableReference variableReference, @Nullable GraphQLInputType locationType, @Nullable InputValueWithState locationDefault) {
        operationScopedNodes++;
        if (shouldRunDocumentLevelRules()) {
            if (isRuleEnabled(OperationValidationRule.VARIABLES_NOT_ALLOWED_IN_DIRECTIVES_ON_VARIABLE_DEFINITIONS)) {
                validateVariableNotAllowedInConstantDirective(variableReference);
            }
        }
        if (shouldRunOperationScopedRules()) {
            ValidatedVariable variable = variables.get(variableReference.getName());
            if (variable == null) {
                visitUndefinedVariable(variableReference);
                return;
            }
            if (isRuleEnabled(OperationValidationRule.VARIABLE_TYPES_MATCH)) {
                validateVariableTypesMatch(variableReference, variable, locationType, locationDefault);
            }
            variable.used = true;
        }
    }

    private void checkObjectValue(ObjectValue objectValue) {
        if (shouldRunDocumentLevelRules()) {
            if (isRuleEnabled(OperationValidationRule.UNIQUE_OBJECT_FIELD_NAME)) {
                validateUniqueObjectFieldName(objectValue);
            }
        }
    }

    private void leaveOperationDefinition(OperationDefinition operationDefinition) {
        if (!spreadsInCurrentDefinition.isEmpty()) {
            spreadsInOperations = spreadsInOperations.isEmpty() ? new ArrayList<>() : spreadsInOperations;
            spreadsInOperations.addAll(spreadsInCurrentDefinition);
        }
        currentOperation = null;

        if (isRuleEnabled(OperationValidationRule.NO_UNUSED_VARIABLES)) {
            for (VariableDefinition variableDefinition : operationDefinition.getVariableDefinitions()) {
                if (!assertNotNull(variables.get(variableDefinition.getName())).used) {
                    String message = i18n(UnusedVariable, "NoUnusedVariables.unusedVariable", variableDefinition.getName());
                    addError(UnusedVariable, variableDefinition.getSourceLocation(), message);
                }
            }
        }

        introspectionQueryDetected = false;
        mergedFieldCounts = null;
    }

    private void documentFinished() {
        if (!fragments.isEmpty() && isRuleEnabled(OperationValidationRule.NO_UNUSED_FRAGMENTS)) {
            validateNoUnusedFragments();
        }
    }

    // --- ExecutableDefinitions ---
    private void validateExecutableDefinitions(Document document) {
        document.getDefinitions().forEach(definition -> {
            if (!(definition instanceof OperationDefinition)
                    && !(definition instanceof FragmentDefinition)) {
                String message = nonExecutableDefinitionMessage(definition);
                addError(NonExecutableDefinition, definition.getSourceLocation(), message);
            }
        });
    }

    private String nonExecutableDefinitionMessage(Definition definition) {
        if (definition instanceof TypeDefinition) {
            return i18n(NonExecutableDefinition, "ExecutableDefinitions.notExecutableType", ((TypeDefinition) definition).getName());
        } else if (definition instanceof SchemaDefinition) {
            return i18n(NonExecutableDefinition, "ExecutableDefinitions.notExecutableSchema");
        } else if (definition instanceof DirectiveDefinition) {
            return i18n(NonExecutableDefinition, "ExecutableDefinitions.notExecutableDirective", ((DirectiveDefinition) definition).getName());
        }
        return i18n(NonExecutableDefinition, "ExecutableDefinitions.notExecutableDefinition");
    }

    // --- ArgumentsOfCorrectType ---
    private void validateArgumentsOfCorrectType(Argument argument, GraphQLArgument fieldArgument) {
        if (argument.getValue() instanceof VariableReference) {
            return;
        }
        ArgumentValidationUtil argValidationUtil = new ArgumentValidationUtil(argument);
        if (!argValidationUtil.isValidLiteralValue(argument.getValue(), fieldArgument.getType(),
                validationContext.getSchema(), validationContext.getGraphQLContext(), validationContext.getI18n().getLocale())) {
            String message = i18n(WrongType, argValidationUtil.getMsgAndArgs());
            addError(newValidationError()
                    .validationErrorType(WrongType)
                    .sourceLocation(argument.getSourceLocation())
                    .description(message)
                    .extensions(argValidationUtil.getErrorExtensions()));
        }
    }

    // --- FieldsOnCorrectType ---
    private void validateFieldsOnCorrectType(Field field) {
        if (parentType != null && fieldDefinition == null) {
            String message = i18n(FieldUndefined, "FieldsOnCorrectType.unknownField", field.getName(), parentType.getName());
            addError(FieldUndefined, field.getSourceLocation(), message);
        }
    }

    // --- FragmentsOnCompositeType ---
    private void validateFragmentsOnCompositeType_inline(InlineFragment inlineFragment) {
        if (inlineFragment.getTypeCondition() == null) {
            return;
        }
        GraphQLType type = validationContext.getSchema().getType(inlineFragment.getTypeCondition().getName());
        if (type == null) {
            return;
        }
        if (!(type instanceof GraphQLCompositeType)) {
            String message = i18n(InlineFragmentTypeConditionInvalid, "FragmentsOnCompositeType.invalidInlineTypeCondition");
            addError(InlineFragmentTypeConditionInvalid, inlineFragment.getSourceLocation(), message);
        }
    }

    private void validateFragmentsOnCompositeType_definition(FragmentDefinition fragmentDefinition) {
        GraphQLType type = validationContext.getSchema().getType(fragmentDefinition.getTypeCondition().getName());
        if (type == null) {
            return;
        }
        if (!(type instanceof GraphQLCompositeType)) {
            String message = i18n(FragmentTypeConditionInvalid, "FragmentsOnCompositeType.invalidFragmentTypeCondition");
            addError(FragmentTypeConditionInvalid, fragmentDefinition.getSourceLocation(), message);
        }
    }

    // --- KnownArgumentNames ---
    private void validateKnownArgumentNames(Argument argument) {
        if (directiveDefinition != null) {
            String message = i18n(UnknownDirective, "KnownArgumentNames.unknownDirectiveArg", argument.getName());
            addError(UnknownDirective, argument.getSourceLocation(), message);
        } else if (fieldDefinition != null) {
            String message = i18n(UnknownArgument, "KnownArgumentNames.unknownFieldArg", argument.getName());
            addError(UnknownArgument, argument.getSourceLocation(), message);
        }
    }

    // --- KnownDirectives ---
    private void validateKnownDirectives(Directive directive, Node<?> container) {
        GraphQLDirective graphQLDirective = directiveDefinition;
        if (graphQLDirective == null) {
            String message = i18n(UnknownDirective, "KnownDirectives.unknownDirective", directive.getName());
            addError(UnknownDirective, directive.getSourceLocation(), message);
            return;
        }
        if (hasInvalidLocation(graphQLDirective, container)) {
            String message = i18n(MisplacedDirective, "KnownDirectives.directiveNotAllowed", directive.getName());
            addError(MisplacedDirective, directive.getSourceLocation(), message);
        }
    }

    private boolean hasInvalidLocation(GraphQLDirective directive, Node ancestor) {
        EnumSet<DirectiveLocation> validLocations = directive.validLocations();
        if (ancestor instanceof OperationDefinition) {
            OperationDefinition.Operation operation = ((OperationDefinition) ancestor).getOperation();
            if (OperationDefinition.Operation.QUERY.equals(operation)) {
                return !validLocations.contains(DirectiveLocation.QUERY);
            } else if (OperationDefinition.Operation.MUTATION.equals(operation)) {
                return !validLocations.contains(DirectiveLocation.MUTATION);
            } else if (OperationDefinition.Operation.SUBSCRIPTION.equals(operation)) {
                return !validLocations.contains(DirectiveLocation.SUBSCRIPTION);
            }
        } else if (ancestor instanceof Field) {
            return !(validLocations.contains(DirectiveLocation.FIELD));
        } else if (ancestor instanceof FragmentSpread) {
            return !(validLocations.contains(DirectiveLocation.FRAGMENT_SPREAD));
        } else if (ancestor instanceof FragmentDefinition) {
            return !(validLocations.contains(DirectiveLocation.FRAGMENT_DEFINITION));
        } else if (ancestor instanceof InlineFragment) {
            return !(validLocations.contains(DirectiveLocation.INLINE_FRAGMENT));
        } else if (ancestor instanceof VariableDefinition) {
            return !(validLocations.contains(DirectiveLocation.VARIABLE_DEFINITION));
        }
        return true;
    }

    // --- KnownFragmentNames ---
    private void validateKnownFragmentNames(FragmentSpread fragmentSpread) {
        if (!fragments.containsKey(fragmentSpread.getName())) {
            String message = i18n(UndefinedFragment, "KnownFragmentNames.undefinedFragment", fragmentSpread.getName());
            addError(UndefinedFragment, fragmentSpread.getSourceLocation(), message);
        }
    }

    // --- KnownTypeNames ---
    private void validateKnownTypeNames(TypeName typeName) {
        if (validationContext.getSchema().getType(typeName.getName()) == null) {
            String message = i18n(UnknownType, "KnownTypeNames.unknownType", typeName.getName());
            addError(UnknownType, typeName.getSourceLocation(), message);
        }
    }

    // --- NoFragmentCycles ---
    /**
     * Returns the names of the fragments spread in each fragment, in document order.
     */
    private Map<String, Set<String>> findFragmentSpreads() {
        Map<String, Set<String>> result = new LinkedHashMap<>();
        Deque<Selection> pending = new ArrayDeque<>();
        for (Definition<?> definition : validationContext.getDocument().getDefinitions()) {
            if (definition instanceof FragmentDefinition) {
                FragmentDefinition fragmentDefinition = (FragmentDefinition) definition;
                result.put(fragmentDefinition.getName(), gatherSpreads(fragmentDefinition, pending));
            }
        }
        return result;
    }

    private static Set<String> gatherSpreads(FragmentDefinition fragmentDefinition, Deque<Selection> pending) {
        Set<String> spreads = Collections.emptySet();
        pushSelections(pending, fragmentDefinition.getSelectionSet());
        while (!pending.isEmpty()) {
            Selection<?> selection = pending.pop();
            if (selection instanceof FragmentSpread) {
                spreads = spreads.isEmpty() ? new LinkedHashSet<>() : spreads;
                spreads.add(((FragmentSpread) selection).getName());
            } else if (selection instanceof Field) {
                pushSelections(pending, ((Field) selection).getSelectionSet());
            } else {
                pushSelections(pending, ((InlineFragment) selection).getSelectionSet());
            }
        }
        return spreads;
    }

    private static void pushSelections(Deque<Selection> pending, @Nullable SelectionSet selectionSet) {
        if (selectionSet == null) {
            return;
        }
        List<Selection> selections = selectionSet.getSelections();
        for (int index = selections.size() - 1; index >= 0; index--) {
            Selection<?> selection = selections.get(index);
            if (!(selection instanceof Field) || ((Field) selection).getSelectionSet() != null) {
                pending.push(selection);
            }
        }
    }

    private void validateNoFragmentCycles(FragmentDefinition fragmentDefinition) {
        if (!fragmentsWithCycleErrors.contains(fragmentDefinition.getName())) {
            return;
        }
        String message = i18n(FragmentCycle, "NoFragmentCycles.cyclesNotAllowed");
        addError(FragmentCycle, Collections.singletonList(fragmentDefinition), message);
    }

    private void findFragmentCycles(Map<String, Set<String>> fragmentSpreads) {
        Set<String> visitedFragments = new HashSet<>();
        for (Map.Entry<String, Set<String>> entry : fragmentSpreads.entrySet()) {
            if (!visitedFragments.add(entry.getKey()) || entry.getValue().isEmpty()) {
                continue;
            }
            findFragmentCycles(fragmentSpreads, entry.getKey(), visitedFragments);
        }
    }

    private void findFragmentCycles(Map<String, Set<String>> fragmentSpreads, String firstFragment, Set<String> visitedFragments) {
        Set<String> visitingFragments = new HashSet<>();
        Deque<String> fragmentStack = new ArrayDeque<>();
        Deque<Iterator<String>> spreadIteratorStack = new ArrayDeque<>();
        visitingFragments.add(firstFragment);
        fragmentStack.push(firstFragment);
        spreadIteratorStack.push(assertNotNull(fragmentSpreads.get(firstFragment)).iterator());

        while (!fragmentStack.isEmpty()) {
            Iterator<String> spreadIterator = spreadIteratorStack.getFirst();
            if (!spreadIterator.hasNext()) {
                visitingFragments.remove(fragmentStack.pop());
                spreadIteratorStack.pop();
                continue;
            }

            String childFragment = spreadIterator.next();
            Set<String> childSpreads = fragmentSpreads.get(childFragment);
            if (childSpreads == null) {
                continue;
            }
            if (visitingFragments.contains(childFragment)) {
                fragmentsWithCycleErrors = fragmentsWithCycleErrors.isEmpty() ? new HashSet<>() : fragmentsWithCycleErrors;
                fragmentsWithCycleErrors.add(childFragment);
                fragmentsWithCycleErrors.add(fragmentStack.getFirst());
                continue;
            }
            if (!visitedFragments.add(childFragment)) {
                continue;
            }

            visitingFragments.add(childFragment);
            fragmentStack.push(childFragment);
            spreadIteratorStack.push(childSpreads.iterator());
        }
    }

    // --- NoUndefinedVariables ---
    private void visitUndefinedVariable(VariableReference variableReference) {
        undefinedVariables = undefinedVariables == null ? new HashSet<>() : undefinedVariables;
        undefinedVariables.add(variableReference.getName());
        if (isRuleEnabled(OperationValidationRule.NO_UNDEFINED_VARIABLES)) {
            String message = i18n(UndefinedVariable, "NoUndefinedVariables.undefinedVariable", variableReference.getName());
            addError(UndefinedVariable, variableReference.getSourceLocation(), message);
        }
    }

    // --- VariablesNotAllowedInDirectivesOnVariableDefinitions ---
    /**
     * Per the GraphQL spec, directives applied to variable definitions accept only constant values.
     * Variable references like {@code $v} are not allowed in directive arguments on variable definitions.
     *
     * <p>For example, {@code query ($v:Int @dir(arg:$v)) { ... }} is invalid because {@code $v}
     * is used in a directive argument on a variable definition.
     */
    private void validateVariableNotAllowedInConstantDirective(VariableReference variableReference) {
        if (inVariableDefinitionDirective) {
            String message = i18n(VariableNotAllowed, "VariableNotAllowedInConstantDirective.variableNotAllowed", variableReference.getName());
            addError(VariableNotAllowed, variableReference.getSourceLocation(), message);
        }
    }

    // --- NoUnusedFragments ---
    private void validateNoUnusedFragments() {
        Set<String> usedFragments = new HashSet<>();
        Deque<String> pending = new ArrayDeque<>(spreadsInOperations);
        while (!pending.isEmpty()) {
            String name = pending.pop();
            if (usedFragments.add(name)) {
                pending.addAll(spreadsInFragment.getOrDefault(name, Collections.emptyList()));
            }
        }
        for (Definition<?> definition : validationContext.getDocument().getDefinitions()) {
            if (definition instanceof FragmentDefinition && !usedFragments.contains(((FragmentDefinition) definition).getName())) {
                String message = i18n(UnusedFragment, "NoUnusedFragments.unusedFragments", ((FragmentDefinition) definition).getName());
                addError(UnusedFragment, definition.getSourceLocation(), message);
            }
        }
    }

    // --- Good Faith Introspection ---
    private boolean containsIntrospection(Map<String, Set<FieldAndType>> fields, @Nullable GraphQLType rootType) {
        if (rootType != validationContext.getSchema().getQueryType()) {
            return false;
        }
        for (Set<FieldAndType> group : fields.values()) {
            if (containsIntrospectionField(group)) {
                return true;
            }
        }
        return false;
    }

    private boolean containsIntrospectionField(Set<FieldAndType> fields) {
        for (FieldAndType field : fields) {
            String name = field.field.getName();
            if (Introspection.SchemaMetaFieldDef.getName().equals(name) || Introspection.TypeMetaFieldDef.getName().equals(name)) {
                return true;
            }
        }
        return false;
    }

    private @Nullable String introspectionCoordinate(Set<FieldAndType> fields) {
        return introspectionQueryDetected ? introspectionCoordinate(fields.iterator().next()) : null;
    }

    private @Nullable String introspectionCoordinate(FieldAndType field) {
        String name = field.field.getName();
        if (field.parentType == validationContext.getSchema().getQueryType()
                && (Introspection.SchemaMetaFieldDef.getName().equals(name) || Introspection.TypeMetaFieldDef.getName().equals(name))) {
            return validationContext.getSchema().getQueryType().getName() + "." + name;
        }
        if (field.parentType instanceof GraphQLObjectType && Introspection.__Type.getName().equals(((GraphQLObjectType) field.parentType).getName())
                && ("fields".equals(name) || "inputFields".equals(name)
                || "interfaces".equals(name) || "possibleTypes".equals(name))) {
            return Introspection.__Type.getName() + "." + name;
        }
        return null;
    }

    // --- OverlappingFieldsCanBeMerged ---
    /**
     * Only for operations that do not pass {@link MergedFieldsPreCheck}. This finds the errors, if there are any.
     * <p>
     * A set of fields is checked once per document, with the types of the first operation that has it. A document built by hand
     * can use the same nodes below different types, so the operations before this one, which passed, have to go first.
     */
    private void validateOverlappingFieldsCanBeMerged() {
        List<Definition> definitions = validationContext.getDocument().getDefinitions();
        while (mergedOperations < operationNumber) {
            Definition<?> definition = definitions.get(nextMergedDefinition++);
            if (definition instanceof OperationDefinition) {
                mergedOperations++;
                introspectionQueryDetected = false;
                mergedFieldCounts = null;
                OperationDefinition operationDefinition = (OperationDefinition) definition;
                overlappingFieldsImpl(operationDefinition.getSelectionSet(), getOperationType(operationDefinition));
            }
        }
    }

    private void overlappingFieldsImpl(SelectionSet selectionSet, @Nullable GraphQLOutputType graphQLOutputType) {
        Map<String, Set<FieldAndType>> fieldMap = new LinkedHashMap<>(selectionSet.getSelections().size());
        Set<String> visitedFragments = new LinkedHashSet<>();
        overlappingFields_collectFields(fieldMap, selectionSet, graphQLOutputType, visitedFragments);
        if (complexityLimits.isIntrospectionLimitsEnabled() && containsIntrospection(fieldMap, graphQLOutputType)) {
            introspectionQueryDetected = true;
        }
        if (generalMergedLimitsEnabled || introspectionQueryDetected) {
            mergedFieldCounts = new IdentityHashMap<>(fieldMap.size());
        }
        List<Conflict> conflicts = findConflicts(fieldMap);
        for (Conflict conflict : conflicts) {
            if (conflictsReported.contains(conflict.fields)) {
                continue;
            }
            conflictsReported.add(conflict.fields);
            addError(FieldsConflict, conflict.fields, conflict.reason);
        }
    }

    private void overlappingFields_collectFields(Map<String, Set<FieldAndType>> fieldMap, SelectionSet selectionSet, @Nullable GraphQLType parentType, Set<String> visitedFragments) {
        Deque<SelectionSetTraversalFrame<GraphQLType>> frames = fieldCollectionFrames;
        if (frames == null) {
            frames = new ArrayDeque<>();
            fieldCollectionFrames = frames;
        }
        frames.push(new SelectionSetTraversalFrame<>(selectionSet, parentType));
        while (!frames.isEmpty()) {
            SelectionSetTraversalFrame<GraphQLType> frame = frames.getFirst();
            Selection selection = frame.nextSelection();
            if (selection == null) {
                frames.pop();
                continue;
            }
            collectValidationSelection(fieldMap, visitedFragments, frames, frame.getContext(), selection);
        }
    }

    private void collectValidationSelection(Map<String, Set<FieldAndType>> fieldMap, Set<String> visitedFragments,
                                           Deque<SelectionSetTraversalFrame<GraphQLType>> frames, @Nullable GraphQLType parentType, Selection selection) {
        if (selection instanceof Field) {
            overlappingFields_collectFieldsForField(fieldMap, parentType, (Field) selection);
        } else if (selection instanceof InlineFragment) {
            InlineFragment fragment = (InlineFragment) selection;
            GraphQLType type = fragment.getTypeCondition() == null ? parentType
                    : TypeFromAST.getTypeFromAST(validationContext.getSchema(), fragment.getTypeCondition());
            frames.push(new SelectionSetTraversalFrame<>(fragment.getSelectionSet(), type));
        } else if (selection instanceof FragmentSpread) {
            collectValidationFragment(frames, visitedFragments, (FragmentSpread) selection);
        }
    }

    private void collectValidationFragment(Deque<SelectionSetTraversalFrame<GraphQLType>> frames, Set<String> visitedFragments, FragmentSpread spread) {
        FragmentDefinition fragment = validationContext.getFragment(spread.getName());
        if (fragment == null || !visitedFragments.add(fragment.getName())) {
            return;
        }
        GraphQLType type = TypeFromAST.getTypeFromAST(validationContext.getSchema(), fragment.getTypeCondition());
        frames.push(new SelectionSetTraversalFrame<>(fragment.getSelectionSet(), type));
    }

    private void overlappingFields_collectFieldsForField(Map<String, Set<FieldAndType>> fieldMap, @Nullable GraphQLType parentType, Field field) {
        String responseName = field.getResultKey();
        GraphQLOutputType fieldType = null;
        GraphQLUnmodifiedType unwrappedParent = parentType != null ? unwrapAll(parentType) : null;
        if (unwrappedParent instanceof GraphQLCompositeType) {
            GraphQLFieldDefinition fieldDefinition = getFieldDefinition((GraphQLCompositeType) unwrappedParent, field.getName());
            fieldType = fieldDefinition != null ? fieldDefinition.getType() : null;
        }
        fieldMap.computeIfAbsent(responseName, k -> new LinkedHashSet<>()).add(new FieldAndType(field, fieldType, unwrappedParent));
    }

    private List<Conflict> findConflicts(Map<String, Set<FieldAndType>> fieldMap) {
        List<Conflict> result = new ArrayList<>();
        // Both walks restore this path after each field; conflicts capture its string value.
        List<String> path = new ArrayList<>();
        boolean checkMerging = isRuleEnabled(OperationValidationRule.OVERLAPPING_FIELDS_CAN_BE_MERGED);
        if (checkMerging && mergedFieldCounts == null) {
            sameResponseShapeByName(fieldMap, path, result);
        }
        if (checkMerging || mergedFieldCounts != null) {
            sameForCommonParentsByName(fieldMap, path, result);
        }
        // Bound the common-parent walk before the other recursive merge checks.
        if (checkMerging && mergedFieldCounts != null) {
            responseShapeAfterCounting(fieldMap, path, result);
        }
        return result;
    }

    private void responseShapeAfterCounting(Map<String, Set<FieldAndType>> fieldMap, List<String> path, List<Conflict> conflicts) {
        if (!introspectionQueryDetected && !conflicts.isEmpty()) {
            List<Conflict> commonParentConflicts = new ArrayList<>(conflicts);
            conflicts.clear();
            sameResponseShapeByName(fieldMap, path, conflicts);
            conflicts.addAll(commonParentConflicts);
            return;
        }
        sameResponseShapeByName(fieldMap, path, conflicts);
    }

    private void sameResponseShapeByName(Map<String, Set<FieldAndType>> fieldMap, List<String> currentPath, List<Conflict> conflictsResult) {
        for (Map.Entry<String, Set<FieldAndType>> entry : fieldMap.entrySet()) {
            FieldValidationState<FieldAndType> state = fieldValidationStates.computeIfAbsent(entry.getValue(), fields -> new FieldValidationState<>());
            if (!state.markResponseShapeChecked()) {
                continue;
            }
            currentPath.add(entry.getKey());
            sameResponseShape(entry.getValue(), state, currentPath, conflictsResult);
            currentPath.remove(currentPath.size() - 1);
        }
    }

    private void sameResponseShape(Set<FieldAndType> fields, FieldValidationState<FieldAndType> state,
                                  List<String> path, List<Conflict> conflicts) {
        Conflict conflict = requireSameOutputTypeShape(path, fields);
        if (conflict != null) {
            conflicts.add(conflict);
            return;
        }
        Map<String, Set<FieldAndType>> subSelections = mergeSubSelections(fields, state);
        sameResponseShapeByName(subSelections, path, conflicts);
    }

    private Map<String, Set<FieldAndType>> mergeSubSelections(Set<FieldAndType> sameNameFields, FieldValidationState<FieldAndType> state) {
        Map<String, Set<FieldAndType>> subSelections = state.getMergedSubSelections();
        if (subSelections == null) {
            subSelections = collectSubSelections(sameNameFields);
            state.setMergedSubSelections(subSelections);
        }
        return subSelections;
    }

    private Map<String, Set<FieldAndType>> collectSubSelections(Set<FieldAndType> sameNameFields) {
        Map<String, Set<FieldAndType>> fieldMap = null;
        for (FieldAndType fieldAndType : sameNameFields) {
            SelectionSet selectionSet = fieldAndType.field.getSelectionSet();
            if (selectionSet == null) {
                continue;
            }
            if (fieldMap == null) {
                fieldMap = new LinkedHashMap<>();
            }
            Set<String> visitedFragments = new LinkedHashSet<>();
            overlappingFields_collectFields(fieldMap, selectionSet, fieldAndType.graphQLType, visitedFragments);
        }
        return fieldMap == null ? Collections.emptyMap() : fieldMap;
    }

    private @Nullable MergedFieldComplexityCounts sameForCommonParentsByName(Map<String, Set<FieldAndType>> fieldMap,
                                                                      List<String> currentPath, List<Conflict> conflictsResult) {
        if (fieldMap.isEmpty()) {
            return null;
        }
        MergedFieldComplexityCounts counts = mergedFieldCounts == null ? null : new MergedFieldComplexityCounts(complexityLimits, introspectionQueryDetected);
        for (Map.Entry<String, Set<FieldAndType>> entry : fieldMap.entrySet()) {
            List<Set<FieldAndType>> groups = groupByCommonParents(entry.getValue());
            currentPath.add(entry.getKey());
            for (Set<FieldAndType> group : groups) {
                sameForCommonParentGroup(group, currentPath, conflictsResult, counts);
            }
            currentPath.remove(currentPath.size() - 1);
        }
        return counts;
    }

    private void sameForCommonParentGroup(Set<FieldAndType> group, List<String> path, List<Conflict> conflictsResult,
                                          @Nullable MergedFieldComplexityCounts selectionCounts) {
        FieldValidationState<FieldAndType> state = fieldValidationStates.computeIfAbsent(group, fields -> new FieldValidationState<>());
        if (selectionCounts != null && hasMergedSubSelections(state) && reuseMergedFieldCounts(state, path.size() - 1, selectionCounts)) {
            return;
        }
        boolean newlyChecked = state.markSameForCommonParentsChecked();
        if (!newlyChecked && selectionCounts == null) {
            return;
        }
        boolean compatible = !newlyChecked || !isRuleEnabled(OperationValidationRule.OVERLAPPING_FIELDS_CAN_BE_MERGED)
                || checkCommonParentFields(group, path, conflictsResult);
        if (!compatible && selectionCounts == null) {
            return;
        }
        if (selectionCounts != null) {
            selectionCounts.checkFieldDepth(path.size() - 1);
        }
        Map<String, Set<FieldAndType>> subSelections = mergeSubSelections(group, state);
        if (selectionCounts != null && subSelections.isEmpty()) {
            selectionCounts.addLeafField(introspectionCoordinate(group));
            return;
        }
        MergedFieldComplexityCounts groupCounts = null;
        if (selectionCounts != null) {
            groupCounts = new MergedFieldComplexityCounts(complexityLimits, introspectionQueryDetected);
            groupCounts.enterField(introspectionCoordinate(group));
            // A null value marks an in-progress group, stopping invalid fragment cycles.
            Assert.assertNotNull(mergedFieldCounts).put(state, null);
        }
        MergedFieldComplexityCounts children = sameForCommonParentsByName(subSelections, path, conflictsResult);
        if (groupCounts != null) {
            groupCounts.addChildren(Assert.assertNotNull(children));
            Assert.assertNotNull(mergedFieldCounts).put(state, groupCounts);
            Assert.assertNotNull(selectionCounts).add(groupCounts);
        }
    }

    private boolean hasMergedSubSelections(FieldValidationState<FieldAndType> state) {
        Map<String, Set<FieldAndType>> subSelections = state.getMergedSubSelections();
        return subSelections != null && !subSelections.isEmpty();
    }

    private boolean checkCommonParentFields(Set<FieldAndType> fields, List<String> path, List<Conflict> conflicts) {
        Conflict conflict = requireSameNameAndArguments(path, fields);
        if (conflict == null) {
            return true;
        }
        conflicts.add(conflict);
        return false;
    }

    private boolean reuseMergedFieldCounts(FieldValidationState<FieldAndType> state, int parentDepth, MergedFieldComplexityCounts selectionCounts) {
        Map<FieldValidationState<FieldAndType>, @Nullable MergedFieldComplexityCounts> cache = Assert.assertNotNull(mergedFieldCounts);
        if (!cache.containsKey(state)) {
            return false;
        }
        MergedFieldComplexityCounts cached = cache.get(state);
        if (cached != null) {
            cached.checkDepth(parentDepth);
            selectionCounts.add(cached);
        }
        return true;
    }

    private List<Set<FieldAndType>> groupByCommonParents(Set<FieldAndType> fields) {
        if (fields.size() <= 1) {
            return Collections.singletonList(fields);
        }
        // Single-pass: partition into abstract types and concrete groups simultaneously
        List<FieldAndType> abstractTypes = null;
        Map<GraphQLType, Set<FieldAndType>> concreteGroups = null;

        for (FieldAndType fieldAndType : fields) {
            if (isInterfaceOrUnion(fieldAndType.parentType)) {
                if (abstractTypes == null) {
                    abstractTypes = new ArrayList<>();
                }
                abstractTypes.add(fieldAndType);
            } else if (fieldAndType.parentType instanceof GraphQLObjectType) {
                if (concreteGroups == null) {
                    concreteGroups = new LinkedHashMap<>();
                }
                concreteGroups.computeIfAbsent(fieldAndType.parentType, k -> new LinkedHashSet<>()).add(fieldAndType);
            }
        }

        if (concreteGroups == null || concreteGroups.isEmpty()) {
            // No concrete types — return all abstract types as a single group
            if (abstractTypes == null) {
                return Collections.singletonList(fields);
            }
            return Collections.singletonList(new LinkedHashSet<>(abstractTypes));
        }

        List<Set<FieldAndType>> result = new ArrayList<>(concreteGroups.size());
        for (Set<FieldAndType> concreteGroup : concreteGroups.values()) {
            if (abstractTypes != null) {
                concreteGroup.addAll(abstractTypes);
            }
            result.add(concreteGroup);
        }
        return result;
    }

    private boolean isInterfaceOrUnion(@Nullable GraphQLType type) {
        return type instanceof GraphQLInterfaceType || type instanceof GraphQLUnionType;
    }

    private @Nullable Conflict requireSameNameAndArguments(List<String> path, Set<FieldAndType> fieldAndTypes) {
        if (fieldAndTypes.size() <= 1) {
            return null;
        }
        String name = null;
        List<Argument> arguments = null;
        List<Field> fields = new ArrayList<>();
        for (FieldAndType fieldAndType : fieldAndTypes) {
            Field field = fieldAndType.field;
            fields.add(field);
            if (name == null) {
                name = field.getName();
                arguments = field.getArguments();
                continue;
            }
            if (!field.getName().equals(name)) {
                String reason = i18n(FieldsConflict, "OverlappingFieldsCanBeMerged.differentFields", pathToString(path), name, field.getName());
                return new Conflict(reason, fields);
            }
            if (!sameArguments(field.getArguments(), arguments)) {
                String reason = i18n(FieldsConflict, "OverlappingFieldsCanBeMerged.differentArgs", pathToString(path));
                return new Conflict(reason, fields);
            }
        }
        return null;
    }

    private String pathToString(List<String> path) {
        return String.join("/", path);
    }

    private boolean sameArguments(List<Argument> arguments1, @Nullable List<Argument> arguments2) {
        if (arguments2 == null || arguments1.size() != arguments2.size()) {
            return false;
        }
        for (Argument argument : arguments1) {
            Argument matchedArgument = findArgumentByName(arguments2, argument.getName());
            if (matchedArgument == null) {
                return false;
            }
            if (!AstComparator.sameValue(argument.getValue(), matchedArgument.getValue())) {
                return false;
            }
        }
        return true;
    }

    private @Nullable Conflict requireSameOutputTypeShape(List<String> path, Set<FieldAndType> fieldAndTypes) {
        if (fieldAndTypes.size() <= 1) {
            return null;
        }
        List<Field> fields = new ArrayList<>();
        GraphQLType typeAOriginal = null;
        for (FieldAndType fieldAndType : fieldAndTypes) {
            fields.add(fieldAndType.field);
            if (typeAOriginal == null) {
                typeAOriginal = fieldAndType.graphQLType;
                continue;
            }
            GraphQLType typeA = typeAOriginal;
            GraphQLType typeB = fieldAndType.graphQLType;
            if (typeA == null || typeB == null) {
                continue;
            }
            while (true) {
                if (isNonNull(typeA) || isNonNull(typeB)) {
                    if (isNullable(typeA) || isNullable(typeB)) {
                        String reason = i18n(FieldsConflict, "OverlappingFieldsCanBeMerged.differentNullability", pathToString(path));
                        return new Conflict(reason, fields);
                    }
                }
                if (isList(typeA) || isList(typeB)) {
                    if (!isList(typeA) || !isList(typeB)) {
                        String reason = i18n(FieldsConflict, "OverlappingFieldsCanBeMerged.differentLists", pathToString(path));
                        return new Conflict(reason, fields);
                    }
                }
                if (isNotWrapped(typeA) && isNotWrapped(typeB)) {
                    break;
                }
                typeA = unwrapOne(typeA);
                typeB = unwrapOne(typeB);
            }
            if (isScalar(typeA) || isScalar(typeB)) {
                if (notSameType(typeA, typeB)) {
                    return mkNotSameTypeError(path, fields, typeA, typeB);
                }
            }
            if (isEnum(typeA) || isEnum(typeB)) {
                if (notSameType(typeA, typeB)) {
                    return mkNotSameTypeError(path, fields, typeA, typeB);
                }
            }
        }
        return null;
    }

    private Conflict mkNotSameTypeError(List<String> path, List<Field> fields, @Nullable GraphQLType typeA, @Nullable GraphQLType typeB) {
        String name1 = typeA != null ? simplePrint(typeA) : "null";
        String name2 = typeB != null ? simplePrint(typeB) : "null";
        String reason = i18n(FieldsConflict, "OverlappingFieldsCanBeMerged.differentReturnTypes", pathToString(path), name1, name2);
        return new Conflict(reason, fields);
    }

    private boolean notSameType(@Nullable GraphQLType type1, @Nullable GraphQLType type2) {
        if (type1 == null || type2 == null) {
            return false;
        }
        return !type1.equals(type2);
    }

    private static class FieldAndType {
        final Field field;
        final @Nullable GraphQLType graphQLType;
        final @Nullable GraphQLType parentType;

        public FieldAndType(Field field, @Nullable GraphQLType graphQLType, @Nullable GraphQLType parentType) {
            this.field = field;
            this.graphQLType = graphQLType;
            this.parentType = parentType;
        }

        @Override
        public String toString() {
            return "FieldAndType{" +
                    "field=" + field +
                    ", graphQLType=" + graphQLType +
                    ", parentType=" + parentType +
                    '}';
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (o == null || getClass() != o.getClass()) {
                return false;
            }
            FieldAndType that = (FieldAndType) o;
            return Objects.equals(field, that.field);
        }

        @Override
        public int hashCode() {
            return Objects.hashCode(field);
        }
    }

    private static class Conflict {
        final String reason;
        final Set<Field> fields = new LinkedHashSet<>();

        public Conflict(String reason, List<Field> fields) {
            this.reason = reason;
            this.fields.addAll(fields);
        }
    }

    // --- PossibleFragmentSpreads ---
    private void validatePossibleFragmentSpreads_inline(InlineFragment inlineFragment) {
        GraphQLOutputType fragType = getInlineFragmentType(inlineFragment);
        if (fragType == null || parentType == null) {
            return;
        }

        if (isValidTargetCompositeType(fragType) && isValidTargetCompositeType(parentType) && typesDoNotOverlap(fragType, parentType)) {
            String message = i18n(InvalidFragmentType, "PossibleFragmentSpreads.inlineIncompatibleTypes", parentType.getName(), simplePrint(fragType));
            addError(InvalidFragmentType, inlineFragment.getSourceLocation(), message);
        }
    }

    private void validatePossibleFragmentSpreads_spread(FragmentSpread fragmentSpread) {
        ValidatedFragment fragment = fragments.get(fragmentSpread.getName());
        if (fragment == null) {
            return;
        }
        GraphQLType typeCondition = fragment.type;
        if (typeCondition == null || parentType == null) {
            return;
        }

        if (isValidTargetCompositeType(typeCondition) && isValidTargetCompositeType(parentType) && typesDoNotOverlap(typeCondition, parentType)) {
            String message = i18n(InvalidFragmentType, "PossibleFragmentSpreads.fragmentIncompatibleTypes", fragmentSpread.getName(), parentType.getName(), simplePrint(typeCondition));
            addError(InvalidFragmentType, fragmentSpread.getSourceLocation(), message);
        }
    }

    private boolean typesDoNotOverlap(GraphQLType type, GraphQLCompositeType parent) {
        if (type == parent) {
            return false;
        }
        if (type instanceof GraphQLObjectType && parent instanceof GraphQLInterfaceType) {
            return !implementsInterface((GraphQLObjectType) type, (GraphQLInterfaceType) parent);
        }
        List<? extends GraphQLType> possibleParentTypes = getPossibleType(parent);
        List<? extends GraphQLType> possibleConditionTypes = getPossibleType(type);
        return Collections.disjoint(possibleParentTypes, possibleConditionTypes);
    }

    private static boolean implementsInterface(GraphQLObjectType objectType, GraphQLInterfaceType interfaceType) {
        for (GraphQLNamedType implemented : objectType.getInterfaces()) {
            if (implemented.getName().equals(interfaceType.getName())) {
                return true;
            }
        }
        return false;
    }

    private List<? extends GraphQLType> getPossibleType(GraphQLType type) {
        if (type instanceof GraphQLObjectType) {
            return Collections.singletonList(type);
        } else if (type instanceof GraphQLInterfaceType) {
            List<GraphQLObjectType> implementations = validationContext.getSchema().getImplementations((GraphQLInterfaceType) type);
            return implementations != null ? implementations : Collections.emptyList();
        } else if (type instanceof GraphQLUnionType) {
            return ((GraphQLUnionType) type).getTypes();
        } else {
            Assert.assertShouldNeverHappen();
        }
        return Collections.emptyList();
    }

    private boolean isValidTargetCompositeType(GraphQLType type) {
        return type instanceof GraphQLCompositeType;
    }

    private @Nullable GraphQLOutputType getInlineFragmentType(
            InlineFragment inlineFragment) {
        TypeName typeCondition = inlineFragment.getTypeCondition();
        if (typeCondition == null) {
            return parentType;
        }
        GraphQLType type = validationContext.getSchema().getType(typeCondition.getName());
        return type instanceof GraphQLOutputType ? (GraphQLOutputType) type : null;
    }

    // --- ProvidedNonNullArguments ---
    private void validateProvidedNonNullArguments_field(Field field) {
        if (fieldDefinition == null || fieldDefinition.getArguments().isEmpty()) {
            return;
        }
        List<Argument> providedArguments = field.getArguments();

        for (GraphQLArgument graphQLArgument : fieldDefinition.getArguments()) {
            Argument argument = findArgumentByName(providedArguments, graphQLArgument.getName());
            boolean nonNullType = isNonNull(graphQLArgument.getType());
            boolean noDefaultValue = graphQLArgument.getArgumentDefaultValue().isNotSet();
            if (argument == null && nonNullType && noDefaultValue) {
                String message = i18n(MissingFieldArgument, "ProvidedNonNullArguments.missingFieldArg", graphQLArgument.getName());
                addError(MissingFieldArgument, field.getSourceLocation(), message);
            }
            if (argument != null) {
                Value value = argument.getValue();
                if (value instanceof NullValue && nonNullType && noDefaultValue) {
                    String message = i18n(NullValueForNonNullArgument, "ProvidedNonNullArguments.nullValue", graphQLArgument.getName());
                    addError(NullValueForNonNullArgument, field.getSourceLocation(), message);
                }
            }
        }
    }

    private void validateProvidedNonNullArguments_directive(Directive directive) {
        GraphQLDirective graphQLDirective = directiveDefinition;
        if (graphQLDirective == null) {
            return;
        }
        List<Argument> providedArguments = directive.getArguments();

        for (GraphQLArgument graphQLArgument : graphQLDirective.getArguments()) {
            Argument argument = findArgumentByName(providedArguments, graphQLArgument.getName());
            boolean nonNullType = isNonNull(graphQLArgument.getType());
            boolean noDefaultValue = graphQLArgument.getArgumentDefaultValue().isNotSet();
            if (argument == null && nonNullType && noDefaultValue) {
                String message = i18n(MissingDirectiveArgument, "ProvidedNonNullArguments.missingDirectiveArg", graphQLArgument.getName());
                addError(MissingDirectiveArgument, directive.getSourceLocation(), message);
            }
        }
    }

    static @Nullable Argument findArgumentByName(List<Argument> arguments, String name) {
        for (Argument argument : arguments) {
            if (argument.getName().equals(name)) {
                return argument;
            }
        }
        return null;
    }

    // --- ScalarLeaves ---
    private void validateScalarLeaves(Field field) {
        if (fieldDefinition == null) {
            return;
        }
        GraphQLOutputType type = fieldDefinition.getType();
        if (isLeaf(type)) {
            if (field.getSelectionSet() != null) {
                String message = i18n(SubselectionNotAllowed, "ScalarLeaves.subselectionOnLeaf", simplePrint(type), field.getName());
                addError(SubselectionNotAllowed, field.getSourceLocation(), message);
            }
        } else {
            if (field.getSelectionSet() == null) {
                String message = i18n(SubselectionRequired, "ScalarLeaves.subselectionRequired", simplePrint(type), field.getName());
                addError(SubselectionRequired, field.getSourceLocation(), message);
            }
        }
    }

    // --- VariableDefaultValuesOfCorrectType ---
    private void validateVariableDefaultValuesOfCorrectType(VariableDefinition variableDefinition, @Nullable GraphQLInputType inputType) {
        if (inputType == null) {
            return;
        }
        if (variableDefinition.getDefaultValue() != null
                && !validationUtil.isValidLiteralValue(variableDefinition.getDefaultValue(), inputType,
                validationContext.getSchema(), validationContext.getGraphQLContext(), validationContext.getI18n().getLocale())) {
            String message = i18n(BadValueForDefaultArg, "VariableDefaultValuesOfCorrectType.badDefault", variableDefinition.getDefaultValue(), simplePrint(inputType));
            addError(BadValueForDefaultArg, variableDefinition.getSourceLocation(), message);
        }
    }

    // --- VariablesAreInputTypes ---
    private void validateVariablesAreInputTypes(VariableDefinition variableDefinition) {
        TypeName unmodifiedAstType = validationUtil.getUnmodifiedType(variableDefinition.getType());
        GraphQLType type = validationContext.getSchema().getType(unmodifiedAstType.getName());
        if (type == null) {
            return;
        }
        if (!isInput(type)) {
            String message = i18n(NonInputTypeOnVariable, "VariablesAreInputTypes.wrongType", variableDefinition.getName(), unmodifiedAstType.getName());
            addError(NonInputTypeOnVariable, variableDefinition.getSourceLocation(), message);
        }
    }

    // --- VariableTypesMatch ---
    private void validateVariableTypesMatch(VariableReference variableReference,
                                            ValidatedVariable variable,
                                            @Nullable GraphQLInputType locationType,
                                            @Nullable InputValueWithState locationDefault) {
        VariableDefinition variableDefinition = variable.definition;
        GraphQLType variableType = variable.type;
        if (variableType == null || locationType == null) {
            return;
        }
        Value<?> locationDefaultValue = null;
        if (locationDefault != null && locationDefault.isLiteral()) {
            locationDefaultValue = (Value<?>) locationDefault.getValue();
        } else if (locationDefault != null && locationDefault.isSet()) {
            locationDefaultValue = ValuesResolver.valueToLiteral(locationDefault, locationType,
                    validationContext.getGraphQLContext(), validationContext.getI18n().getLocale());
        }
        boolean variableDefMatches = variablesTypesMatcher.doesVariableTypesMatch(variableType, variableDefinition.getDefaultValue(), locationType, locationDefaultValue);
        if (!variableDefMatches) {
            GraphQLType effectiveType = variablesTypesMatcher.effectiveType(variableType, variableDefinition.getDefaultValue());
            String message = i18n(VariableTypeMismatch, "VariableTypesMatchRule.unexpectedType",
                    variableDefinition.getName(),
                    GraphQLTypeUtil.simplePrint(effectiveType),
                    GraphQLTypeUtil.simplePrint(locationType));
            addError(VariableTypeMismatch, variableReference.getSourceLocation(), message);
        }
    }

    // --- LoneAnonymousOperation ---
    private void validateLoneAnonymousOperation(OperationDefinition operationDefinition) {
        String name = operationDefinition.getName();
        if (name == null) {
            hasAnonymousOp = true;
            if (loneAnon_count > 0) {
                String message = i18n(LoneAnonymousOperationViolation, "LoneAnonymousOperation.withOthers");
                addError(LoneAnonymousOperationViolation, operationDefinition.getSourceLocation(), message);
            }
        } else {
            if (hasAnonymousOp) {
                String message = i18n(LoneAnonymousOperationViolation, "LoneAnonymousOperation.namedOperation", name);
                addError(LoneAnonymousOperationViolation, operationDefinition.getSourceLocation(), message);
            }
        }
        loneAnon_count++;
    }

    // --- UniqueOperationNames ---
    private void validateUniqueOperationNames(OperationDefinition operationDefinition) {
        String name = operationDefinition.getName();
        if (name == null) {
            return;
        }
        if (operationNames.contains(name)) {
            String message = i18n(DuplicateOperationName, "UniqueOperationNames.oneOperation", name);
            addError(DuplicateOperationName, operationDefinition.getSourceLocation(), message);
        } else {
            operationNames.add(name);
        }
    }

    // --- UniqueFragmentNames ---
    private void validateUniqueFragmentNames(FragmentDefinition fragmentDefinition) {
        String name = fragmentDefinition.getName();
        if (name == null) {
            return;
        }
        if (fragmentNames.contains(name)) {
            String message = i18n(DuplicateFragmentName, "UniqueFragmentNames.oneFragment", name);
            addError(DuplicateFragmentName, fragmentDefinition.getSourceLocation(), message);
        } else {
            fragmentNames.add(name);
        }
    }

    // --- UniqueDirectiveNamesPerLocation ---
    private void validateUniqueDirectiveNamesPerLocation(Node<?> directivesContainer, List<Directive> directives) {
        if (directives.size() <= 1) {
            return;
        }
        Set<String> directiveNames = new HashSet<>();
        for (Directive directive : directives) {
            String name = directive.getName();
            GraphQLDirective graphQLDirective = validationContext.getSchema().getDirective(name);
            boolean nonRepeatable = graphQLDirective != null && graphQLDirective.isNonRepeatable();
            if (directiveNames.contains(name) && nonRepeatable) {
                String message = i18n(DuplicateDirectiveName, "UniqueDirectiveNamesPerLocation.uniqueDirectives", name, directivesContainer.getClass().getSimpleName());
                addError(DuplicateDirectiveName, directive.getSourceLocation(), message);
            } else {
                directiveNames.add(name);
            }
        }
    }

    // --- UniqueArgumentNames ---
    private void validateUniqueArgumentNames_field(Field field) {
        validateUniqueArgumentNames(field.getArguments(), field.getSourceLocation());
    }

    private void validateUniqueArgumentNames_directive(Directive directive) {
        validateUniqueArgumentNames(directive.getArguments(), directive.getSourceLocation());
    }

    private void validateUniqueArgumentNames(List<Argument> argumentList, @Nullable SourceLocation sourceLocation) {
        if (argumentList.size() <= 1) {
            return;
        }
        Set<String> arguments = Sets.newHashSetWithExpectedSize(argumentList.size());
        for (Argument argument : argumentList) {
            if (arguments.contains(argument.getName())) {
                String message = i18n(DuplicateArgumentNames, "UniqueArgumentNames.uniqueArgument", argument.getName());
                addError(DuplicateArgumentNames, sourceLocation, message);
            } else {
                arguments.add(argument.getName());
            }
        }
    }

    // --- UniqueVariableNames ---
    private void validateUniqueVariableNames(OperationDefinition operationDefinition) {
        List<VariableDefinition> variableDefinitions = operationDefinition.getVariableDefinitions();
        if (variableDefinitions == null || variableDefinitions.size() <= 1) {
            return;
        }
        Set<String> variableNameList = Sets.newLinkedHashSetWithExpectedSize(variableDefinitions.size());
        for (VariableDefinition variableDefinition : variableDefinitions) {
            if (variableNameList.contains(variableDefinition.getName())) {
                String message = i18n(DuplicateVariableName, "UniqueVariableNames.oneVariable", variableDefinition.getName());
                addError(DuplicateVariableName, variableDefinition.getSourceLocation(), message);
            } else {
                variableNameList.add(variableDefinition.getName());
            }
        }
    }

    // --- SubscriptionUniqueRootField ---
    private void validateSubscriptionUniqueRootField(OperationDefinition operationDef) {
        if (operationDef.getOperation() == SUBSCRIPTION) {
            GraphQLObjectType subscriptionType = validationContext.getSchema().getSubscriptionType();
            FieldCollectorParameters collectorParameters = FieldCollectorParameters.newParameters()
                    .schema(validationContext.getSchema())
                    .fragments(NodeUtil.getFragmentsByName(validationContext.getDocument()))
                    .variables(CoercedVariables.emptyVariables().toMap())
                    .objectType(subscriptionType)
                    .graphQLContext(validationContext.getGraphQLContext())
                    .build();
            MergedSelectionSet fields = new FieldCollector().collectFields(collectorParameters, operationDef.getSelectionSet());
            if (fields.size() > 1) {
                String message = i18n(SubscriptionMultipleRootFields, "SubscriptionUniqueRootField.multipleRootFields", Objects.toString(operationDef.getName(), ""));
                addError(SubscriptionMultipleRootFields, operationDef.getSourceLocation(), message);
            } else {
                MergedField mergedField = fields.getSubFieldsList().get(0);
                if (isIntrospectionField(mergedField)) {
                    String message = i18n(SubscriptionIntrospectionRootField, "SubscriptionIntrospectionRootField.introspectionRootField", Objects.toString(operationDef.getName(), ""), mergedField.getName());
                    addError(SubscriptionIntrospectionRootField, mergedField.getSingleField().getSourceLocation(), message);
                }
            }
        }
    }

    private boolean isIntrospectionField(MergedField field) {
        return field.getName().startsWith("__");
    }

    // --- UniqueObjectFieldName ---
    private void validateUniqueObjectFieldName(ObjectValue objectValue) {
        if (objectValue.getObjectFields().size() <= 1) {
            return;
        }
        Set<String> fieldNames = Sets.newHashSetWithExpectedSize(objectValue.getObjectFields().size());
        for (ObjectField field : objectValue.getObjectFields()) {
            String fieldName = field.getName();
            if (fieldNames.contains(fieldName)) {
                String message = i18n(UniqueObjectFieldName, "UniqueObjectFieldName.duplicateFieldName", fieldName);
                addError(UniqueObjectFieldName, objectValue.getSourceLocation(), message);
            } else {
                fieldNames.add(fieldName);
            }
        }
    }

    // --- DeferDirectiveOnRootLevel ---
    private void validateDeferDirectiveOnRootLevel(Directive directive) {
        if (!isExperimentalApiKeyEnabled(ExperimentalApi.ENABLE_INCREMENTAL_SUPPORT)) {
            return;
        }
        if (!Directives.DeferDirective.getName().equals(directive.getName())) {
            return;
        }
        GraphQLObjectType mutationType = validationContext.getSchema().getMutationType();
        GraphQLObjectType subscriptionType = validationContext.getSchema().getSubscriptionType();
        if (mutationType != null && parentType != null && parentType.getName().equals(mutationType.getName())) {
            String message = i18n(MisplacedDirective, "DeferDirective.notAllowedOperationRootLevelMutation", parentType.getName());
            addError(MisplacedDirective, directive.getSourceLocation(), message);
        } else if (subscriptionType != null && parentType != null && parentType.getName().equals(subscriptionType.getName())) {
            String message = i18n(MisplacedDirective, "DeferDirective.notAllowedOperationRootLevelSubscription", parentType.getName());
            addError(MisplacedDirective, directive.getSourceLocation(), message);
        }
    }

    // --- DeferDirectiveOnValidOperation ---
    private void validateDeferDirectiveOnValidOperation(Directive directive) {
        if (!isExperimentalApiKeyEnabled(ExperimentalApi.ENABLE_INCREMENTAL_SUPPORT)) {
            return;
        }
        if (!Directives.DeferDirective.getName().equals(directive.getName())) {
            return;
        }
        OperationDefinition operationDefinition = Assert.assertNotNull(currentOperation);
        if (SUBSCRIPTION.equals(operationDefinition.getOperation()) &&
                !ifArgumentMightBeFalse(directive)) {
            String message = i18n(MisplacedDirective, "IncrementalDirective.notAllowedSubscriptionOperation", directive.getName());
            addError(MisplacedDirective, directive.getSourceLocation(), message);
        }
    }

    private boolean ifArgumentMightBeFalse(Directive directive) {
        Argument ifArgument = directive.getArgumentsByName().get("if");
        if (ifArgument == null) {
            return false;
        }
        if (ifArgument.getValue() instanceof BooleanValue) {
            return !((BooleanValue) ifArgument.getValue()).isValue();
        }
        return ifArgument.getValue() instanceof VariableReference;
    }

    // --- DeferDirectiveLabel ---
    private void validateDeferDirectiveLabel(Directive directive) {
        if (!isExperimentalApiKeyEnabled(ExperimentalApi.ENABLE_INCREMENTAL_SUPPORT) ||
                !Directives.DeferDirective.getName().equals(directive.getName()) ||
                directive.getArguments().size() == 0) {
            return;
        }
        Argument labelArgument = directive.getArgument("label");
        if (labelArgument == null || labelArgument.getValue() instanceof NullValue) {
            return;
        }
        Value labelArgumentValue = labelArgument.getValue();
        if (!(labelArgumentValue instanceof StringValue)) {
            String message = i18n(WrongType, "DeferDirective.labelMustBeStaticString");
            addError(WrongType, directive.getSourceLocation(), message);
        } else {
            String labelValue = ((StringValue) labelArgumentValue).getValue();
            checkedDeferLabels = checkedDeferLabels == null ? new HashSet<>() : checkedDeferLabels;
            if (labelValue != null && checkedDeferLabels.contains(labelValue)) {
                String message = i18n(DuplicateIncrementalLabel, "IncrementalDirective.uniqueArgument", labelArgument.getName(), directive.getName());
                addError(DuplicateIncrementalLabel, directive.getSourceLocation(), message);
            } else if (labelValue != null) {
                checkedDeferLabels.add(labelValue);
            }
        }
    }

    // --- KnownOperationTypes ---
    private void validateKnownOperationTypes(OperationDefinition operationDefinition) {
        OperationDefinition.Operation documentOperation = operationDefinition.getOperation();
        if (documentOperation == OperationDefinition.Operation.MUTATION
                && validationContext.getSchema().getMutationType() == null) {
            String message = i18n(UnknownOperation, "KnownOperationTypes.noOperation", formatOperation(documentOperation));
            addError(UnknownOperation, operationDefinition.getSourceLocation(), message);
        } else if (documentOperation == OperationDefinition.Operation.SUBSCRIPTION
                && validationContext.getSchema().getSubscriptionType() == null) {
            String message = i18n(UnknownOperation, "KnownOperationTypes.noOperation", formatOperation(documentOperation));
            addError(UnknownOperation, operationDefinition.getSourceLocation(), message);
        }
        // Note: No check for QUERY - a GraphQL schema always has a query type
    }

    private String formatOperation(OperationDefinition.Operation operation) {
        return StringKit.capitalize(operation.name().toLowerCase(Locale.ROOT));
    }

    @Override
    public String toString() {
        return "OperationValidator{" + validationContext + "}";
    }
}
