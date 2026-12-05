package com.khouch.tv.ui.common

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import coil3.Bitmap
import coil3.compose.AsyncImage
import coil3.decode.DataSource
import coil3.request.ImageRequest
import coil3.request.transformations
import coil3.size.Size
import coil3.transform.Transformation
import kotlinx.coroutines.launch

/**
 * Title logo art in place of a plain text title (Netflix-style). TV copy of
 * the phone's `ui/common/TitleLogo.kt`; keep the two in sync.
 *
 * - [logoUrl] null → just [text] (marked as a heading); layout unchanged.
 * - Otherwise the text shows while the PNG loads or if it fails, then
 *   crossfades to the logo ([height] tall, width capped at [maxWidth], plus
 *   the optional [caption] under it). Unlike the phone copy, the logo layer
 *   takes no space until it has loaded: the TV heroes are fixed-height bands
 *   that also hold the action buttons, so they only make room for the logo
 *   (1-line plot, tag in the meta row) once [onLogoShown] reports true; on a
 *   404 / decode failure the band keeps the text layout. A memory-cache hit
 *   (e.g. returning to a hero) snaps straight to the logo with no fade.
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
    captionFontSize: TextUnit = 13.sp,
    onLogoShown: (Boolean) -> Unit = {},
    text: @Composable () -> Unit,
) {
    if (logoUrl == null) {
        Box(modifier.semantics(mergeDescendants = true) { heading() }) { text() }
        return
    }
    val shown = remember(logoUrl) { Animatable(0f) }
    var loaded by remember(logoUrl) { mutableStateOf(false) }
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
            .clearAndSetSemantics {
                contentDescription = title
                heading()
            },
        contentAlignment = Alignment.BottomStart,
    ) {
        Box(Modifier.graphicsLayer { alpha = 1f - shown.value }) { text() }
        Column(
            Modifier
                // Measured (so Coil gets real constraints) but sized 0x0
                // until loaded, so a failed logo never reserves space.
                .layout { m, c ->
                    val p = m.measure(c)
                    if (loaded) layout(p.width, p.height) { p.place(0, 0) }
                    else layout(0, 0) { p.place(0, 0) }
                }
                .graphicsLayer { alpha = shown.value },
        ) {
            AsyncImage(
                model = request,
                contentDescription = null,
                contentScale = ContentScale.Fit,
                alignment = Alignment.BottomStart,
                onSuccess = { s ->
                    loaded = true
                    onLogoShown(true)
                    scope.launch {
                        if (s.result.dataSource == DataSource.MEMORY_CACHE) shown.snapTo(1f)
                        else shown.animateTo(1f, tween(250))
                    }
                },
                onError = {
                    loaded = false
                    onLogoShown(false)
                    scope.launch { shown.snapTo(0f) }
                },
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
                    fontSize = captionFontSize,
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
