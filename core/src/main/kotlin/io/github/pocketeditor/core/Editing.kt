package io.github.pocketeditor.core

import java.util.regex.Matcher
import java.util.regex.Pattern

/** Replace [before] at [start] with [after]. */
data class Edit(val start: Int, val before: String, val after: String) {
    fun inverse() = Edit(start, after, before)
}

class UndoStack(private val maxChars: Int = 8_000_000) {
    private val undo = ArrayDeque<Edit>()
    private val redo = ArrayDeque<Edit>()
    private var chars = 0
    private var lastTime = 0L

    val canUndo get() = undo.isNotEmpty()
    val canRedo get() = redo.isNotEmpty()

    fun clear() {
        undo.clear()
        redo.clear()
        chars = 0
        lastTime = 0
    }

    /** Keyboards rewrite the whole word per keystroke, so edits are first cut down to what changed. */
    fun record(start: Int, before: String, after: String, time: Long) {
        val prefix = before.commonPrefixWith(after).length
        val suffix = before.substring(prefix).commonSuffixWith(after.substring(prefix)).length
        val e = Edit(
            start + prefix,
            before.substring(prefix, before.length - suffix),
            after.substring(prefix, after.length - suffix),
        )
        if (e.before == e.after) return
        redo.clear()
        val last = undo.lastOrNull()
        val merged = if (last != null && time - lastTime < 1000) merge(last, e) else null
        if (merged != null) {
            undo.removeLast()
            chars -= last!!.size
        }
        val added = merged ?: e
        undo.addLast(added)
        chars += added.size
        lastTime = time
        while (chars > maxChars && undo.size > 1) chars -= undo.removeFirst().size
    }

    private fun merge(a: Edit, b: Edit): Edit? = when {
        // typing on
        b.before.isEmpty() && b.after.length <= 2 && '\n' !in b.after && a.after.isNotEmpty() &&
            '\n' !in a.after && b.start == a.start + a.after.length -> a.copy(after = a.after + b.after)
        // backspacing on
        b.after.isEmpty() && b.before.length <= 2 && a.after.isEmpty() &&
            b.start + b.before.length == a.start -> Edit(b.start, b.before + a.before, "")
        else -> null
    }

    /** The edit to apply to the text, or null. */
    fun undo(): Edit? {
        val e = undo.removeLastOrNull() ?: return null
        chars -= e.size
        redo.addLast(e)
        lastTime = 0
        return e.inverse()
    }

    fun redo(): Edit? {
        val e = redo.removeLastOrNull() ?: return null
        undo.addLast(e)
        chars += e.size
        lastTime = 0
        return e
    }

    private val Edit.size get() = before.length + after.length
}

/** Offsets of line starts, for line numbers and column lookups. */
class LineIndex(text: CharSequence) {
    private var starts = IntArray(64)
    var count = 1
        private set
    private val length = text.length

    init {
        for (i in text.indices) if (text[i] == '\n') {
            if (count == starts.size) starts = starts.copyOf(count * 2)
            starts[count++] = i + 1
        }
    }

    /** Zero-based line holding [offset]. */
    fun lineOf(offset: Int): Int {
        val i = starts.binarySearch(offset, 0, count)
        return if (i >= 0) i else -i - 2
    }

    fun startOf(line: Int) = starts[line.coerceIn(0, count - 1)]
    fun isStart(offset: Int) = starts.binarySearch(offset, 0, count) >= 0
    fun columnOf(offset: Int) = offset.coerceAtMost(length) - startOf(lineOf(offset))
}

object AutoIndent {
    /** Whitespace to insert at [pos], just after a newline was typed there. */
    fun after(text: CharSequence, pos: Int, unit: String): String {
        val lineEnd = pos - 1
        var start = lineEnd
        while (start > 0 && text[start - 1] != '\n') start--
        var i = start
        while (i < lineEnd && (text[i] == ' ' || text[i] == '\t')) i++
        val base = text.subSequence(start, i).toString()
        var last = lineEnd - 1
        while (last >= i && text[last] == ' ') last--
        return if (last >= i && text[last] in "{[(") base + unit else base
    }
}

/** Throws [java.util.regex.PatternSyntaxException] on a bad regular expression. */
class Search(query: String, private val regex: Boolean, matchCase: Boolean) {
    private val pattern: Pattern = Pattern.compile(
        query,
        Pattern.MULTILINE or (if (regex) 0 else Pattern.LITERAL) or
            (if (matchCase) 0 else Pattern.CASE_INSENSITIVE or Pattern.UNICODE_CASE),
    )

    fun findAll(text: CharSequence, limit: Int = 10_000): List<IntRange> {
        val out = ArrayList<IntRange>()
        val m = pattern.matcher(text)
        while (out.size < limit && m.find()) if (m.end() > m.start()) out.add(m.start() until m.end())
        return out
    }

    /** With a regex, [replacement] may use `$1`; throws if it names a group that isn't there. */
    fun replaceAll(text: String, replacement: String): String =
        pattern.matcher(text).replaceAll(prepare(replacement))

    /** The replacement for the match at exactly [range], or null if it no longer matches. */
    fun replacementAt(text: String, range: IntRange, replacement: String): String? {
        val m = pattern.matcher(text)
        if (!m.find(range.first) || m.start() != range.first) return null
        val out = StringBuffer()
        m.appendReplacement(out, prepare(replacement))
        return out.substring(m.start())
    }

    private fun prepare(r: String) = if (regex) r else Matcher.quoteReplacement(r)
}
