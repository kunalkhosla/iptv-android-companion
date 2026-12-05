package com.khouch.phone.ui.player

import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import kotlinx.coroutines.delay
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// Subtitle picker: icon button in the player's top row that opens a dialog with
// Off / languages, text size and a +/- 0.5 s sync offset. Hoisted `expanded`
// like QualityButton/AudioTrackButton so the chrome stays up while it's open.
@Composable
fun SubtitleButton(
    ui: PlayerViewModel.SubtitleUi,
    offsetMs: Long,
    sizeIdx: Int,
    onOpen: () -> Unit,
    onSelect: (String?) -> Unit,
    onNudge: (Long) -> Unit,
    onResetOffset: () -> Unit,
    onSize: (Int) -> Unit,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
) {
    DisposableEffect(Unit) { onDispose { onExpandedChange(false) } }
    IconButton(
        onClick = { onOpen(); onExpandedChange(true) },
        modifier = Modifier.size(48.dp),
    ) {
        Icon(
            Icons.Filled.Subtitles,
            contentDescription = "Subtitles",
            tint = if (ui.selected == null) Color.White else MaterialTheme.colorScheme.primary,
        )
    }
    if (!expanded) return
    AlertDialog(
        onDismissRequest = { onExpandedChange(false) },
        title = { Text("Subtitles") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                SubtitleRow("Off", ui.selected == null) { onSelect(null) }
                ui.options.forEach { o ->
                    val label = o.label.ifBlank { o.lang }
                    SubtitleRow(
                        if (o.lang == ui.lastLang && ui.selected != o.lang) "$label (last used)" else label,
                        ui.selected == o.lang,
                    ) { onSelect(o.lang) }
                }
                if (ui.loading) {
                    Row(Modifier.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.size(12.dp))
                        Text("Loading...")
                    }
                }
                ui.message?.let {
                    Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(vertical = 8.dp))
                }
                Spacer(Modifier.height(12.dp))
                Text("Text size", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                    SUBTITLE_SIZES.forEachIndexed { i, (name, _) ->
                        FilterChip(
                            selected = i == sizeIdx,
                            onClick = { onSize(i) },
                            label = { Text(name, fontSize = 12.sp) },
                        )
                    }
                }
                Spacer(Modifier.height(12.dp))
                Text("Sync (subtitles later +, earlier -)", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { onNudge(-SUBTITLE_NUDGE_MS) }) { Text("-0.5") }
                    Text(formatOffset(offsetMs), textAlign = TextAlign.Center, modifier = Modifier.padding(horizontal = 4.dp))
                    OutlinedButton(onClick = { onNudge(SUBTITLE_NUDGE_MS) }) { Text("+0.5") }
                }
                // Big steps for a different cut that is minutes off; +/-5 repeat while held.
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    RepeatingButton("-5") { onNudge(-SUBTITLE_BIG_NUDGE_MS) }
                    RepeatingButton("+5") { onNudge(SUBTITLE_BIG_NUDGE_MS) }
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { onNudge(-SUBTITLE_MINUTE_NUDGE_MS) }) { Text("-1 min") }
                    OutlinedButton(onClick = { onNudge(SUBTITLE_MINUTE_NUDGE_MS) }) { Text("+1 min") }
                    TextButton(onClick = onResetOffset, enabled = offsetMs != 0L) { Text("Reset") }
                }
            }
        },
        confirmButton = {
            KeepImmersive()
            TextButton(onClick = { onExpandedChange(false) }) { Text("Done") }
        },
    )
}

// Tap = one step; held = one step, then repeats every 250 ms after 500 ms.
@Composable
private fun RepeatingButton(label: String, onStep: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val step by rememberUpdatedState(onStep)
    LaunchedEffect(pressed) {
        if (!pressed) return@LaunchedEffect
        delay(500L)
        while (true) { step(); delay(250L) }
    }
    OutlinedButton(onClick = { step() }, interactionSource = source) { Text(label) }
}

@Composable
private fun SubtitleRow(label: String, selected: Boolean, onClick: () -> Unit) {
    TextButton(onClick = onClick, modifier = Modifier.fillMaxWidth()) {
        Text(label, modifier = Modifier.weight(1f), textAlign = TextAlign.Start)
        if (selected) Icon(Icons.Filled.Check, contentDescription = "Selected")
    }
}

const val SUBTITLE_NUDGE_MS = com.khouch.core.playback.SubtitleSync.STEP_MS

const val SUBTITLE_BIG_NUDGE_MS = com.khouch.core.playback.SubtitleSync.BIG_STEP_MS
const val SUBTITLE_MINUTE_NUDGE_MS = 60_000L

fun formatOffset(ms: Long): String = com.khouch.core.playback.SubtitleSync.label(ms)

// The text itself, bottom-centre over the video. Lifted when the native
// controller is showing so it doesn't sit on the scrubber.
@Composable
fun BoxScope.SubtitleOverlay(text: String, sizeMult: Float, liftForControls: Boolean, isPip: Boolean) {
    Text(
        text,
        color = Color.White,
        fontSize = ((if (isPip) 11f else 18f) * sizeMult).sp,
        // 1.5x line height + font padding so Devanagari matras aren't clipped.
        style = androidx.compose.ui.text.TextStyle(
            lineHeight = ((if (isPip) 11f else 18f) * sizeMult * 1.5f).sp,
            platformStyle = androidx.compose.ui.text.PlatformTextStyle(includeFontPadding = true),
        ),
        textAlign = TextAlign.Center,
        modifier = Modifier
            .align(Alignment.BottomCenter)
            .windowInsetsPadding(playerSafeInsets)
            .padding(horizontal = if (isPip) 8.dp else 32.dp)
            .padding(bottom = if (isPip) 4.dp else if (liftForControls) 104.dp else 32.dp)
            .background(Color(0x99000000), RoundedCornerShape(6.dp))
            .padding(horizontal = 8.dp, vertical = 5.dp),
    )
}
