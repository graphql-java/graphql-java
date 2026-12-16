package graphql.util

import spock.lang.Specification

import java.util.stream.Collectors

class IdGeneratorTest extends Specification {
    def "can generate uuids"() {
        when:
        def set = new HashSet()
        for (int i = 0; i < 1000; i++) {
            set.add(IdGenerator.uuid().toString());
        }

        then:
        // should this fail - the universe has ended and has retracted back into the singularity
        set.size() == 1000
    }

    def "ids are different on all threads and have the format of a UUID"() {
        when:
        def ids = (0..<8_000).toList().parallelStream().map { IdGenerator.uuid().toString() }.collect(Collectors.toList())

        then:
        ids.toSet().size() == 8_000
        ids.every { it ==~ /[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}/ && UUID.fromString(it).toString() == it }
    }

    def "generators do not repeat each other"() {
        expect:
        new IdGenerator().generateId() != new IdGenerator().generateId()
    }
}
