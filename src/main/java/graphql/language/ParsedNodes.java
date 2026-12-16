package graphql.language;

import com.google.common.collect.ImmutableList;
import graphql.Internal;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.math.BigDecimal;
import java.math.BigInteger;

import static graphql.collect.ImmutableKit.emptyList;
import static graphql.collect.ImmutableKit.emptyMap;

/**
 * Lets the parser create nodes straight from their constructors, which are not visible outside this package. A builder
 * per node would allocate more than the nodes themselves.
 */
@Internal
@NullMarked
public class ParsedNodes {

    public static Document document(ImmutableList<Definition> definitions, SourceLocation location, ImmutableList<Comment> comments) {
        return new Document(definitions, location, comments, IgnoredChars.EMPTY, emptyMap());
    }

    public static OperationDefinition operationDefinition(@Nullable String name,
                                                          OperationDefinition.Operation operation,
                                                          ImmutableList<VariableDefinition> variableDefinitions,
                                                          ImmutableList<Directive> directives,
                                                          SelectionSet selectionSet,
                                                          @Nullable Description description,
                                                          SourceLocation location,
                                                          ImmutableList<Comment> comments) {
        return new OperationDefinition(name, operation, variableDefinitions, directives, selectionSet, description, location, comments, IgnoredChars.EMPTY, emptyMap());
    }

    public static VariableDefinition variableDefinition(String name,
                                                        Type<?> type,
                                                        @Nullable Value<?> defaultValue,
                                                        ImmutableList<Directive> directives,
                                                        @Nullable Description description,
                                                        SourceLocation location,
                                                        ImmutableList<Comment> comments) {
        return new VariableDefinition(name, type, defaultValue, directives, description, location, comments, IgnoredChars.EMPTY, emptyMap());
    }

    public static FragmentDefinition fragmentDefinition(String name,
                                                        TypeName typeCondition,
                                                        ImmutableList<Directive> directives,
                                                        SelectionSet selectionSet,
                                                        @Nullable Description description,
                                                        SourceLocation location,
                                                        ImmutableList<Comment> comments) {
        return new FragmentDefinition(name, typeCondition, directives, selectionSet, description, location, comments, IgnoredChars.EMPTY, emptyMap());
    }

    public static SelectionSet selectionSet(ImmutableList<Selection> selections, SourceLocation location, ImmutableList<Comment> comments) {
        return new SelectionSet(selections, location, comments, IgnoredChars.EMPTY, emptyMap());
    }

    public static Field field(String internedName,
                              @Nullable String alias,
                              ImmutableList<Argument> arguments,
                              ImmutableList<Directive> directives,
                              @Nullable SelectionSet selectionSet,
                              SourceLocation location,
                              ImmutableList<Comment> comments) {
        return new Field(location, comments, internedName, alias, arguments, directives, selectionSet);
    }

    public static FragmentSpread fragmentSpread(String name, ImmutableList<Directive> directives, SourceLocation location, ImmutableList<Comment> comments) {
        return new FragmentSpread(name, directives, location, comments, IgnoredChars.EMPTY, emptyMap());
    }

    public static InlineFragment inlineFragment(@Nullable TypeName typeCondition,
                                                ImmutableList<Directive> directives,
                                                SelectionSet selectionSet,
                                                SourceLocation location,
                                                ImmutableList<Comment> comments) {
        return new InlineFragment(typeCondition, directives, selectionSet, location, comments, IgnoredChars.EMPTY, emptyMap());
    }

    public static Directive directive(String name, ImmutableList<Argument> arguments, SourceLocation location, ImmutableList<Comment> comments) {
        return new Directive(name, arguments, location, comments, IgnoredChars.EMPTY, emptyMap());
    }

    public static Argument argument(String name, Value<?> value, SourceLocation location, ImmutableList<Comment> comments) {
        return new Argument(name, value, location, comments, IgnoredChars.EMPTY, emptyMap());
    }

    public static TypeName typeName(String name, @Nullable SourceLocation location, ImmutableList<Comment> comments) {
        return new TypeName(name, location, comments, IgnoredChars.EMPTY, emptyMap());
    }

    public static ListType listType(Type<?> type, SourceLocation location, ImmutableList<Comment> comments) {
        return new ListType(type, location, comments, IgnoredChars.EMPTY, emptyMap());
    }

    public static NonNullType nonNullType(Type<?> type, SourceLocation location, ImmutableList<Comment> comments) {
        return new NonNullType(type, location, comments, IgnoredChars.EMPTY, emptyMap());
    }

    public static VariableReference variableReference(String name, SourceLocation location, ImmutableList<Comment> comments) {
        return new VariableReference(name, location, comments, IgnoredChars.EMPTY, emptyMap());
    }

    public static StringValue stringValue(String value, SourceLocation location, ImmutableList<Comment> comments) {
        return new StringValue(value, location, comments, IgnoredChars.EMPTY, emptyMap());
    }

    public static IntValue intValue(BigInteger value, SourceLocation location, ImmutableList<Comment> comments) {
        return new IntValue(value, location, comments, IgnoredChars.EMPTY, emptyMap());
    }

    public static FloatValue floatValue(BigDecimal value, SourceLocation location, ImmutableList<Comment> comments) {
        return new FloatValue(value, location, comments, IgnoredChars.EMPTY, emptyMap());
    }

    public static BooleanValue booleanValue(boolean value, SourceLocation location, ImmutableList<Comment> comments) {
        return new BooleanValue(value, location, comments, IgnoredChars.EMPTY, emptyMap());
    }

    public static NullValue nullValue(SourceLocation location, ImmutableList<Comment> comments) {
        return new NullValue(location, comments, IgnoredChars.EMPTY, emptyMap());
    }

    public static EnumValue enumValue(String name, SourceLocation location, ImmutableList<Comment> comments) {
        return new EnumValue(name, location, comments, IgnoredChars.EMPTY, emptyMap());
    }

    public static ArrayValue arrayValue(ImmutableList<Value> values, SourceLocation location, ImmutableList<Comment> comments) {
        return new ArrayValue(values, location, comments, IgnoredChars.EMPTY, emptyMap());
    }

    public static ObjectValue objectValue(ImmutableList<ObjectField> fields, SourceLocation location, ImmutableList<Comment> comments) {
        return new ObjectValue(fields, location, comments, IgnoredChars.EMPTY, emptyMap());
    }

    public static ObjectField objectField(String name, Value<?> value) {
        return new ObjectField(name, value, null, emptyList(), IgnoredChars.EMPTY, emptyMap());
    }
}
