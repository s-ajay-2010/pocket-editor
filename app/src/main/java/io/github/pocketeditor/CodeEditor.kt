package io.github.pocketeditor

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.text.Editable
import android.text.Spanned
import android.text.TextWatcher
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.MotionEvent
import android.widget.OverScroller
import androidx.appcompat.widget.AppCompatEditText
import io.github.pocketeditor.core.AutoIndent
import io.github.pocketeditor.core.Edit
import io.github.pocketeditor.core.LineIndex
import io.github.pocketeditor.core.TokenType
import io.github.pocketeditor.core.Tokens
import io.github.pocketeditor.core.UndoStack

/** An EditText with line numbers, undo, flinging and windowed syntax colours. */
class CodeEditor(context: Context, attrs: AttributeSet?) : AppCompatEditText(context, attrs) {
    private class SyntaxSpan(color: Int) : ForegroundColorSpan(color)

    // The superclass constructor calls overrides before these exist, hence the null checks on [lines].
    private var lines: LineIndex? = LineIndex("")
    private val undoStack = UndoStack()
    private var tokens = Tokens()
    private var replaying = false
    private var matchSpan: BackgroundColorSpan? = null
    private val dp = resources.displayMetrics.density
    private var gutter = 0f
    private var wrap = true

    var indentUnit = "  "
    var onEdited: () -> Unit = {}
    var onCursorMoved: () -> Unit = {}

    private val colors = TokenType.entries.map {
        context.getColor(
            when (it) {
                TokenType.KEY -> R.color.syntax_key
                TokenType.STRING -> R.color.syntax_string
                TokenType.NUMBER -> R.color.syntax_number
                TokenType.KEYWORD -> R.color.syntax_keyword
                TokenType.COMMENT -> R.color.syntax_comment
                TokenType.HEADING -> R.color.syntax_heading
            }
        )
    }
    private val numberPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.getColor(R.color.ink_muted)
        textAlign = Paint.Align.RIGHT
        typeface = Typeface.MONOSPACE
    }

    private val fling = OverScroller(context)
    private val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
            if (hasSelection()) return false
            fling.fling(
                scrollX, scrollY, if (wrap) 0 else -vx.toInt(), -vy.toInt(),
                0, maxScrollX(), 0, maxScrollY(),
            )
            postInvalidateOnAnimation()
            return false
        }
    })

    init {
        typeface = Typeface.MONOSPACE
        // Files can exceed what saved instance state may hold; the activity keeps a draft instead.
        isSaveEnabled = false
        addTextChangedListener(Watcher())
        setFontSize(14f)
    }

    private inner class Watcher : TextWatcher {
        private var before = ""
        private var newlineAt = -1

        override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) {
            before = if (replaying) "" else s.subSequence(start, start + count).toString()
        }

        override fun onTextChanged(s: CharSequence, start: Int, removed: Int, count: Int) {
            newlineAt = -1
            if (replaying) return
            val after = s.subSequence(start, start + count).toString()
            undoStack.record(start, before, after, System.currentTimeMillis())
            if (removed == 0 && after == "\n") newlineAt = start + 1
            before = ""
        }

        override fun afterTextChanged(s: Editable) {
            lines = LineIndex(s)
            updateGutter()
            val at = newlineAt
            newlineAt = -1
            if (at in 1..s.length) {
                val indent = AutoIndent.after(s, at, indentUnit)
                if (indent.isNotEmpty()) {
                    s.insert(at, indent) // re-enters this watcher, which reports the edit
                    return
                }
            }
            onEdited()
        }
    }

    val canUndo get() = undoStack.canUndo
    val canRedo get() = undoStack.canRedo
    val lineIndex get() = lines ?: LineIndex("")

    fun undo() = undoStack.undo()?.let(::replay)
    fun redo() = undoStack.redo()?.let(::replay)

    private fun replay(e: Edit) {
        val t = text ?: return
        clearComposingText()
        replaying = true
        t.replace(e.start, e.start + e.before.length, e.after)
        replaying = false
        goTo(e.start + e.after.length)
    }

    /** Loads a document, forgetting history. */
    fun load(content: String, cursor: Int = 0) {
        fling.abortAnimation()
        setTokens(Tokens())
        matchSpan = null
        replaying = true
        setText(content)
        replaying = false
        undoStack.clear()
        val at = cursor.coerceIn(0, content.length)
        setSelection(at)
        if (at == 0) scrollTo(0, 0)
    }

    /** Swaps the whole text as a single undoable edit. */
    fun replaceAllText(content: String) {
        val cursor = selectionStart
        text?.let { it.replace(0, it.length, content) }
        setSelection(cursor.coerceIn(0, length()))
    }

    fun insert(s: String) {
        val a = minOf(selectionStart, selectionEnd).coerceAtLeast(0)
        val b = maxOf(selectionStart, selectionEnd).coerceAtLeast(0)
        text?.replace(a, b, s)
    }

    fun goTo(offset: Int) {
        val at = offset.coerceIn(0, length())
        setSelection(at)
        reveal(at)
    }

    private fun reveal(offset: Int) {
        fling.abortAnimation()
        post { if (offset <= length()) bringPointIntoView(offset) }
    }

    fun showMatch(range: IntRange?) {
        val t = text ?: return
        matchSpan?.let(t::removeSpan)
        matchSpan = null
        if (range == null || range.last >= t.length) return
        matchSpan = BackgroundColorSpan(context.getColor(R.color.match)).also {
            t.setSpan(it, range.first, range.last + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        setSelection(range.first, range.last + 1)
        reveal(range.first)
    }

    fun setWrap(on: Boolean) {
        wrap = on
        setHorizontallyScrolling(!on)
        if (on) scrollTo(0, scrollY)
    }

    fun setFontSize(sp: Float) {
        textSize = sp
        numberPaint.textSize = textSize * 0.85f
        gutter = 0f
        updateGutter()
    }

    private fun updateGutter() {
        val digits = maxOf(2, lineIndex.count.toString().length)
        val width = numberPaint.measureText("0".repeat(digits)) + 12 * dp
        if (width == gutter) return
        gutter = width
        val pad = (8 * dp).toInt()
        setPadding((width + 10 * dp).toInt(), pad, pad, pad)
    }

    fun setTokens(t: Tokens) {
        tokens = t
        colourVisible()
    }

    /** Only text near the viewport carries spans: thousands of them make an EditText crawl. */
    private fun colourVisible() {
        val t = text ?: return
        val l = layout
        t.getSpans(0, t.length, SyntaxSpan::class.java).forEach(t::removeSpan)
        if (l == null || tokens.size == 0) return
        val from = l.getLineStart(l.getLineForVertical(scrollY - height / 2))
        val to = l.getLineEnd(l.getLineForVertical(scrollY + height + height / 2))
        var i = tokens.firstEndingAfter(from)
        val stop = minOf(tokens.size, i + MAX_SPANS)
        while (i < stop && tokens.start(i) < to) {
            if (tokens.end(i) > t.length) break
            t.setSpan(
                SyntaxSpan(colors[tokens.type(i).ordinal]),
                tokens.start(i), tokens.end(i), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
            )
            i++
        }
        colouredAt = scrollY
    }

    private var colouredAt = 0
    private var edited = false

    /** Until new tokens arrive after an edit, the old offsets must not be painted. */
    fun invalidateTokens() {
        edited = true
    }

    fun applyTokens(t: Tokens) {
        edited = false
        setTokens(t)
    }

    override fun onScrollChanged(l: Int, t: Int, oldl: Int, oldt: Int) {
        super.onScrollChanged(l, t, oldl, oldt)
        if (lines != null && !edited && kotlin.math.abs(t - colouredAt) > height / 3) colourVisible()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        post { if (!edited) colourVisible() }
    }

    override fun onSelectionChanged(selStart: Int, selEnd: Int) {
        super.onSelectionChanged(selStart, selEnd)
        @Suppress("SENSELESS_COMPARISON")
        if (lines != null && onCursorMoved != null) onCursorMoved()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val l = layout ?: return
        val index = lines ?: return
        val top = totalPaddingTop
        val x = scrollX + gutter
        val last = l.getLineForVertical(scrollY + height - top)
        for (row in l.getLineForVertical(scrollY - top)..last) {
            val start = l.getLineStart(row)
            if (!index.isStart(start)) continue // continuation of a wrapped line
            canvas.drawText(
                (index.lineOf(start) + 1).toString(), x, (top + l.getLineBaseline(row)).toFloat(), numberPaint,
            )
        }
    }

    private fun maxScrollY(): Int {
        val l = layout ?: return 0
        return maxOf(0, l.height + totalPaddingTop + totalPaddingBottom - height)
    }

    private fun maxScrollX(): Int {
        val l = layout ?: return 0
        if (wrap) return 0
        val last = l.getLineForVertical(scrollY + height)
        val widest = (l.getLineForVertical(scrollY)..last).maxOf { l.getLineRight(it) }
        return maxOf(scrollX, (widest + totalPaddingLeft + totalPaddingRight - width).toInt(), 0)
    }

    @Suppress("ClickableViewAccessibility") // clicks are still handled by EditText
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) fling.abortAnimation()
        val handled = super.onTouchEvent(event)
        gestures.onTouchEvent(event)
        return handled
    }

    override fun computeScroll() {
        super.computeScroll()
        @Suppress("SENSELESS_COMPARISON")
        if (fling != null && fling.computeScrollOffset()) {
            scrollTo(fling.currX, fling.currY)
            postInvalidateOnAnimation()
        }
    }

    private companion object {
        const val MAX_SPANS = 3000
    }
}
