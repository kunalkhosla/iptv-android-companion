package com.khouch.phone.ui.player

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.khouch.core.data.model.CatchupProgramme
import com.khouch.core.playback.PlaybackSpeeds
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// Playback speed and rewind live TV controls.

/** Top-row control showing the current speed; opens the presets. */
@Composable
fun SpeedButton(speed: Float, onSelect: (Float) -> Unit, expanded: Boolean, onExpandedChange: (Boolean) -> Unit) {
    DisposableEffect(Unit) { onDispose { onExpandedChange(false) } }
    Box {
        TextButton(
            onClick = { onExpandedChange(true) },
            modifier = Modifier.semantics { contentDescription = "Playback speed ${PlaybackSpeeds.label(speed)}" },
        ) {
            Text(
                PlaybackSpeeds.label(speed),
                color = if (speed == 1f) Color.White else MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.SemiBold,
                fontSize = 14.sp,
            )
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { onExpandedChange(false) }) {
            KeepImmersive()
            PlaybackSpeeds.options.forEach { v ->
                DropdownMenuItem(
                    text = { Text(PlaybackSpeeds.label(v)) },
                    onClick = { onExpandedChange(false); onSelect(v) },
                    trailingIcon = { if (v == speed) Icon(Icons.Filled.Check, contentDescription = "Selected") },
                )
            }
        }
    }
}

fun rewindTimeLabel(sec: Long): String {
    val d = Date(sec * 1000)
    val day = SimpleDateFormat("yyyyDDD", Locale.US)
    val pattern = if (day.format(d) == day.format(Date())) "h:mm a" else "EEE h:mm a"
    return SimpleDateFormat(pattern, Locale.US).format(d)
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun RewindSheet(
    archiveSecs: Long,
    behindLive: Boolean,
    positionSec: () -> Long,
    programmes: suspend () -> List<CatchupProgramme>,
    onJump: (Long) -> Unit,
    onSeek: (Long) -> Unit,
    onReplay: (Long) -> Unit,
    onGoLive: () -> Unit,
    onDismiss: () -> Unit,
) {
    var list by remember { mutableStateOf<List<CatchupProgramme>?>(null) }
    LaunchedEffect(Unit) { list = programmes() }
    var pos by remember { mutableLongStateOf(positionSec()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1_000L)
            pos = positionSec()
        }
    }
    // Non-null while a finger is on the slider.
    var drag by remember { mutableStateOf<Float?>(null) }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        KeepImmersive()
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
            val now = System.currentTimeMillis() / 1000
            val shown = drag?.let { now - archiveSecs + it.toLong() } ?: if (behindLive) pos else now
            Text(
                if (drag != null || behindLive) rewindTimeLabel(shown) else "Live",
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Slider(
                value = drag ?: (archiveSecs - (now - shown)).toFloat().coerceIn(0f, archiveSecs.toFloat()),
                onValueChange = { drag = it },
                onValueChangeFinished = {
                    drag?.let { onSeek(System.currentTimeMillis() / 1000 - archiveSecs + it.toLong()) }
                    drag = null
                },
                valueRange = 0f..archiveSecs.toFloat(),
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton(
                    enabled = !list.isNullOrEmpty(),
                    onClick = {
                        val at = positionSec()
                        list?.lastOrNull { it.startTs <= at && it.stopTs > at }?.let { onReplay(it.startTs) }
                    },
                ) { Text("Start over") }
                FilledTonalButton(onClick = { onJump(-600) }) { Text("-10 min") }
                FilledTonalButton(onClick = { onJump(-60) }) { Text("-1 min") }
                FilledTonalButton(onClick = { onJump(-10) }) { Text("-10 s") }
                FilledTonalButton(onClick = { onJump(30) }) { Text("+30 s") }
                FilledTonalButton(onClick = onGoLive) { Text("Go live") }
            }
            Text("Earlier", fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 12.dp, bottom = 4.dp))
            val items = list
            when {
                items == null -> Text("Loading…", fontSize = 14.sp)
                items.isEmpty() -> Text("No earlier programmes in the guide.", fontSize = 14.sp)
                else -> LazyColumn(Modifier.heightIn(max = 260.dp)) {
                    items(items.asReversed()) { p ->
                        Row(
                            Modifier.fillMaxWidth().clickable { onReplay(p.startTs) }.padding(vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(p.title.ifBlank { "Untitled" }, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                            Text(rewindTimeLabel(p.startTs), fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }
}
