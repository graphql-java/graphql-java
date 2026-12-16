import graphql.GraphQL;
import graphql.GraphQLContext;
import graphql.Internal;
import graphql.execution.ExecutionContext;
import graphql.execution.ExecutionContextBuilder;
import graphql.execution.ExecutionId;

import java.io.ObjectStreamClass;
import java.io.Serializable;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.function.Supplier;
import java.util.jar.JarFile;

/**
 * The {@code api} mode of {@link Driver}: what can be observed of classes without executing an operation.
 */
class ApiCases {

    static String run() {
        return Driver.outcome(() -> serialisedForms() + contexts());
    }

    /** Documents and errors are kept in caches that both builds read, so the ids of their classes have to stay. */
    private static String serialisedForms() throws Exception {
        StringBuilder out = new StringBuilder();
        Path jar = Path.of(GraphQL.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        try (JarFile file = new JarFile(jar.toFile())) {
            List<String> names = file.stream().map(entry -> entry.getName()).filter(name -> name.matches("graphql/.*\\.class"))
                    // the jars for benchmarks contain the tests too
                    .filter(name -> !name.contains("Test") && !name.contains("_closure")).sorted().toList();
            for (String name : names) {
                Class<?> type;
                try {
                    type = Class.forName(name.substring(0, name.length() - 6).replace('/', '.'), false, ApiCases.class.getClassLoader());
                } catch (LinkageError e) {
                    continue;
                }
                if (Arrays.stream(type.getInterfaces()).anyMatch(parent -> parent.getName().equals("groovy.lang.GroovyObject"))) {
                    // a helper of a test
                    continue;
                }
                // a document also contains classes that are not public
                boolean relevant = Modifier.isPublic(type.getModifiers()) && !type.isAnnotationPresent(Internal.class) || type.getName().startsWith("graphql.language.");
                if (Serializable.class.isAssignableFrom(type) && relevant && !type.isInterface()) {
                    out.append(type.getName()).append(' ').append(ObjectStreamClass.lookup(type).getSerialVersionUID()).append('\n');
                }
            }
        }
        return out.toString();
    }

    /** Contexts that are built by hand, each with one thing that is null. */
    private static String contexts() throws Exception {
        StringBuilder out = new StringBuilder(context(null));
        List<Method> setters = Arrays.stream(ExecutionContextBuilder.class.getMethods())
                .filter(method -> method.getReturnType() == ExecutionContextBuilder.class && method.getParameterCount() == 1 && !Modifier.isStatic(method.getModifiers()))
                .filter(method -> !method.getParameterTypes()[0].isPrimitive())
                .sorted(Comparator.comparing(Method::toString)).toList();
        for (Method setter : setters) {
            out.append(context(setter));
        }
        return out.toString();
    }

    private static String context(Method setter) throws Exception {
        String name = "context " + (setter == null ? "" : setter.getName() + " " + setter.getParameterTypes()[0].getSimpleName()) + ": ";
        ExecutionContextBuilder builder = ExecutionContextBuilder.newExecutionContextBuilder().executionId(ExecutionId.from("1")).graphQLContext(GraphQLContext.getDefault());
        ExecutionContext context;
        try {
            if (setter != null) {
                setter.invoke(builder, (Object) null);
            }
            context = builder.build();
        } catch (InvocationTargetException e) {
            return name + "setter " + e.getCause().getClass().getName() + "\n";
        } catch (RuntimeException e) {
            return name + "build " + e.getClass().getName() + "\n";
        }
        return name + getters(context) + "\n    transformed " + Driver.outcome(() -> getters(context.transform(copy -> { }))) + "\n";
    }

    private static String getters(ExecutionContext context) throws Exception {
        StringBuilder out = new StringBuilder();
        List<Method> getters = Arrays.stream(ExecutionContext.class.getMethods())
                .filter(method -> method.getDeclaringClass() == ExecutionContext.class && method.getParameterCount() == 0 && method.getName().matches("(get|is|propagate|has).*"))
                .filter(method -> !method.isAnnotationPresent(Internal.class))
                .sorted(Comparator.comparing(Method::getName)).toList();
        for (Method getter : getters) {
            String value;
            try {
                Object result = getter.invoke(context);
                value = result == null ? "null" : result instanceof Supplier ? "supplier" : result instanceof Iterable ? result.toString() : "present";
            } catch (InvocationTargetException e) {
                value = e.getCause().getClass().getSimpleName();
            }
            out.append(getter.getName()).append('=').append(value).append(' ');
        }
        return out.toString();
    }
}
