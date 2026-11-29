package graphql.contract.misc;

import graphql.AssertException;
import graphql.Internal;
import graphql.TypeMismatchError;
import graphql.execution.ResultPath;
import graphql.introspection.Introspection.TypeKind;
import graphql.normalized.NormalizedInputValue;
import graphql.relay.DefaultConnection;
import graphql.relay.DefaultConnectionCursor;
import graphql.relay.DefaultEdge;
import graphql.relay.DefaultPageInfo;
import graphql.schema.GraphQLEnumType;
import graphql.schema.GraphQLInputObjectType;
import graphql.schema.GraphQLInterfaceType;
import graphql.schema.GraphQLNonNull;
import graphql.schema.GraphQLObjectType;
import graphql.schema.GraphQLType;
import graphql.schema.GraphQLUnionType;
import graphql.validation.QueryComplexityLimits;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.List;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static graphql.Scalars.GraphQLInt;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

@Internal
public class ValueObjectsContractTest {
    @ParameterizedTest(name = "{0}")
    @MethodSource("typeKinds")
    public void describesExpectedTypeKindInMismatchError(String label, GraphQLType type, TypeKind expectedKind) {
        var error = new TypeMismatchError(ResultPath.rootPath().segment("test"), type);

        assertThat(error.getMessage()).isEqualTo(
                "Can't resolve value (/test) : type mismatch error, expected type " + expectedKind);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("validPaths")
    public void parsesRootAndTrimmedPaths(String label, @Nullable String input, List<Object> expected) {
        var path = ResultPath.parse(input);

        assertThat(path.toList()).containsExactlyElementsOf(expected);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("invalidPaths")
    public void rejectsInvalidPathSyntax(String label, String input) {
        assertThat(catchThrowable(() -> ResultPath.parse(input))).isInstanceOf(AssertException.class);
    }

    @Test
    public void acceptsOtherPathSegmentValuesAsStrings() {
        var path = ResultPath.fromList(List.of("a", "b", true));

        assertThat(path.toList()).containsExactly("a", "b", "true");
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("invalidTypeNames")
    public void rejectsInvalidNormalizedInputTypeNames(String label, @Nullable String name) {
        assertThat(catchThrowable(() -> new NormalizedInputValue(name, 1))).isInstanceOf(AssertException.class);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("relayEdges")
    public void comparesRelayEdges(String label, String leftNode, String leftCursor, String rightNode, String rightCursor,
                                  boolean equal) {
        var left = new DefaultEdge<>(leftNode, new DefaultConnectionCursor(leftCursor));
        var right = new DefaultEdge<>(rightNode, new DefaultConnectionCursor(rightCursor));

        assertThat(left.equals(right)).isEqualTo(equal);
        assertThat(left.hashCode() == right.hashCode()).isEqualTo(equal);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("relayPages")
    public void comparesRelayPageInformation(String label, DefaultPageInfo left, DefaultPageInfo right, boolean equal) {
        assertThat(left.equals(right)).isEqualTo(equal);
        assertThat(left.hashCode() == right.hashCode()).isEqualTo(equal);
    }

    @Test
    public void comparesRelayConnections() {
        var edge = new DefaultEdge<>("a", new DefaultConnectionCursor("a"));
        var anotherEdge = new DefaultEdge<>("b", new DefaultConnectionCursor("b"));
        var page = page("c", "c", true, false);
        var differentPage = page("d", "d", false, true);
        var connection = new DefaultConnection<>(List.of(edge), page);
        var equal = new DefaultConnection<>(List.of(edge), page);
        var differentEdges = new DefaultConnection<>(List.of(anotherEdge), page);
        var differentPageInfo = new DefaultConnection<>(List.of(edge), differentPage);

        assertThat(connection).isEqualTo(equal).hasSameHashCodeAs(equal)
                .isNotEqualTo(differentEdges)
                .isNotEqualTo(differentPageInfo);
        assertThat(differentPageInfo).isNotEqualTo(connection);
        assertThat(connection.hashCode()).isNotIn(differentEdges.hashCode(), differentPageInfo.hashCode());
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("invalidIntrospectionLimits")
    public void rejectsNonPositiveIntrospectionLimitsEvenWhenDisabled(String label, String setting, int value) {
        var builder = QueryComplexityLimits.newLimitsWithDefaults().introspectionLimitsEnabled(false);

        assertThat(catchThrowable(() -> setIntrospectionLimit(builder, setting, value).build()))
                .isInstanceOf(IllegalArgumentException.class).hasMessage(setting + " must be positive");
    }

    @Test
    public void rejectsNonPositiveQueryDepthAndFieldCount() {
        assertThat(catchThrowable(() -> QueryComplexityLimits.newLimitsWithDefaults().maxDepth(0).build()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(catchThrowable(() -> QueryComplexityLimits.newLimitsWithDefaults().maxMergedFieldCount(-1).build()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    public static Stream<Arguments> typeKinds() {
        var object = GraphQLObjectType.newObject().name("myObject").build();
        return Stream.of(
                Arguments.of("Spock 736", GraphQLInt, TypeKind.SCALAR),
                Arguments.of("Spock 737", object, TypeKind.OBJECT),
                Arguments.of("Spock 738", GraphQLEnumType.newEnum().name("myEnum").build(), TypeKind.ENUM),
                Arguments.of("Spock 739", GraphQLInputObjectType.newInputObject().name("myInputType").build(), TypeKind.INPUT_OBJECT),
                Arguments.of("Spock 740", GraphQLInterfaceType.newInterface().name("myInterfaceType").build(), TypeKind.INTERFACE),
                Arguments.of("Spock 741", GraphQLNonNull.nonNull(GraphQLInt), TypeKind.NON_NULL),
                Arguments.of("Spock 742", GraphQLUnionType.newUnionType().name("myUnion").possibleType(object).build(), TypeKind.UNION));
    }

    public static Stream<Arguments> validPaths() {
        return Stream.of(Arguments.of("Spock 1195", null, List.of()),
                Arguments.of("Spock 1198", " /a/b ", List.of("a", "b")));
    }

    public static Stream<Arguments> invalidPaths() {
        return cases(1200, List.of("a", "a/b", "a/b[x]", "a/b[0", "a/b[0/c[1]", "a/b[0]c[1/", "/"));
    }

    public static Stream<Arguments> invalidTypeNames() {
        return Stream.concat(cases(2573, List.of("   !", "", "   ", " Name", "Name  ", "[]!", "!!", "[Name", "Name]")),
                Stream.of(Arguments.of("Spock 2582", null)));
    }

    public static Stream<Arguments> relayEdges() {
        return Stream.of(
                Arguments.of("Spock 2971", "a", "b", "a", "b", true),
                Arguments.of("Spock 2972", "x", "b", "a", "b", false),
                Arguments.of("Spock 2973", "a", "x", "a", "b", false),
                Arguments.of("Spock 2974", "a", "b", "x", "b", false),
                Arguments.of("Spock 2975", "a", "b", "a", "x", false));
    }

    public static Stream<Arguments> relayPages() {
        var standard = page("a", "b", true, true);
        var alternatives = List.of(page("x", "b", true, true), page("a", "x", true, true),
                page("a", "b", false, true), page("a", "b", true, false));
        return Stream.concat(Stream.of(Arguments.of("Spock 2976", standard, page("a", "b", true, true), true)),
                IntStream.range(0, alternatives.size()).boxed().flatMap(i -> Stream.of(
                        Arguments.of("Spock " + (2977 + i), alternatives.get(i), standard, false),
                        Arguments.of("Spock " + (2981 + i), standard, alternatives.get(i), false))));
    }

    public static Stream<Arguments> invalidIntrospectionLimits() {
        return Stream.of(
                Arguments.of("Spock 4687", "maxIntrospectionMergedFieldCount", 0),
                Arguments.of("Spock 4688", "maxIntrospectionDepth", 0),
                Arguments.of("Spock 4689", "maxIntrospectionMergedFieldCount", -1),
                Arguments.of("Spock 4690", "maxIntrospectionDepth", -1));
    }

    private static QueryComplexityLimits.Builder setIntrospectionLimit(QueryComplexityLimits.Builder builder, String setting, int value) {
        return switch (setting) {
            case "maxIntrospectionMergedFieldCount" -> builder.maxIntrospectionMergedFieldCount(value);
            case "maxIntrospectionDepth" -> builder.maxIntrospectionDepth(value);
            default -> throw new IllegalArgumentException(setting);
        };
    }

    private static Stream<Arguments> cases(int firstId, List<String> values) {
        return IntStream.range(0, values.size()).mapToObj(index -> Arguments.of("Spock " + (firstId + index), values.get(index)));
    }

    private static DefaultPageInfo page(String first, String last, boolean previous, boolean next) {
        return new DefaultPageInfo(new DefaultConnectionCursor(first), new DefaultConnectionCursor(last), previous, next);
    }
}
