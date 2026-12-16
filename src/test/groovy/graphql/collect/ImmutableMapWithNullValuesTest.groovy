package graphql.collect

import spock.lang.Specification

class ImmutableMapWithNullValuesTest extends Specification {

    def "can have nulls as keys"() {
        when:
        def map = ImmutableMapWithNullValues.copyOf([a: null, b: "b"])
        then:
        map.get("a") == null
        map.get("b") == "b"
    }

    def "can be empty"() {
        when:
        def map = ImmutableMapWithNullValues.copyOf([:])
        then:
        map.isEmpty()
        map == ImmutableMapWithNullValues.emptyMap()

        when:
        map = ImmutableMapWithNullValues.copyOf(ImmutableKit.emptyMap())
        then:
        map.isEmpty()
        map == ImmutableMapWithNullValues.emptyMap()

        when:
        map = ImmutableMapWithNullValues.copyOf(Collections.emptyMap())
        then:
        map.isEmpty()
        map == ImmutableMapWithNullValues.emptyMap()
    }

    def "copies #size entries like a LinkedHashMap that cannot be changed"() {
        given:
        def source = new LinkedHashMap((0..<size).collectEntries { ["k$it".toString(), it % 3 == 0 ? null : it] })
        def expected = new LinkedHashMap(source)

        when:
        def map = ImmutableMapWithNullValues.copyOf(source)
        source.clear()

        then:
        map == expected
        expected == map
        map.hashCode() == expected.hashCode()
        String.valueOf((Object) map) == "{" + expected.collect { k, v -> "$k=$v" }.join(", ") + "}"
        map.size() == size
        map.keySet().toList() == expected.keySet().toList()
        map.values().toList() == expected.values().toList()
        map.containsKey("k0") && map.getOrDefault("k0", 1) == null
        !map.containsKey("other") && map.getOrDefault("other", 1) == 1

        when:
        change(map)

        then:
        thrown(UnsupportedOperationException)

        where:
        [size, change] << [[1, 8, 9], [
                { it.put("a", 1) }, { it.keySet().remove("other") }, { it.values().clear() }, { it.entrySet().first().setValue(1) },
                { def i = it.entrySet().iterator(); i.next(); i.remove() }]].combinations()
    }

    def "a builder keeps the position of a repeated key"() {
        given:
        def builder = ImmutableMapWithNullValues.builderWithExpectedSize(0)
        def expected = [:]

        when:
        (keys + keys.reverse()).eachWithIndex { key, index ->
            builder.put(key, index)
            expected.put(key, index)
        }
        def map = builder.build()

        then:
        map == expected
        map.keySet().toList() == keys

        where:
        keys << [["a"], ["a", "b", null], (1..8).toList(), (1..20).toList()]
    }
}
