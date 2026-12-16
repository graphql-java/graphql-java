package graphql.schema

import spock.lang.Specification

import java.util.function.Supplier

import static graphql.Scalars.GraphQLString
import static graphql.schema.GraphQLFieldDefinition.newFieldDefinition

class PropertyReaderTest extends Specification {

    static class Cat {
        String name = "cat"
    }

    static class Dog {
        String name = "dog"

        String getWithEnvironment(DataFetchingEnvironment environment) {
            return "dog in " + environment.getLocalContext()
        }
    }

    def field = newFieldDefinition().name("name").type(GraphQLString).build()
    Supplier<DataFetchingEnvironment> noEnvironment = { -> throw new IllegalStateException("not needed") }

    void setup() {
        PropertyDataFetcher.clearReflectionCache()
    }

    def "reads what the data fetchers read from any object it is given"() {
        given:
        def reader = PropertyDataFetcherHelper.newPropertyReader(dataFetcher, field)

        expect:
        3.times {
            assert reader.read(new Cat(), noEnvironment) == "cat"
            assert reader.read(new Dog(), noEnvironment) == "dog"
            assert reader.read([name: "map"], noEnvironment) == "map"
            assert reader.read("no name", noEnvironment) == null
            assert reader.read(null, noEnvironment) == null
        }

        where:
        dataFetcher << [SingletonPropertyDataFetcher.singleton(), PropertyDataFetcher.fetching("name")]
    }

    def "remembers a few classes and still reads from more"() {
        given:
        def reader = PropertyDataFetcherHelper.newPropertyReader(SingletonPropertyDataFetcher.singleton(), field)
        def objects = [new Cat(), new Dog()] + (1..5).collect { new GroovyClassLoader().parseClass("class C$it { String name = 'c$it' }").getDeclaredConstructor().newInstance() }

        expect:
        3.times {
            assert (objects + objects).collect { reader.read(it, noEnvironment) } == ["cat", "dog", "c1", "c2", "c3", "c4", "c5"] * 2
            PropertyDataFetcher.clearReflectionCache()
        }
    }

    def "keeps working when the reflection cache is cleared"() {
        given:
        def reader = PropertyDataFetcherHelper.newPropertyReader(SingletonPropertyDataFetcher.singleton(), field)

        when:
        def before = reader.read(new Cat(), noEnvironment)
        PropertyDataFetcher.clearReflectionCache()
        def after = [reader.read(new Cat(), noEnvironment), reader.read(new Cat(), noEnvironment)]

        then:
        before == "cat"
        after == ["cat", "cat"]
    }

    def "gives the environment to getters that take one"() {
        given:
        def reader = PropertyDataFetcherHelper.newPropertyReader(PropertyDataFetcher.fetching("withEnvironment"), field)
        def environment = DataFetchingEnvironmentImpl.newDataFetchingEnvironment().localContext("the park").build()

        expect:
        2.times { assert reader.read(new Dog(), { -> environment }) == "dog in the park" }
    }

    def "there is no reader for data fetchers that do something else"() {
        expect:
        PropertyDataFetcherHelper.newPropertyReader(dataFetcher, field) == null

        where:
        dataFetcher << [PropertyDataFetcher.fetching({ it } as java.util.function.Function),
                        new PropertyDataFetcher("name") {},
                        { env -> "x" } as DataFetcher]
    }
}
