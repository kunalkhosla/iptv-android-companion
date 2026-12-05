package com.khouch.phone.ui.common

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.khouch.core.util.TitleCard

/**
 * Generated title card: the cleaned title on a gradient from a fixed palette
 * (stable per title). Drawn wherever a tile has no poster art, never the old
 * two-letter initials box.
 */
@Composable
fun TitleCardArt(title: String, modifier: Modifier = Modifier) {
    val (top, bottom) = remember(title) { TitleCard.PALETTE[TitleCard.paletteIndex(title)] }
    val text = remember(title) { TitleCard.displayTitle(title) }
    BoxWithConstraints(
        modifier
            .background(Brush.linearGradient(listOf(Color(top), Color(bottom))))
            .padding(10.dp),
        contentAlignment = Alignment.Center,
    ) {
        // Scale with the tile: ~124 dp phone tiles get 17 sp, the 120 dp detail poster too.
        val size = (maxWidth.value / 7.3f).coerceIn(12f, 26f)
        Text(
            text,
            color = Color.White.copy(alpha = 0.94f),
            fontSize = size.sp,
            lineHeight = (size * 1.18f).sp,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center,
            maxLines = 5,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * Poster image that falls back to a generated title card when there is no URL
 * or it fails to load (while loading: the caller's plain background).
 */
@Composable
fun PosterImage(
    url: String?,
    title: String,
    modifier: Modifier = Modifier,
    contentDescription: String? = title,
) {
    var failed by remember(url) { mutableStateOf(false) }
    Box(modifier) {
        if (url.isNullOrBlank() || failed) {
            TitleCardArt(title, Modifier.fillMaxSize())
        } else {
            AsyncImage(
                model = url,
                contentDescription = contentDescription,
                contentScale = ContentScale.Crop,
                onError = { failed = true },
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}
