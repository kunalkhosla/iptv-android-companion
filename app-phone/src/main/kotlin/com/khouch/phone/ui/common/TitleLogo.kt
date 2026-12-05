package com.khouch.phone.ui.common

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.Bitmap
import coil3.compose.AsyncImage
import coil3.decode.DataSource
import coil3.request.ImageRequest
import coil3.request.transformations
import coil3.size.Size
import coil3.transform.Transformation
import com.khouch.core.util.TitleLogoLogic
import kotlinx.coroutines.launch

/**
 * Title logo art in place of a plain text title (Netflix-style).
 *
 * - [logoUrl] null → just [text] (marked as a heading); layout unchanged.
 * - Otherwise the text layer and the logo layer (logo [height] tall, width
 *   capped at [maxWidth], plus the optional [caption] under it) are both
 *   always laid out and crossfaded, so the box is the taller of the two and
 *   nothing jumps or clips: the text shows while the PNG loads or if it
 *   fails, then fades to the logo. A memory-cache hit (e.g. swiping back
 *   in a hero pager) snaps straight to the logo with no replayed fade.
 * - [caption] carries what the logo hides from the IPTV name (language /
 *   quality, see [TitleLogoLogic.tagCaption]); it fades in with the logo.
 * - Accessibility: the box reads as [title] (a heading) either way.
 * - Dark-on-transparent logos would vanish on our dark scrims, so
 *   [DarkLogoToWhite] recolours them white at decode time. Callers only
 *   use this over dark hero/scrim areas.
 */
@Composable
fun TitleLogo(
    logoUrl: String?,
    title: String,
    height: Dp,
    maxWidth: Dp,
    modifier: Modifier = Modifier,
    caption: String? = null,
    captionColor: Color = Color(0xFFCCCCCC),
    text: @Composable () -> Unit,
) {
    if (logoUrl == null) {
        Box(modifier.semantics(mergeDescendants = true) { heading() }) { text() }
        return
    }
    val shown = remember(logoUrl) { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    val request = remember(logoUrl) {
        ImageRequest.Builder(ctx)
            .data(logoUrl)
            .transformations(DarkLogoToWhite)
            .build()
    }
    Box(
        modifier
            .heightIn(min = height)
            .clearAndSetSemantics {
                contentDescription = title
                heading()
            },
        contentAlignment = Alignment.BottomStart,
    ) {
        Box(Modifier.graphicsLayer { alpha = 1f - shown.value }) { text() }
        Column(Modifier.graphicsLayer { alpha = shown.value }) {
            AsyncImage(
                model = request,
                contentDescription = null,
                contentScale = ContentScale.Fit,
                alignment = Alignment.BottomStart,
                onSuccess = { s ->
                    scope.launch {
                        if (s.result.dataSource == DataSource.MEMORY_CACHE) shown.snapTo(1f)
                        else shown.animateTo(1f, tween(250))
                    }
                },
                onError = { scope.launch { shown.snapTo(0f) } },
                modifier = Modifier
                    .height(height)
                    .widthIn(max = maxWidth)
                    .fillMaxWidth(),
            )
            if (!caption.isNullOrBlank()) {
                Spacer(Modifier.height(4.dp))
                Text(
                    caption,
                    color = captionColor,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/**
 * Coil transformation: if the logo would be hard to read on the dark scrim
 * ([TitleLogoLogic.isTooDark]) recolour it white (alpha kept), else pass it
 * through untouched. Transformations force a software bitmap, so getPixels
 * is safe here. The result is memory-cached under [cacheKey].
 */
object DarkLogoToWhite : Transformation() {
    override val cacheKey: String = "khouch.darkLogoToWhite.v2"

    override suspend fun transform(input: Bitmap, size: Size): Bitmap {
        val w = input.width
        val h = input.height
        if (w <= 0 || h <= 0) return input
        val px = IntArray(w * h)
        input.getPixels(px, 0, w, 0, 0, w, h)
        if (!TitleLogoLogic.isTooDark(px)) return input
        TitleLogoLogic.whiten(px)
        val out = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888)
        out.setPixels(px, 0, w, 0, 0, w, h)
        return out
    }
}
