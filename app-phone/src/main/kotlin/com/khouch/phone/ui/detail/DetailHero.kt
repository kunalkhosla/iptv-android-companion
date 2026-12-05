package com.khouch.phone.ui.detail

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.khouch.phone.ui.common.TrailerPreview

/**
 * Movie / series detail header art. The backdrop and the muted trailer
 * preview share ONE box (the trailer covers the backdrop once its
 * first frame is up, never a taller backdrop around it), and a vertical scrim
 * drawn over both fades the bottom edge into the page background: no seam
 * with or without the trailer. [overlay] (title block on a tablet, Cast) draws
 * above the scrim. Phone: the same stops as before; tablet: a deeper fade so
 * the title block can sit on the art.
 */
@Composable
fun DetailHeroArt(
    backdropUrl: String?,
    trailerKey: String?,
    trailerActive: Boolean,
    wide: Boolean,
    modifier: Modifier,
    overlay: @Composable BoxScope.() -> Unit,
) {
    val bg = MaterialTheme.colorScheme.background
    val scrim = remember(bg, wide) {
        if (wide) {
            Brush.verticalGradient(
                0f to Color.Transparent,
                0.45f to Color(0x44000000),
                0.6f to Color(0x77000000),
                0.8f to bg.copy(alpha = 0.85f),
                1f to bg,
            )
        } else {
            Brush.verticalGradient(
                0f to Color.Transparent,
                0.6f to Color(0x88000000),
                1f to bg,
            )
        }
    }
    Box(modifier) {
        // AsyncImage clips itself; the TextureView clips itself (TrailerPreview).
        Box(Modifier.matchParentSize()) {
            if (backdropUrl != null) {
                AsyncImage(
                    model = backdropUrl,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
                // Muted trailer preview in the backdrop's own box while the header is in view.
                if (trailerKey != null) {
                    TrailerPreview(
                        trailerKey = trailerKey,
                        active = trailerActive,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }
        // The scrim: a sibling drawn after the art, so it also covers the
        // trailer's TextureView.
        Box(Modifier.matchParentSize().background(scrim))
        // Tablet: the art's last pixel row showed through the scrim as a 1 px
        // line at some hero heights (emulator, 824 dp portrait); a solid strip
        // of page colour over the bottom edge closes it.
        if (wide) Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(2.dp).background(bg))
        overlay()
    }
}

/** Tablet: a detail-page secondary action as an icon-over-label tile; the tiles share one row. */
@Composable
fun DetailActionTile(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    contentColor: Color = MaterialTheme.colorScheme.onBackground,
    enabled: Boolean = true,
) {
    val color = if (enabled) contentColor else contentColor.copy(alpha = 0.38f)
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(12.dp),
        color = Color.Transparent,
        contentColor = color,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.6f)),
        modifier = modifier.heightIn(min = 64.dp),
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
            modifier = Modifier.fillMaxSize().padding(horizontal = 6.dp, vertical = 8.dp),
        ) {
            Icon(icon, null, Modifier.size(22.dp), tint = color)
            Spacer(Modifier.height(4.dp))
            Text(
                label,
                fontSize = 12.sp,
                lineHeight = 15.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
            )
        }
    }
}

/**
 * The plot, capped so the page stays short (phone 3 lines; tablet 5 in
 * landscape, 10 in portrait); a tap shows it all.
 */
@Composable
fun DetailPlot(plot: String, wide: Boolean) {
    val cfg = androidx.compose.ui.platform.LocalConfiguration.current
    val cap = if (!wide) 3 else if (cfg.screenWidthDp > cfg.screenHeightDp) 5 else 10
    var expanded by androidx.compose.runtime.saveable.rememberSaveable(plot) { androidx.compose.runtime.mutableStateOf(false) }
    var overflows by remember(plot) { androidx.compose.runtime.mutableStateOf(false) }
    Text(
        plot,
        style = MaterialTheme.typography.bodyLarge,
        color = MaterialTheme.colorScheme.onSurface,
        maxLines = if (expanded) Int.MAX_VALUE else cap,
        overflow = TextOverflow.Ellipsis,
        onTextLayout = { if (!expanded) overflows = it.hasVisualOverflow },
        modifier = if (overflows || expanded) {
            Modifier.clickable(onClickLabel = if (expanded) "Show less" else "Show more") { expanded = !expanded }
        } else Modifier,
    )
}
