package com.khouch.tv.ui.player

import android.view.KeyEvent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import com.khouch.tv.data.model.CatchupProgramme
import com.khouch.tv.playback.RewindRules
import com.khouch.tv.ui.theme.KhouchColors
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// The live player's rewind panel (channels with catch-up): a timeline over the
// archive window and a button row. The screen forwards every key while it is
// open (nothing here takes Compose focus).

sealed class RewindAction {
    data class Jump(val secs: Long) : RewindAction()
    data class Seek(val atSec: Long) : RewindAction()
    data class Replay(val startSec: Long) : RewindAction()
    object StartOver : RewindAction()
    object Earlier : RewindAction()
    object GoLive : RewindAction()
    object Close : RewindAction()
    object None : RewindAction()
}

private val BUTTONS: List<Pair<String, RewindAction>> = listOf(
    "Start over" to RewindAction.StartOver,
    "-10 min" to RewindAction.Jump(-600),
    "-1 min" to RewindAction.Jump(-60),
    "-10 s" to RewindAction.Jump(-10),
    "+30 s" to RewindAction.Jump(30),
    "Earlier" to RewindAction.Earlier,
    "Go live" to RewindAction.GoLive,
)

class RewindPanelState {
    /** 0 = timeline, 1 = buttons. */
    var row by mutableStateOf(1)
        private set
    var button by mutableStateOf(0)
        private set
    /** Timeline preview (epoch s); 0 = follows the playing position. */
    var preview by mutableLongStateOf(0L)
        private set
    var earlier by mutableStateOf<List<CatchupProgramme>?>(null)
        private set
    var highlight by mutableStateOf(0)
        private set

    fun open(@Suppress("UNUSED_PARAMETER") positionSec: Long) {
        row = 1
        button = 3 // -10 s
        preview = 0L
        earlier = null
    }

    fun showEarlier(newestFirst: List<CatchupProgramme>) {
        earlier = newestFirst
        highlight = 0
    }

    /** True when the Earlier list was open (and is now closed). */
    fun closeEarlier(): Boolean {
        if (earlier == null) return false
        earlier = null
        return true
    }

    fun onKey(code: Int, repeatCount: Int, positionSec: Long, archiveSecs: Long, nowSec: Long = System.currentTimeMillis() / 1000): RewindAction {
        val ok = code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER
        val back = code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_ESCAPE
        val list = earlier
        if (list != null) {
            when {
                code == KeyEvent.KEYCODE_DPAD_UP -> highlight = (highlight - 1).coerceAtLeast(0)
                code == KeyEvent.KEYCODE_DPAD_DOWN -> highlight = (highlight + 1).coerceAtMost(list.lastIndex)
                back -> earlier = null
                ok && repeatCount == 0 -> return list.getOrNull(highlight)?.let { RewindAction.Replay(it.startTs) } ?: RewindAction.None
            }
            return RewindAction.None
        }
        val dir = when (code) {
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_MEDIA_REWIND -> -1
            KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> 1
            else -> 0
        }
        return when {
            back -> RewindAction.Close
            code == KeyEvent.KEYCODE_DPAD_UP -> { row = 0; RewindAction.None }
            code == KeyEvent.KEYCODE_DPAD_DOWN -> { row = 1; preview = 0L; RewindAction.None }
            dir != 0 && row == 0 -> {
                val from = if (preview > 0L) preview else positionSec
                preview = RewindRules.clamp(from + dir * RewindRules.scrubStepSecs(repeatCount), nowSec, archiveSecs)
                RewindAction.None
            }
            dir != 0 -> { button = (button + dir).coerceIn(0, BUTTONS.lastIndex); RewindAction.None }
            ok && repeatCount == 0 && row == 0 -> {
                val target = preview
                preview = 0L
                if (target > 0L) RewindAction.Seek(target) else RewindAction.None
            }
            ok && repeatCount == 0 -> BUTTONS[button].second
            else -> RewindAction.None
        }
    }
}

private fun timeLabel(sec: Long): String {
    val d = Date(sec * 1000)
    val day = SimpleDateFormat("yyyyDDD", Locale.US)
    val pattern = if (day.format(d) == day.format(Date())) "h:mm:ss a" else "EEE h:mm a"
    return SimpleDateFormat(pattern, Locale.US).format(d)
}

@Composable
private fun rememberTicking(positionSec: () -> Long): Long {
    var v by remember { mutableLongStateOf(positionSec()) }
    LaunchedEffect(Unit) {
        while (true) {
            v = positionSec()
            delay(500L)
        }
    }
    return v
}

@Composable
fun BehindLiveBadge(positionSec: () -> Long, modifier: Modifier = Modifier) {
    val pos = rememberTicking(positionSec)
    Text(
        "Behind live  ·  ${timeLabel(pos)}",
        color = KhouchColors.Fg,
        fontSize = 16.sp,
        modifier = modifier
            .background(KhouchColors.Scrim.copy(alpha = 0.72f), RoundedCornerShape(12.dp))
            .padding(horizontal = 16.dp, vertical = 8.dp),
    )
}

@Composable
fun RewindPanel(
    state: RewindPanelState,
    positionSec: () -> Long,
    archiveSecs: Long,
    behindLive: Boolean,
    modifier: Modifier = Modifier,
) {
    val pos = rememberTicking(positionSec)
    val now = System.currentTimeMillis() / 1000
    Column(
        modifier = modifier
            .width(820.dp)
            .background(KhouchColors.Scrim.copy(alpha = 0.94f), RoundedCornerShape(20.dp))
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        val list = state.earlier
        if (list != null) {
            Text("Earlier", color = KhouchColors.Fg, fontSize = 22.sp)
            // A fixed window that follows the highlight.
            val first = (state.highlight - 3).coerceIn(0, (list.size - 7).coerceAtLeast(0))
            list.drop(first).take(7).forEachIndexed { i, p ->
                val hi = first + i == state.highlight
                Text(
                    "${timeLabel(p.startTs)}   ${p.title.ifBlank { "Untitled" }}",
                    color = if (hi) KhouchColors.OnFocus else KhouchColors.Fg,
                    fontSize = 18.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(if (hi) KhouchColors.Focus else Color.Transparent, RoundedCornerShape(8.dp))
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
            return@Column
        }
        val shown = if (state.preview > 0L) state.preview else if (behindLive) pos else now
        Row {
            Text(
                if (state.preview > 0L || behindLive) timeLabel(shown) else "Live",
                color = KhouchColors.Fg,
                fontSize = 20.sp,
                modifier = Modifier.weight(1f),
            )
            val days = archiveSecs / 86_400
            Text("Last $days ${if (days == 1L) "day" else "days"}", color = KhouchColors.FgDim, fontSize = 14.sp)
        }
        val fraction = (1f - (now - shown).toFloat() / archiveSecs).coerceIn(0.005f, 1f)
        val barHeight = if (state.row == 0) 12.dp else 6.dp
        Box(Modifier.fillMaxWidth().height(barHeight).background(KhouchColors.Track, RoundedCornerShape(6.dp))) {
            Box(Modifier.fillMaxWidth(fraction).height(barHeight).background(KhouchColors.Accent, RoundedCornerShape(6.dp)))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            BUTTONS.forEachIndexed { i, (label, _) ->
                val hi = state.row == 1 && state.button == i
                Text(
                    label,
                    color = if (hi) KhouchColors.OnFocus else KhouchColors.Fg,
                    fontSize = 16.sp,
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier
                        .background(if (hi) KhouchColors.Focus else KhouchColors.Bg3, RoundedCornerShape(10.dp))
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                )
            }
        }
    }
}
