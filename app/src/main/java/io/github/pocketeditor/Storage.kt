package io.github.pocketeditor

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.core.content.edit
import io.github.pocketeditor.core.FileFormat
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.charset.Charset

class FileTooLargeException : IOException()

data class Document(
    val uri: Uri? = null,
    val name: String? = null,
    val format: FileFormat = FileFormat(),
)

/** File access through content URIs, plus the draft, recents and settings kept in private storage. */
class Storage(private val context: Context) {
    private val resolver = context.contentResolver
    val prefs = context.getSharedPreferences("editor", Context.MODE_PRIVATE)

    class Draft(val document: Document, val text: String, val dirty: Boolean, val cursor: Int, val language: String?)

    fun read(uri: Uri): ByteArray {
        val input = resolver.openInputStream(uri) ?: throw IOException("No stream")
        return input.use {
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val n = it.read(buffer)
                if (n < 0) break
                out.write(buffer, 0, n)
                if (out.size() > MAX_BYTES) throw FileTooLargeException()
            }
            out.toByteArray()
        }
    }

    fun write(uri: Uri, bytes: ByteArray) {
        val output = resolver.openOutputStream(uri, "wt") ?: throw IOException("No stream")
        output.use { it.write(bytes) }
    }

    fun nameOf(uri: Uri): String {
        val name = try {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0) else null
            }
        } catch (_: RuntimeException) {
            null // providers may throw anything here; the name is only cosmetic
        }
        return name ?: uri.lastPathSegment?.substringAfterLast('/') ?: context.getString(R.string.untitled)
    }

    /** Remembers access across restarts, if the provider allows it, and lists the file as recent. */
    fun remember(uri: Uri, name: String) {
        val both = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        val kept = tryPersist(uri, both) || tryPersist(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) ||
            resolver.persistedUriPermissions.any { it.uri == uri }
        if (!kept) return
        val all = listOf(uri to name) + recent().filter { it.first != uri }
        val array = JSONArray()
        all.take(MAX_RECENT).forEach { (u, n) -> array.put(JSONObject().put("uri", u.toString()).put("name", n)) }
        prefs.edit { putString("recent", array.toString()) }
        all.drop(MAX_RECENT).forEach { (u, _) ->
            try {
                resolver.releasePersistableUriPermission(u, both)
            } catch (_: SecurityException) {
                // already gone
            }
        }
    }

    private fun tryPersist(uri: Uri, flags: Int) = try {
        resolver.takePersistableUriPermission(uri, flags)
        true
    } catch (_: SecurityException) {
        false
    }

    fun recent(): List<Pair<Uri, String>> {
        val array = JSONArray(prefs.getString("recent", "[]"))
        return (0 until array.length()).map {
            val o = array.getJSONObject(it)
            Uri.parse(o.getString("uri")) to o.getString("name")
        }
    }

    private val draftText = File(context.filesDir, "draft.txt")
    private val draftMeta = File(context.filesDir, "draft.json")

    fun saveDraft(d: Draft) {
        val meta = JSONObject()
            .put("uri", d.document.uri?.toString())
            .put("name", d.document.name)
            .put("charset", d.document.format.charset.name())
            .put("bom", d.document.format.bom)
            .put("crlf", d.document.format.lineEnding == "\r\n")
            .put("dirty", d.dirty)
            .put("cursor", d.cursor)
            .put("language", d.language)
        replace(draftText, d.text)
        replace(draftMeta, meta.toString())
    }

    private fun replace(file: File, content: String) {
        val temp = File(file.path + ".tmp")
        temp.writeText(content)
        if (!temp.renameTo(file)) throw IOException("Can't replace ${file.name}")
    }

    fun loadDraft(): Draft? = try {
        val o = JSONObject(draftMeta.readText())
        fun string(key: String) = if (o.has(key)) o.getString(key) else null
        val format = FileFormat(
            Charset.forName(o.getString("charset")), o.getBoolean("bom"), if (o.getBoolean("crlf")) "\r\n" else "\n",
        )
        Draft(
            Document(string("uri")?.let(Uri::parse), string("name"), format),
            draftText.readText(), o.getBoolean("dirty"), o.getInt("cursor"), string("language"),
        )
    } catch (_: Exception) {
        null // first run, or an unreadable draft
    }

    companion object {
        const val MAX_MB = 5
        private const val MAX_BYTES = MAX_MB * 1024 * 1024
        private const val MAX_RECENT = 15
    }
}
