package graphql.execution;

import graphql.Internal;
import org.jspecify.annotations.NullMarked;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.LinkedHashMap;
import java.util.Map;

import static graphql.Assert.assertTrue;
import static graphql.Scalars.GraphQLString;

/**
 * A Java 17 class file with one static method and straight-line code, no branches or stack maps.
 * Only the width and built-in scalar kinds affect the code. Source names and response keys are
 * bound to the reader as data, preserving key identity even for identity-based source maps.
 * A bounded set of unbound readers is shared across operations. It holds no schemas or user data.
 */
@Internal
@NullMarked
public final class ProjectionCompiler {
    private static final int MAX_READERS = 64;
    private static final Map<Integer, MethodHandle> READERS = new LinkedHashMap<>(MAX_READERS, 0.75f, true);
    private static final MethodType READER = MethodType.methodType(boolean.class,
            PlannedExecution.class, PlannedFrame.class, Map.class, LinkedHashMap.class, String[].class);
    private static final MethodType READ_STRING = MethodType.methodType(Object.class, PlannedFrame.class, Map.class, int.class, String.class);
    private static final int READ_PROPERTY_REF = 16;
    private static final int PUT_REF = 22;
    private static final int FUTURE_CLASS = 24;
    private static final int READ_STRING_REF = 13;

    private ProjectionCompiler() {
    }

    public static MethodHandle compile(PlannedField[] fields) throws ReflectiveOperationException {
        MethodHandle reader = reader(fields);
        String[] names = new String[fields.length * 2];
        for (int i = 0; i < fields.length; i++) {
            names[2 * i] = fields[i].getKey();
            names[2 * i + 1] = fields[i].getName();
        }
        return MethodHandles.insertArguments(reader, 4, (Object) names);
    }

    // Compilation runs off the execution thread. Only this cold path takes the cache lock.
    private static synchronized MethodHandle reader(PlannedField[] fields) throws ReflectiveOperationException {
        int shape = 1;
        // A leading one encodes the width. Each subsequent bit selects readString or readProperty.
        for (PlannedField field : fields) {
            int tag = field.getType() == GraphQLString ? 1 : 0;
            shape = (shape << 1) | tag;
        }
        MethodHandle reader = READERS.get(shape);
        if (reader != null) {
            return reader;
        }
        MethodHandles.Lookup lookup = MethodHandles.lookup().defineHiddenClass(bytes(fields), true);
        reader = lookup.findStatic(lookup.lookupClass(), "read", READER);
        if (READERS.size() >= MAX_READERS) {
            READERS.remove(READERS.keySet().iterator().next());
        }
        READERS.put(shape, reader);
        return reader;
    }

    private static byte[] bytes(PlannedField[] fields) {
        assertTrue(fields.length >= 1 && fields.length <= 16, "Invalid projection width");
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(buffer)) {
            out.writeInt(0xCAFEBABE);
            out.writeShort(0);
            out.writeShort(61);
            constants(out);
            out.writeShort(0x0030); // final, super
            out.writeShort(2);
            out.writeShort(4);
            out.writeShort(0); // interfaces
            out.writeShort(0); // fields
            method(out, fields);
            out.writeShort(0); // class attributes
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return buffer.toByteArray();
    }

    private static void constants(DataOutputStream out) throws IOException {
        out.writeShort(FUTURE_CLASS + 1);
        utf(out, "graphql/execution/RowReader"); // 1
        reference(out, 7, 1); // 2 Class
        utf(out, "java/lang/Object"); // 3
        reference(out, 7, 3); // 4 Class
        utf(out, "read"); // 5
        utf(out, READER.descriptorString()); // 6
        utf(out, "Code"); // 7
        utf(out, "graphql/execution/PlannedExecution"); // 8
        reference(out, 7, 8); // 9 Class
        utf(out, "readString"); // 10
        utf(out, READ_STRING.descriptorString()); // 11
        reference(out, 12, 10); // 12 NameAndType
        out.writeShort(11);
        reference(out, 10, 9); // 13 Methodref
        out.writeShort(12);
        utf(out, "readProperty"); // 14
        reference(out, 12, 14); // 15 NameAndType
        out.writeShort(11);
        reference(out, 10, 9); // 16 Methodref
        out.writeShort(15);
        utf(out, "java/util/LinkedHashMap"); // 17
        reference(out, 7, 17); // 18 Class
        utf(out, "put"); // 19
        utf(out, "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;"); // 20
        reference(out, 12, 19); // 21 NameAndType
        out.writeShort(20);
        reference(out, 10, 18); // 22 Methodref
        out.writeShort(21);
        utf(out, "java/util/concurrent/CompletableFuture"); // 23
        reference(out, 7, 23); // 24 Class
    }

    private static void utf(DataOutputStream out, String value) throws IOException {
        out.writeByte(1);
        out.writeUTF(value);
    }

    private static void reference(DataOutputStream out, int tag, int target) throws IOException {
        out.writeByte(tag);
        out.writeShort(target);
    }

    private static void name(ByteArrayOutputStream code, int index) {
        code.write(0x19); // aload 4
        code.write(4);
        code.write(0x10); // bipush
        code.write(index);
        code.write(0x32); // aaload
    }

    private static void method(DataOutputStream out, PlannedField[] fields) throws IOException {
        ByteArrayOutputStream code = new ByteArrayOutputStream();
        code.write(0x03); // iconst_0: keep the pending bit on the operand stack
        for (int i = 0; i < fields.length; i++) {
            // result.put(names[2*i], value = execution.read...(frame, source, i, names[2*i+1]))
            code.write(0x2d); // aload_3
            name(code, 2 * i);
            code.write(0x2a); // aload_0
            code.write(0x2b); // aload_1
            code.write(0x2c); // aload_2
            code.write(0x10); // bipush
            code.write(i);
            name(code, 2 * i + 1);
            code.write(0xb6); // invokevirtual
            code.write(0);
            code.write(fields[i].getType() == GraphQLString ? READ_STRING_REF : READ_PROPERTY_REF);
            code.write(0x5b); // dup_x2: pending, value, result, key, value
            code.write(0xb6); // invokevirtual
            code.write(0);
            code.write(PUT_REF);
            code.write(0x57); // pop the previous value
            code.write(0xc1); // instanceof CompletableFuture
            code.write(0);
            code.write(FUTURE_CLASS);
            code.write(0x80); // ior
        }
        code.write(0xac); // ireturn
        out.writeShort(1); // methods
        out.writeShort(0x0009); // public static
        out.writeShort(5);
        out.writeShort(6);
        out.writeShort(1); // attributes
        out.writeShort(7);
        out.writeInt(12 + code.size());
        out.writeShort(9); // max stack
        out.writeShort(5); // locals
        out.writeInt(code.size());
        code.writeTo(out);
        out.writeShort(0); // exception handlers
        out.writeShort(0); // code attributes
    }
}
