package org.cygnusx1.eeremote.ui

import android.view.KeyEvent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PadsTest {
    private val size = IntSize(300, 300)

    @Test
    fun `the ring has a key on each side and one in the middle`() {
        assertEquals(KeyEvent.KEYCODE_DPAD_UP, keyAt(Offset(150f, 20f), size))
        assertEquals(KeyEvent.KEYCODE_DPAD_DOWN, keyAt(Offset(150f, 280f), size))
        assertEquals(KeyEvent.KEYCODE_DPAD_LEFT, keyAt(Offset(20f, 150f), size))
        assertEquals(KeyEvent.KEYCODE_DPAD_RIGHT, keyAt(Offset(280f, 150f), size))
        assertEquals(KeyEvent.KEYCODE_DPAD_CENTER, keyAt(Offset(150f, 150f), size))
        assertEquals(KeyEvent.KEYCODE_DPAD_CENTER, keyAt(Offset(110f, 180f), size))
    }

    @Test
    fun `the corners around the ring are no key`() {
        assertNull(keyAt(Offset(5f, 5f), size))
        assertNull(keyAt(Offset(295f, 295f), size))
    }

    @Test
    fun `a swipe goes along its longer side`() {
        assertEquals(KeyEvent.KEYCODE_DPAD_RIGHT, directionOf(Offset(30f, -20f)))
        assertEquals(KeyEvent.KEYCODE_DPAD_LEFT, directionOf(Offset(-30f, 20f)))
        assertEquals(KeyEvent.KEYCODE_DPAD_UP, directionOf(Offset(10f, -20f)))
        assertEquals(KeyEvent.KEYCODE_DPAD_DOWN, directionOf(Offset(10f, 20f)))
    }
}
