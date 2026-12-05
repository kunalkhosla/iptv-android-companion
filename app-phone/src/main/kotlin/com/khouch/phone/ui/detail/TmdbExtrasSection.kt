package com.khouch.phone.ui.detail

import com.khouch.fonts.display
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.khouch.core.util.tmdbSize
import coil3.compose.AsyncImage
import com.khouch.core.data.model.PosterResponse
import com.khouch.core.data.model.TmdbCastMember

/**
 * The trailer opened from [TmdbExtrasSection]. Compose it at screen level, not
 * inside a lazy list: rotating can scroll the section out and dispose it.
 */
@Composable
fun DetailTrailer(key: String, title: String?, onClose: () -> Unit) {
    val profile by org.koin.compose.koinInject<com.khouch.core.data.repo.KhouchRepository>().profile.collectAsState()
    com.khouch.phone.ui.player.TrailerPlayer(
        trailerKey = key, title = title,
        kid = profile?.kidsBirthYear != null,
        onClose = onClose,
    )
}

/**
 * Renders the TMDB-driven enrichment block on a detail screen:
 * tagline, ▸ Trailer button, director(s) with clickable links, cast
 * strip with portraits (each tappable to open "More from <person>"),
 * keywords as text chips. Each block self-hides when its underlying
 * field is null/empty so titles without rich metadata still render a
 * clean page.
 *
 * Same shape as the web client's renderTmdbExtras — keeps the UX
 * consistent across browsers and the phone app.
 */
@Composable
fun TmdbExtrasSection(
    mode: String,
    poster: PosterResponse?,
    onPerson: (name: String) -> Unit,
    onTrailer: (key: String) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (poster == null) return

    Column(modifier = modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        // Tagline — italic, in the brand accent so it doesn't compete
        // with the plot below.
        poster.tagline?.takeIf { it.isNotBlank() }?.let { tagline ->
            Text(
                tagline,
                style = MaterialTheme.typography.bodyMedium,
                fontStyle = FontStyle.Italic,
                color = MaterialTheme.colorScheme.primary,
            )
        }

        // Trailer button. Plays natively (server-proxied mp4 via
        // /api/trailer/{key}.mp4); TrailerPlayer falls back to the YouTube
        // intent itself when the server can't produce it.
        poster.trailerKey?.takeIf { it.isNotBlank() }?.let { key ->
            OutlinedButton(
                onClick = { onTrailer(key) },
                modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                colors = androidx.compose.material3.ButtonDefaults.outlinedButtonColors(
                    contentColor = MaterialTheme.colorScheme.onBackground,
                ),
            ) {
                Icon(Icons.Default.PlayArrow, null, Modifier.size(20.dp))
                Spacer(Modifier.width(6.dp))
                Text("Trailer", fontSize = 15.sp)
            }
        }

        // Director(s) / Creator(s). Names are clickable to launch the
        // person-credits screen — same UX as tapping a cast portrait.
        if (poster.directors.isNotEmpty()) {
            Column {
                Text(
                    if (mode == "series") "Created by" else "Directed by",
                    style = MaterialTheme.typography.titleMedium.display(),
                    fontSize = 18.sp,
                    color = MaterialTheme.colorScheme.onBackground,
                )
                Spacer(Modifier.height(4.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    poster.directors.forEachIndexed { i, name ->
                        Text(
                            name,
                            color = MaterialTheme.colorScheme.onBackground,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .clickable { onPerson(name) }
                                .wrapContentHeight(Alignment.CenterVertically),
                        )
                        if (i < poster.directors.lastIndex) {
                            Text(", ", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }

        // Cast strip — circular portraits + name + character. Each
        // card is tappable; goes to PersonCreditsScreen so the user
        // can browse the rest of the actor's filmography in the
        // catalog.
        if (poster.cast.isNotEmpty()) {
            Column {
                Text(
                    "Cast",
                    style = MaterialTheme.typography.titleMedium.display(),
                    fontSize = 18.sp,
                    color = MaterialTheme.colorScheme.onBackground,
                )
                Spacer(Modifier.height(8.dp))
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    contentPadding = PaddingValues(end = 16.dp),
                ) {
                    items(poster.cast) { c ->
                        CastCard(c, onClick = { onPerson(c.name) })
                    }
                }
            }
        }

        // Keyword text chips. Read-only on phone for now (no
        // click-to-search wiring like on web) — keeps the surface
        // simpler. TMDB keywords are tag-shaped phrases like
        // "haunted house" or "post-apocalyptic future".
        if (poster.keywords.isNotEmpty()) {
            Column {
                Text(
                    "Keywords",
                    style = MaterialTheme.typography.titleMedium.display(),
                    fontSize = 18.sp,
                    color = MaterialTheme.colorScheme.onBackground,
                )
                Spacer(Modifier.height(8.dp))
                androidx.compose.foundation.layout.FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    poster.keywords.forEach { kw ->
                        Text(
                            kw,
                            color = MaterialTheme.colorScheme.onBackground,
                            fontSize = 13.sp,
                            modifier = Modifier
                                .background(
                                    MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                                    RoundedCornerShape(50),
                                )
                                .padding(horizontal = 12.dp, vertical = 6.dp),
                        )
                    }
                }
            }
        }
    }
}

// Also the People row in search.
@Composable
internal fun CastCard(c: TmdbCastMember, onClick: () -> Unit) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .width(88.dp)
            .clickable(onClick = onClick),
    ) {
        Box(
            modifier = Modifier
                .size(88.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center,
        ) {
            if (!c.profile.isNullOrBlank()) {
                AsyncImage(
                    model = c.profile.tmdbSize("w185"),
                    contentDescription = c.name,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Text(
                    c.name.take(1).uppercase(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontWeight = FontWeight.Bold,
                )
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            c.name,
            color = MaterialTheme.colorScheme.onBackground,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            lineHeight = 16.sp,
        )
        c.character?.takeIf { it.isNotBlank() }?.let { ch ->
            Text(
                ch,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 12.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                lineHeight = 15.sp,
            )
        }
    }
}
