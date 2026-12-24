package io.github.pocketeditor.core

enum class JsonType { OBJECT, ARRAY, STRING, NUMBER, BOOLEAN, NULL }

/**
 * A parsed value that remembers where it sits in the source ([start] until [end]).
 * [rawKey] is the quoted key exactly as written, for members of an object.
 */
class JsonNode(
    val type: JsonType,
    val start: Int,
    val end: Int,
    val rawKey: String?,
    val children: List<JsonNode>,
) {
    val isContainer get() = type == JsonType.OBJECT || type == JsonType.ARRAY
    val key: String? by lazy(LazyThreadSafetyMode.NONE) { rawKey?.let(Json::unquote) }
}

class JsonException(val reason: String, val offset: Int) : Exception("$reason at offset $offset")

/**
 * Strict RFC 8259 JSON. Literals are always copied verbatim from the source, so
 * formatting never loses number precision, escapes, key order or duplicate keys.
 */
object Json {
    const val MAX_DEPTH = 500

    fun parse(text: String): JsonNode = Parser(text).parseDocument()

    /** Null when [text] is valid. */
    fun validate(text: String): JsonException? = try {
        parse(text); null
    } catch (e: JsonException) {
        e
    }

    fun format(text: String, indent: String = "  ", sortKeys: Boolean = false): String {
        val out = StringBuilder(text.length + text.length / 2)
        write(parse(text), text, out, indent, sortKeys, 0)
        return out.append('\n').toString()
    }

    fun minify(text: String): String {
        val out = StringBuilder(text.length)
        write(parse(text), text, out, null, false, 0)
        return out.toString()
    }

    private fun write(n: JsonNode, src: String, out: StringBuilder, indent: String?, sort: Boolean, depth: Int) {
        if (!n.isContainer) {
            out.append(src, n.start, n.end)
            return
        }
        val isObject = n.type == JsonType.OBJECT
        out.append(if (isObject) '{' else '[')
        val children = if (sort && isObject) n.children.sortedBy { it.key } else n.children
        children.forEachIndexed { i, c ->
            if (i > 0) out.append(',')
            newline(out, indent, depth + 1)
            if (isObject) out.append(c.rawKey).append(if (indent == null) ":" else ": ")
            write(c, src, out, indent, sort, depth + 1)
        }
        if (children.isNotEmpty()) newline(out, indent, depth)
        out.append(if (isObject) '}' else ']')
    }

    private fun newline(out: StringBuilder, indent: String?, depth: Int) {
        if (indent == null) return
        out.append('\n')
        repeat(depth) { out.append(indent) }
    }

    /** Decodes a valid quoted JSON string. */
    fun unquote(raw: String): String {
        if (raw.indexOf('\\') < 0) return raw.substring(1, raw.length - 1)
        val out = StringBuilder(raw.length)
        var i = 1
        while (i < raw.length - 1) {
            val c = raw[i++]
            if (c != '\\') {
                out.append(c)
                continue
            }
            when (val e = raw[i++]) {
                'n' -> out.append('\n')
                't' -> out.append('\t')
                'r' -> out.append('\r')
                'b' -> out.append('\b')
                'f' -> out.append('\u000C')
                'u' -> {
                    out.append(raw.substring(i, i + 4).toInt(16).toChar())
                    i += 4
                }
                else -> out.append(e)
            }
        }
        return out.toString()
    }

    fun quote(value: String): String = buildString(value.length + 2) {
        append('"')
        for (c in value) when {
            c == '"' -> append("\\\"")
            c == '\\' -> append("\\\\")
            c == '\n' -> append("\\n")
            c == '\r' -> append("\\r")
            c == '\t' -> append("\\t")
            c < ' ' -> append("\\u").append(c.code.toString(16).padStart(4, '0'))
            else -> append(c)
        }
        append('"')
    }

    private val simpleKey = Regex("[A-Za-z_][A-Za-z0-9_]*")

    /** JSONPath of a child, given its parent's path. */
    fun childPath(parent: String, child: JsonNode, index: Int): String {
        val key = child.key ?: return "$parent[$index]"
        return if (simpleKey.matches(key)) "$parent.$key" else "$parent[${quote(key)}]"
    }

    private class Parser(private val s: String) {
        private var i = 0

        fun parseDocument(): JsonNode {
            skipSpace()
            if (i == s.length) fail("Document is empty")
            val node = value(null, 0)
            skipSpace()
            if (i < s.length) fail("Unexpected content after the end of the document")
            return node
        }

        private fun fail(message: String, at: Int = i): Nothing = throw JsonException(message, at)

        private fun skipSpace() {
            while (i < s.length && (s[i] == ' ' || s[i] == '\n' || s[i] == '\t' || s[i] == '\r')) i++
        }

        private fun value(key: String?, depth: Int): JsonNode {
            if (depth > MAX_DEPTH) fail("Nested too deeply")
            if (i == s.length) fail("Expected a value but the document ended")
            val start = i
            return when (val c = s[i]) {
                '{' -> container(key, depth, JsonType.OBJECT, '}')
                '[' -> container(key, depth, JsonType.ARRAY, ']')
                '"' -> { string(); leaf(JsonType.STRING, start, key) }
                't' -> { word("true"); leaf(JsonType.BOOLEAN, start, key) }
                'f' -> { word("false"); leaf(JsonType.BOOLEAN, start, key) }
                'n' -> { word("null"); leaf(JsonType.NULL, start, key) }
                '\'' -> fail("Strings must use double quotes")
                ',', ']', '}' -> fail("Expected a value before '$c'")
                else -> {
                    if (c != '-' && !digit(c)) fail("Unexpected character '$c'")
                    number()
                    leaf(JsonType.NUMBER, start, key)
                }
            }
        }

        private fun leaf(type: JsonType, start: Int, key: String?) = JsonNode(type, start, i, key, emptyList())

        private fun container(key: String?, depth: Int, type: JsonType, close: Char): JsonNode {
            val start = i++
            val children = ArrayList<JsonNode>()
            skipSpace()
            if (i < s.length && s[i] == close) {
                i++
                return JsonNode(type, start, i, key, children)
            }
            while (true) {
                skipSpace()
                var childKey: String? = null
                if (type == JsonType.OBJECT) {
                    if (i == s.length) fail("Missing '$close'")
                    if (s[i] != '"') fail("Expected a key in double quotes")
                    val k = i
                    string()
                    childKey = s.substring(k, i)
                    skipSpace()
                    if (i == s.length || s[i] != ':') fail("Expected ':' after the key")
                    i++
                    skipSpace()
                }
                children.add(value(childKey, depth + 1))
                skipSpace()
                if (i == s.length) fail("Missing '$close'")
                when (s[i]) {
                    ',' -> {
                        val comma = i++
                        skipSpace()
                        if (i < s.length && s[i] == close) fail("Trailing comma", comma)
                    }
                    close -> {
                        i++
                        return JsonNode(type, start, i, key, children)
                    }
                    else -> fail("Expected ',' or '$close'")
                }
            }
        }

        private fun word(w: String) {
            if (!s.startsWith(w, i)) fail("Unknown value")
            i += w.length
        }

        private fun string() {
            val start = i++
            while (true) {
                if (i >= s.length) fail("Unclosed string", start)
                val c = s[i]
                when {
                    c == '"' -> { i++; return }
                    c == '\n' -> fail("Unclosed string", start)
                    c < ' ' -> fail("Control characters must be escaped")
                    c == '\\' -> escape()
                    else -> i++
                }
            }
        }

        private fun escape() {
            val at = i++
            if (i >= s.length) fail("Unfinished escape", at)
            when (s[i++]) {
                '"', '\\', '/', 'b', 'f', 'n', 'r', 't' -> Unit
                'u' -> repeat(4) {
                    val ok = i < s.length && (digit(s[i]) || s[i] in 'a'..'f' || s[i] in 'A'..'F')
                    if (!ok) fail("\\u needs four hex digits", at)
                    i++
                }
                else -> fail("Invalid escape", at)
            }
        }

        private fun number() {
            if (s[i] == '-') i++
            if (i < s.length && s[i] == '0') {
                i++
                if (i < s.length && digit(s[i])) fail("Numbers can't start with 0")
            } else {
                digits()
            }
            if (i < s.length && s[i] == '.') { i++; digits() }
            if (i < s.length && (s[i] == 'e' || s[i] == 'E')) {
                i++
                if (i < s.length && (s[i] == '+' || s[i] == '-')) i++
                digits()
            }
        }

        private fun digits() {
            if (i == s.length || !digit(s[i])) fail("Expected a digit")
            while (i < s.length && digit(s[i])) i++
        }

        private fun digit(c: Char) = c in '0'..'9'
    }
}
