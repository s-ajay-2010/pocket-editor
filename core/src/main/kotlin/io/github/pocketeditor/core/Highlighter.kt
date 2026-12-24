package io.github.pocketeditor.core

enum class TokenType { KEY, STRING, NUMBER, KEYWORD, COMMENT, HEADING }

/** Non-overlapping tokens in ascending order. */
class Tokens {
    private var data = IntArray(256)
    var size = 0
        private set

    fun start(i: Int) = data[i * 3]
    fun end(i: Int) = data[i * 3 + 1]
    fun type(i: Int) = TokenType.entries[data[i * 3 + 2]]

    internal fun add(start: Int, end: Int, type: TokenType) {
        if (end <= start) return
        if (size * 3 + 3 > data.size) data = data.copyOf(data.size * 2)
        data[size * 3] = start
        data[size * 3 + 1] = end
        data[size * 3 + 2] = type.ordinal
        size++
    }

    /** Index of the first token ending after [offset]; [size] if there is none. */
    fun firstEndingAfter(offset: Int): Int {
        var lo = 0
        var hi = size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (end(mid) > offset) hi = mid else lo = mid + 1
        }
        return lo
    }
}

/** Forgiving single-pass scanners: broken or half-typed input must still colour sensibly. */
object Highlighter {
    private class Rules(
        val keywords: Set<String>,
        val lineComments: List<String> = listOf("//"),
        val blockComments: Boolean = true,
        val quotes: String = "\"'",
        val multilineQuotes: String = "",
        val tripleQuotes: Boolean = false,
        val ignoreCase: Boolean = false,
    )

    private fun words(s: String) = s.split(' ').toSet()

    private val rules = mapOf(
        Language.JAVASCRIPT to Rules(
            words("async await break case catch class const continue default delete do else enum export extends false finally for from function if implements import in instanceof interface let new null of return static super switch this throw true try type typeof undefined var void while yield"),
            quotes = "\"'`", multilineQuotes = "`",
        ),
        Language.KOTLIN to Rules(
            words("abstract as boolean break byte case catch char class companion const continue data default do double else enum extends false final finally float for fun if implements import in init instanceof int interface internal is lateinit long new null object open override package private protected public return sealed short static super suspend switch this throw throws true try typealias val var void when while"),
            tripleQuotes = true,
        ),
        Language.PYTHON to Rules(
            words("False None True and as assert async await break class continue def del elif else except finally for from global if import in is lambda nonlocal not or pass raise return try while with yield"),
            lineComments = listOf("#"), blockComments = false, tripleQuotes = true,
        ),
        Language.C_LIKE to Rules(
            words("as auto bool break case char class const continue default defer delete do double else enum extern false float fn for foreach func function if impl import in int interface let long match mod mut namespace new nil null nullptr package private protected pub public return self short signed sizeof static string struct switch template this throw trait true try type typedef union unsigned use using var virtual void volatile while"),
        ),
        Language.CSS to Rules(emptySet(), lineComments = emptyList()),
        Language.SHELL to Rules(
            words("case do done elif else esac exit export fi for function if in local read return set shift then until while"),
            lineComments = listOf("#"), blockComments = false, multilineQuotes = "\"'",
        ),
        Language.SQL to Rules(
            words("add all alter and as asc between by case create cross default delete desc distinct drop else end exists foreign from full group having in index inner insert into is join key left like limit not null offset on or order outer primary references right select set table then union unique update values view when where with"),
            lineComments = listOf("--"), ignoreCase = true, multilineQuotes = "'",
        ),
    )

    fun tokenize(text: String, language: Language): Tokens {
        val out = Tokens()
        when (language) {
            Language.PLAIN -> Unit
            Language.JSON, Language.JSON_LINES -> json(text, out)
            Language.XML -> xml(text, out)
            Language.YAML -> keyed(text, out, ":", "#")
            Language.CONFIG -> keyed(text, out, "=:", "#;")
            Language.MARKDOWN -> markdown(text, out)
            else -> code(text, out, rules.getValue(language))
        }
        return out
    }

    /** End of a string opened at [start]; stops at the line end unless [multiline]. */
    private fun stringEnd(s: String, start: Int, limit: Int = s.length, multiline: Boolean = false): Int {
        val quote = s[start]
        var i = start + 1
        while (i < limit) {
            val c = s[i]
            if (c == quote) return i + 1
            if (c == '\n' && !multiline) return i
            i += if (c == '\\' && i + 1 < limit && (multiline || s[i + 1] != '\n')) 2 else 1
        }
        return limit
    }

    private fun wordEnd(s: String, start: Int): Int {
        var i = start
        while (i < s.length && (s[i].isLetterOrDigit() || s[i] == '_')) i++
        return i
    }

    private fun numberEnd(s: String, start: Int): Int {
        var i = start + 1
        while (i < s.length) {
            val c = s[i]
            val exponentSign = (c == '+' || c == '-') && (s[i - 1] == 'e' || s[i - 1] == 'E')
            if (!c.isLetterOrDigit() && c != '.' && c != '_' && !exponentSign) break
            i++
        }
        return i
    }

    private fun indexOrEnd(s: String, needle: String, from: Int): Int {
        val i = s.indexOf(needle, from)
        return if (i < 0) s.length else i
    }

    private fun json(s: String, out: Tokens) {
        var i = 0
        while (i < s.length) {
            val c = s[i]
            when {
                c == '"' -> {
                    val end = stringEnd(s, i)
                    var next = end
                    while (next < s.length && s[next].isWhitespace()) next++
                    val isKey = next < s.length && s[next] == ':'
                    out.add(i, end, if (isKey) TokenType.KEY else TokenType.STRING)
                    i = end
                }
                c == '-' || c in '0'..'9' -> {
                    val end = numberEnd(s, i)
                    out.add(i, end, TokenType.NUMBER)
                    i = end
                }
                c.isLetter() -> {
                    val end = wordEnd(s, i)
                    val word = s.substring(i, end)
                    if (word == "true" || word == "false" || word == "null") out.add(i, end, TokenType.KEYWORD)
                    i = end
                }
                else -> i++
            }
        }
    }

    private fun code(s: String, out: Tokens, r: Rules) {
        var i = 0
        while (i < s.length) {
            val c = s[i]
            val end: Int
            when {
                r.blockComments && s.startsWith("/*", i) -> {
                    end = minOf(s.length, indexOrEnd(s, "*/", i + 2) + 2)
                    out.add(i, end, TokenType.COMMENT)
                }
                r.lineComments.any { s.startsWith(it, i) } &&
                    // $# and ${x#y} in shell are not comments
                    (c != '#' || i == 0 || s[i - 1].isWhitespace() || s[i - 1] == ';' || s[i - 1] == ')') -> {
                    end = indexOrEnd(s, "\n", i)
                    out.add(i, end, TokenType.COMMENT)
                }
                c in r.quotes -> {
                    val triple = c.toString().repeat(3)
                    end = if (r.tripleQuotes && s.startsWith(triple, i)) {
                        minOf(s.length, indexOrEnd(s, triple, i + 3) + 3)
                    } else {
                        stringEnd(s, i, multiline = c in r.multilineQuotes)
                    }
                    out.add(i, end, TokenType.STRING)
                }
                c in '0'..'9' -> {
                    end = numberEnd(s, i)
                    out.add(i, end, TokenType.NUMBER)
                }
                c.isLetter() || c == '_' -> {
                    end = wordEnd(s, i)
                    val word = s.substring(i, end)
                    if ((if (r.ignoreCase) word.lowercase() else word) in r.keywords) {
                        out.add(i, end, TokenType.KEYWORD)
                    }
                }
                else -> end = i + 1
            }
            i = end
        }
    }

    private fun xml(s: String, out: Tokens) {
        var i = 0
        while (true) {
            i = s.indexOf('<', i)
            if (i < 0) return
            if (s.startsWith("<!--", i)) {
                val end = minOf(s.length, indexOrEnd(s, "-->", i + 4) + 3)
                out.add(i, end, TokenType.COMMENT)
                i = end
                continue
            }
            if (s.startsWith("<![CDATA[", i)) {
                val end = minOf(s.length, indexOrEnd(s, "]]>", i + 9) + 3)
                out.add(i, end, TokenType.STRING)
                i = end
                continue
            }
            var p = i + 1
            if (p < s.length && s[p] in "/?!") p++
            if (p >= s.length || !s[p].isLetter()) {
                i = p
                continue
            }
            while (p < s.length && !s[p].isWhitespace() && s[p] !in "></") p++
            out.add(i, p, TokenType.KEYWORD)
            while (p < s.length && s[p] != '>' && s[p] != '<') {
                val c = s[p]
                if (c == '"' || c == '\'') {
                    val end = indexOrEnd(s, c.toString(), p + 1).let { if (it < s.length) it + 1 else it }
                    out.add(p, end, TokenType.STRING)
                    p = end
                } else if (c.isLetter()) {
                    val start = p
                    while (p < s.length && (s[p].isLetterOrDigit() || s[p] in "-_:.")) p++
                    out.add(start, p, TokenType.KEY)
                } else {
                    p++
                }
            }
            if (p < s.length && s[p] == '>') {
                out.add(p, p + 1, TokenType.KEYWORD)
                p++
            }
            i = p
        }
    }

    private inline fun forEachLine(s: String, block: (start: Int, end: Int) -> Unit) {
        var i = 0
        while (i < s.length) {
            val end = indexOrEnd(s, "\n", i)
            block(i, end)
            i = end + 1
        }
    }

    /** Line-based `key: value` / `key = value` formats. */
    private fun keyed(s: String, out: Tokens, separators: String, comments: String) {
        val yaml = separators == ":"
        forEachLine(s) { start, end ->
            var i = start
            while (i < end && (s[i] == ' ' || s[i] == '\t')) i++
            while (yaml && i + 1 < end && s[i] == '-' && s[i + 1] == ' ') i += 2
            if (i < end && s[i] in comments) {
                out.add(i, end, TokenType.COMMENT)
                return@forEachLine
            }
            if (!yaml && i < end && s[i] == '[') {
                out.add(i, end, TokenType.HEADING)
                return@forEachLine
            }
            val keyStart = i
            var k = if (i < end && s[i] in "\"'") stringEnd(s, i, end) else i
            while (k < end && !(s[k] in separators && (!yaml || k + 1 == end || s[k + 1] == ' ')) &&
                !(s[k] == '#' && k > start && s[k - 1] == ' ')
            ) k++
            if (k < end && s[k] in separators) {
                out.add(keyStart, k, TokenType.KEY)
                i = k + 1
            }
            values(s, out, i, end, comments)
        }
    }

    private fun values(s: String, out: Tokens, from: Int, end: Int, comments: String) {
        var i = from
        while (i < end) {
            val c = s[i]
            if (c == ' ' || c in "[]{},") {
                i++
                continue
            }
            if (c in comments && (i == from || s[i - 1] == ' ')) {
                out.add(i, end, TokenType.COMMENT)
                return
            }
            if (c == '"' || c == '\'') {
                val e = stringEnd(s, i, end)
                out.add(i, e, TokenType.STRING)
                i = e
                continue
            }
            var e = i
            while (e < end && s[e] != ' ' && s[e] !in ",]}") e++
            val word = s.substring(i, e)
            when {
                word.lowercase() in scalarWords -> out.add(i, e, TokenType.KEYWORD)
                word.toDoubleOrNull() != null -> out.add(i, e, TokenType.NUMBER)
            }
            i = maxOf(e, i + 1)
        }
    }

    private val scalarWords = setOf("true", "false", "null", "yes", "no", "on", "off", "~")

    private fun markdown(s: String, out: Tokens) {
        var fenced = false
        forEachLine(s) { start, end ->
            var i = start
            while (i < end && s[i] == ' ') i++
            val fence = s.startsWith("```", i) || s.startsWith("~~~", i)
            if (fence) fenced = !fenced
            when {
                fence || fenced -> out.add(start, end, TokenType.STRING)
                i < end && s[i] == '#' -> out.add(start, end, TokenType.HEADING)
                i < end && s[i] == '>' -> out.add(start, end, TokenType.COMMENT)
                else -> {
                    if (i + 1 < end && s[i] in "-*+" && s[i + 1] == ' ') {
                        out.add(i, i + 1, TokenType.KEYWORD)
                        i += 2
                    }
                    while (i < end) {
                        val close = when (s[i]) {
                            '`' -> s.indexOf('`', i + 1)
                            '[' -> s.indexOf("](", i + 1).let { if (it in 0 until end) s.indexOf(')', it) else -1 }
                            '*' -> if (s.startsWith("**", i)) s.indexOf("**", i + 2).let { if (it < 0) it else it + 1 } else -1
                            else -> -1
                        }
                        if (close in i until end) {
                            val type = when (s[i]) {
                                '`' -> TokenType.STRING
                                '[' -> TokenType.KEY
                                else -> TokenType.KEYWORD
                            }
                            out.add(i, close + 1, type)
                            i = close + 1
                        } else {
                            i++
                        }
                    }
                }
            }
        }
    }
}
