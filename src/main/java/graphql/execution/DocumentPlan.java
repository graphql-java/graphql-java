package graphql.execution;

import com.google.common.collect.ImmutableMap;
import graphql.Internal;
import graphql.language.Argument;
import graphql.language.ArrayValue;
import graphql.language.Definition;
import graphql.language.Directive;
import graphql.language.Document;
import graphql.language.Field;
import graphql.language.FragmentDefinition;
import graphql.language.FragmentSpread;
import graphql.language.InlineFragment;
import graphql.language.Node;
import graphql.language.NodeUtil;
import graphql.language.ObjectField;
import graphql.language.ObjectValue;
import graphql.language.OperationDefinition;
import graphql.language.SelectionSet;
import graphql.language.StringValue;
import graphql.language.VariableDefinition;
import graphql.schema.GraphQLSchema;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * What the engine knows about the operations of a document that is executed with a schema.
 * <p>
 * A {@link graphql.execution.preparsed.PreparsedDocumentEntry} leads to it when it is used again, so that requests for the same document only have to
 * work it out once, and a {@link DocumentPlanCache} decides how long it lives.  It holds nothing that belongs to a request.
 */
@Internal
@NullMarked
public final class DocumentPlan {

    // Rough sizes in bytes.  Whoever cached the document has its nodes anyway, so they count for less than they take.
    private static final int SIZE = 500;
    private static final int NODE_SIZE = 64;
    private static final int FRAGMENT_SIZE = 50;

    private final Document document;
    private final GraphQLSchema schema;
    // keyed by the names that requests gave, but only by those that led to an operation, so by no more than the document has and ""
    private final Map<String, OperationPlan> operationsByName = new ConcurrentHashMap<>(4);
    private volatile @Nullable OperationPlan operationWithoutName;
    // one for all operations, since there may be many of both; guarded by this
    private @Nullable ImmutableMap<String, FragmentDefinition> fragmentsByName;
    // of everything that was worked out so far
    private final @Nullable AtomicInteger plannedSize;
    private volatile int documentSize;

    // these belong to the cache
    final @Nullable Object mark;
    volatile boolean isKept;
    int accountedSize;
    /** a data race on this is harmless */
    int lastUse;

    /**
     * @param document the document
     * @param schema   the schema it is executed with
     */
    public DocumentPlan(Document document, GraphQLSchema schema) {
        this(document, schema, false, null);
    }

    /**
     * @param document the document
     * @param schema   the schema it is executed with
     * @param cache    the cache of the instance that makes this plan for other requests too
     */
    public DocumentPlan(Document document, GraphQLSchema schema, DocumentPlanCache cache) {
        this(document, schema, true, cache.getMark());
    }

    private DocumentPlan(Document document, GraphQLSchema schema, boolean reused, @Nullable Object mark) {
        this.document = document;
        this.schema = schema;
        this.mark = mark;
        this.plannedSize = reused ? new AtomicInteger(SIZE) : null;
    }

    /**
     * @return the size in bytes, more or less
     */
    int getSize() {
        return plannedSize == null ? 0 : plannedSize.get() + documentSize;
    }

    boolean isTooLarge() {
        return getSize() > DocumentPlanCache.MAX_DOCUMENT_SIZE;
    }

    /**
     * To be called before the plan is kept, since it keeps the document.
     */
    void measureDocument() {
        if (documentSize == 0) {
            documentSize = Math.max(1, sizeOf(document));
        }
    }

    /**
     * Saves measuring the document again.
     *
     * @param other a plan that may be for the same document
     */
    public void takeMeasureFrom(DocumentPlan other) {
        if (other.document == document) {
            documentSize = other.documentSize;
        }
    }

    private static int sizeOf(Document document) {
        int size = 0;
        Deque<Node<?>> nodes = new ArrayDeque<>();
        for (Definition<?> definition : document.getDefinitions()) {
            nodes.add(definition);
        }
        Node<?> node;
        while ((node = nodes.poll()) != null) {
            size += NODE_SIZE;
            if (node instanceof OperationDefinition) {
                nodes.addAll(((OperationDefinition) node).getDirectives());
                nodes.addAll(((OperationDefinition) node).getVariableDefinitions());
                addIfPresent(nodes, ((OperationDefinition) node).getSelectionSet());
            } else if (node instanceof FragmentDefinition) {
                nodes.addAll(((FragmentDefinition) node).getDirectives());
                addIfPresent(nodes, ((FragmentDefinition) node).getSelectionSet());
            } else if (node instanceof SelectionSet) {
                ((SelectionSet) node).getSelections().forEach(selection -> nodes.add(selection));
            } else if (node instanceof Field) {
                nodes.addAll(((Field) node).getArguments());
                nodes.addAll(((Field) node).getDirectives());
                addIfPresent(nodes, ((Field) node).getSelectionSet());
            } else if (node instanceof InlineFragment) {
                nodes.addAll(((InlineFragment) node).getDirectives());
                addIfPresent(nodes, ((InlineFragment) node).getSelectionSet());
            } else if (node instanceof FragmentSpread) {
                nodes.addAll(((FragmentSpread) node).getDirectives());
            } else if (node instanceof VariableDefinition) {
                addIfPresent(nodes, ((VariableDefinition) node).getDefaultValue());
            } else if (node instanceof Directive) {
                nodes.addAll(((Directive) node).getArguments());
            } else if (node instanceof Argument) {
                addIfPresent(nodes, ((Argument) node).getValue());
            } else if (node instanceof ArrayValue) {
                ((ArrayValue) node).getValues().forEach(value -> nodes.add(value));
            } else if (node instanceof ObjectValue) {
                nodes.addAll(((ObjectValue) node).getObjectFields());
            } else if (node instanceof ObjectField) {
                addIfPresent(nodes, ((ObjectField) node).getValue());
            } else if (node instanceof StringValue && ((StringValue) node).getValue() != null) {
                size += ((StringValue) node).getValue().length();
            }
        }
        return size;
    }

    private static void addIfPresent(Deque<Node<?>> nodes, @Nullable Node<?> node) {
        if (node != null) {
            nodes.add(node);
        }
    }

    public boolean isFor(Document document, GraphQLSchema schema) {
        return this.document == document && this.schema == schema;
    }

    Document getDocument() {
        return document;
    }

    GraphQLSchema getSchema() {
        return schema;
    }

    /**
     * @param operationName the name in the request
     *
     * @return the plan of that operation
     *
     * @throws UnknownOperationException if there is no such operation or if it needs a name
     */
    OperationPlan getOperation(@Nullable String operationName) {
        OperationPlan known = findOperation(operationName);
        if (known != null) {
            return known;
        }
        // Not under the lock: anybody can ask for operations that do not exist, and that looks at the whole document each time
        NodeUtil.GetOperationResult found = NodeUtil.getOperation(document, operationName);
        return plannedSize != null
                ? planOperation(operationName, found, plannedSize)
                : new OperationPlan(schema, found.operationDefinition, ImmutableMap.copyOf(found.fragmentsByName), null);
    }

    private @Nullable OperationPlan findOperation(@Nullable String operationName) {
        return operationName == null ? operationWithoutName : operationsByName.get(operationName);
    }

    private synchronized OperationPlan planOperation(@Nullable String operationName, NodeUtil.GetOperationResult found, AtomicInteger plannedSize) {
        OperationPlan known = findOperation(operationName);
        if (known != null) {
            return known;
        }
        ImmutableMap<String, FragmentDefinition> fragments = fragmentsByName;
        if (fragments == null) {
            fragmentsByName = fragments = ImmutableMap.copyOf(found.fragmentsByName);
            plannedSize.addAndGet(FRAGMENT_SIZE * fragments.size());
        }
        OperationPlan operation = new OperationPlan(schema, found.operationDefinition, fragments, plannedSize);
        if (operationName == null) {
            operationWithoutName = operation;
        } else {
            operationsByName.put(operationName, operation);
        }
        return operation;
    }
}
