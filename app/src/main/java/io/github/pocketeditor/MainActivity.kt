package io.github.pocketeditor

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.view.MenuItem
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.edit
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import io.github.pocketeditor.core.BinaryFileException
import io.github.pocketeditor.core.Highlighter
import io.github.pocketeditor.core.Json
import io.github.pocketeditor.core.JsonException
import io.github.pocketeditor.core.JsonNode
import io.github.pocketeditor.core.Language
import io.github.pocketeditor.core.Search
import io.github.pocketeditor.core.TextFile
import io.github.pocketeditor.core.Tokens
import io.github.pocketeditor.databinding.ActivityMainBinding
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.regex.PatternSyntaxException

class MainActivity : AppCompatActivity() {
    private lateinit var ui: ActivityMainBinding
    private lateinit var storage: Storage
    private val editor get() = ui.editor

    private var document = Document()
    private var language = Language.PLAIN
    /** Set when the user picked the language, which stops it being guessed again. */
    private var languageChosen = false
    private var dirty = false
    /** Counts edits, so that work finishing in the background can tell whether it is stale. */
    private var revision = 0
    private var draftRevision = -1
    private val fileWork = Mutex()
    private var loading = false

    private var analysis: Job? = null
    private var jsonError: JsonException? = null
    private var matches = emptyList<IntRange>()
    private var currentMatch = -1
    private var searchJob: Job? = null
    private var afterSave: (() -> Unit)? = null

    private val tree = JsonTreeAdapter(::editValue, ::showNodeActions)

    private val openLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(::openFile)
    }
    // A generic type stops the file picker from appending an extension of its own.
    private val createLauncher =
        registerForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
            if (uri != null) saveTo(uri) else afterSave = null
        }

    private val closePanels = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            if (ui.tree.isVisible) showText() else closeFind()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        storage = Storage(this)
        ui = ActivityMainBinding.inflate(layoutInflater)
        setContentView(ui.root)
        ViewCompat.setOnApplyWindowInsetsListener(ui.root) { v, insets ->
            val i = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime() or
                    WindowInsetsCompat.Type.displayCutout()
            )
            v.updatePadding(i.left, i.top, i.right, i.bottom)
            WindowInsetsCompat.CONSUMED
        }
        onBackPressedDispatcher.addCallback(this, closePanels)

        ui.tree.layoutManager = LinearLayoutManager(this)
        ui.tree.adapter = tree
        setUpMenu()
        setUpKeys()
        setUpFind()
        applySettings()

        editor.onEdited = ::onEdited
        editor.onCursorMoved = ::showPosition
        ui.status.setOnClickListener {
            jsonError?.let { e ->
                showText()
                editor.requestFocus()
                editor.goTo(e.offset)
            }
        }

        // Dirty text comes from the draft; clean files are read again in case they changed on disk.
        val incoming = if (savedInstanceState == null) incomingUri(intent) else null
        val draft = storage.loadDraft()
        if (draft != null) {
            show(draft.document, draft.text, draft.cursor, draft.dirty, draft.language)
            draftRevision = revision
        } else {
            show(Document(), "")
        }
        when {
            incoming != null -> confirmDiscard { openFile(incoming) }
            draft != null && !draft.dirty && draft.document.uri != null ->
                openFile(draft.document.uri, draft.cursor, draft.language, quiet = true)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        incomingUri(intent)?.let { uri -> confirmDiscard { openFile(uri) } }
    }

    private fun incomingUri(intent: Intent): Uri? {
        val fromHistory = intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0
        val opens = intent.action == Intent.ACTION_VIEW || intent.action == Intent.ACTION_EDIT
        return if (opens && !fromHistory) intent.data else null
    }

    override fun onStop() {
        super.onStop()
        if (loading) return
        try {
            if (draftRevision != revision || !dirty) {
                storage.saveDraft(
                    Storage.Draft(
                        document, editor.text.toString(), dirty, editor.selectionStart.coerceAtLeast(0),
                        language.name.takeIf { languageChosen },
                    )
                )
                draftRevision = revision
            }
        } catch (_: IOException) {
            // Out of space: there is nothing useful to do while leaving the screen.
        }
    }

    // region Documents

    private fun show(doc: Document, text: String, cursor: Int = 0, dirty: Boolean = false, chosen: String? = null) {
        document = doc
        loading = true
        editor.load(text, cursor)
        loading = false
        this.dirty = dirty
        revision++
        val picked = Language.entries.firstOrNull { it.name == chosen }
        languageChosen = picked != null
        language = picked ?: Language.detect(doc.name.orEmpty(), text)
        tree.reset()
        showText()
        refreshTitle()
        showPosition()
        analyse(0)
        if (ui.findBar.isVisible) search(jump = false)
    }

    private fun openFile(uri: Uri, cursor: Int = 0, chosen: String? = null, quiet: Boolean = false) {
        val before = revision
        work {
            try {
                val (name, decoded) = withContext(Dispatchers.IO) {
                    storage.nameOf(uri) to TextFile.decode(storage.read(uri))
                }
                // A quiet reload must never overwrite something typed meanwhile.
                if (quiet && revision != before) return@work
                show(Document(uri, name, decoded.format), decoded.text, cursor, chosen = chosen)
                withContext(Dispatchers.IO) { storage.remember(uri, name) }
            } catch (_: BinaryFileException) {
                if (!quiet) message(getString(R.string.open_binary))
            } catch (_: FileTooLargeException) {
                if (!quiet) message(getString(R.string.too_large, Storage.MAX_MB))
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) { // providers throw all kinds of runtime exceptions
                // Without the file, keep the draft's text and let Save as rescue it.
                if (quiet) setDirty(true)
                message(getString(R.string.open_failed))
            }
        }
    }

    private fun save(then: (() -> Unit)? = null) {
        afterSave = then
        document.uri?.let(::saveTo) ?: saveAs()
    }

    private fun saveAs() {
        val name = document.name ?: getString(R.string.untitled) + if (language == Language.JSON) ".json" else ".txt"
        try {
            createLauncher.launch(name)
        } catch (_: ActivityNotFoundException) {
            message(getString(R.string.save_failed))
        }
    }

    private fun saveTo(uri: Uri) {
        val text = editor.text.toString()
        val saving = revision
        val format = document.format
        val then = afterSave
        afterSave = null
        work {
            try {
                val (name, encoded) = withContext(Dispatchers.IO) {
                    val encoded = TextFile.encode(text, format)
                    storage.write(uri, encoded.bytes)
                    storage.nameOf(uri) to encoded
                }
                document = Document(uri, name, encoded.format)
                if (revision == saving) dirty = false
                draftRevision = -1
                if (!languageChosen) language = Language.detect(name, text)
                refreshTitle()
                analyse(0)
                withContext(Dispatchers.IO) { storage.remember(uri, name) }
                message(getString(if (encoded.format.charset == format.charset) R.string.saved else R.string.saved_as_utf8))
                // Anything typed during the save would be lost by moving on.
                if (revision == saving) then?.invoke()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                message(getString(R.string.save_failed))
            }
        }
    }

    /** Runs file operations one after another, with a progress bar. */
    private fun work(block: suspend () -> Unit) {
        lifecycleScope.launch {
            fileWork.withLock {
                ui.progress.isVisible = true
                try {
                    block()
                } finally {
                    ui.progress.isVisible = false
                }
            }
        }
    }

    private fun confirmDiscard(then: () -> Unit) {
        if (!dirty) return then()
        MaterialAlertDialogBuilder(this)
            .setTitle(getString(R.string.unsaved_title, displayName()))
            .setPositiveButton(R.string.save) { _, _ -> save(then) }
            .setNegativeButton(R.string.discard) { _, _ -> then() }
            .setNeutralButton(R.string.cancel, null)
            .show()
    }

    private fun showRecent() {
        val recent = storage.recent()
        if (recent.isEmpty()) return message(getString(R.string.no_recent))
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.recent)
            .setItems(recent.map { it.second }.toTypedArray()) { _, i -> confirmDiscard { openFile(recent[i].first) } }
            .show()
    }

    // endregion
    // region Editing

    private fun onEdited() {
        if (loading) return
        revision++
        editor.invalidateTokens()
        setDirty(true)
        analyse(200)
        if (ui.findBar.isVisible) search(jump = false)
    }

    private fun setDirty(value: Boolean) {
        dirty = value
        refreshTitle()
    }

    private class Analysis(val language: Language, val tokens: Tokens, val error: JsonException?)

    /** Recolours and revalidates off the main thread once typing pauses. */
    private fun analyse(wait: Long) {
        analysis?.cancel()
        analysis = lifecycleScope.launch {
            delay(wait)
            val text = editor.text.toString()
            val at = revision
            // JSON pasted into a new document is recognised, and stays JSON while it is edited.
            val guess = language == Language.PLAIN && document.uri == null && !languageChosen
            val current = language
            val result = withContext(Dispatchers.Default) {
                val lang = if (guess) Language.detect("", text) else current
                Analysis(lang, Highlighter.tokenize(text, lang), if (lang == Language.JSON) Json.validate(text) else null)
            }
            if (at != revision) return@launch
            if (language != result.language) {
                language = result.language
                refreshTitle()
            }
            editor.applyTokens(result.tokens)
            jsonError = result.error.takeIf { text.isNotBlank() }
            showStatus(language == Language.JSON && text.isNotBlank())
        }
    }

    private fun showStatus(checked: Boolean) {
        val error = jsonError
        ui.status.setTextColor(getColor(if (error != null) R.color.error else R.color.ink_muted))
        ui.status.text = when {
            error != null -> getString(R.string.json_error, editor.lineIndex.lineOf(error.offset) + 1, error.reason)
            checked -> getString(R.string.json_valid)
            else -> language.label
        }
    }

    private fun showPosition() {
        val at = editor.selectionEnd.coerceAtLeast(0)
        val lines = editor.lineIndex
        ui.position.text = getString(R.string.position, lines.lineOf(at) + 1, lines.columnOf(at) + 1)
    }

    private fun displayName() = document.name ?: getString(R.string.untitled)

    private fun refreshTitle() {
        ui.toolbar.title = (if (dirty) "• " else "") + displayName()
        ui.toolbar.subtitle = "${language.label} · ${document.format.label}"
        setEnabled(R.id.undo, editor.canUndo && !ui.tree.isVisible)
        setEnabled(R.id.redo, editor.canRedo && !ui.tree.isVisible)
    }

    private fun setEnabled(id: Int, on: Boolean) {
        ui.toolbar.menu.findItem(id).apply {
            isEnabled = on
            icon?.mutate()?.alpha = if (on) 255 else 90
        }
    }

    // endregion
    // region Menu and settings

    private fun setUpMenu() {
        ui.toolbar.setOnMenuItemClickListener(::onMenu)
    }

    private fun onMenu(item: MenuItem): Boolean {
        when (item.itemId) {
            R.id.undo -> editor.undo()
            R.id.redo -> editor.redo()
            R.id.save -> save()
            R.id.save_as -> { afterSave = null; saveAs() }
            R.id.new_file -> confirmDiscard { show(Document(), "") }
            R.id.open -> confirmDiscard {
                try {
                    openLauncher.launch(arrayOf("*/*"))
                } catch (_: ActivityNotFoundException) {
                    message(getString(R.string.open_failed))
                }
            }
            R.id.recent -> showRecent()
            R.id.find -> openFind()
            R.id.go_to_line -> askLine()
            R.id.json_tree -> if (ui.tree.isVisible) showText() else showTree()
            R.id.json_format -> transform { Json.format(it, editor.indentUnit) }
            R.id.json_sort -> transform { Json.format(it, editor.indentUnit, sortKeys = true) }
            R.id.json_minify -> transform(Json::minify)
            R.id.word_wrap -> toggle("wrap", true)
            R.id.indent_four -> toggle("indent4", false)
            R.id.text_larger -> changeFont(1)
            R.id.text_smaller -> changeFont(-1)
            R.id.language -> pickLanguage()
            R.id.share -> share()
            else -> return false
        }
        return true
    }

    private fun toggle(key: String, default: Boolean) {
        storage.prefs.edit { putBoolean(key, !storage.prefs.getBoolean(key, default)) }
        applySettings()
    }

    private fun changeFont(by: Int) {
        val size = (storage.prefs.getInt("font", 14) + by).coerceIn(9, 30)
        storage.prefs.edit { putInt("font", size) }
        applySettings()
    }

    private fun applySettings() {
        val p = storage.prefs
        val wrap = p.getBoolean("wrap", true)
        val four = p.getBoolean("indent4", false)
        editor.setWrap(wrap)
        editor.setFontSize(p.getInt("font", 14).toFloat())
        editor.indentUnit = if (four) "    " else "  "
        ui.toolbar.menu.findItem(R.id.word_wrap).isChecked = wrap
        ui.toolbar.menu.findItem(R.id.indent_four).isChecked = four
    }

    private fun pickLanguage() {
        val all = Language.entries
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.language)
            .setSingleChoiceItems(all.map { it.label }.toTypedArray(), language.ordinal) { dialog, i ->
                language = all[i]
                languageChosen = true
                refreshTitle()
                analyse(0)
                dialog.dismiss()
            }
            .show()
    }

    private fun askLine() {
        val count = editor.lineIndex.count
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            hint = getString(R.string.line_range, count)
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.go_to_line)
            .setView(padded(input))
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.go) { _, _ ->
                val line = input.text.toString().toLongOrNull() ?: return@setPositiveButton
                showText()
                editor.goTo(editor.lineIndex.startOf((line.coerceIn(1, count.toLong()) - 1).toInt()))
            }
            .show()
        input.requestFocus()
    }

    private fun share() {
        val text = editor.text.toString()
        // Binder transactions fail at around 1 MB.
        if (text.length > 200_000) return message(getString(R.string.share_too_large))
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
        startActivity(Intent.createChooser(send, null))
    }

    private fun setUpKeys() {
        val background = android.util.TypedValue()
        theme.resolveAttribute(android.R.attr.selectableItemBackground, background, true)
        val width = (44 * resources.displayMetrics.density).toInt()
        for (key in listOf("Tab", "{", "}", "[", "]", "\"", ":", ",", "<", ">", "/", "=", "(", ")", ";", "-", "_", "#")) {
            ui.keys.addView(
                TextView(this).apply {
                    text = key
                    gravity = android.view.Gravity.CENTER
                    minWidth = width
                    textSize = 17f
                    typeface = android.graphics.Typeface.MONOSPACE
                    setTextColor(getColor(R.color.ink))
                    setBackgroundResource(background.resourceId)
                    setOnClickListener { editor.insert(if (key == "Tab") editor.indentUnit else key) }
                },
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.MATCH_PARENT,
            )
        }
    }

    // endregion
    // region Find and replace

    private fun setUpFind() {
        ui.findText.doAfterTextChanged { search() }
        ui.findText.setOnEditorActionListener { _, action, _ ->
            if (action == EditorInfo.IME_ACTION_SEARCH) step(1)
            action == EditorInfo.IME_ACTION_SEARCH
        }
        ui.matchCase.setOnCheckedChangeListener { _, _ -> search() }
        ui.regex.setOnCheckedChangeListener { _, _ -> search() }
        ui.findNext.setOnClickListener { step(1) }
        ui.findPrevious.setOnClickListener { step(-1) }
        ui.findClose.setOnClickListener { closeFind() }
        ui.replace.setOnClickListener { replaceCurrent() }
        ui.replaceAll.setOnClickListener { replaceEverything() }
    }

    private fun openFind() {
        showText()
        ui.findBar.isVisible = true
        updateBack()
        val (a, b) = listOf(editor.selectionStart, editor.selectionEnd).sorted()
        if (a in 0 until b && b - a < 200) {
            val selected = editor.text!!.substring(a, b)
            if ('\n' !in selected) ui.findText.setText(selected)
        }
        ui.findText.requestFocus()
        ui.findText.selectAll()
        WindowInsetsCompat.Type.ime().let { androidx.core.view.WindowCompat.getInsetsController(window, ui.findText).show(it) }
        search()
    }

    private fun closeFind() {
        ui.findBar.isVisible = false
        searchJob?.cancel()
        matches = emptyList()
        currentMatch = -1
        editor.showMatch(null)
        editor.requestFocus()
        updateBack()
    }

    private fun currentSearch(): Search? {
        val query = ui.findText.text.toString()
        return if (query.isEmpty()) null else Search(query, ui.regex.isChecked, ui.matchCase.isChecked)
    }

    /** [jump] moves to the first match from the cursor on; otherwise only the matches are refreshed. */
    private fun search(jump: Boolean = true) {
        searchJob?.cancel()
        matches = emptyList()
        currentMatch = -1
        editor.showMatch(null)
        ui.findCount.text = ""
        val search = try {
            currentSearch() ?: return
        } catch (_: PatternSyntaxException) {
            ui.findCount.text = getString(R.string.bad_regex)
            return
        }
        searchJob = lifecycleScope.launch {
            delay(150)
            val text = editor.text.toString()
            val at = revision
            val found = withContext(Dispatchers.Default) { search.findAll(text) }
            if (at != revision) return@launch
            matches = found
            if (found.isEmpty()) {
                ui.findCount.text = getString(R.string.no_matches)
            } else {
                val cursor = minOf(editor.selectionStart, editor.selectionEnd)
                val next = found.indexOfFirst { it.first >= cursor }.coerceAtLeast(0)
                if (jump) select(next) else ui.findCount.text = found.size.toString()
            }
        }
    }

    private fun select(i: Int) {
        currentMatch = i
        editor.showMatch(matches[i])
        ui.findCount.text = getString(R.string.match_position, i + 1, matches.size)
    }

    private fun step(by: Int) {
        if (matches.isEmpty()) return
        if (currentMatch >= 0) return select((currentMatch + by).mod(matches.size))
        val cursor = minOf(editor.selectionStart, editor.selectionEnd)
        val next = matches.indexOfFirst { it.first >= cursor }
        select(if (by > 0) maxOf(next, 0) else (if (next < 0) matches.size else next).minus(1).mod(matches.size))
    }

    private fun replaceCurrent() {
        if (currentMatch < 0) return step(1)
        val range = matches[currentMatch]
        val new = try {
            currentSearch()?.replacementAt(editor.text.toString(), range, ui.replaceText.text.toString()) ?: return
        } catch (_: RuntimeException) { // a reference to a group that doesn't exist
            ui.findCount.text = getString(R.string.bad_regex)
            return
        }
        editor.showMatch(null)
        editor.text!!.replace(range.first, range.last + 1, new)
        editor.setSelection(range.first + new.length)
        search()
    }

    private fun replaceEverything() {
        val count = matches.size
        if (count == 0) return
        val search = try {
            currentSearch() ?: return
        } catch (_: PatternSyntaxException) {
            return
        }
        val with = ui.replaceText.text.toString()
        rewrite(R.string.bad_regex, { search.replaceAll(it, with) }) {
            message(resources.getQuantityString(R.plurals.replaced, count, count))
        }
    }

    /** Computes a new text in the background and applies it as one undoable edit. */
    private fun rewrite(failure: Int, change: (String) -> String, done: () -> Unit = {}) = work {
        val text = editor.text.toString()
        val at = revision
        val result = withContext(Dispatchers.Default) { runCatching { change(text) } }
        if (at != revision) return@work
        result.onSuccess {
            if (it != text) editor.replaceAllText(it)
            done()
        }.onFailure { e ->
            if (e is JsonException) showJsonError(e) else message(getString(failure))
        }
    }

    // endregion
    // region JSON

    private fun transform(change: (String) -> String) {
        rewrite(R.string.bad_regex, change) {
            if (language != Language.JSON) {
                language = Language.JSON
                refreshTitle()
                analyse(0)
            }
            if (ui.tree.isVisible) showTree()
        }
    }

    private fun showJsonError(e: JsonException) {
        showText()
        editor.requestFocus()
        editor.goTo(e.offset)
        message(getString(R.string.json_error, editor.lineIndex.lineOf(e.offset) + 1, e.reason))
    }

    private fun showTree() {
        val text = editor.text.toString()
        lifecycleScope.launch {
            val at = revision
            val parsed = withContext(Dispatchers.Default) { runCatching { Json.parse(text) } }
            if (at != revision) return@launch
            parsed.onSuccess {
                if (ui.findBar.isVisible) closeFind()
                tree.show(text, it)
                setTreeVisible(true)
                androidx.core.view.WindowCompat.getInsetsController(window, editor).hide(WindowInsetsCompat.Type.ime())
            }.onFailure { e -> if (e is JsonException) showJsonError(e) else throw e }
        }
    }

    private fun showText() = setTreeVisible(false)

    private fun setTreeVisible(on: Boolean) {
        ui.tree.isVisible = on
        editor.isVisible = !on
        ui.keysScroll.isVisible = !on
        ui.toolbar.menu.findItem(R.id.json_tree).setTitle(if (on) R.string.json_text else R.string.json_tree)
        updateBack()
        refreshTitle()
    }

    private fun updateBack() {
        closePanels.isEnabled = ui.tree.isVisible || ui.findBar.isVisible
    }

    private fun showNodeActions(node: JsonNode, path: String) {
        val value = editor.text!!.substring(node.start, node.end)
        val actions = listOf(R.string.edit_value, R.string.copy_value, R.string.copy_path, R.string.show_in_text)
        MaterialAlertDialogBuilder(this)
            .setTitle(path)
            .setItems(actions.map(::getString).toTypedArray()) { _, i ->
                when (actions[i]) {
                    R.string.edit_value -> editValue(node)
                    R.string.copy_value -> copy(if (node.type == io.github.pocketeditor.core.JsonType.STRING) Json.unquote(value) else value)
                    R.string.copy_path -> copy(path)
                    else -> {
                        showText()
                        editor.requestFocus()
                        editor.goTo(node.start)
                    }
                }
            }
            .show()
    }

    private fun copy(s: String) {
        if (s.length > 200_000) return message(getString(R.string.share_too_large))
        getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(null, s))
    }

    private fun editValue(node: JsonNode) {
        val at = revision
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            typeface = android.graphics.Typeface.MONOSPACE
            maxLines = 10
            hint = getString(R.string.edit_value_hint)
            setText(editor.text!!.substring(node.start, node.end))
        }
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.edit_value)
            .setView(padded(input))
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.apply, null)
            .show()
        // Set here rather than above, so that an invalid value keeps the dialog open.
        dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val value = input.text.toString().trim()
            val error = Json.validate(value)
            if (error != null) {
                input.error = error.reason
                return@setOnClickListener
            }
            if (at == revision) {
                editor.text!!.replace(node.start, node.end, value)
                showTree()
            }
            dialog.dismiss()
        }
    }

    // endregion

    private fun padded(input: EditText) = FrameLayout(this).apply {
        val side = (20 * resources.displayMetrics.density).toInt()
        setPadding(side, side / 2, side, 0)
        addView(input)
    }

    private fun message(text: String) {
        Snackbar.make(ui.root, text, Snackbar.LENGTH_LONG).setAnchorView(ui.keysScroll.takeIf { it.isVisible }).show()
    }
}
