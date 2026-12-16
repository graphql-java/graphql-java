package graphql.execution;

import graphql.Internal;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Keeps the {@link DocumentPlan}s that a {@link graphql.GraphQL} instance uses again and again, up to a total size.
 * <p>
 * The plans are found through the {@link graphql.execution.preparsed.PreparsedDocumentEntry} of their document, which only has a weak
 * reference, so this just decides which of them stay.  When a plan is not kept then it still serves other requests until the next garbage collection.
 * And when the {@code GraphQL} instance goes, the plans and their schema go too.
 * <p>
 * <b>Which plans stay.</b>  Often there are more documents than there is room for.  If each new plan replaced an old one then all of them would be gone
 * before they are used again.  So a plan gets the place of another only if that one has not been used for several times as long as it took the document
 * of the new one to come again.  Time is counted in requests that did not find a kept plan, since only those need a place.
 * <p>
 * <b>Cost.</b>  A request that finds its plan reads two fields, and writes one from time to time.  The lock is only for those that do not, and they do not
 * wait for it: whoever does not get it does without a place.
 */
@Internal
@NullMarked
public final class DocumentPlanCache {

    /**
     * In bytes, approximately.  It is meant to be small in comparison with what a server has, so that nobody has to think about it, and still enough for the
     * operations that make up most of the traffic: a plan has about 300 bytes for each field, so this is room for some 50,000 fields.
     */
    static final int MAX_SIZE = 16 * 1024 * 1024;

    /** Nobody can take all the places with one document, however large it is or however many combinations of its variables there are. */
    static final int MAX_DOCUMENT_SIZE = MAX_SIZE / 8;

    private static final int CANDIDATES = 8;
    private static final int RECENT = 2;
    private static final int MISSES_PER_TICK = 16;
    private static final int PATIENCE = 8;

    private final ReentrantLock lock = new ReentrantLock();
    // also the mark of the plans that were made for this cache.  They do not lead to the cache itself, as user code may keep a request and with it its plan
    private final AtomicInteger misses = new AtomicInteger();
    // changes seldom, because every request reads it
    private volatile int now;

    // the rest is guarded by the lock; the order of the plans has no meaning
    private final List<DocumentPlan> plans = new ArrayList<>(0);
    private int nextCandidate;
    private long totalSize;

    /**
     * @return the time, to be compared with a later one
     */
    public int getTime() {
        return now;
    }

    Object getMark() {
        return misses;
    }

    /**
     * To be called for each request that uses a plan again.
     *
     * @return false if the plan is not kept and should be offered
     */
    public boolean onReuse(DocumentPlan plan) {
        if (plan.mark != misses) {
            // it belongs to another instance with the same schema
            return true;
        }
        if (!plan.isKept) {
            return false;
        }
        int now = this.now;
        if (plan.lastUse != now) {
            plan.lastUse = now;
        }
        if (plan.accountedSize != plan.getSize() && lock.tryLock()) {
            try {
                if (plan.isKept) {
                    account(plan);
                    if (plan.isTooLarge()) {
                        remove(plans.indexOf(plan));
                    }
                    trim();
                }
            } finally {
                lock.unlock();
            }
        }
        return true;
    }

    /**
     * Keeps a plan if there is room or if it is more useful than others.
     *
     * @param plan     a plan of this cache that is not kept
     * @param interval the time from one use of its document to the next
     */
    public void offer(DocumentPlan plan, int interval) {
        plan.measureDocument();
        if (plan.isTooLarge()) {
            return;
        }
        int count = misses.incrementAndGet();
        if (count % MISSES_PER_TICK == 0) {
            now = count / MISSES_PER_TICK;
        }
        int now = this.now;
        plan.lastUse = now;
        if (!lock.tryLock()) {
            return;
        }
        try {
            // a plan is still empty when it gets here, but the previous ones have been used by now
            for (int i = Math.max(0, plans.size() - RECENT); i < plans.size(); i++) {
                account(plans.get(i));
            }
            trim();
            // and it is going to be as large as they are, so without room for that it would soon push out one of them
            int expectedSize = plans.isEmpty() ? 0 : (int) (totalSize / plans.size());
            if (!plan.isKept && makeRoom(Math.max(plan.getSize(), expectedSize), now, (long) PATIENCE * interval)) {
                plan.isKept = true;
                plan.accountedSize = 0;
                account(plan);
                plans.add(plan);
            }
        } finally {
            lock.unlock();
        }
    }

    private boolean makeRoom(int size, int now, long time) {
        while (totalSize + size > MAX_SIZE) {
            int index = findUnused(now, time);
            if (index < 0) {
                return false;
            }
            remove(index);
        }
        return true;
    }

    /**
     * Plans that were kept while they were small can grow beyond the limit together.
     */
    private void trim() {
        while (totalSize > MAX_SIZE) {
            remove(findUnused(now, -1));
        }
    }

    /**
     * Looks at the next few plans.
     *
     * @return the index of the one that has not been used for the longest time, or -1 if none has been unused for more than the given time
     */
    private int findUnused(int now, long time) {
        int found = -1;
        for (int i = Math.min(CANDIDATES, plans.size()); i > 0; i--) {
            nextCandidate = nextCandidate + 1 < plans.size() ? nextCandidate + 1 : 0;
            DocumentPlan plan = plans.get(nextCandidate);
            // plans grow while they are used, and nobody else notices that if the plan is not used again
            account(plan);
            if (plan.isTooLarge()) {
                return nextCandidate;
            }
            int unused = Math.abs(now - plan.lastUse);
            if (unused > time) {
                time = unused;
                found = nextCandidate;
            }
        }
        return found;
    }

    private void account(DocumentPlan plan) {
        int size = plan.getSize();
        totalSize += size - plan.accountedSize;
        plan.accountedSize = size;
    }

    private void remove(int index) {
        DocumentPlan plan = plans.get(index);
        DocumentPlan last = plans.remove(plans.size() - 1);
        if (last != plan) {
            plans.set(index, last);
        }
        totalSize -= plan.accountedSize;
        plan.isKept = false;
    }

    int getKeptCount() {
        lock.lock();
        try {
            return plans.size();
        } finally {
            lock.unlock();
        }
    }

    long getTotalSize() {
        lock.lock();
        try {
            return totalSize;
        } finally {
            lock.unlock();
        }
    }
}
