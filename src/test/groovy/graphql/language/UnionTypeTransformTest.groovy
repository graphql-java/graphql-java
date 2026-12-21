package graphql.language

import spock.lang.Specification

class UnionTypeTransformTest extends Specification {

    def "transform preserves additional data on a union type definition"() {
        given:
        def original = UnionTypeDefinition.newUnionTypeDefinition().name("U").additionalData("k", "v").build()

        when:
        def transformed = original.transform { it.name("V") }

        then:
        transformed.name == "V"
        transformed.additionalData == [k: "v"]
    }

    def "transformExtension preserves additional data on a union type extension"() {
        given:
        def original = UnionTypeExtensionDefinition.newUnionTypeExtensionDefinition()
                .name("U").additionalData("k", "v").build()

        when:
        def transformed = original.transformExtension { it.name("V") }

        then:
        transformed.name == "V"
        transformed.additionalData == [k: "v"]
    }

    def "adding data during transform leaves the original union unchanged"() {
        given:
        def original = UnionTypeDefinition.newUnionTypeDefinition().name("U").additionalData("k", "v").build()

        when:
        def transformed = original.transform { it.additionalData("x", "y") }

        then:
        transformed.additionalData == [k: "v", x: "y"]
        original.additionalData == [k: "v"]
    }
}
