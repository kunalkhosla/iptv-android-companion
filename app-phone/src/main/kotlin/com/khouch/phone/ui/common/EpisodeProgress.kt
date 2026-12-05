package com.khouch.phone.ui.common

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.khouch.core.series.EpisodeMark

/** Episode still overlay: a watched check (top-end) and a progress bar along the bottom. */
@Composable
fun BoxScope.EpisodeProgressOverlay(mark: EpisodeMark) {
    if (mark.watched) {
        Icon(
            Icons.Default.CheckCircle,
            contentDescription = "Watched",
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(4.dp)
                .size(20.dp)
                .background(Color(0xCC000000), CircleShape),
        )
    }
    val f = mark.fraction ?: return
    Box(
        Modifier
            .align(Alignment.BottomStart)
            .fillMaxWidth()
            .height(4.dp)
            .background(Color(0x99FFFFFF)),
    ) {
        Box(
            Modifier
                .fillMaxWidth(f)
                .height(4.dp)
                .background(MaterialTheme.colorScheme.primary),
        )
    }
}
