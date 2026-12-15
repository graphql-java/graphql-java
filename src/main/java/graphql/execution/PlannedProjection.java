package graphql.execution;

import graphql.Internal;
import graphql.schema.GraphQLEnumType;
import graphql.schema.GraphQLScalarType;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.lang.invoke.MethodHandle;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static graphql.Scalars.GraphQLBoolean;
import static graphql.Scalars.GraphQLInt;
import static graphql.Scalars.GraphQLString;

/** A straight-line sequence of argument-free property reads. All unusual values rejoin normal completion. */
@Internal
@NullMarked
public final class PlannedProjection {
    public static final String COMPILE = "graphql.execution.v2.compile";
    private static final boolean DEFAULT_COMPILE = Boolean.parseBoolean(System.getProperty(COMPILE, "true"));
    private static final int HOT_BATCHES = 64;
    private static final int MIN_ROWS = 128;
    private final PlannedField[] fields;
    private final @Nullable PlannedCompilation compilation;
    private final AtomicInteger batches = new AtomicInteger();
    private volatile @Nullable MethodHandle reader;
    private volatile boolean unavailable;

    private PlannedProjection(PlannedField[] fields, @Nullable PlannedCompilation compilation) {
        this.fields = fields;
        this.compilation = compilation;
    }

    public static @Nullable PlannedProjection forFields(PlannedField[] fields, PlannedCompilation compilation) {
        if (fields.length == 0) {
            return null;
        }
        boolean compilable = fields.length <= 16;
        for (PlannedField field : fields) {
            if (!field.isProperty() || !(field.getType() instanceof GraphQLScalarType || field.getType() instanceof GraphQLEnumType)) {
                return null;
            }
            compilable &= field.getType() == GraphQLString || field.getType() == GraphQLInt || field.getType() == GraphQLBoolean;
        }
        return new PlannedProjection(fields, compilable ? compilation : null);
    }

    /** Only full-size batches on a reusable plan pay for hotness tracking. No request state enters the compiler. */
    public @Nullable MethodHandle readerForBatch(ExecutionContext context, int size) {
        if (compilation == null || size < MIN_ROWS || context.getResponseMapFactory() != ResponseMapFactory.DEFAULT
                || !context.getGraphQLContext().getBoolean(COMPILE, DEFAULT_COMPILE)) {
            return null;
        }
        MethodHandle current = reader;
        if (current != null) {
            return current;
        }
        if (unavailable || !compilation.isEnabled()) {
            return null;
        }
        if (batches.incrementAndGet() == HOT_BATCHES && !compilation.submit(this)) {
            batches.set(0);
        }
        return null;
    }

    public void compile() {
        try {
            reader = ProjectionCompiler.compile(fields);
        } catch (LinkageError | ReflectiveOperationException | RuntimeException e) {
            // Restricted runtimes may disallow hidden classes. Keep the Java loop for this plan.
            unavailable = true;
        }
    }

    public void read(PlannedExecution execution, PlannedFrame frame, Map<?, ?> source, @Nullable Object[] slots) {
        for (int i = 0; i < fields.length; i++) {
            slots[i] = execution.readSlot(frame, source, fields[i]);
        }
    }

    public static boolean readCompiled(MethodHandle reader, PlannedExecution execution, PlannedFrame frame,
                                       Map<?, ?> source, LinkedHashMap<String, @Nullable Object> result) {
        try {
            return (boolean) reader.invokeExact(execution, frame, source, result);
        } catch (RuntimeException | Error failure) {
            throw failure;
        } catch (Throwable failure) {
            // Never replay the projection after a property has been read.
            throw new IllegalStateException(failure);
        }
    }
}
