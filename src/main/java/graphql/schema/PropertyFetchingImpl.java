package graphql.schema;

import graphql.GraphQLException;
import graphql.Internal;
import graphql.schema.fetching.LambdaFetchingSupport;
import graphql.util.StringKit;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;

import static graphql.Assert.assertShouldNeverHappen;
import static graphql.Scalars.GraphQLBoolean;
import static graphql.schema.GraphQLTypeUtil.isNonNull;
import static graphql.schema.GraphQLTypeUtil.unwrapOne;

/**
 * A re-usable class that can fetch from POJOs
 */
@Internal
public class PropertyFetchingImpl {
    private final AtomicBoolean USE_SET_ACCESSIBLE = new AtomicBoolean(true);
    private final AtomicBoolean USE_LAMBDA_FACTORY = new AtomicBoolean(true);
    private final AtomicBoolean USE_NEGATIVE_CACHE = new AtomicBoolean(true);
    // replaced as a whole when the cache is cleared
    private volatile AccessorsByClass accessorsByClass = new AccessorsByClass();
    // replaced after an accessor in the cache was removed or replaced, which is how a PropertyReader knows that what it remembered is out of date
    private volatile Object cacheIdentity = new Object();
    private final Class<?> singleArgumentType;

    public PropertyFetchingImpl(Class<?> singleArgumentType) {
        this.singleArgumentType = singleArgumentType;
    }

    /**
     * What we know about the properties of each class, by property name.  A known property is one of
     * <ul>
     * <li>a {@link Function} that calls the getter, or a {@link WeakReference} to one, see {@link AccessorsByClass#asEntry(Class, Function)}</li>
     * <li>a {@link Method} that takes no arguments or only the single argument type</li>
     * <li>a {@link Field}</li>
     * <li>{@link #NO_SUCH_PROPERTY} if every strategy to find it has failed</li>
     * <li>an {@code Object[]} with the one getter function (or reference to it) that has not returned a value yet, because it threw an exception each time</li>
     * </ul>
     * Threads that look for the same property at the same time can find different accessors, see {@link #precedence(Object)}.
     * <p>
     * The table lives and dies with the class it describes. That class can outlive this library, say when a web application is
     * undeployed, so nothing in the table may keep our class loader alive. In particular it can't hold instances of our own classes.
     */
    static final class AccessorsByClass extends ClassValue<ConcurrentMap<String, Object>> {
        // holds the getters that the tables only refer to weakly, for as long as those tables are in use
        private final Set<Function<Object, Object>> gettersOfOurLoader = ConcurrentHashMap.newKeySet();

        @Override
        protected ConcurrentMap<String, Object> computeValue(Class<?> type) {
            return new ConcurrentHashMap<>();
        }

        /**
         * The class of a getter function is normally defined next to the class it reads from.  Where we are not allowed to do that, as with
         * all JDK classes, it is defined in our own class loader, and then the table of the class it reads from must not hold it strongly.
         */
        Object asEntry(Class<?> type, Function<Object, Object> getter) {
            if (getter.getClass().getClassLoader() == type.getClassLoader()) {
                return getter;
            }
            gettersOfOurLoader.add(getter);
            return new WeakReference<>(getter);
        }
    }

    private static final Object NO_SUCH_PROPERTY = Boolean.FALSE;

    /**
     * The place in the cache for one property of one class.  What is found goes into the cache as it is by then, even if it was
     * cleared after we started looking.
     */
    private final class PropertySlot {
        private final Class<?> type;
        private final String propertyName;

        PropertySlot(Class<?> type, String propertyName) {
            this.type = type;
            this.propertyName = propertyName;
        }

        void found(Object accessor) {
            store(accessorsByClass, accessor);
        }

        void foundGetter(Function<Object, Object> getter) {
            AccessorsByClass accessorsByClass = PropertyFetchingImpl.this.accessorsByClass;
            store(accessorsByClass, accessorsByClass.asEntry(type, getter));
        }

        void foundUnprovenGetter(Function<Object, Object> getter) {
            AccessorsByClass accessorsByClass = PropertyFetchingImpl.this.accessorsByClass;
            accessorsByClass.get(type).computeIfAbsent(propertyName, name -> new Object[]{accessorsByClass.asEntry(type, getter)});
        }

        void notFound() {
            store(accessorsByClass, NO_SUCH_PROPERTY);
        }

        private void store(AccessorsByClass accessorsByClass, Object entry) {
            ConcurrentMap<String, Object> accessors = accessorsByClass.get(type);
            Object existing = accessors.putIfAbsent(propertyName, entry);
            while (existing != null && precedence(entry) > precedence(existing)) {
                if (accessors.replace(propertyName, existing, entry)) {
                    if (isAccessor(existing)) {
                        cacheIdentity = new Object();
                    }
                    return;
                }
                existing = accessors.putIfAbsent(propertyName, entry);
            }
        }
    }

    /**
     * An entry only gives way to one of higher precedence, so of two equals the first is kept.  It matters which one is kept because an
     * exception thrown by a getter is wrapped if it was called via its {@link Method}, but not if it was called by a function.
     */
    private static int precedence(Object entry) {
        if (entry instanceof Function || entry instanceof WeakReference) {
            return 4;
        }
        if (entry instanceof Method) {
            return 3;
        }
        if (entry instanceof Field) {
            return 2;
        }
        return entry == NO_SUCH_PROPERTY ? 1 : 0;
    }

    private static boolean isAccessor(Object known) {
        return known != NO_SUCH_PROPERTY && !(known instanceof Object[]);
    }

    /**
     * @return the entry itself or what it refers to, which is null only if the cache has been cleared since we got hold of the table
     */
    private static Object dereference(Object entry) {
        return entry instanceof WeakReference ? ((WeakReference<?>) entry).get() : entry;
    }

    @SuppressWarnings("unchecked")
    public Object getPropertyValue(String propertyName, Object object, GraphQLType graphQLType, boolean dfeInUse, Supplier<?> singleArgumentValue) {
        if (object instanceof Map) {
            return ((Map<?, ?>) object).get(propertyName);
        }

        Object known = dereference(accessorsByClass.get(object.getClass()).get(propertyName));

        // let's try positive cache mechanisms first.  If we have seen the method or field before
        // then we invoke it directly without burning any cycles doing reflection.
        if (known instanceof Function) {
            return ((Function<Object, Object>) known).apply(object);
        }
        if (known != null && isAccessor(known)) {
            return access(known, propertyName, object, singleArgumentValue);
        }

        //
        // if we have tried all strategies before, and they have all failed then we negatively cache
        // the property and assume that it's never going to turn up.  This shortcuts the property lookup
        // in systems where there was a `foo` graphql property, but they never provided an POJO
        // version of `foo`.
        //
        if (known == NO_SUCH_PROPERTY && USE_NEGATIVE_CACHE.get()) {
            return null;
        }
        return findPropertyValue(new PropertySlot(object.getClass(), propertyName), known, object, graphQLType, dfeInUse, singleArgumentValue);
    }

    private Object access(Object accessor, String propertyName, Object object, Supplier<?> singleArgumentValue) {
        if (accessor instanceof Function) {
            @SuppressWarnings("unchecked")
            Function<Object, Object> getter = (Function<Object, Object>) accessor;
            return getter.apply(object);
        }
        if (accessor instanceof Field) {
            return invokeField(object, (Field) accessor);
        }
        Method method = (Method) accessor;
        try {
            // we only remember methods that take no arguments or the single argument type
            return invokeMethod(object, singleArgumentValue, method, method.getParameterCount() > 0);
        } catch (NoSuchMethodException ignored) {
            return assertShouldNeverHappen("A method cached as 'CacheKey{classLoader=%s, className='%s', propertyName='%s'}' is no longer available??",
                    object.getClass().getClassLoader(), object.getClass().getName(), propertyName);
        }
    }

    /**
     * Stays the same for as long as every accessor in the cache does, see {@link #getKnownAccessor(Class, String)}
     */
    public Object getCacheIdentity() {
        return cacheIdentity;
    }

    /**
     * Returns how the property of a class is accessed if that has been found out before.  It can be used on objects of exactly that class
     * for as long as {@link #getCacheIdentity()} returns the same object.
     *
     * @return the accessor or null if there is none, which includes a property that is known not to exist
     */
    public Object getKnownAccessor(Class<?> objectClass, String propertyName) {
        Object known = dereference(accessorsByClass.get(objectClass).get(propertyName));
        return known != null && isAccessor(known) ? known : null;
    }

    /**
     * Gets the value of a property via an accessor returned by {@link #getKnownAccessor(Class, String)}
     */
    public Object getPropertyValue(Object knownAccessor, String propertyName, Object object, Supplier<?> singleArgumentValue) {
        return access(knownAccessor, propertyName, object, singleArgumentValue);
    }

    /**
     * We haven't cached it, and we haven't negatively cached it, so we have to find the POJO method which is the most
     * expensive operation here
     */
    private Object findPropertyValue(PropertySlot slot, Object known, Object object, GraphQLType graphQLType, boolean dfeInUse, Supplier<?> singleArgumentValue) {
        String propertyName = slot.propertyName;
        Function<Object, Object> getter = USE_LAMBDA_FACTORY.get() ? lambdaGetter(slot, known, object) : null;
        if (getter != null) {
            try {
                Object value = getter.apply(object);
                slot.foundGetter(getter);
                return value;
            } catch (LinkageError | ClassCastException ignored) {
                //
                // if we get a linkage error then it maybe that class loader challenges
                // are preventing the Meta Lambda from working.  So let's continue with
                // old skool reflection and if it's all broken there then it will eventually
                // end up negatively cached
            }
        }

        //
        // try by record like name - object.propertyName()
        try {
            MethodFinder methodFinder = (rootClass, methodName) -> findRecordMethod(slot, rootClass, methodName);
            return getPropertyViaRecordMethod(object, propertyName, methodFinder, singleArgumentValue);
        } catch (NoSuchMethodException ignored) {
        }
        //
        // try by public getters name -  object.getPropertyName()
        try {
            MethodFinder methodFinder = (rootClass, methodName) -> findPubliclyAccessibleMethod(slot, rootClass, methodName, dfeInUse, false);
            return getPropertyViaGetterMethod(object, propertyName, graphQLType, methodFinder, singleArgumentValue);
        } catch (NoSuchMethodException ignored) {
        }
        //
        // try by public getters name -  object.getPropertyName() where its static
        try {
            // we allow static getXXX() methods because we always have.  It's strange in retrospect but
            // in order to not break things we allow statics to be used.  In theory this double code check is not needed
            // because you CANT have a `static getFoo()` and a `getFoo()` in the same class hierarchy but to make the code read clearer
            // I have repeated the lookup.  Since we cache methods, this happens only once and does not slow us down
            MethodFinder methodFinder = (rootClass, methodName) -> findPubliclyAccessibleMethod(slot, rootClass, methodName, dfeInUse, true);
            return getPropertyViaGetterMethod(object, propertyName, graphQLType, methodFinder, singleArgumentValue);
        } catch (NoSuchMethodException ignored) {
        }
        //
        // try by accessible getters name -  object.getPropertyName()
        try {
            MethodFinder methodFinder = (aClass, methodName) -> findViaSetAccessible(slot, aClass, methodName, dfeInUse);
            return getPropertyViaGetterMethod(object, propertyName, graphQLType, methodFinder, singleArgumentValue);
        } catch (NoSuchMethodException ignored) {
        }
        //
        // try by field name -  object.propertyName;
        try {
            return getPropertyViaFieldAccess(slot, object, propertyName);
        } catch (NoSuchMethodException ignored) {
        }
        // we have nothing to ask for, and we have exhausted our lookup strategies
        if (USE_NEGATIVE_CACHE.get()) {
            slot.notFound();
        }
        return null;
    }

    /*
     * A getter is only trusted once it has returned a value, but making the function is far more expensive than
     * calling it, so we don't make it again for a getter that throws an exception
     */
    @SuppressWarnings("unchecked")
    private Function<Object, Object> lambdaGetter(PropertySlot slot, Object known, Object object) {
        Function<Object, Object> getter = known instanceof Object[] ? (Function<Object, Object>) dereference(((Object[]) known)[0]) : null;
        if (getter != null) {
            return getter;
        }
        getter = LambdaFetchingSupport.createGetter(object.getClass(), slot.propertyName).orElse(null);
        if (getter != null) {
            slot.foundUnprovenGetter(getter);
        }
        return getter;
    }

    private interface MethodFinder {
        Method apply(Class<?> aClass, String s) throws NoSuchMethodException;
    }

    private Object getPropertyViaRecordMethod(Object object, String propertyName, MethodFinder methodFinder, Supplier<?> singleArgumentValue) throws NoSuchMethodException {
        Method method = methodFinder.apply(object.getClass(), propertyName);
        return invokeMethod(object, singleArgumentValue, method, takesSingleArgumentTypeAsOnlyArgument(method));
    }

    private Object getPropertyViaGetterMethod(Object object, String propertyName, GraphQLType graphQLType, MethodFinder methodFinder, Supplier<?> singleArgumentValue) throws NoSuchMethodException {
        if (isBooleanProperty(graphQLType)) {
            try {
                return getPropertyViaGetterUsingPrefix(object, propertyName, "is", methodFinder, singleArgumentValue);
            } catch (NoSuchMethodException e) {
                return getPropertyViaGetterUsingPrefix(object, propertyName, "get", methodFinder, singleArgumentValue);
            }
        } else {
            return getPropertyViaGetterUsingPrefix(object, propertyName, "get", methodFinder, singleArgumentValue);
        }
    }

    private Object getPropertyViaGetterUsingPrefix(Object object, String propertyName, String prefix, MethodFinder methodFinder, Supplier<?> singleArgumentValue) throws NoSuchMethodException {
        String getterName = prefix + StringKit.capitalize(propertyName);
        Method method = methodFinder.apply(object.getClass(), getterName);
        return invokeMethod(object, singleArgumentValue, method, takesSingleArgumentTypeAsOnlyArgument(method));
    }

    /**
     * Invoking public methods on package-protected classes via reflection
     * causes exceptions. This method searches a class's hierarchy for
     * public visibility parent classes with the desired getter. This
     * particular case is required to support AutoValue style data classes,
     * which have abstract public interfaces implemented by package-protected
     * (generated) subclasses.
     */
    private Method findPubliclyAccessibleMethod(PropertySlot slot, Class<?> rootClass, String methodName, boolean dfeInUse, boolean allowStaticMethods) throws NoSuchMethodException {
        Class<?> currentClass = rootClass;
        while (currentClass != null) {
            if (Modifier.isPublic(currentClass.getModifiers())) {
                if (dfeInUse) {
                    //
                    // try a getter that takes singleArgumentType first (if we have one)
                    try {
                        Method method = currentClass.getMethod(methodName, singleArgumentType);
                        if (isSuitablePublicMethod(method, allowStaticMethods)) {
                            slot.found(method);
                            return method;
                        }
                    } catch (NoSuchMethodException e) {
                        // ok try the next approach
                    }
                }
                Method method = currentClass.getMethod(methodName);
                if (isSuitablePublicMethod(method, allowStaticMethods)) {
                    slot.found(method);
                    return method;
                }
            }
            // Check public interfaces implemented by this class (handles non-public classes
            // like TreeMap.Entry that implement public interfaces like Map.Entry)
            Method method = findMethodOnPublicInterfaces(slot, currentClass.getInterfaces(), methodName, dfeInUse, allowStaticMethods);
            if (method != null) {
                return method;
            }
            currentClass = currentClass.getSuperclass();
        }
        assert rootClass != null;
        return rootClass.getMethod(methodName);
    }

    private Method findMethodOnPublicInterfaces(PropertySlot slot, Class<?>[] interfaces, String methodName, boolean dfeInUse, boolean allowStaticMethods) {
        for (Class<?> iface : interfaces) {
            if (Modifier.isPublic(iface.getModifiers())) {
                if (dfeInUse) {
                    try {
                        Method method = iface.getMethod(methodName, singleArgumentType);
                        if (isSuitablePublicMethod(method, allowStaticMethods)) {
                            slot.found(method);
                            return method;
                        }
                    } catch (NoSuchMethodException e) {
                        // ok try the next approach
                    }
                }
                try {
                    Method method = iface.getMethod(methodName);
                    if (isSuitablePublicMethod(method, allowStaticMethods)) {
                        slot.found(method);
                        return method;
                    }
                } catch (NoSuchMethodException e) {
                    // continue searching
                }
            }
            // Also search super-interfaces of non-public interfaces
            Method method = findMethodOnPublicInterfaces(slot, iface.getInterfaces(), methodName, dfeInUse, allowStaticMethods);
            if (method != null) {
                return method;
            }
        }
        return null;
    }

    private boolean isSuitablePublicMethod(Method method, boolean allowStaticMethods) {
        int methodModifiers = method.getModifiers();
        if (Modifier.isPublic(methodModifiers)) {
            //noinspection RedundantIfStatement
            if (Modifier.isStatic(methodModifiers) && !allowStaticMethods) {
                return false;
            }
            return true;
        }
        return false;
    }

    /*
       https://docs.oracle.com/en/java/javase/15/language/records.html

       A record class declares a sequence of fields, and then the appropriate accessors, constructors, equals, hashCode, and toString methods are created automatically.

       Records cannot extend any class - so we need only check the root class for a publicly declared method with the propertyName

       However, we won't just restrict ourselves strictly to true records.  We will find methods that are record like
       and fetch them - e.g. `object.propertyName()`

       We won't allow static methods for record like methods however
     */
    private Method findRecordMethod(PropertySlot slot, Class<?> rootClass, String methodName) throws NoSuchMethodException {
        return findPubliclyAccessibleMethod(slot, rootClass, methodName, false, false);
    }

    private Method findViaSetAccessible(PropertySlot slot, Class<?> aClass, String methodName, boolean dfeInUse) throws NoSuchMethodException {
        if (!USE_SET_ACCESSIBLE.get()) {
            throw new FastNoSuchMethodException(methodName);
        }
        Class<?> currentClass = aClass;
        while (currentClass != null) {
            Predicate<Method> whichMethods = mth -> {
                if (dfeInUse) {
                    return hasZeroArgs(mth) || takesSingleArgumentTypeAsOnlyArgument(mth);
                }
                return hasZeroArgs(mth);
            };
            Method[] declaredMethods = currentClass.getDeclaredMethods();
            Optional<Method> m = Arrays.stream(declaredMethods)
                    .filter(mth -> methodName.equals(mth.getName()))
                    .filter(whichMethods)
                    .min(mostMethodArgsFirst());
            if (m.isPresent()) {
                try {
                    // few JVMs actually enforce this but it might happen
                    Method method = m.get();
                    method.setAccessible(true);
                    slot.found(method);
                    return method;
                } catch (SecurityException ignored) {
                }
            }
            currentClass = currentClass.getSuperclass();
        }
        throw new FastNoSuchMethodException(methodName);
    }

    private Object getPropertyViaFieldAccess(PropertySlot slot, Object object, String propertyName) throws FastNoSuchMethodException {
        Class<?> aClass = object.getClass();
        try {
            Field field = aClass.getField(propertyName);
            slot.found(field);
            return field.get(object);
        } catch (NoSuchFieldException e) {
            if (!USE_SET_ACCESSIBLE.get()) {
                throw new FastNoSuchMethodException(propertyName);
            }
            // if not public fields then try via setAccessible
            try {
                Field field = aClass.getDeclaredField(propertyName);
                field.setAccessible(true);
                slot.found(field);
                return field.get(object);
            } catch (SecurityException | NoSuchFieldException ignored2) {
                throw new FastNoSuchMethodException(propertyName);
            } catch (IllegalAccessException e1) {
                throw new GraphQLException(e);
            }
        } catch (IllegalAccessException e) {
            throw new GraphQLException(e);
        }
    }

    private Object invokeMethod(Object object, Supplier<?> singleArgumentValue, Method method, boolean takesSingleArgument) throws FastNoSuchMethodException {
        try {
            if (takesSingleArgument) {
                Object argValue = singleArgumentValue.get();
                if (argValue == null) {
                    throw new FastNoSuchMethodException(method.getName());
                }
                return method.invoke(object, argValue);
            } else {
                return method.invoke(object);
            }
        } catch (IllegalAccessException | InvocationTargetException e) {
            throw new GraphQLException(e);
        }
    }

    private Object invokeField(Object object, Field field) {
        try {
            return field.get(object);
        } catch (IllegalAccessException e) {
            throw new GraphQLException(e);
        }
    }

    @SuppressWarnings("SimplifiableIfStatement")
    private boolean isBooleanProperty(GraphQLType graphQLType) {
        if (graphQLType == GraphQLBoolean) {
            return true;
        }
        if (isNonNull(graphQLType)) {
            return unwrapOne(graphQLType) == GraphQLBoolean;
        }
        return false;
    }

    public void clearReflectionCache() {
        accessorsByClass = new AccessorsByClass();
        cacheIdentity = new Object();
    }

    public boolean setUseSetAccessible(boolean flag) {
        return USE_SET_ACCESSIBLE.getAndSet(flag);
    }

    public boolean setUseLambdaFactory(boolean flag) {
        return USE_LAMBDA_FACTORY.getAndSet(flag);
    }

    public boolean setUseNegativeCache(boolean flag) {
        return USE_NEGATIVE_CACHE.getAndSet(flag);
    }

    // by not filling out the stack trace, we gain speed when using the exception as flow control
    private boolean hasZeroArgs(Method mth) {
        return mth.getParameterCount() == 0;
    }

    private boolean takesSingleArgumentTypeAsOnlyArgument(Method mth) {
        return mth.getParameterCount() == 1 &&
                mth.getParameterTypes()[0].equals(singleArgumentType);
    }

    private static Comparator<? super Method> mostMethodArgsFirst() {
        return Comparator.comparingInt(Method::getParameterCount).reversed();
    }

    private static class FastNoSuchMethodException extends NoSuchMethodException {
        public FastNoSuchMethodException(String methodName) {
            super(methodName);
        }

        @Override
        public synchronized Throwable fillInStackTrace() {
            return this;
        }
    }
}
