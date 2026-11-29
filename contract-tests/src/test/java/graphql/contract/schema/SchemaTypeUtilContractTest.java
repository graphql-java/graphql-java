package graphql.contract.schema;

import graphql.Internal;
import graphql.schema.GraphQLEnumType;
import graphql.schema.GraphQLInputObjectType;
import graphql.schema.GraphQLList;
import graphql.schema.GraphQLNamedType;
import graphql.schema.GraphQLScalarType;
import graphql.schema.GraphQLType;
import graphql.schema.GraphQLTypeReference;
import graphql.schema.GraphQLTypeUtil;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static graphql.Scalars.GraphQLString;
import static graphql.schema.GraphQLList.list;
import static graphql.schema.GraphQLNonNull.nonNull;
import static graphql.schema.GraphQLObjectType.newObject;
import static graphql.schema.GraphQLTypeReference.typeRef;
import static org.assertj.core.api.Assertions.assertThat;

@Internal
public class SchemaTypeUtilContractTest {
    private final GraphQLType heroType = newObject().name("Hero").build();
    private final GraphQLType inputType = GraphQLInputObjectType.newInputObject().name("Input").build();
    private final GraphQLType enumType = GraphQLEnumType.newEnum().name("enumType").value("X").build();

    @Test
    @DisplayName("test it builds its wrapped types")
    public void case3289() {
        var nonnull_heroType = nonNull(heroType);
        var list_nonnull_heroType = list(nonnull_heroType);
        var nonnull_list_nonnull_heroType = nonNull(list_nonnull_heroType);
        var heroTypeStr = GraphQLTypeUtil.simplePrint(heroType);
        var nonnull_heroType_str = GraphQLTypeUtil.simplePrint(nonnull_heroType);
        var list_nonnull_heroType_str = GraphQLTypeUtil.simplePrint(list_nonnull_heroType);
        var nonnull_list_nonnull_heroType_str = GraphQLTypeUtil.simplePrint(nonnull_list_nonnull_heroType);
        assertThat(heroTypeStr).isEqualTo("Hero");
        assertThat(nonnull_heroType_str).isEqualTo("Hero!");
        assertThat(list_nonnull_heroType_str).isEqualTo("[Hero!]");
        assertThat(nonnull_list_nonnull_heroType_str).isEqualTo("[Hero!]!");
    }

    @Test
    @DisplayName("isList tests")
    public void case3290() {
        assertThat(GraphQLTypeUtil.isList(list(GraphQLString))).isTrue();
        assertThat(GraphQLTypeUtil.isList(nonNull(GraphQLString))).isFalse();
        assertThat(GraphQLTypeUtil.isList(GraphQLString)).isFalse();
        assertThat(GraphQLTypeUtil.isList(nonNull(list(GraphQLString)))).isFalse();
    }

    @Test
    @DisplayName("isNonNull tests")
    public void case3291() {
        assertThat(GraphQLTypeUtil.isNonNull(nonNull(GraphQLString))).isTrue();
        assertThat(GraphQLTypeUtil.isNonNull(list(GraphQLString))).isFalse();
        assertThat(GraphQLTypeUtil.isNonNull(GraphQLString)).isFalse();
        assertThat(GraphQLTypeUtil.isNonNull(list(nonNull(GraphQLString)))).isFalse();
    }

    @Test
    @DisplayName("isWrapperType tests")
    public void case3292() {
        assertThat(GraphQLTypeUtil.isWrapped(nonNull(GraphQLString))).isTrue();
        assertThat(GraphQLTypeUtil.isWrapped(list(GraphQLString))).isTrue();
        assertThat(GraphQLTypeUtil.isWrapped(GraphQLString)).isFalse();
    }

    @Test
    @DisplayName("isNotWrapped tests")
    public void case3293() {
        assertThat(GraphQLTypeUtil.isNotWrapped(nonNull(GraphQLString))).isFalse();
        assertThat(GraphQLTypeUtil.isNotWrapped(list(GraphQLString))).isFalse();
        assertThat(GraphQLTypeUtil.isNotWrapped(GraphQLString)).isTrue();
    }

    @Test
    @DisplayName("isScalar tests")
    public void case3294() {
        assertThat(GraphQLTypeUtil.isScalar(GraphQLString)).isTrue();
        assertThat(GraphQLTypeUtil.isScalar(list(GraphQLString))).isFalse();
    }

    @Test
    @DisplayName("isEnum tests")
    public void case3295() {
        assertThat(GraphQLTypeUtil.isEnum(enumType)).isTrue();
        assertThat(GraphQLTypeUtil.isEnum(GraphQLString)).isFalse();
        assertThat(GraphQLTypeUtil.isEnum(list(GraphQLString))).isFalse();
    }

    @Test
    @DisplayName("unwrap tests")
    public void case3296() {
        GraphQLType type = list(nonNull(GraphQLString));
        assertThat(GraphQLTypeUtil.isList(type)).isTrue();
        type = GraphQLTypeUtil.unwrapOne(type);
        assertThat(GraphQLTypeUtil.isNonNull(type)).isTrue();
        type = GraphQLTypeUtil.unwrapOne(type);
        assertThat(GraphQLTypeUtil.isWrapped(type)).isFalse();
        assertThat(type).isEqualTo(GraphQLString);
        GraphQLScalarType scalar = GraphQLTypeUtil.unwrapOneAs(nonNull(GraphQLString));
        assertThat(scalar).isEqualTo(GraphQLString);
    }

    @Test
    @DisplayName("unwrapAll tests")
    public void case3297() {
        GraphQLType type = list(nonNull(list(nonNull(GraphQLString))));
        assertThat(GraphQLTypeUtil.simplePrint(type)).isEqualTo("[[String!]!]");
        type = GraphQLTypeUtil.unwrapAll(type);
        assertThat(type).isEqualTo(GraphQLString);
        type = GraphQLTypeUtil.unwrapAll(type);
        assertThat(type).isEqualTo(GraphQLString);
    }

    @Test
    @DisplayName("unwrapAllAs tests")
    public void case3298() {
        GraphQLType type = list(nonNull(list(nonNull(GraphQLString))));
        GraphQLType typeRef = list(nonNull(list(nonNull(typeRef("A")))));
        type = GraphQLTypeUtil.unwrapAllAs(type);
        assertThat(type).isEqualTo(GraphQLString);
        type = GraphQLTypeUtil.unwrapAllAs(type);
        assertThat(type).isEqualTo(GraphQLString);
        typeRef = GraphQLTypeUtil.unwrapAllAs(typeRef);
        assertThat(typeRef).isInstanceOf(GraphQLTypeReference.class);
        assertThat(GraphQLTypeReference.class.cast(typeRef).getName()).isEqualTo("A");
        typeRef = GraphQLTypeUtil.unwrapAllAs(typeRef);
        assertThat(typeRef).isInstanceOf(GraphQLTypeReference.class);
        assertThat(GraphQLTypeReference.class.cast(typeRef).getName()).isEqualTo("A");
    }

    @Test
    @DisplayName("isLeaf tests")
    public void case3299() {
        GraphQLType type = GraphQLString;
        assertThat(GraphQLTypeUtil.isLeaf(type)).isTrue();
        type = enumType;
        assertThat(GraphQLTypeUtil.isLeaf(type)).isTrue();
        type = heroType;
        assertThat(GraphQLTypeUtil.isLeaf(type)).isFalse();
    }

    @Test
    @DisplayName("isInput tests")
    public void case3300() {
        GraphQLType type = GraphQLString;
        assertThat(GraphQLTypeUtil.isInput(type)).isTrue();
        type = inputType;
        assertThat(GraphQLTypeUtil.isInput(type)).isTrue();
        type = enumType;
        assertThat(GraphQLTypeUtil.isInput(type)).isTrue();
        type = heroType;
        assertThat(GraphQLTypeUtil.isInput(type)).isFalse();
    }

    @Test
    @DisplayName("can unwrap non null-ness")
    public void case3301() {
        GraphQLType type = GraphQLTypeUtil.unwrapNonNull(nonNull(GraphQLString));
        assertThat(GraphQLNamedType.class.cast(type).getName()).isEqualTo("String");
        type = GraphQLTypeUtil.unwrapNonNull(nonNull(list(GraphQLString)));
        assertThat(type).isInstanceOf(GraphQLList.class);
        type = GraphQLTypeUtil.unwrapNonNull(list(GraphQLString));
        assertThat(type).isInstanceOf(GraphQLList.class);
        type = GraphQLTypeUtil.unwrapNonNull(GraphQLString);
        assertThat(GraphQLNamedType.class.cast(type).getName()).isEqualTo("String");
    }
}
