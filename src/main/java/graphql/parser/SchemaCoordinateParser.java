package graphql.parser;

import graphql.PublicApi;
import graphql.schema.SchemaCoordinate;
import org.jspecify.annotations.NullMarked;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static graphql.schema.SchemaCoordinate.argumentCoordinate;
import static graphql.schema.SchemaCoordinate.directiveArgumentCoordinate;
import static graphql.schema.SchemaCoordinate.directiveCoordinate;
import static graphql.schema.SchemaCoordinate.memberCoordinate;
import static graphql.schema.SchemaCoordinate.typeCoordinate;

/**
 * Parses the schema coordinate syntax of the specification, for example {@code Query.user(id:)} or {@code @deprecated}.
 */
@PublicApi
@NullMarked
public class SchemaCoordinateParser {

    private static final String NAME = "([_A-Za-z][_0-9A-Za-z]*)";
    private static final String ARGUMENT = "(?:\\(" + NAME + ":\\))?";
    private static final Pattern TYPE_PATTERN = Pattern.compile(NAME + "(?:\\." + NAME + ARGUMENT + ")?");
    private static final Pattern DIRECTIVE_PATTERN = Pattern.compile("@" + NAME + ARGUMENT);

    /**
     * Parses a schema coordinate.  It does not check that the element exists in a schema.
     *
     * @param coordinate the coordinate, which must not contain white space
     *
     * @return the parsed coordinate
     *
     * @throws InvalidSyntaxException if the syntax is not valid
     */
    public static SchemaCoordinate parseSchemaCoordinate(String coordinate) throws InvalidSyntaxException {
        Matcher directive = DIRECTIVE_PATTERN.matcher(coordinate);
        if (directive.matches()) {
            return toDirectiveCoordinate(directive);
        }
        Matcher type = TYPE_PATTERN.matcher(coordinate);
        if (type.matches()) {
            return toTypeCoordinate(type);
        }
        throw new InvalidSyntaxException("Invalid schema coordinate '" + coordinate + "'", null, null, coordinate, null);
    }

    private static SchemaCoordinate toDirectiveCoordinate(Matcher matcher) {
        String directiveName = matcher.group(1);
        String argumentName = matcher.group(2);
        return argumentName == null ? directiveCoordinate(directiveName) : directiveArgumentCoordinate(directiveName, argumentName);
    }

    private static SchemaCoordinate toTypeCoordinate(Matcher matcher) {
        String typeName = matcher.group(1);
        String memberName = matcher.group(2);
        String argumentName = matcher.group(3);
        if (memberName == null) {
            return typeCoordinate(typeName);
        }
        return argumentName == null ? memberCoordinate(typeName, memberName) : argumentCoordinate(typeName, memberName, argumentName);
    }
}
