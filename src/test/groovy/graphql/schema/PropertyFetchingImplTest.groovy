package graphql.schema

import graphql.GraphQLException
import spock.lang.Specification

import java.lang.ref.WeakReference
import java.lang.reflect.Method
import java.util.function.Function

import static graphql.Scalars.GraphQLString

class PropertyFetchingImplTest extends Specification {

    static class Cat {
        String name = "cat"
    }

    def impl = new PropertyFetchingImpl(DataFetchingEnvironment)

    def read(String property, Object source) {
        return impl.getPropertyValue(property, source, GraphQLString, false, { -> null })
    }

    def "a class that can outlive us does not hold on to functions that were defined in our class loader"() {
        given:
        def table = impl.accessorsByClass.get(File)

        when:
        def value = read("name", new File("/x/y"))

        then:
        value == "y"
        table.get("name") instanceof WeakReference

        when: "nobody but the cache refers to the function"
        def function = System.identityHashCode(impl.getKnownAccessor(File, "name"))
        System.gc()

        then:
        impl.getKnownAccessor(File, "name") instanceof Function
        System.identityHashCode(impl.getKnownAccessor(File, "name")) == function
        read("name", new File("/x/y")) == "y"
    }

    def "the same goes for a getter that has only thrown exceptions so far"() {
        when:
        read("orElseThrow", Optional.empty())

        then:
        thrown(NoSuchElementException)
        def unproven = impl.accessorsByClass.get(Optional).get("orElseThrow") as Object[]
        unproven[0] instanceof WeakReference

        when: "it returns something"
        def value = read("orElseThrow", Optional.of("something"))

        then: "it was not made again"
        value == "something"
        impl.getKnownAccessor(Optional, "orElseThrow").is(unproven[0].get())
        impl.accessorsByClass.gettersOfOurLoader.size() == 1
    }

    def "a function that was defined next to the class it reads from is held by that class"() {
        when:
        def value = read("name", new Cat())

        then:
        value == "cat"
        impl.accessorsByClass.get(Cat).get("name") instanceof Function
        impl.accessorsByClass.gettersOfOurLoader.isEmpty()
    }

    static class Busy {
        Runnable work = { -> }

        String getName() {
            work.run()
            return "busy"
        }

        static Busy throwing(RuntimeException e) {
            return new Busy(work: { -> throw e })
        }
    }

    def "a getter that returns a value while it is called by reflection elsewhere is called directly from then on"() {
        given: "a reader that has remembered the method"
        def reader = new PropertyReader(impl, "name", GraphQLString)
        def failure = new IllegalStateException("busy")
        def known = []
        def first = new Busy(work: { ->
            try {
                reader.read(Busy.throwing(new ClassCastException()), { -> null })
            } catch (GraphQLException ignored) {
                known << impl.getKnownAccessor(Busy, "name")
            }
            try {
                reader.read(Busy.throwing(failure), { -> null })
            } catch (GraphQLException ignored) {
                known << "wrapped"
            }
        })

        when:
        def value = read("name", first)

        then:
        value == "busy"
        known[0] instanceof Method
        known[1] == "wrapped"
        impl.getKnownAccessor(Busy, "name") instanceof Function

        when:
        read("name", Busy.throwing(failure))

        then:
        def e = thrown(IllegalStateException)
        e.is(failure)

        when:
        reader.read(Busy.throwing(failure), { -> null })

        then:
        def e2 = thrown(IllegalStateException)
        e2.is(failure)
    }

    def "a getter that returns a value after the cache was cleared is remembered"() {
        when:
        def value = read("name", new Busy(work: { -> impl.clearReflectionCache() }))

        then:
        value == "busy"
        impl.getKnownAccessor(Busy, "name") instanceof Function
    }

    def "the best accessor is kept in whatever order they are found"() {
        given:
        def field = Cat.getDeclaredField("name")
        def method = Cat.getMethod("getName")
        def getter = { it } as Function
        def slot = new PropertyFetchingImpl.PropertySlot(impl, Cat, "name")
        def identities = [impl.cacheIdentity]

        when:
        slot.notFound()
        slot.found(field)
        identities << impl.cacheIdentity
        slot.notFound()
        slot.found(method)
        identities << impl.cacheIdentity
        slot.found(field)

        then: "only replacing an accessor is a new identity"
        impl.getKnownAccessor(Cat, "name") == method
        identities[0].is(identities[1])
        !identities[1].is(identities[2])

        when:
        slot.foundGetter(getter)
        slot.found(method)

        then:
        impl.getKnownAccessor(Cat, "name").is(getter)
        !impl.cacheIdentity.is(identities[2])
    }
}
