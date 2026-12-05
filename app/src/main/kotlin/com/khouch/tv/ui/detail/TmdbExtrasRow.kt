package com.khouch.tv.ui.detail

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Button
import androidx.tv.material3.ButtonDefaults
import androidx.tv.material3.Card
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.Text
import coil3.compose.AsyncImage
import com.khouch.tv.data.model.PosterResponse
import com.khouch.tv.data.model.TmdbCastMember
import com.khouch.tv.ui.player.TrailerPlayer
import com.khouch.tv.ui.common.KhouchCardBorder
import com.khouch.tv.ui.common.bleedHorizontal
import com.khouch.tv.ui.common.trapHorizontalFocus
import com.khouch.tv.ui.theme.KhouchColors
import com.khouch.tv.ui.theme.TvDimens

/**
 * TV detail-screen enrichment block — tagline, trailer button (native
 * TrailerPlayer overlay),
 * director(s), interactive cast strip (D-pad focusable), keywords.
 *
 * Cast and director taps both invoke `onPerson(name)`, which the nav
 * graph routes to the PersonCreditsScreen for the "More from <X>"
 * filmography view.
 */
@Composable
fun TmdbExtrasRow(
    mode: String,
    poster: PosterResponse?,
    onPerson: (name: String) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    if (poster == null) return
    // Native trailer player (server-proxied mp4); falls back to YouTube itself.
    var trailerKey by remember { mutableStateOf<String?>(null) }
    trailerKey?.let { key ->
        val profile by org.koin.compose.koinInject<com.khouch.tv.data.repo.KhouchRepository>().profile.collectAsState()
        TrailerPlayer(
            trailerKey = key, title = poster.tmdbTitle,
            kid = com.khouch.tv.ui.main.isKidProfile(profile),
            onClose = { trailerKey = null },
        )
    }
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(14.dp)) {
        poster.tagline?.takeIf { it.isNotBlank() }?.let { tagline ->
            Text(
                tagline,
                color = KhouchColors.Accent,
                fontSize = 14.sp,
                fontStyle = FontStyle.Italic,
                modifier = Modifier.width(720.dp),
            )
        }
        poster.trailerKey?.takeIf { it.isNotBlank() }?.let { key ->
            Button(
                onClick = { trailerKey = key },
                colors = com.khouch.tv.ui.common.secondaryButtonColors(),
            ) { Text("▸ Trailer", fontSize = 14.sp) }
        }
        if (poster.directors.isNotEmpty()) {
            Column {
                Text(
                    if (mode == "series") "CREATED BY" else "DIRECTED BY",
                    color = KhouchColors.FgDim,
                    fontSize = 14.sp,
                    style = com.khouch.tv.ui.theme.KhouchDisplay,
                )
                Spacer(Modifier.height(6.dp))
                // One Card per director name. Focusable so the D-pad
                // can land on it and CENTER opens the person view.
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(horizontal = TvDimens.SafeH),
                    modifier = Modifier.bleedHorizontal(TvDimens.SafeH).trapHorizontalFocus(),
                ) {
                    items(poster.directors, key = { it }) { name ->
                        Card(
                            onClick = { onPerson(name) },
                            colors = CardDefaults.colors(
                                containerColor = KhouchColors.Bg2,
                                contentColor = KhouchColors.Fg,
                                focusedContainerColor = KhouchColors.Bg3,
                            ),
                            border = KhouchCardBorder(),
                            glow = com.khouch.tv.ui.common.KhouchCardGlow(),
                        ) {
                            Text(
                                name,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            )
                        }
                    }
                }
            }
        }
        if (poster.cast.isNotEmpty()) {
            Column {
                Text(
                    "CAST",
                    color = KhouchColors.FgDim,
                    fontSize = 14.sp,
                    style = com.khouch.tv.ui.theme.KhouchDisplay,
                )
                Spacer(Modifier.height(8.dp))
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    contentPadding = PaddingValues(horizontal = TvDimens.SafeH),
                    modifier = Modifier.bleedHorizontal(TvDimens.SafeH).trapHorizontalFocus(),
                ) {
                    items(poster.cast, key = { it.name }) { c ->
                        CastCard(c, onClick = { onPerson(c.name) })
                    }
                }
            }
        }
        if (poster.keywords.isNotEmpty()) {
            Text(
                poster.keywords.take(10).joinToString(" · "),
                color = KhouchColors.FgDim,
                fontSize = 14.sp,
                modifier = Modifier.width(720.dp),
            )
        }
    }
}

// Also the People row in search.
@Composable
internal fun CastCard(c: TmdbCastMember, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Card(
        onClick = onClick,
        modifier = modifier,
        colors = CardDefaults.colors(
            containerColor = KhouchColors.Bg2,
            contentColor = KhouchColors.Fg,
            focusedContainerColor = KhouchColors.Bg3,
        ),
        border = KhouchCardBorder(),
        glow = com.khouch.tv.ui.common.KhouchCardGlow(),
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.padding(8.dp).width(100.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(80.dp)
                    .clip(CircleShape)
                    .background(KhouchColors.Bg3),
                contentAlignment = Alignment.Center,
            ) {
                if (!c.profile.isNullOrBlank()) {
                    AsyncImage(
                        model = c.profile,
                        contentDescription = c.name,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    Text(c.name.take(1).uppercase(), color = KhouchColors.FgDim, fontSize = 24.sp)
                }
            }
            Spacer(Modifier.height(6.dp))
            Text(
                c.name,
                color = KhouchColors.Fg,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                lineHeight = 13.sp,
            )
            c.character?.takeIf { it.isNotBlank() }?.let { ch ->
                Text(
                    ch,
                    color = KhouchColors.FgDim,
                    fontSize = 14.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                )
            }
        }
    }
}
