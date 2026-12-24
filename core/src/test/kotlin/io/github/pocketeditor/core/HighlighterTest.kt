package io.github.pocketeditor.core

import org.junit.Assert.*
import org.junit.Test

class HighlighterTest {
    private fun tokens(s: String, l: Language) = Highlighter.tokenize(s, l).let { t ->
        (0 until t.size).map { s.substring(t.start(it), t.end(it)) to t.type(it) }
    }

    @Test fun json() = assertEquals(
        listOf("\"a\"" to TokenType.KEY, "-1.5e+3" to TokenType.NUMBER, "\"b\"" to TokenType.STRING, "true" to TokenType.KEYWORD),
        tokens("""{"a" : [-1.5e+3, "b", true]}""", Language.JSON),
    )

    @Test fun yaml() = assertEquals(
        listOf("url" to TokenType.KEY, "# c" to TokenType.COMMENT, "n" to TokenType.KEY, "3" to TokenType.NUMBER),
        tokens("- url: http://x # c\n  n: 3", Language.YAML),
    )

    @Test fun xml() = assertEquals(
        listOf("<a" to TokenType.KEYWORD, "b" to TokenType.KEY, "\"c>\"" to TokenType.STRING, ">" to TokenType.KEYWORD, "</a" to TokenType.KEYWORD, ">" to TokenType.KEYWORD),
        tokens("<a b=\"c>\">t</a>", Language.XML),
    )

    @Test fun kotlin() = assertEquals(
        listOf("val" to TokenType.KEYWORD, "\"\"\"a\n\"b\"\"\"" to TokenType.STRING, "// c" to TokenType.COMMENT),
        tokens("val x = \"\"\"a\n\"b\"\"\" // c", Language.KOTLIN),
    )

    /** Every scanner must terminate and give ordered, in-bounds tokens on junk input. */
    @Test fun fuzz() {
        val r = java.util.Random(3)
        val alphabet = "\"'`\\\n #-*/<>![]{}():=;a1e.~,&"
        repeat(3000) {
            val s = String(CharArray(r.nextInt(40)) { alphabet[r.nextInt(alphabet.length)] })
            for (l in Language.entries) {
                val t = Highlighter.tokenize(s, l)
                var prev = 0
                for (i in 0 until t.size) {
                    assertTrue("$l: $s", t.start(i) >= prev && t.end(i) > t.start(i) && t.end(i) <= s.length)
                    prev = t.end(i)
                }
            }
        }
    }

    @Test fun detect() {
        assertEquals(Language.YAML, Language.detect("a.YML", ""))
        assertEquals(Language.JSON, Language.detect("noext", " {}"))
        assertEquals(Language.PLAIN, Language.detect("noext", "[todo] x"))
    }
}
