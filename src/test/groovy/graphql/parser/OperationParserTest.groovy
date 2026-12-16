package graphql.parser

import com.sun.management.ThreadMXBean
import graphql.i18n.I18n
import graphql.language.AstPrinter
import graphql.language.Document
import graphql.language.Node
import graphql.language.SourceLocation
import graphql.parser.exceptions.ParseCancelledException
import spock.lang.Specification

import java.lang.management.ManagementFactory

import static graphql.parser.ParserEnvironment.newParserEnvironment

/**
 * {@link OperationParser} has to build what the ANTLR grammar builds. A subclass of {@link Parser} always uses the grammar.
 */
class OperationParserTest extends Specification {

    static class GrammarParser extends Parser {
    }

    static Document parseWithOperationParser(String text, ParserOptions options = ParserOptions.defaultParserOptions) {
        return OperationParser.parseDocument(text, null, options, { -> I18n.i18n(I18n.BundleType.Parsing, Locale.ENGLISH) })
    }

    static List<String> describe(Node<?> node) {
        def self = node.class.simpleName + " " + location(node.sourceLocation) + node.comments.collect { it.content + location(it.sourceLocation) }
        return [self] + node.children.collectMany { describe(it as Node<?>) }
    }

    static String location(SourceLocation location) {
        return location == null ? "none" : "$location.line:$location.column:$location.sourceName"
    }

    def "builds the same nodes as the grammar"() {
        given:
        def expected = new GrammarParser().parseDocument(text)

        when:
        def actual = parseWithOperationParser(text)

        then:
        actual != null
        describe(actual) == describe(expected)
        AstPrinter.printAst(actual) == AstPrinter.printAst(expected)

        where:
        text << [
                '{ a }',
                '{ query on fragment type null true: false }',
                'query query($on: on! = on, $a: [[Int!]]! = [{b: -0, c: [1.5e3 ""]}] @d(x: $y) "about b" $b: B) @e @f { a }',
                '"about q" query Q { a } """\n  about\r\n  f\n""" fragment null on T @a { a: b(c: $d, e: {f: [true null X]}) @g { h } }',
                '{ ... @a { b } ... on T { c } ...one @d ... { e } }',
                '#first\n{ a # \ud83d\ude00 same line\r\n#next\r b(c: "\ud83d\ude00\\u{1F600}\\n", # last\n d: "") }',
                '\ufeff,{,a,\tb(c: """ \\""" \ud83d\ude00\r\rx"""), d }',
                '{ a(b: 12345678901234567890, c: 0.1E-2) }',
        ]
    }

    def "leaves everything it is not sure about to the grammar"() {
        expect:
        parseWithOperationParser(text) == null

        where:
        text << ['', '{', '{}', '{ a', '{ a } }', '{ a() }', '{ ...on }', '"d" { a }', 'type A', '{ a } type A', 'extend type A @b', 'fragment on on T { a }',
                 'query ($a: Int = $b) { a }', '{ a(b: 01) }', '{ a(b: 1x) }', '{ a(b: 1.) }', '{ a(b: "\\x") }', '{ a(b: "\\u12") }', '{ a(b: "\\uD83D") }',
                 '{ a(b: "\ud83d") }', '{ a(b: "\n") }', '{ a & b }', '{ a(b: 1e99999999999) }', '{ a\u0000 }', '{ a(b: """a\\""") }']
    }

    def "an escaped delimiter ends a block string if there is no other one"() {
        when:
        def value = Parser.parseValue('"""a\\"""')

        then:
        value.value == 'a\\'
    }

    def "too many tokens are reported like the grammar does"() {
        given:
        def options = limit(ParserOptions.newParserOptions()).build()

        when:
        parseWithOperationParser(text, options)
        then:
        def actual = thrown(ParseCancelledException)

        when:
        new GrammarParser().parseDocument(newParserEnvironment().document(text).parserOptions(options).build())
        then:
        def expected = thrown(ParseCancelledException)
        actual.toInvalidSyntaxError().toString() == expected.toInvalidSyntaxError().toString()

        where:
        text                 | limit
        '{ a\n  b #c\n}'     | { it.maxTokens(3) }
        '{ a\n  b #c\n}'     | { it.maxTokens(4) }
        '{ a #c\n #d\n #e\n' | { it.maxTokens(2) }
        '{ a\n  b #c\n}'     | { it.maxWhitespaceTokens(1) }
        '{ a\n  b #c\n}'     | { it.maxWhitespaceTokens(3) }
    }

    def "other exceeded limits are left to the grammar"() {
        expect:
        parseWithOperationParser(text) != null
        parseWithOperationParser(text, limit(ParserOptions.newParserOptions()).build()) == null

        where:
        text          | limit
        '{ a(b: 12) }' | { it.maxNumericLiteralCharacters(1) }
        '{ a { b } }' | { it.maxRuleDepth(8) }
    }

    def "stops in the middle of a run of ignored tokens when a limit is exceeded"() {
        given:
        def threads = ManagementFactory.threadMXBean as ThreadMXBean
        def text = "#\n" * 500_000
        def options = ParserOptions.newParserOptions().maxTokens(100).build()
        def allocatedFor = { String comments ->
            def before = threads.currentThreadAllocatedBytes
            try {
                parseWithOperationParser(comments, options)
                return -1
            } catch (ParseCancelledException e) {
                return threads.currentThreadAllocatedBytes - before
            }
        }
        allocatedFor("#\n" * 101)

        when:
        def allocated = allocatedFor(text)

        then:
        allocated > 0
        allocated < 1_000_000
    }

    def "nesting is bounded even if the options do not limit it"() {
        given:
        def options = ParserOptions.newParserOptions().maxRuleDepth(Integer.MAX_VALUE).maxTokens(Integer.MAX_VALUE).build()

        expect:
        parseWithOperationParser('{ a ' * 100_000, options) == null
        parseWithOperationParser('{ a(b: ' + '[' * 100_000, options) == null
        parseWithOperationParser('query ($a: ' + '[' * 100_000, options) == null
    }

    def "the reader of an environment can be read before parsing and is used up afterwards"() {
        given:
        def environment = newParserEnvironment().document("{ a } { b }").build()

        when:
        environment.document.skip(6)
        def document = Parser.parse(environment)

        then:
        document.definitions.size() == 1

        when:
        environment.document.read()

        then:
        thrown(IOException)
    }
}
