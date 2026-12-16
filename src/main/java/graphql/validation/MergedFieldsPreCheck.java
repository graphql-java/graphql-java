package graphql.validation;

import graphql.Internal;
import graphql.introspection.Introspection;
import graphql.language.Argument;
import graphql.language.ArrayValue;
import graphql.language.Definition;
import graphql.language.Document;
import graphql.language.EnumValue;
import graphql.language.Field;
import graphql.language.FloatValue;
import graphql.language.FragmentDefinition;
import graphql.language.FragmentSpread;
import graphql.language.InlineFragment;
import graphql.language.IntValue;
import graphql.language.ObjectField;
import graphql.language.ObjectValue;
import graphql.language.OperationDefinition;
import graphql.language.Selection;
import graphql.language.SelectionSet;
import graphql.language.SourceLocation;
import graphql.language.StringValue;
import graphql.language.TypeName;
import graphql.language.Value;
import graphql.language.VariableReference;
import graphql.schema.GraphQLCompositeType;
import graphql.schema.GraphQLFieldDefinition;
import graphql.schema.GraphQLInterfaceType;
import graphql.schema.GraphQLObjectType;
import graphql.schema.GraphQLSchema;
import graphql.schema.GraphQLType;
import graphql.schema.GraphQLUnionType;
import graphql.schema.GraphQLUnmodifiedType;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static graphql.schema.GraphQLTypeUtil.isEnum;
import static graphql.schema.GraphQLTypeUtil.isList;
import static graphql.schema.GraphQLTypeUtil.isNonNull;
import static graphql.schema.GraphQLTypeUtil.isNotWrapped;
import static graphql.schema.GraphQLTypeUtil.isScalar;
import static graphql.schema.GraphQLTypeUtil.unwrapAll;
import static graphql.schema.GraphQLTypeUtil.unwrapOne;

/**
 * Decides whether the fields of an operation can be merged and stay within the complexity limits, without explaining why
 * they do not. Nearly all operations pass, and for them {@link OperationValidator} skips the check that builds a set of
 * fields for every response name to report conflicts and exact counts. If this check fails, or meets something it does not
 * handle, the operation validator runs its own check, which alone decides about errors.
 * <p>
 * Documents can be written so that this check would do far more work than the other one, which may stop early or remember
 * more. So it has a budget for the whole document, a constant plus a small multiple of the number of selections and
 * arguments, which is fixed before it starts. Every step is paid for before it is taken: visiting a selection or a field of a group,
 * comparing names and values (long ones cost more), sorting fields by object type, remembering a result. Two things have no
 * price that is known: finding a fragment compares its name, which can be long, and a field visibility is code of the
 * application. They are done once for each spread, and once for each field of a type, however often it is visited. When the budget
 * is spent the check fails for good. A failed check changes nothing for the other one. Therefore validation takes at most as long as
 * with the other check alone, plus a time linear in the size of the document, whatever the document and the limits are. Nothing
 * else here has to bound the time.
 * <p>
 * The fields of the selection levels being visited are on one stack made of parallel arrays. Fields with the same response
 * name in one level are linked, in document order. There are two walks as in {@link OperationValidator}: all fields with one
 * response name must have the same shape, and those whose parent types can be the same object must also have the same name
 * and arguments. Both walks run together until a group has fields on different object types. Fields are visited in the order of
 * the other check, so that both usually stop at the same field if a limit is exceeded.
 */
@Internal
@NullMarked
final class MergedFieldsPreCheck {
    static final int SAME_SHAPE = 1;
    static final int COMMON_PARENTS = 2;

    private static final int NONE = -1;
    private static final int BUDGET = 2_000;
    /**
     * The largest query among the benchmarks spreads many fragments in several places and needs 17 for each node. Others need
     * less than half of that. If all is spent, it takes less time than parsing the document.
     */
    private static final int BUDGET_PER_NODE = 40;
    /**
     * Counting the nodes takes time too. Only a document built by hand can have more, by using nodes in several places.
     */
    private static final int MAX_NODES = 2_000_000;
    /**
     * The budget does not bound the stack. This check needs up to two and a half times as much of the Java stack for a level
     * as the other one. So it goes only as deep as it can with the stack that the other check needs for
     * {@link QueryComplexityLimits#DEFAULT_MAX_DEPTH} levels.
     */
    private static final int MAX_LEVELS = 40;

    // Introspection fields that may occur once per operation. See OperationValidator.introspectionCoordinate.
    private static final int SCHEMA = 1;
    private static final int TYPE = 1 << 1;
    private static final int TYPE_FIELDS = 1 << 2;
    private static final int TYPE_INPUT_FIELDS = 1 << 3;
    private static final int TYPE_INTERFACES = 1 << 4;
    private static final int TYPE_POSSIBLE_TYPES = 1 << 5;
    private static final int REPEATED = 1 << 6;

    private final OperationValidator validator;
    private final GraphQLSchema schema;
    private final boolean checkMerging;
    private final QueryComplexityLimits limits;
    private boolean introspection;
    private long maxFieldCount;
    private int maxDepth;
    private long budget;
    private boolean gaveUp;

    // --- the stack of collected fields ---
    private Field[] fields = new Field[8];
    private @Nullable GraphQLType[] types = new GraphQLType[8];
    private @Nullable GraphQLUnmodifiedType[] parentTypes = new GraphQLUnmodifiedType[8];
    /**
     * The next field with the same response name.
     */
    private int[] next = new int[8];
    /**
     * For the first field with a response name, the last one, and otherwise {@link #NONE}.
     */
    private int[] last = new int[8];
    /**
     * True for fields that can be collected again, as part of the same or of another group.
     */
    private boolean[] shared = new boolean[8];
    private int top;

    // --- the selection sets being collected ---
    private List<Selection>[] pendingSelections = newPendingSelections(4);
    private int[] pendingIndex = new int[4];
    private @Nullable GraphQLType[] pendingType = new GraphQLType[4];
    private boolean[] pendingShared = new boolean[4];
    private int level;

    /**
     * A hash table with the first field of each response name of the level being collected. The upper half of an entry is the
     * level, so entries of other levels count as empty.
     */
    private long[] nameTable = new long[16];
    private int nameCount;

    /**
     * Results for selections that can be met again. The key is a fragment, if there is nothing but a spread of it, or the field
     * or list of fields that have the selections.
     */
    private final Map<Object, MergedFieldsSummary> summaries = new HashMap<>();

    /**
     * The fragment of each spread that has been met, or null if it is not defined. Finding it by name takes as long as the name
     * is, and a spread can be met far more often than the other check meets it. This way every name in the document is looked
     * up once.
     */
    private final Map<FragmentSpread, @Nullable ValidatedFragment> fragmentsOfSpreads;

    // --- the result of the last call of visitLevel, visitGroup or visitSelections ---
    private long fieldCount;
    private int depth;
    private int coordinates;

    MergedFieldsPreCheck(OperationValidator validator, Document document, GraphQLSchema schema, QueryComplexityLimits limits, boolean checkMerging) {
        this.validator = validator;
        this.schema = schema;
        this.limits = limits;
        this.checkMerging = checkMerging;
        // count the selections and arguments of all operations and fragments
        int spreads = 0;
        long nodes = 0;
        List<@Nullable SelectionSet> pending = new ArrayList<>();
        for (Definition<?> definition : document.getDefinitions()) {
            if (definition instanceof OperationDefinition) {
                pending.add(((OperationDefinition) definition).getSelectionSet());
            } else if (definition instanceof FragmentDefinition) {
                pending.add(((FragmentDefinition) definition).getSelectionSet());
            }
        }
        while (!pending.isEmpty() && nodes < MAX_NODES) {
            SelectionSet selectionSet = pending.remove(pending.size() - 1);
            if (selectionSet == null) {
                continue;
            }
            for (Selection<?> selection : selectionSet.getSelections()) {
                nodes++;
                if (selection instanceof InlineFragment) {
                    pending.add(((InlineFragment) selection).getSelectionSet());
                } else if (selection instanceof Field) {
                    Field field = (Field) selection;
                    nodes += field.getArguments().size();
                    if (field.getSelectionSet() != null) {
                        pending.add(field.getSelectionSet());
                    }
                } else {
                    spreads++;
                }
            }
        }
        this.budget = BUDGET + BUDGET_PER_NODE * Math.min(nodes, MAX_NODES);
        this.fragmentsOfSpreads = spreads == 0 ? Collections.emptyMap() : new IdentityHashMap<>(spreads);
    }

    /**
     * If an operation does not pass, then all later ones do not pass either. The other check has to look at the document
     * anyway and remembers what it finds.
     *
     * @param selectionSet the selection set of an operation
     * @param rootType     the type of the operation
     *
     * @return true if there are no conflicts and no limit is exceeded
     */
    boolean passes(SelectionSet selectionSet, @Nullable GraphQLObjectType rootType) {
        gaveUp = gaveUp || !visitOperation(selectionSet, rootType);
        return !gaveUp;
    }

    /**
     * Must be called before any work whose amount depends on the document. One unit covers a constant number of steps, about
     * 10 ns.
     *
     * @return false if the budget does not cover it
     */
    private boolean pay(long units) {
        budget -= units;
        return budget >= 0;
    }

    private boolean payForText(int length) {
        return pay(1 + (length >> 6));
    }

    private boolean visitOperation(SelectionSet selectionSet, @Nullable GraphQLObjectType rootType) {
        top = 0;
        startLevel();
        if (!collect(0, selectionSet, rootType, false)) {
            return false;
        }
        introspection = limits.isIntrospectionLimitsEnabled() && rootType == schema.getQueryType() && selectsIntrospection();
        maxFieldCount = limits.getMaxMergedFieldCount();
        maxDepth = limits.getMaxDepth();
        if (introspection) {
            maxFieldCount = Math.min(maxFieldCount, limits.getMaxIntrospectionMergedFieldCount());
            maxDepth = Math.min(maxDepth, limits.getMaxIntrospectionDepth());
        }
        return (top == 0 || maxDepth >= 1) && visitLevel(0, top, 1, checkMerging ? SAME_SHAPE | COMMON_PARENTS : COMMON_PARENTS, 0);
    }

    private boolean selectsIntrospection() {
        for (int i = 0; i < top; i++) {
            String name = fields[i].getName();
            if (Introspection.SchemaMetaFieldDef.getName().equals(name) || Introspection.TypeMetaFieldDef.getName().equals(name)) {
                return true;
            }
        }
        return false;
    }

    // --- visiting ---

    /**
     * Visits the groups of fields from start to end, which are all at the given depth, and everything below them.
     *
     * @param countBefore the merged fields already counted for this level
     */
    private boolean visitLevel(int start, int end, int levelDepth, int walks, long countBefore) {
        if (!pay(end - start)) {
            return false;
        }
        long count = countBefore;
        int deepest = 0;
        int seen = 0;
        for (int i = start; i < end; i++) {
            if (last[i] == NONE) {
                continue;
            }
            if (last[i] != i) {
                if (!visitGroup(i, levelDepth, walks, count)) {
                    return false;
                }
            } else {
                if (!visitSelections(i, levelDepth, walks)) {
                    return false;
                }
                addField(coordinate(i));
            }
            count += fieldCount;
            deepest = Math.max(deepest, depth);
            seen = merge(seen, coordinates);
            if ((walks & COMMON_PARENTS) != 0 && (count > maxFieldCount || (introspection && seen >= REPEATED))) {
                return false;
            }
        }
        fieldCount = count - countBefore;
        depth = deepest;
        coordinates = seen;
        return true;
    }

    /**
     * Turns the result for the selections of a field into the result for the field.
     */
    private void addField(int coordinate) {
        fieldCount++;
        depth++;
        coordinates = merge(coordinates, coordinate);
    }

    private static int merge(int left, int right) {
        return (left & right) == 0 ? left | right : left | right | REPEATED;
    }

    /**
     * Visits several fields with the same response name.
     */
    private boolean visitGroup(int first, int levelDepth, int walks, long countBefore) {
        if (repeatsNode(first) || ((walks & SAME_SHAPE) != 0 && !haveSameShape(first))) {
            return false;
        }
        if ((walks & COMMON_PARENTS) != 0) {
            GraphQLType objectType = null;
            boolean differentObjects = false;
            boolean inOrder = true;
            for (int i = first; i != NONE; i = next[i]) {
                GraphQLType parentType = parentTypes[i];
                if (parentType instanceof GraphQLObjectType) {
                    inOrder &= i == first || objectType != null;
                    objectType = objectType == null ? parentType : objectType;
                    differentObjects |= parentType != objectType;
                } else if (!(parentType instanceof GraphQLInterfaceType || parentType instanceof GraphQLUnionType)) {
                    return false;
                }
            }
            if (differentObjects || !inOrder) {
                int start = top;
                if (!pushByObjectType(first) || !visitLevel(start, top, levelDepth, differentObjects ? COMMON_PARENTS : walks, countBefore)) {
                    return false;
                }
                top = start;
                return !differentObjects || (walks & SAME_SHAPE) == 0 || compareShapes(first, levelDepth);
            }
            if (checkMerging && !haveSameNameAndArguments(first)) {
                return false;
            }
        }
        int coordinate = coordinate(first);
        if (!visitSelections(first, levelDepth, walks)) {
            return false;
        }
        addField(coordinate);
        return true;
    }

    /**
     * Fields on different object types never meet in a response, so they only need the same shape. The fields on each object
     * type have to merge with one another and with those on abstract types. This pushes a group for each object type, as if it had
     * a response name of its own, with the fields on the object type first.
     */
    private boolean pushByObjectType(int first) {
        Map<GraphQLType, List<Integer>> onObjectTypes = new LinkedHashMap<>();
        List<Integer> onAbstractTypes = new ArrayList<>();
        for (int i = first; i != NONE; i = next[i]) {
            if (!pay(2)) {
                return false;
            }
            GraphQLType parentType = parentTypes[i];
            (parentType instanceof GraphQLObjectType ? onObjectTypes.computeIfAbsent(parentType, type -> new ArrayList<>(2)) : onAbstractTypes).add(i);
        }
        boolean severalGroups = onObjectTypes.size() > 1;
        for (List<Integer> onObjectType : onObjectTypes.values()) {
            if (!pay(2L + onObjectType.size() + onAbstractTypes.size())) {
                return false;
            }
            int groupStart = top;
            for (int i : onObjectType) {
                push(fields[i], types[i], parentTypes[i], shared[i]);
            }
            for (int i : onAbstractTypes) {
                push(fields[i], types[i], parentTypes[i], shared[i] || severalGroups);
            }
            for (int i = groupStart; i < top; i++) {
                last[i] = NONE;
                next[i] = i + 1;
            }
            last[groupStart] = top - 1;
            next[top - 1] = NONE;
        }
        return true;
    }

    /**
     * Compares the shape below fields on different object types and keeps the result of the walk before.
     */
    private boolean compareShapes(int first, int levelDepth) {
        long count = fieldCount;
        int deepest = depth;
        int seen = coordinates;
        if (!visitSelections(first, levelDepth, SAME_SHAPE)) {
            return false;
        }
        fieldCount = count;
        depth = deepest;
        coordinates = seen;
        return true;
    }

    /**
     * Visits the merged selections of a group of fields.
     */
    private boolean visitSelections(int first, int fieldDepth, int walks) {
        boolean composite = false;
        boolean metAgain = true;
        int size = 0;
        for (int i = first; i != NONE; i = next[i]) {
            composite |= fields[i].getSelectionSet() != null;
            metAgain &= shared[i];
            size++;
        }
        if (!composite) {
            fieldCount = 0;
            depth = 0;
            coordinates = 0;
            return true;
        }
        if (fieldDepth == MAX_LEVELS || !pay(size)) {
            return false;
        }
        Object key = summaryKey(first, size, metAgain);
        MergedFieldsSummary summary = null;
        int missingWalks = walks;
        if (key != null) {
            if (!pay(2L + size)) {
                return false;
            }
            summary = summaries.computeIfAbsent(key, k -> new MergedFieldsSummary());
            if (summary.inProgress) {
                return false;
            }
            missingWalks = walks & ~summary.walks;
            summary.inProgress = true;
        }
        if (missingWalks != 0) {
            int start = top;
            if (!collectSelections(first)
                    || (top > start && (walks & COMMON_PARENTS) != 0 && fieldDepth >= maxDepth)
                    || !visitLevel(start, top, fieldDepth + 1, missingWalks, 0)) {
                return false;
            }
            top = start;
        }
        if (summary == null) {
            return true;
        }
        summary.inProgress = false;
        summary.walks |= missingWalks;
        if ((missingWalks & COMMON_PARENTS) != 0) {
            summary.fieldCount = fieldCount;
            summary.depth = depth;
            summary.coordinates = coordinates;
        }
        fieldCount = summary.fieldCount;
        depth = summary.depth;
        coordinates = summary.coordinates;
        return (walks & COMMON_PARENTS) == 0 || (long) fieldDepth + depth <= maxDepth;
    }

    /**
     * Returns null for selections that are only met once.
     */
    private @Nullable Object summaryKey(int first, int size, boolean metAgain) {
        if (size == 1) {
            ValidatedFragment fragment = onlyFragment(fields[first].getSelectionSet());
            return fragment != null ? fragment : metAgain ? fields[first] : null;
        }
        if (!metAgain) {
            return null;
        }
        Field[] group = new Field[size];
        int length = 0;
        for (int i = first; i != NONE; i = next[i]) {
            group[length++] = fields[i];
        }
        return Arrays.asList(group);
    }

    private @Nullable ValidatedFragment onlyFragment(@Nullable SelectionSet selectionSet) {
        if (selectionSet == null || selectionSet.getSelections().size() != 1) {
            return null;
        }
        Selection selection = selectionSet.getSelections().get(0);
        return selection instanceof FragmentSpread ? fragmentOf((FragmentSpread) selection) : null;
    }

    private @Nullable ValidatedFragment fragmentOf(FragmentSpread spread) {
        ValidatedFragment fragment = fragmentsOfSpreads.get(spread);
        if (fragment == null && !fragmentsOfSpreads.containsKey(spread)) {
            fragment = validator.getFragment(spread.getName());
            fragmentsOfSpreads.put(spread, fragment);
        }
        return fragment;
    }

    private boolean collectSelections(int first) {
        int start = top;
        startLevel();
        for (int i = first; i != NONE; i = next[i]) {
            SelectionSet selectionSet = fields[i].getSelectionSet();
            if (selectionSet != null && !collect(start, selectionSet, types[i], shared[i])) {
                return false;
            }
        }
        return true;
    }

    private int coordinate(int index) {
        GraphQLType parentType = parentTypes[index];
        if (!(parentType instanceof GraphQLObjectType)) {
            return 0;
        }
        String name = fields[index].getName();
        if (parentType == schema.getQueryType() && name.startsWith("__")) {
            return Introspection.SchemaMetaFieldDef.getName().equals(name) ? SCHEMA : Introspection.TypeMetaFieldDef.getName().equals(name) ? TYPE : 0;
        }
        String typeName = ((GraphQLObjectType) parentType).getName();
        if (typeName.length() != 6 || !Introspection.__Type.getName().equals(typeName)) {
            return 0;
        }
        switch (name) {
            case "fields":
                return TYPE_FIELDS;
            case "inputFields":
                return TYPE_INPUT_FIELDS;
            case "interfaces":
                return TYPE_INTERFACES;
            case "possibleTypes":
                return TYPE_POSSIBLE_TYPES;
            default:
                return 0;
        }
    }

    // --- comparing the fields of a group ---

    /**
     * Only documents built by hand use one node in several places. The other check counts such a node once per group.
     */
    private boolean repeatsNode(int first) {
        int size = 0;
        boolean increasing = true;
        SourceLocation previous = null;
        for (int i = first; i != NONE; i = next[i]) {
            SourceLocation location = fields[i].getSourceLocation();
            increasing &= location != null && (previous == null || isBefore(previous, location));
            previous = location;
            size++;
        }
        if (increasing) {
            return false;
        }
        if (!pay(2L * size)) {
            return true;
        }
        Set<Field> nodes = Collections.newSetFromMap(new IdentityHashMap<>(size));
        for (int i = first; i != NONE; i = next[i]) {
            if (!nodes.add(fields[i])) {
                return true;
            }
        }
        return false;
    }

    private static boolean isBefore(SourceLocation left, SourceLocation right) {
        return left.getLine() < right.getLine() || (left.getLine() == right.getLine() && left.getColumn() < right.getColumn());
    }

    private boolean haveSameShape(int first) {
        GraphQLType type = null;
        for (int i = first; i != NONE; i = next[i]) {
            if (type == null) {
                type = types[i];
            } else if (types[i] != null && types[i] != type && !(pay(1) && isSameShape(type, types[i]))) {
                return false;
            }
        }
        return true;
    }

    private static boolean isSameShape(GraphQLType left, GraphQLType right) {
        while (true) {
            if (isNonNull(left) != isNonNull(right) || isList(left) != isList(right)) {
                return false;
            }
            if (isNotWrapped(left)) {
                break;
            }
            left = unwrapOne(left);
            right = unwrapOne(right);
        }
        boolean leaf = isScalar(left) || isScalar(right) || isEnum(left) || isEnum(right);
        return !leaf || left.equals(right);
    }

    /**
     * Compares all fields with the first one. The other check compares them with another field if object types and abstract
     * types are mixed, so this must be true only if it is for every choice of that field. It would depend on the choice if an
     * argument name was repeated. Such fields are left to the other check.
     */
    private boolean haveSameNameAndArguments(int first) {
        String name = fields[first].getName();
        List<Argument> arguments = fields[first].getArguments();
        for (int i = next[first]; i != NONE; i = next[i]) {
            if (!isSameText(name, fields[i].getName()) || !isSameArguments(arguments, fields[i].getArguments())) {
                return false;
            }
        }
        return true;
    }

    /**
     * The order of the arguments does not matter to the other check. It is rarely different, so this one does not look for it.
     */
    private boolean isSameArguments(List<Argument> left, List<Argument> right) {
        if (left.size() != right.size()) {
            return false;
        }
        for (int i = 0; i < left.size(); i++) {
            Argument argument = left.get(i);
            for (int j = 0; j < i; j++) {
                if (isSameText(argument.getName(), left.get(j).getName()) || budget < 0) {
                    return false;
                }
            }
            if (!isSameText(argument.getName(), right.get(i).getName()) || !isSameValue(argument.getValue(), right.get(i).getValue())) {
                return false;
            }
        }
        return true;
    }

    private boolean isSameText(String left, String right) {
        return payForText(left.length()) && left.equals(right);
    }

    private boolean isSameValue(@Nullable Value<?> left, @Nullable Value<?> right) {
        if (left == null || right == null) {
            return false;
        }
        if (left instanceof ArrayValue && right instanceof ArrayValue) {
            List<Value> leftValues = ((ArrayValue) left).getValues();
            List<Value> rightValues = ((ArrayValue) right).getValues();
            boolean same = pay(1) && leftValues.size() == rightValues.size();
            for (int i = 0; same && i < leftValues.size(); i++) {
                same = isSameValue(leftValues.get(i), rightValues.get(i));
            }
            return same;
        }
        if (left instanceof ObjectValue && right instanceof ObjectValue) {
            List<ObjectField> leftFields = ((ObjectValue) left).getObjectFields();
            List<ObjectField> rightFields = ((ObjectValue) right).getObjectFields();
            boolean same = pay(1) && leftFields.size() == rightFields.size();
            for (int i = 0; same && i < leftFields.size(); i++) {
                same = isSameText(leftFields.get(i).getName(), rightFields.get(i).getName())
                        && isSameValue(leftFields.get(i).getValue(), rightFields.get(i).getValue());
            }
            return same;
        }
        return payForText(length(left)) && left.isEqualTo(right);
    }

    private static int length(Value<?> value) {
        if (value instanceof StringValue) {
            String text = ((StringValue) value).getValue();
            return text == null ? 0 : text.length();
        }
        if (value instanceof VariableReference) {
            return ((VariableReference) value).getName().length();
        }
        if (value instanceof EnumValue) {
            return ((EnumValue) value).getName().length();
        }
        if (value instanceof IntValue) {
            return ((IntValue) value).getValue().bitLength();
        }
        return value instanceof FloatValue ? ((FloatValue) value).getValue().unscaledValue().bitLength() : 0;
    }

    // --- collecting ---

    private void startLevel() {
        level++;
        nameCount = 0;
    }

    /**
     * Adds the fields of a selection set to the level that begins at start. Fragments that are already part of the level are
     * skipped, since all their fields are there.
     */
    private boolean collect(int start, SelectionSet selectionSet, @Nullable GraphQLType parentType, boolean sharedSelections) {
        int pending = 0;
        List<Selection> selections = selectionSet.getSelections();
        GraphQLType type = parentType;
        GraphQLUnmodifiedType unwrappedType = parentType == null ? null : unwrapAll(parentType);
        boolean isShared = sharedSelections;
        int index = 0;
        while (true) {
            if (index == selections.size()) {
                if (pending == 0) {
                    return true;
                }
                pending--;
                selections = pendingSelections[pending];
                index = pendingIndex[pending];
                type = pendingType[pending];
                unwrappedType = type == null ? null : unwrapAll(type);
                isShared = pendingShared[pending];
                continue;
            }
            if (!pay(1)) {
                return false;
            }
            Selection<?> selection = selections.get(index++);
            if (selection instanceof Field) {
                if (!addField(start, (Field) selection, unwrappedType, isShared)) {
                    return false;
                }
                continue;
            }
            SelectionSet nested;
            GraphQLType nestedType;
            boolean nestedShared = isShared;
            if (selection instanceof InlineFragment) {
                InlineFragment inlineFragment = (InlineFragment) selection;
                TypeName typeCondition = inlineFragment.getTypeCondition();
                if (typeCondition != null && !payForText(typeCondition.getName().length())) {
                    return false;
                }
                nested = inlineFragment.getSelectionSet();
                nestedType = typeCondition == null ? type : schema.getType(typeCondition.getName());
            } else {
                ValidatedFragment fragment = fragmentOf((FragmentSpread) selection);
                if (fragment == null || fragment.collectedInLevel == level) {
                    continue;
                }
                fragment.collectedInLevel = level;
                nested = fragment.definition.getSelectionSet();
                nestedType = fragment.type;
                nestedShared = true;
            }
            if (index < selections.size()) {
                if (pending == pendingIndex.length) {
                    growPending();
                }
                pendingSelections[pending] = selections;
                pendingIndex[pending] = index;
                pendingType[pending] = type;
                pendingShared[pending] = isShared;
                pending++;
            }
            selections = nested.getSelections();
            index = 0;
            type = nestedType;
            unwrappedType = type == null ? null : unwrapAll(type);
            isShared = nestedShared;
        }
    }

    private boolean addField(int start, Field field, @Nullable GraphQLUnmodifiedType parentType, boolean isShared) {
        GraphQLType type = null;
        if (parentType instanceof GraphQLCompositeType) {
            GraphQLFieldDefinition definition = validator.getFieldDefinition((GraphQLCompositeType) parentType, field.getName());
            type = definition == null ? null : definition.getType();
        }
        int added = push(field, type, parentType, isShared);
        next[added] = NONE;
        int first = findOrAddName(added, field.getResultKey());
        if (first == NONE) {
            return false;
        }
        if (first == added) {
            last[added] = added;
            return true;
        }
        next[last[first]] = added;
        last[first] = added;
        last[added] = NONE;
        return true;
    }

    /**
     * Returns the first field with the response name, which is the added one if the name is new, or NONE if the budget is spent.
     */
    private int findOrAddName(int added, String responseName) {
        if (2 * nameCount == nameTable.length) {
            growNameTable();
        }
        int hash = responseName.hashCode();
        int slot = firstSlot(hash);
        while (isUsed(nameTable[slot])) {
            int first = (int) nameTable[slot];
            String name = fields[first].getResultKey();
            if (!pay(1)) {
                return NONE;
            }
            // names can be very long and differ only at the end, but each knows its hash code
            if (name.hashCode() == hash) {
                if (isSameText(name, responseName)) {
                    return first;
                }
                if (budget < 0) {
                    return NONE;
                }
            }
            slot = (slot + 1) & (nameTable.length - 1);
        }
        nameTable[slot] = (long) level << 32 | added;
        nameCount++;
        return added;
    }

    /**
     * This is paid for by the fields added since it grew the last time. Probing can take longer if names were chosen to collide.
     */
    private void growNameTable() {
        long[] oldTable = nameTable;
        nameTable = new long[4 * oldTable.length];
        for (long entry : oldTable) {
            if (isUsed(entry)) {
                int slot = firstSlot(fields[(int) entry].getResultKey().hashCode());
                while (isUsed(nameTable[slot]) && pay(1)) {
                    slot = (slot + 1) & (nameTable.length - 1);
                }
                nameTable[slot] = entry;
            }
        }
    }

    private boolean isUsed(long entry) {
        return entry >>> 32 == level;
    }

    private int firstSlot(int hash) {
        int spread = hash * 0x9E3779B9;
        return (spread ^ (spread >>> 16)) & (nameTable.length - 1);
    }

    private int push(Field field, @Nullable GraphQLType type, @Nullable GraphQLUnmodifiedType parentType, boolean isShared) {
        if (top == fields.length) {
            int capacity = 4 * top;
            fields = Arrays.copyOf(fields, capacity);
            types = Arrays.copyOf(types, capacity);
            parentTypes = Arrays.copyOf(parentTypes, capacity);
            next = Arrays.copyOf(next, capacity);
            last = Arrays.copyOf(last, capacity);
            shared = Arrays.copyOf(shared, capacity);
        }
        fields[top] = field;
        types[top] = type;
        parentTypes[top] = parentType;
        shared[top] = isShared;
        return top++;
    }

    private void growPending() {
        int capacity = 4 * pendingIndex.length;
        pendingSelections = Arrays.copyOf(pendingSelections, capacity);
        pendingIndex = Arrays.copyOf(pendingIndex, capacity);
        pendingType = Arrays.copyOf(pendingType, capacity);
        pendingShared = Arrays.copyOf(pendingShared, capacity);
    }

    @SuppressWarnings("unchecked")
    private static List<Selection>[] newPendingSelections(int capacity) {
        return new List[capacity];
    }
}
