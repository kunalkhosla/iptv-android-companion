package com.khouch.phone.ui.player

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BrightnessMedium
import androidx.compose.material.icons.filled.FastForward
import androidx.compose.material.icons.filled.FastRewind
import androidx.compose.material.icons.filled.VolumeOff
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.khouch.core.playback.PlayerGestureMath
import com.khouch.core.playback.PlayerGestureMath.Zone
import kotlinx.coroutines.launch

// Callbacks for the player's touch gestures. All run on the main thread.
class PlayerGestureCallbacks(
    val canSeek: () -> Boolean,
    // direction -1/+1; newChain = first tap of a rapid run (re-base on the
    // current position), otherwise continue from the previous target.
    val onSeekTap: (direction: Int, newChain: Boolean) -> Unit,
    // Called when a vertical swipe starts on [half]; returns the current level 0..1.
    val onAdjustStart: (half: Zone) -> Float,
    val onAdjust: (half: Zone, level: Float) -> Unit,
    val onAdjustEnd: () -> Unit,
)

/**
 * Double-tap-to-seek on the left/right sides and brightness (left) / volume
 * (right) swipes. Observes in the Initial pass so it sees touches before the
 * PlayerView (and its controller buttons) do, and consumes only what it owns:
 * swipes, and the 3rd+ tap of a rapid seek run. Ordinary taps and the first
 * two taps of a double tap still reach PlayerView, whose tap-to-toggle runs
 * twice and so nets out. The top chrome and bottom scrubber bands are ignored.
 */
fun Modifier.playerGestures(
    enabled: Boolean,
    topExcludePx: Float,
    bottomExcludePx: Float,
    cb: PlayerGestureCallbacks,
): Modifier = if (!enabled) this else pointerInput(topExcludePx, bottomExcludePx) {
    var prevUp = 0L
    var prevX = 0f
    var prevY = 0f
    var chainTime = 0L
    var chainSide = Zone.CENTER
    val radius = 48.dp.toPx()
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        val w = size.width.toFloat()
        val h = size.height.toFloat()
        val excluded = PlayerGestureMath.inExcludedBand(down.position.y, h, topExcludePx, bottomExcludePx)
        val slop = viewConfiguration.touchSlop
        val half = PlayerGestureMath.half(down.position.x, w)
        val side = PlayerGestureMath.zone(down.position.x, w)
        var dragging = false
        var startLevel = 0f
        var originY = 0f
        var moved = false
        var upChange: androidx.compose.ui.input.pointer.PointerInputChange? = null
        while (true) {
            val ev = awaitPointerEvent(PointerEventPass.Initial)
            val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
            if (ev.changes.size > 1 && !dragging) { moved = true; break } // multi-touch: not ours
            if (ch.changedToUpIgnoreConsumed()) { upChange = ch; break }
            if (excluded) continue
            val dx = ch.position.x - down.position.x
            val dy = ch.position.y - down.position.y
            if (!dragging && !moved && PlayerGestureMath.isVerticalDrag(dx, dy, slop)) {
                dragging = true
                originY = ch.position.y
                startLevel = cb.onAdjustStart(half)
            } else if (!dragging && (kotlin.math.abs(dx) > slop || kotlin.math.abs(dy) > slop)) {
                moved = true
            }
            if (dragging) {
                cb.onAdjust(half, PlayerGestureMath.adjustLevel(startLevel, ch.position.y - originY, (h - topExcludePx - bottomExcludePx).coerceAtLeast(1f)))
                ch.consume()
            }
        }
        if (dragging) {
            cb.onAdjustEnd()
            // The finger-up must not toggle the controller either.
            upChange?.consume()
            return@awaitEachGesture
        }
        val up = upChange
        if (excluded || moved || up == null || side == Zone.CENTER || !cb.canSeek()) {
            prevUp = 0L
            return@awaitEachGesture
        }
        val tapMs = up.uptimeMillis - down.uptimeMillis
        if (tapMs > 400) { prevUp = 0L; return@awaitEachGesture }
        val chain = side == chainSide && PlayerGestureMath.isChainTap(chainTime, down.uptimeMillis)
        val dbl = PlayerGestureMath.isDoubleTap(prevUp, prevX, prevY, down.uptimeMillis, down.position.x, down.position.y, radius)
        if (chain || dbl) {
            cb.onSeekTap(if (side == Zone.LEFT) -1 else 1, !chain)
            chainTime = up.uptimeMillis
            chainSide = side
            prevUp = 0L
            // 3rd+ taps of a run are ours alone; the 2nd falls through so the
            // PlayerView toggle count stays even.
            if (chain) up.consume()
        } else {
            prevUp = up.uptimeMillis
            prevX = down.position.x
            prevY = down.position.y
        }
    }
}

enum class HudKind { BRIGHTNESS, VOLUME }
data class GestureHud(val kind: HudKind, val level: Float)

@Composable
fun GestureHudView(hud: GestureHud, modifier: Modifier = Modifier) {
    val pct = PlayerGestureMath.percent(hud.level)
    Column(
        modifier = modifier
            .background(Color(0xB3000000), RoundedCornerShape(12.dp))
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .width(120.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            imageVector = when {
                hud.kind == HudKind.BRIGHTNESS -> Icons.Filled.BrightnessMedium
                pct == 0 -> Icons.Filled.VolumeOff
                else -> Icons.Filled.VolumeUp
            },
            contentDescription = if (hud.kind == HudKind.BRIGHTNESS) "Brightness" else "Volume",
            tint = Color.White,
        )
        LinearProgressIndicator(progress = { hud.level }, modifier = Modifier.width(96.dp))
        Text("$pct%", color = Color.White, fontSize = 13.sp)
    }
}

data class SeekFeedback(val direction: Int, val totalSecs: Int, val token: Int)

// Ripple + accumulating "+20 s" label for the double-tap seek.
@Composable
fun SeekFeedbackView(fb: SeekFeedback, modifier: Modifier = Modifier) {
    val scale = remember { Animatable(0.5f) }
    val rippleAlpha = remember { Animatable(0f) }
    LaunchedEffect(fb.token) {
        scale.snapTo(0.5f)
        rippleAlpha.snapTo(0.28f)
        launch { scale.animateTo(1f, tween(450)) }
        rippleAlpha.animateTo(0f, tween(450))
    }
    Box(modifier, contentAlignment = Alignment.Center) {
        Box(
            Modifier
                .size(180.dp)
                .graphicsLayer { scaleX = scale.value; scaleY = scale.value }
                .alpha(rippleAlpha.value)
                .background(Color.White, CircleShape),
        )
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(
                if (fb.direction < 0) Icons.Filled.FastRewind else Icons.Filled.FastForward,
                contentDescription = if (fb.direction < 0) "Rewind" else "Fast forward",
                tint = Color.White,
                modifier = Modifier.size(32.dp),
            )
            Text(
                (if (fb.totalSecs > 0) "+" else "") + "${fb.totalSecs} s",
                color = Color.White,
                fontSize = 15.sp,
            )
        }
    }
}
