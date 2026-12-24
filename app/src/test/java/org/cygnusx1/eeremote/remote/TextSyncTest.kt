package org.cygnusx1.eeremote.remote

import org.cygnusx1.eeremote.protocol.PhoneMessage
import org.cygnusx1.eeremote.protocol.TvMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TextSyncTest {
    private val sent = mutableListOf<PhoneMessage>()
    private val sync = TextSync(sent::add)

    private fun focus(fieldId: Int = 1, textId: Int = 1, inputType: Int = 1, text: String = "", app: String = "com.example") =
        sync.onFieldFocused(TvMessage.FieldFocused(fieldId, textId, inputType, 3, "Search", app, text))

    private fun assertSent(vararg expected: PhoneMessage) {
        assertEquals(expected.toList(), sent)
        sent.clear()
    }

    @Test
    fun `sends the whole text on each change`() {
        focus(fieldId = 4, textId = 9, text = "he")
        sync.setText("hello")
        assertSent(PhoneMessage.ReplaceText(4, 9, 2, "hello"))
        sync.setText("")
        assertSent(PhoneMessage.ReplaceText(4, 9, 5, ""))
        sync.setText("")
        assertSent()
        sync.performAction()
        assertSent(PhoneMessage.EditorAction(4, 9, 3))
    }

    @Test
    fun `late echoes don't undo what was typed since`() {
        focus()
        sync.setText("a")
        sync.setText("ab")
        sync.setText("abc")
        sync.onTextChanged(TvMessage.TextChanged(2, "a"))
        sync.onTextChanged(TvMessage.TextChanged(3, "ab"))
        assertEquals("abc", sync.field?.text)
        val edits = sync.field!!.tvEdits
        // The TV skipped none: its next text is another one's
        sync.onTextChanged(TvMessage.TextChanged(4, "abc"))
        sync.onTextChanged(TvMessage.TextChanged(5, "ab"))
        assertEquals("ab", sync.field?.text)
        assertEquals(edits + 1, sync.field?.tvEdits)
        sent.clear()
        sync.setText("abd")
        assertSent(PhoneMessage.ReplaceText(1, 5, 2, "abd"))
    }

    @Test
    fun `sends the text again when the TV dropped the end of it`() {
        focus(fieldId = 4)
        sync.setText("k")
        sync.setText("ko")
        sync.setText("kod")
        // Nothing is known of the TV's text yet
        assertFalse(sync.isBehind)
        sync.onTextChanged(TvMessage.TextChanged(2, "k"))
        assertTrue(sync.isBehind)
        sent.clear()
        sync.catchUp()
        assertSent(PhoneMessage.ReplaceText(4, 2, 1, "kod"))
        assertEquals("kod", sync.field?.text)
        sync.onTextChanged(TvMessage.TextChanged(3, "kod"))
        assertFalse(sync.isBehind)
        sync.catchUp()
        assertSent()
    }

    @Test
    fun `a TV that keeps its own text has its way in the end`() {
        focus()
        sync.setText("k")
        sync.setText("kodi")
        sync.onTextChanged(TvMessage.TextChanged(2, "k"))
        val edits = sync.field!!.tvEdits
        sent.clear()
        for (textId in 2..4) {
            sync.catchUp()
            assertSent(PhoneMessage.ReplaceText(1, textId, 1, "kodi"))
            sync.onTextChanged(TvMessage.TextChanged(textId + 1, "k"))
            assertEquals("kodi", sync.field?.text)
        }
        sync.catchUp()
        assertSent()
        assertEquals("k", sync.field?.text)
        assertEquals(edits + 1, sync.field?.tvEdits)
        assertFalse(sync.isBehind)
    }

    @Test
    fun `a TV that never tells its text back gets nothing twice`() {
        focus(textId = 0)
        sync.setText("a")
        sync.setText("ab")
        assertFalse(sync.isBehind)
        sent.clear()
        sync.catchUp()
        sync.performAction()
        assertSent(PhoneMessage.EditorAction(1, 0, 3))
    }

    @Test
    fun `the search waits for the whole text`() {
        focus()
        sync.setText("k")
        sync.setText("ko")
        sync.onTextChanged(TvMessage.TextChanged(2, "k"))
        sent.clear()
        sync.performAction()
        assertSent()
        sync.onTextChanged(TvMessage.TextChanged(3, "ko"))
        assertSent(PhoneMessage.EditorAction(1, 3, 3))
        sync.onTextChanged(TvMessage.TextChanged(4, "ko"))
        assertSent()
    }

    @Test
    fun `a search that waited isn't done in the next field`() {
        focus()
        sync.setText("k")
        sync.setText("ko")
        sync.onTextChanged(TvMessage.TextChanged(2, "k"))
        sync.performAction()
        sent.clear()
        focus(fieldId = 2, textId = 3)
        sync.onTextChanged(TvMessage.TextChanged(4, ""))
        assertSent()
    }

    @Test
    fun `the same field said again keeps its number, another one gets a new one`() {
        focus(fieldId = 1, textId = 1)
        val first = sync.field!!.number
        sync.setText("a")
        focus(fieldId = 1, textId = 2, text = "a")
        assertEquals(first, sync.field!!.number)
        assertEquals("a", sync.field!!.text)
        focus(fieldId = 2, textId = 3)
        assertNotEquals(first, sync.field!!.number)
        assertEquals("", sync.field!!.text)
    }

    @Test
    fun `an app that tells nothing takes single characters`() {
        focus(inputType = 0)
        assertEquals(false, sync.field?.known)
        sync.setText("hex")
        sync.setText("hello")
        assertSent(PhoneMessage.InsertText("hex"), PhoneMessage.DeleteCharacter, PhoneMessage.InsertText("llo"))
        sync.onKey()
        assertEquals("", sync.field?.text)
    }

    @Test
    fun `the launcher and a lost connection have no field`() {
        focus()
        focus(inputType = 0, app = "com.google.android.apps.tv.launcherx")
        assertNull(sync.field)
        sync.setText("nowhere")
        assertTrue(sent.isEmpty())
        focus()
        sync.clear()
        assertNull(sync.field)
    }
}
