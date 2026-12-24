package io.github.pocketeditor.core

import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

/** How a file was stored, so that saving doesn't silently convert it. */
data class FileFormat(
    val charset: Charset = Charsets.UTF_8,
    val bom: Boolean = false,
    val lineEnding: String = "\n",
) {
    val label: String
        get() = charset.name() + (if (bom) " BOM" else "") + if (lineEnding == "\r\n") " · CRLF" else ""
}

class BinaryFileException : Exception("Binary file")

object TextFile {
    class Decoded(val text: String, val format: FileFormat)
    class Encoded(val bytes: ByteArray, val format: FileFormat)

    /** Decodes to text whose line endings are all `\n`. */
    fun decode(bytes: ByteArray): Decoded {
        val (charset, bomSize) = sniffBom(bytes)
        val body = ByteBuffer.wrap(bytes, bomSize, bytes.size - bomSize)
        val used: Charset
        val raw: String
        if (charset != null) {
            used = charset
            raw = charset.decode(body).toString()
        } else {
            if (bytes.any { it == 0.toByte() }) throw BinaryFileException()
            val utf8 = try {
                Charsets.UTF_8.newDecoder().decode(body.duplicate()).toString()
            } catch (_: CharacterCodingException) {
                null
            }
            used = if (utf8 != null) Charsets.UTF_8 else Charsets.ISO_8859_1
            raw = utf8 ?: used.decode(body).toString()
        }
        // Only a consistently CRLF file is saved back as CRLF.
        val crlf = raw.windowedCount("\r\n")
        val ending = if (crlf > 0 && crlf == raw.count { it == '\n' }) "\r\n" else "\n"
        val text = if ('\r' in raw) raw.replace("\r\n", "\n").replace('\r', '\n') else raw
        return Decoded(text, FileFormat(used, bomSize > 0, ending))
    }

    /** Falls back to UTF-8 when the original charset can't represent [text]. */
    fun encode(text: String, format: FileFormat): Encoded {
        val body = if (format.lineEnding == "\n") text else text.replace("\n", format.lineEnding)
        return try {
            val prefixed = if (format.bom) "\uFEFF$body" else body
            val buffer = format.charset.newEncoder()
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .onMalformedInput(CodingErrorAction.REPORT)
                .encode(CharBuffer.wrap(prefixed))
            Encoded(ByteArray(buffer.remaining()).also(buffer::get), format)
        } catch (_: CharacterCodingException) {
            Encoded(body.toByteArray(Charsets.UTF_8), format.copy(charset = Charsets.UTF_8, bom = false))
        }
    }

    private fun sniffBom(b: ByteArray): Pair<Charset?, Int> {
        fun at(i: Int) = if (i < b.size) b[i].toInt() and 0xFF else -1
        return when {
            at(0) == 0xEF && at(1) == 0xBB && at(2) == 0xBF -> Charsets.UTF_8 to 3
            at(0) == 0xFE && at(1) == 0xFF -> Charsets.UTF_16BE to 2
            at(0) == 0xFF && at(1) == 0xFE -> Charsets.UTF_16LE to 2
            else -> null to 0
        }
    }

    private fun String.windowedCount(needle: String): Int {
        var n = 0
        var i = indexOf(needle)
        while (i >= 0) {
            n++
            i = indexOf(needle, i + needle.length)
        }
        return n
    }
}
