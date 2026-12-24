package io.github.pocketeditor.core

import org.junit.Assert.*
import org.junit.Test

class EditingTest {
    private fun String.apply(e: Edit): String {
        assertEquals(e.before, substring(e.start, e.start + e.before.length))
        return replaceRange(e.start, e.start + e.before.length, e.after)
    }

    @Test fun `keyboard word rewrites merge into one undo`() {
        val u = UndoStack()
        u.record(0, "", "h", 10)
        u.record(0, "h", "he", 20)
        u.record(0, "he", "hey", 30)
        assertEquals("", "hey".apply(u.undo()!!))
        assertFalse(u.canUndo)
        assertEquals("hey", "".apply(u.redo()!!))
    }

    @Test fun `random edits undo and redo exactly`() {
        val r = java.util.Random(7)
        val u = UndoStack()
        var text = "start"
        repeat(500) {
            val s = r.nextInt(text.length + 1)
            val n = r.nextInt(minOf(4, text.length - s + 1))
            val ins = "ab\n".repeat(2).take(r.nextInt(4))
            u.record(s, text.substring(s, s + n), ins, it * 300L)
            text = text.replaceRange(s, s + n, ins)
        }
        val final = text
        while (u.canUndo) text = text.apply(u.undo()!!)
        assertEquals("start", text)
        while (u.canRedo) text = text.apply(u.redo()!!)
        assertEquals(final, text)
    }

    @Test fun `line index`() {
        val l = LineIndex("ab\n\ncd")
        assertEquals(3, l.count)
        assertEquals(listOf(0, 0, 0, 1, 2, 2, 2), (0..6).map(l::lineOf))
        assertEquals(2, l.columnOf(6))
        assertTrue(l.isStart(4))
        assertFalse(l.isStart(5))
    }

    @Test fun `auto indent`() {
        assertEquals("    ", AutoIndent.after("  {\n", 4, "  "))
        assertEquals("  ", AutoIndent.after("x\n  a\n", 6, "  "))
        assertEquals("", AutoIndent.after("\n", 1, "  "))
    }

    @Test fun `search and replace`() {
        val plain = Search("a.b", regex = false, matchCase = false)
        assertEquals(listOf(4..6), plain.findAll("axb A.B"))
        assertEquals("axb $1", plain.replaceAll("axb A.B", "$1"))
        val rx = Search("(\\w)=(\\w)", regex = true, matchCase = true)
        assertEquals("2=1 b=a", rx.replaceAll("1=2 a=b", "$2=$1"))
        assertEquals("b=a", rx.replacementAt("1=2 a=b", 4..6, "$2=$1"))
        assertTrue(Search("x*", regex = true, matchCase = true).findAll("abc").isEmpty())
    }

    @Test fun `file formats round trip`() {
        val e = "é\r\nb\r\n"
        for (bytes in listOf(
            e.toByteArray(), e.toByteArray(Charsets.ISO_8859_1),
            byteArrayOf(-1, -2) + e.toByteArray(Charsets.UTF_16LE),
            byteArrayOf(-17, -69, -65) + e.toByteArray(), "a\nb".toByteArray(), ByteArray(0),
        )) {
            val d = TextFile.decode(bytes)
            assertFalse('\r' in d.text)
            assertArrayEquals(bytes, TextFile.encode(d.text, d.format).bytes)
        }
        val latin = TextFile.decode(byteArrayOf(-23))
        val saved = TextFile.encode(latin.text + "😀", latin.format)
        assertEquals(Charsets.UTF_8, saved.format.charset)
        assertEquals("é😀", String(saved.bytes))
        assertThrows(BinaryFileException::class.java) { TextFile.decode(byteArrayOf(1, 0, 2)) }
    }
}
