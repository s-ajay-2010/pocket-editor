package io.github.pocketeditor

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.os.Looper
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.graphics.createBitmap
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.appbar.MaterialToolbar
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import java.io.File
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w400dp-h800dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MainActivityTest {
    private lateinit var controller: ActivityController<MainActivity>
    private val activity get() = controller.get()
    private val editor get() = activity.findViewById<CodeEditor>(R.id.editor)
    private val status get() = activity.findViewById<TextView>(R.id.status).text.toString()
    private val toolbar get() = activity.findViewById<MaterialToolbar>(R.id.toolbar)

    private fun launch(intent: Intent? = null) {
        controller = Robolectric.buildActivity(MainActivity::class.java, intent).setup()
        settle()
    }

    /** Lets delayed work and background dispatchers finish. */
    private fun settle() = repeat(12) {
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(60))
        Thread.sleep(15)
    }

    private fun menu(id: Int) {
        assertTrue(toolbar.menu.performIdentifierAction(id, 0))
        settle()
    }

    private fun screenshot(name: String) {
        val dir = System.getenv("SCREENSHOTS") ?: return
        val v = activity.window.decorView
        val b = createBitmap(v.width, v.height)
        v.draw(Canvas(b))
        File(dir, "$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private val sample = """{"name":"Pocket Editor","version":1.50,"tags":["json","text"],"ok":true,"none":null,"nested":{"a":{"b":[1,2,3]}}}"""

    @Test fun `format, undo, tree and validation`() {
        launch()
        editor.setText(sample)
        menu(R.id.json_format)
        assertTrue(editor.text.toString().contains("\n  \"version\": 1.50,"))
        assertEquals(activity.getString(R.string.json_valid), status)
        screenshot("editor")

        menu(R.id.json_tree)
        val tree = activity.findViewById<RecyclerView>(R.id.tree)
        assertEquals(View.VISIBLE, tree.visibility)
        assertTrue(tree.adapter!!.itemCount > 6)
        screenshot("tree")
        activity.onBackPressedDispatcher.onBackPressed()
        assertEquals(View.VISIBLE, editor.visibility)

        editor.undo()
        assertEquals(sample, editor.text.toString())
        editor.setText("{\n \"a\": 1,\n}")
        settle()
        assertEquals("Line 2: Trailing comma", status)
        screenshot("error")
    }

    @Test fun `typing auto indents and undoes`() {
        launch()
        val input = editor.onCreateInputConnection(EditorInfo())!!
        input.commitText("{", 1)
        input.commitText("\n", 1)
        assertEquals("{\n  ", editor.text.toString())
        while (editor.canUndo) editor.undo()
        assertEquals("", editor.text.toString())
    }

    @Test fun `find and replace all`() {
        launch()
        editor.setText("cat Cat dog cat")
        menu(R.id.find)
        activity.findViewById<TextView>(R.id.find_text).text = "cat"
        settle()
        assertEquals("1 of 3", activity.findViewById<TextView>(R.id.find_count).text.toString())
        screenshot("find")
        activity.findViewById<TextView>(R.id.replace_text).text = "cow"
        activity.findViewById<View>(R.id.replace_all).performClick()
        settle()
        assertEquals("cow cow dog cow", editor.text.toString())
        editor.undo()
        assertEquals("cat Cat dog cat", editor.text.toString())
    }

    @Test fun `opens, edits and saves a file in its own format`() {
        val uri = Uri.parse("content://test/docs/a.json")
        val resolver = shadowOf(RuntimeEnvironment.getApplication().contentResolver)
        resolver.registerInputStream(uri, ByteArrayInputStream("{\r\n}".toByteArray()))
        val out = ByteArrayOutputStream()
        resolver.registerOutputStream(uri, out)
        launch(Intent(Intent.ACTION_VIEW, uri))
        assertEquals("{\n}", editor.text.toString())
        assertEquals("a.json", toolbar.title)
        editor.text!!.insert(1, "\n\"é\": 1")
        assertTrue(toolbar.title.startsWith("•"))
        menu(R.id.save)
        assertEquals("{\r\n\"é\": 1\r\n}", out.toString("UTF-8"))
        assertEquals("a.json", toolbar.title)
    }

    @Test fun `saving from the unsaved prompt continues to the next file`() {
        val resolver = shadowOf(RuntimeEnvironment.getApplication().contentResolver)
        val a = Uri.parse("content://test/a.txt")
        val b = Uri.parse("content://test/b.txt")
        val out = ByteArrayOutputStream()
        resolver.registerInputStream(a, ByteArrayInputStream("one".toByteArray()))
        resolver.registerOutputStream(a, out)
        resolver.registerInputStream(b, ByteArrayInputStream("two".toByteArray()))
        launch(Intent(Intent.ACTION_VIEW, a))
        editor.text!!.append("!")
        controller.newIntent(Intent(Intent.ACTION_VIEW, b))
        settle()
        val dialog = ShadowDialog.getLatestDialog() as AlertDialog
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        settle()
        assertEquals("one!", out.toString("UTF-8"))
        assertEquals("two", editor.text.toString())
        assertEquals("b.txt", toolbar.title)
    }

    @Test fun `pasted json is recognised`() {
        launch()
        editor.setText(sample)
        settle()
        assertEquals(activity.getString(R.string.json_valid), status)
    }

    @Test fun `unsaved text survives the process`() {
        launch()
        editor.setText("draft text")
        controller.pause().stop().destroy()
        launch()
        assertEquals("draft text", editor.text.toString())
        assertTrue(toolbar.title.startsWith("•"))
        assertFalse(editor.canUndo)
    }

    @Test @Config(qualifiers = "+night") fun `long file scrolls with colours`() {
        launch()
        editor.setText((1..5000).joinToString("\n", "[\n", "\n]") { "  {\"id\": $it, \"on\": true}" + if (it < 5000) "," else "" })
        settle()
        editor.goTo(editor.lineIndex.startOf(2500))
        settle()
        assertTrue(editor.scrollY > 0)
        screenshot("night")
    }
}
