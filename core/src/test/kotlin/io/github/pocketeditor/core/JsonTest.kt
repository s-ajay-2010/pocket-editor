package io.github.pocketeditor.core

import org.junit.Assert.*
import org.junit.Test

class JsonTest {
    @Test fun `formats and keeps literals verbatim`() {
        val src = """{"b":12345678901234567890.10,"a":[1,{"x":"\u00e9"}],"e":{},"f":[]}"""
        val pretty = Json.format(src)
        assertEquals(
            "{\n  \"b\": 12345678901234567890.10,\n  \"a\": [\n    1,\n    {\n      \"x\": \"\\u00e9\"\n    }\n  ],\n  \"e\": {},\n  \"f\": []\n}\n",
            pretty,
        )
        assertEquals(src, Json.minify(pretty))
    }

    @Test fun `sorts keys and keeps duplicates`() {
        assertEquals("""{"a":{"c":1,"d":2},"b":1,"b":2}""", Json.minify(Json.format("""{"b":1,"a":{"d":2,"c":1},"b":2}""", sortKeys = true)))
    }

    private fun errorAt(src: String) = Json.validate(src)?.offset

    @Test fun `reports error positions`() {
        assertEquals(6, errorAt("""{"a":1,}"""))
        assertEquals(2, errorAt("[1 2]").let { it!! - 1 })
        assertEquals(1, errorAt("[\"abc"))
        assertEquals(1, errorAt("{a:1}"))
        assertEquals(1, errorAt("01"))
        assertEquals(0, errorAt(""))
        assertEquals(3, errorAt("1  2"))
        assertEquals(1, errorAt("[nul]"))
        for (bad in listOf("1.", "-", "1e", "\"\\x\"", "\"\\u12g4\"", "'a'", "[1,,2]", "{\"a\" 1}", "NaN", "[}")) assertNotNull(bad, errorAt(bad))
        for (ok in listOf("0", "-0.5e+10", "null", " [ ] ", "\"\\u12F4\\n\"")) assertNull(ok, errorAt(ok))
    }

    @Test fun `survives extreme nesting`() {
        assertEquals("Nested too deeply", Json.validate("[".repeat(100_000))?.reason)
        assertNull(Json.validate("[".repeat(400) + "]".repeat(400)))
    }

    @Test fun `quote round trips`() {
        val s = "a\"b\\c\n\t\u0001é😀"
        assertEquals(s, Json.unquote(Json.quote(s)))
        assertNull(Json.validate(Json.quote(s)))
    }

    @Test fun `node offsets and paths`() {
        val src = """{"a b": [10, true]}"""
        val arr = Json.parse(src).children[0]
        val ten = arr.children[0]
        assertEquals("10", src.substring(ten.start, ten.end))
        val p = Json.childPath("$", arr, 0)
        assertEquals("$[\"a b\"][1]", Json.childPath(p, arr.children[1], 1))
    }
}
