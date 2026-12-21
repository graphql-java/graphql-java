package graphql.language

import spock.lang.Specification

class NodeTransformIgnoredCharsTest extends Specification {

    def "transform preserves ignored characters for #node.class.simpleName"() {
        when:
        def changed = node.transform { }

        then:
        changed.ignoredChars.left == node.ignoredChars.left
        changed.ignoredChars.right == node.ignoredChars.right
        changed.ignoredChars.left.size() == 1

        where:
        builder << [
                DirectiveLocation.newDirectiveLocation().name("FIELD"),
                EnumValue.newEnumValue("RED"),
                FloatValue.newFloatValue(BigDecimal.ONE),
                InputObjectTypeDefinition.newInputObjectDefinition().name("Input"),
                InputValueDefinition.newInputValueDefinition().name("count").type(TypeName.newTypeName("Int").build()),
                IntValue.newIntValue(BigInteger.ONE),
                ObjectField.newObjectField().name("count").value(IntValue.newIntValue(BigInteger.ONE).build()),
                ObjectValue.newObjectValue(),
                TypeName.newTypeName("Int"),
                BooleanValue.newBooleanValue(true)
        ]
        node = builder.ignoredChars(ignoredChars()).build()
    }

    def "transform preserves ignored characters when changing a float value"() {
        given:
        def node = FloatValue.newFloatValue(BigDecimal.ONE).ignoredChars(ignoredChars()).build()

        when:
        def changed = node.transform { it.value(BigDecimal.TEN) }

        then:
        changed.value == BigDecimal.TEN
        changed.ignoredChars.left == node.ignoredChars.left
        changed.ignoredChars.right == node.ignoredChars.right
    }

    private static IgnoredChars ignoredChars() {
        def left = new IgnoredChar(" ", IgnoredChar.IgnoredCharKind.SPACE, new SourceLocation(1, 1))
        def right = new IgnoredChar(" ", IgnoredChar.IgnoredCharKind.SPACE, new SourceLocation(1, 5))
        return new IgnoredChars([left], [right])
    }
}
