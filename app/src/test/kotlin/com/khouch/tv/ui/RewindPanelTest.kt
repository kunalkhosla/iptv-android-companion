package com.khouch.tv.ui

import android.view.KeyEvent
import com.khouch.tv.data.model.CatchupProgramme
import com.khouch.tv.ui.player.RewindAction
import com.khouch.tv.ui.player.RewindPanelState
import org.junit.Assert.assertEquals
import org.junit.Test

class RewindPanelTest {
    private val now = 1_000_000L
    private fun RewindPanelState.key(code: Int, repeat: Int = 0, pos: Long = now) = onKey(code, repeat, pos, 86_400L, now)

    @Test fun buttonRowRunsTheFocusedButton() {
        val s = RewindPanelState().apply { open(now) }
        assertEquals(RewindAction.Jump(-10), s.key(KeyEvent.KEYCODE_DPAD_CENTER))
        s.key(KeyEvent.KEYCODE_DPAD_LEFT)
        assertEquals(RewindAction.Jump(-60), s.key(KeyEvent.KEYCODE_DPAD_CENTER))
        assertEquals(RewindAction.None, s.key(KeyEvent.KEYCODE_DPAD_CENTER, repeat = 1))
        assertEquals(RewindAction.Close, s.key(KeyEvent.KEYCODE_BACK))
    }

    @Test fun timelinePreviewsThenSeeks() {
        val s = RewindPanelState().apply { open(now) }
        s.key(KeyEvent.KEYCODE_DPAD_UP)
        s.key(KeyEvent.KEYCODE_DPAD_LEFT)
        s.key(KeyEvent.KEYCODE_DPAD_LEFT)
        assertEquals(RewindAction.Seek(now - 120), s.key(KeyEvent.KEYCODE_DPAD_CENTER))
        assertEquals(RewindAction.None, s.key(KeyEvent.KEYCODE_DPAD_CENTER))
    }

    @Test fun earlierListPicksAProgramme() {
        val s = RewindPanelState().apply { open(now) }
        s.showEarlier(listOf(CatchupProgramme("a", startTs = 5), CatchupProgramme("b", startTs = 3)))
        s.key(KeyEvent.KEYCODE_DPAD_DOWN)
        s.key(KeyEvent.KEYCODE_DPAD_DOWN)
        assertEquals(RewindAction.Replay(3), s.key(KeyEvent.KEYCODE_DPAD_CENTER))
        assertEquals(RewindAction.None, s.key(KeyEvent.KEYCODE_BACK))
        assertEquals(RewindAction.Close, s.key(KeyEvent.KEYCODE_BACK))
    }
}
