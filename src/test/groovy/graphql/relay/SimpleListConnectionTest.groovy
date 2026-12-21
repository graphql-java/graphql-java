package graphql.relay


import graphql.schema.DataFetchingEnvironment
import spock.lang.Specification

import java.nio.charset.StandardCharsets

import static graphql.schema.DataFetchingEnvironmentImpl.newDataFetchingEnvironment

class SimpleListConnectionTest extends Specification {

    DataFetchingEnvironment afterCursorEnv(String cursor) {
        newDataFetchingEnvironment().arguments(["after": cursor]).build()
    }

    DataFetchingEnvironment beforeCursorEnv(String cursor) {
        newDataFetchingEnvironment().arguments(["before": cursor]).build()
    }

    def createCursor(int offset) {
        def string = SimpleListConnection.DUMMY_CURSOR_PREFIX + Integer.toString(offset)
        return Base64.getEncoder().encodeToString(string.getBytes(StandardCharsets.UTF_8))
    }

    def createNonOffsetCursor(String s) {
        def string = SimpleListConnection.DUMMY_CURSOR_PREFIX + s
        return Base64.getEncoder().encodeToString(string.getBytes(StandardCharsets.UTF_8))
    }

    def "invalid list indices handled"() {
        given:
        def testList = ["a", "b"]
        def listConnection = new SimpleListConnection(testList)

        def env = afterCursorEnv(createCursor(3))

        when:
        Object item = listConnection.get(env)

        then:
        item instanceof Connection
    }


    def "invalid cursor throws exception"() {
        given:
        def listConnection = new SimpleListConnection(["a", "b"])

        when:
        listConnection.get(afterCursorEnv("04/29/2017"))

        then:
        thrown(InvalidCursorException)

        when:
        listConnection.get(afterCursorEnv("not-base64"))

        then:
        thrown(InvalidCursorException)

        when:
        listConnection.get(afterCursorEnv(createNonOffsetCursor("base64 but not an integer offset")))

        then:
        thrown(InvalidCursorException)

        when:
        listConnection.get(afterCursorEnv(createCursor(1)))

        then:
        notThrown(InvalidCursorException)

    }

    def "can accept a list with nulls"() {
        given:
        def dataWithNull = ["a", null, "b"]
        def env = newDataFetchingEnvironment().build()

        when:
        def connection = new SimpleListConnection(dataWithNull).get(env)

        then:
        connection.getEdges().size() == 3
        connection.getEdges().get(1).getNode() == null
    }

    def "can accept an empty list"() {
        given:
        def empty = []
        def env = newDataFetchingEnvironment().build()

        when:
        def connection = new SimpleListConnection(empty).get(env)

        then:
        connection.getEdges().size() == 0
    }

    def "negative #argument throws when no edges remain for #items"() {
        given:
        def arguments = [(argument): -1]
        if (after != null) {
            arguments.after = createCursor(after)
        }
        def env = newDataFetchingEnvironment().arguments(arguments).build()

        when:
        new SimpleListConnection(items).get(env)

        then:
        thrown(InvalidPageSizeException)

        where:
        argument | items | after
        "first"  | []    | null
        "last"   | []    | null
        "first"  | ["a"] | 0
        "last"   | ["a"] | 0
    }

    def "after cursor offset at Integer.MAX_VALUE gives an empty connection"() {
        given:
        def listConnection = new SimpleListConnection(["a", "b"])

        when:
        def connection = listConnection.get(afterCursorEnv(createCursor(Integer.MAX_VALUE)))

        then:
        connection.getEdges().isEmpty()
    }

    def "negative cursor offsets throw exception"() {
        given:
        def listConnection = new SimpleListConnection(["a", "b"])

        when:
        listConnection.get(beforeCursorEnv(createCursor(-5)))

        then:
        thrown(InvalidCursorException)

        when:
        listConnection.get(afterCursorEnv(createCursor(-5)))

        then:
        thrown(InvalidCursorException)
    }

    def "cursor with a different prefix throws exception"() {
        given:
        def listConnection = new SimpleListConnection(["a", "b"])
        def cursor = Base64.getEncoder().encodeToString("custom-cursor1".getBytes(StandardCharsets.UTF_8))

        when:
        listConnection.get(afterCursorEnv(cursor))

        then:
        thrown(InvalidCursorException)
    }
}
