package com.khouch.tv.ui.common

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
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
import androidx.tv.material3.Text
import coil3.compose.AsyncImage
import com.khouch.tv.ui.theme.KhouchColors

/**
 * Generated title card: the cleaned title on a gradient from a fixed palette
 * (stable per title). Drawn wherever a VOD tile has no poster art, never the
 * old two-letter initials box. (Same look as the phone's TitleCardArt.)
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
        // Scale with the tile: ~176 dp poster tiles get 24 sp, the 56 dp search thumb 12 sp.
        val size = (maxWidth.value / 7.3f).coerceIn(12f, 28f)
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
 * VOD poster: the image, or the generated title card when there is no URL or
 * it fails to load (plain dark background while loading).
 */
@Composable
fun PosterImage(
    url: String?,
    title: String,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop,
) {
    var failed by remember(url) { mutableStateOf(false) }
    Box(modifier.background(KhouchColors.Bg3)) {
        if (url.isNullOrBlank() || failed) {
            TitleCardArt(title, Modifier.fillMaxSize())
        } else {
            AsyncImage(
                model = url,
                contentDescription = null,
                contentScale = contentScale,
                onError = { failed = true },
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}
