package io.github.pocketeditor

import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.TextUtils
import android.text.style.ForegroundColorSpan
import android.util.TypedValue
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import io.github.pocketeditor.core.Json
import io.github.pocketeditor.core.JsonNode
import io.github.pocketeditor.core.JsonType

class JsonTreeAdapter(
    private val onValueTapped: (JsonNode) -> Unit,
    private val onLongPress: (node: JsonNode, path: String) -> Unit,
) : RecyclerView.Adapter<JsonTreeAdapter.Holder>() {
    class Holder(val view: TextView) : RecyclerView.ViewHolder(view)
    private class Row(val node: JsonNode, val path: String, val label: String, val depth: Int)

    private var source = ""
    private var root: JsonNode? = null
    private var rows = emptyList<Row>()
    private val expanded = HashSet<String>()

    /** Expansion is remembered by path, so it survives edits to the document. */
    fun show(text: String, node: JsonNode) {
        source = text
        root = node
        if (expanded.isEmpty()) {
            expanded.add("$")
            node.children.take(20).forEachIndexed { i, c ->
                if (c.children.size <= 20) expanded.add(Json.childPath("$", c, i))
            }
        }
        rebuild()
    }

    fun reset() {
        expanded.clear()
        root = null
        source = ""
        rebuild()
    }

    @Suppress("NotifyDataSetChanged")
    private fun rebuild() {
        rows = buildList { root?.let { add(it, "$", null, 0) } }
        notifyDataSetChanged()
    }

    private fun MutableList<Row>.add(n: JsonNode, path: String, index: Int?, depth: Int) {
        add(Row(n, path, n.key ?: index?.toString() ?: "", depth))
        if (n.isContainer && path in expanded) {
            n.children.forEachIndexed { i, c -> add(c, Json.childPath(path, c, i), i, depth + 1) }
        }
    }

    override fun getItemCount() = rows.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val c = parent.context
        val background = TypedValue().also { c.theme.resolveAttribute(android.R.attr.selectableItemBackground, it, true) }
        val view = TextView(c).apply {
            layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            typeface = Typeface.MONOSPACE
            textSize = 14f
            maxLines = 3
            ellipsize = TextUtils.TruncateAt.END
            minHeight = dp(44)
            gravity = android.view.Gravity.CENTER_VERTICAL
            setTextColor(c.getColor(R.color.ink))
            setBackgroundResource(background.resourceId)
        }
        return Holder(view).also { h ->
            view.setOnClickListener {
                val row = rows.getOrNull(h.bindingAdapterPosition) ?: return@setOnClickListener
                if (row.node.isContainer) {
                    if (!expanded.remove(row.path)) expanded.add(row.path)
                    rebuild()
                } else {
                    onValueTapped(row.node)
                }
            }
            view.setOnLongClickListener {
                rows.getOrNull(h.bindingAdapterPosition)?.let { onLongPress(it.node, it.path) }
                true
            }
        }
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val row = rows[position]
        val n = row.node
        val v = holder.view
        // Deep documents would otherwise indent their values off the screen.
        v.setPadding(v.dp(16 + 16 * minOf(row.depth, 10)), v.dp(6), v.dp(16), v.dp(6))
        val open = row.path in expanded
        v.text = SpannableStringBuilder().apply {
            append(if (!n.isContainer) "  " else if (open) "▾ " else "▸ ")
            val label = if (row.depth == 0) v.context.getString(R.string.root) else row.label
            coloured(v, label, if (n.rawKey != null) R.color.syntax_key else R.color.ink_muted)
            append("  ")
            if (n.isContainer) {
                val count = v.resources.getQuantityString(R.plurals.items, n.children.size, n.children.size)
                coloured(v, (if (n.type == JsonType.OBJECT) "{ } " else "[ ] ") + count, R.color.ink_muted)
            } else {
                val color = when (n.type) {
                    JsonType.STRING -> R.color.syntax_string
                    JsonType.NUMBER -> R.color.syntax_number
                    else -> R.color.syntax_keyword
                }
                coloured(v, source.substring(n.start, minOf(n.end, n.start + 300)), color)
            }
        }
    }

    private fun SpannableStringBuilder.coloured(v: TextView, s: String, color: Int) {
        val from = length
        append(s)
        setSpan(ForegroundColorSpan(v.context.getColor(color)), from, length, 0)
    }

    private fun TextView.dp(n: Int) = (n * resources.displayMetrics.density).toInt()
}
