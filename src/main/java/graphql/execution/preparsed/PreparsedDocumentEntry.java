package graphql.execution.preparsed;

import graphql.GraphQLError;
import graphql.Internal;
import graphql.PublicApi;
import graphql.execution.DocumentPlan;
import graphql.execution.DocumentPlanCache;
import graphql.language.Document;
import graphql.schema.GraphQLSchema;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.io.Serializable;
import java.lang.ref.WeakReference;
import java.util.Collections;
import java.util.List;

import static graphql.Assert.assertNotNull;
import static java.util.Collections.singletonList;

/**
 * An instance of a preparsed document entry represents the result of a query parse and validation. In the case of
 * failed parsing or no validation errors this class acts as an either implementation. In the case of successful
 * parsing and failed validation this class provides both the document and the validation errors.
 *
 * NOTE: This class implements {@link java.io.Serializable} and hence it can be serialised and placed into a distributed cache.  However we
 * are not aiming to provide long term compatibility and do not intend for you to place this serialised data into permanent storage,
 * with times frames that cross graphql-java versions.  While we don't change things unnecessarily,  we may inadvertently break
 * the serialised compatibility across versions.
 */
@NullMarked
@PublicApi
public class PreparsedDocumentEntry implements Serializable {
    // what it was before there were plans, which are not serialised, so that existing entries can still be read
    private static final long serialVersionUID = 7862838611595751435L;

    private final @Nullable Document document;
    private final List<? extends GraphQLError> errors;

    // more than two or three schemas in turn produce by chance
    private static final int REQUESTS_BEFORE_REPLACEMENT = 8;

    // An entry that is used only once, as they all are without a cache, has no plan.
    private transient boolean used;
    // Weakly, because it is up to the GraphQL instance how long the plan is kept.  There may be any number of entries, and they may outlive the schema
    private transient volatile @Nullable WeakReference<DocumentPlan> documentPlan;
    // How many requests in a row had another schema or document than the plan.  Data races on this are harmless
    private transient int otherRequests;
    // when the document was last used while its plan was not kept, by the clock of the cache of plans, and how long after the use before that.
    // Data races on these are harmless, they only make a difference to which plans are kept
    private transient int lastMiss;
    private transient int lastInterval;

    public PreparsedDocumentEntry(Document document,
                                  List<? extends GraphQLError> errors) {
        assertNotNull(document);
        assertNotNull(errors);
        this.document = document;
        this.errors = errors;
    }

    public PreparsedDocumentEntry(Document document) {
        assertNotNull(document);
        this.document = document;
        this.errors = Collections.emptyList();
    }

    public PreparsedDocumentEntry(List<? extends GraphQLError> errors) {
        assertNotNull(errors);
        this.document = null;
        this.errors = errors;
    }

    public PreparsedDocumentEntry(GraphQLError error) {
        this(singletonList(assertNotNull(error)));
    }

    @Nullable
    public Document getDocument() {
        return document;
    }

    @Nullable
    public List<? extends GraphQLError> getErrors() {
        return errors;
    }

    public boolean hasErrors() {
        return !errors.isEmpty();
    }

    /**
     * What the engine has worked out about the document.  This is remembered from one request to the next if this entry is used again
     * with the same schema.
     * <p>
     * There is one plan.  Requests with several schemas can take turns, for instance when {@code GraphQL} instances share their documents, and then it stays for
     * one of them while the others get by without: a new plan for each would be work for nothing.  It is replaced when nobody seems to use it any more.
     *
     * @param document  the document to execute, usually that of this entry
     * @param schema    the schema it is executed with
     * @param planCache decides if the plan is kept
     *
     * @return the plan to execute the document with
     */
    @Internal
    public DocumentPlan getDocumentPlan(Document document, GraphQLSchema schema, DocumentPlanCache planCache) {
        WeakReference<DocumentPlan> reference = documentPlan;
        DocumentPlan known = reference == null ? null : reference.get();
        if (known != null && known.isFor(document, schema)) {
            if (!planCache.onReuse(known)) {
                offer(known, planCache);
            }
            if (otherRequests != 0) {
                otherRequests = 0;
            }
            return known;
        }
        if (known != null && ++otherRequests < REQUESTS_BEFORE_REPLACEMENT) {
            return new DocumentPlan(document, schema);
        }
        if (!used) {
            used = true;
            lastMiss = planCache.getTime();
            return new DocumentPlan(document, schema);
        }
        DocumentPlan plan = new DocumentPlan(document, schema, planCache);
        if (known != null) {
            plan.takeMeasureFrom(known);
        }
        otherRequests = 0;
        documentPlan = new WeakReference<>(plan);
        // an instrumentation can replace the document, perhaps by a new one each time.  That one gets its chance when it is used again
        if (document == this.document) {
            offer(plan, planCache);
        }
        return plan;
    }

    private void offer(DocumentPlan plan, DocumentPlanCache planCache) {
        int now = planCache.getTime();
        int interval = Math.max(1, Math.abs(now - lastMiss));
        // a document that is used at random times comes again quickly once in a while, but seldom twice in a row
        int longerInterval = lastInterval == 0 ? Integer.MAX_VALUE : Math.max(interval, lastInterval);
        lastMiss = now;
        lastInterval = interval;
        planCache.offer(plan, longerInterval);
    }
}
