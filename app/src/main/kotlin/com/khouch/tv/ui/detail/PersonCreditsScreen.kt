package com.khouch.tv.ui.detail

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.tv.material3.Card
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Surface
import androidx.tv.material3.SurfaceDefaults
import androidx.tv.material3.Text
import coil3.compose.AsyncImage
import com.khouch.tv.data.model.PersonCreditsResponse
import com.khouch.tv.data.model.PersonCreditTile
import com.khouch.tv.data.repo.KhouchRepository
import com.khouch.tv.ui.common.KeepVisibleScroll
import com.khouch.tv.ui.common.KhouchCardBorder
import com.khouch.tv.ui.common.trapHorizontalFocus
import com.khouch.tv.ui.theme.KhouchColors
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.koin.androidx.compose.koinViewModel
import org.koin.core.parameter.parametersOf

class PersonCreditsViewModel(
    internal val repo: KhouchRepository,
    private val name: String,
) : ViewModel() {
    private val _data = MutableStateFlow<PersonCreditsResponse?>(null)
    val data = _data.asStateFlow()
    private val _loading = MutableStateFlow(true)
    val loading = _loading.asStateFlow()
    init {
        viewModelScope.launch {
            runCatching { repo.personCredits(name) }.onSuccess { _data.value = it }
            _loading.value = false
            runCatching { repo.loadNotifyMe() }
        }
    }
}

@Composable
fun PersonCreditsScreen(
    name: String,
    onOpen: (mode: String, tile: PersonCreditTile) -> Unit,
    onBack: () -> Unit,
    // A "Not on Khouch yet" title that turned out to be in the catalog.
    onOpenTitle: (mode: String, id: Long) -> Unit = { _, _ -> },
) {
    val vm: PersonCreditsViewModel = koinViewModel { parametersOf(name) }
    val data by vm.data.collectAsState()
    val notifyList by vm.repo.notifyMe.collectAsState()
    // "Not on Khouch yet" card whose title dialog is open (null = none).
    var tmdbOpen by remember { mutableStateOf<com.khouch.tv.data.model.TmdbCard?>(null) }
    tmdbOpen?.let { c ->
        com.khouch.tv.ui.notify.TmdbTitleDialog(
            seed = c,
            onOpen = { ref -> tmdbOpen = null; onOpenTitle(ref.mode, ref.id) },
            onDismiss = { tmdbOpen = null },
        )
    }
    val loading by vm.loading.collectAsState()
    // The credit last opened ("mode:id"): BACK from its detail focuses it again. Saveable,
    // since this entry leaves composition while the detail is on top.
    var lastOpened by rememberSaveable { mutableStateOf<String?>(null) }
    val lastFocus = remember { FocusRequester() }
    val firstFocus = remember { FocusRequester() }
    val open: (String, PersonCreditTile) -> Unit = { mode, tile -> lastOpened = "$mode:${tile.id}"; onOpen(mode, tile) }
    // Focus the credit last opened (BACK from its detail), else the first credit: without
    // this the page opened with nothing focused and the first DOWN only woke focus up.
    LaunchedEffect(data != null) {
        if (data == null) return@LaunchedEffect
        // The last-opened tile can be gone after a refresh: fall back to the first credit.
        val targets = if (lastOpened != null) listOf(lastFocus, firstFocus) else listOf(firstFocus)
        for (target in targets) {
            for (attempt in 0 until 10) {
                withFrameNanos {}
                if (runCatching { target.requestFocus() }.isSuccess) return@LaunchedEffect
            }
        }
    }

    Surface(
        modifier = Modifier.fillMaxSize(),
        colors = SurfaceDefaults.colors(containerColor = KhouchColors.Bg, contentColor = KhouchColors.Fg),
    ) {
        // Side padding per item (not on the list) so the credit strips run to the screen
        // edge; keep-visible so focusing a strip doesn't pivot the header off screen.
        val side = Modifier.padding(horizontal = SIDE_PAD)
        KeepVisibleScroll { restore ->
        // Tight top: with the focused strip's keep-visible bottom margin the page must fit
        // 540dp, or the title scrolls half off screen on open.
        LazyColumn(contentPadding = PaddingValues(top = 20.dp, bottom = SIDE_PAD)) {
            item {
                Column(side) {
                    Text("More from $name", color = KhouchColors.Fg, fontSize = 28.sp, style = com.khouch.tv.ui.theme.KhouchDisplay)
                    Spacer(Modifier.height(8.dp))
                }
            }
            if (loading) {
                item { Text("Loading filmography…", color = KhouchColors.FgDim, modifier = side) }
            } else if (data == null) {
                item { Text("Couldn't load credits", color = KhouchColors.Accent, modifier = side) }
            } else {
                val d = data!!
                item { Box(side) { PersonHeader(d) } }
                val movie = d.items.movie
                val series = d.items.series
                val elsewhere = com.khouch.tv.ui.notify.NotifyLogic.elsewhere(d, notifyList)
                if (movie.isEmpty() && series.isEmpty()) {
                    item {
                        Spacer(Modifier.height(16.dp))
                        Text(
                            "No titles featuring $name in your catalog.",
                            color = KhouchColors.FgDim,
                            fontSize = 14.sp,
                            modifier = side,
                        )
                    }
                }
                if (movie.isNotEmpty()) {
                    item { Column(side) { SectionHeader("MOVIES · ${movie.size}") } }
                    item { restore { CreditStrip(movie, lastOpened, "movie", lastFocus, firstFocus) { open("movie", it) } } }
                }
                if (series.isNotEmpty()) {
                    item { Column(side) { SectionHeader("SERIES · ${series.size}") } }
                    item {
                        restore {
                            CreditStrip(series, lastOpened, "series", lastFocus, firstFocus.takeIf { movie.isEmpty() }) { open("series", it) }
                        }
                    }
                }
                if (elsewhere.isNotEmpty()) {
                    item { Column(side) { SectionHeader("NOT ON KHOUCH YET \u00B7 ${elsewhere.size}") } }
                    item {
                        restore {
                            ElsewhereStrip(elsewhere, firstFocus.takeIf { movie.isEmpty() && series.isEmpty() }) { tmdbOpen = it }
                        }
                    }
                }
            }
        }
        }
    }
}

private val SIDE_PAD = 32.dp

@Composable
private fun PersonHeader(d: PersonCreditsResponse) {
    val p = d.person
    val total = d.items.movie.size + d.items.series.size
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 12.dp)) {
        Box(
            modifier = Modifier.size(96.dp).clip(CircleShape).background(KhouchColors.Bg2),
            contentAlignment = Alignment.Center,
        ) {
            if (!p?.profile.isNullOrBlank()) {
                AsyncImage(
                    model = p!!.profile,
                    contentDescription = p.name,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
        Spacer(Modifier.width(20.dp))
        Column {
            Text(p?.name ?: d.name, color = KhouchColors.Fg, fontSize = 22.sp, fontWeight = FontWeight.Bold)
            p?.knownForDepartment?.let { dept ->
                Text(dept.uppercase(), color = KhouchColors.Accent, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            }
            Text(
                "$total title${if (total != 1) "s" else ""} in your catalog",
                color = KhouchColors.FgDim,
                fontSize = 14.sp,
            )
        }
    }
}

@Composable
private fun SectionHeader(title: String) {
    Spacer(Modifier.height(16.dp))
    Text(title, color = KhouchColors.Fg, fontSize = 14.sp, style = com.khouch.tv.ui.theme.KhouchDisplay)
    Spacer(Modifier.height(10.dp))
}

@Composable
private fun CreditStrip(
    items: List<PersonCreditTile>,
    lastOpened: String?,
    mode: String,
    lastFocus: FocusRequester,
    firstFocus: FocusRequester?,
    onClick: (PersonCreditTile) -> Unit,
) {
    LazyRow(
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        contentPadding = PaddingValues(horizontal = SIDE_PAD),
        modifier = Modifier.trapHorizontalFocus(),
    ) {
        itemsIndexed(items, key = { _, it -> it.id }) { i, tile ->
            var mod: Modifier = if (lastOpened == "$mode:${tile.id}") Modifier.focusRequester(lastFocus) else Modifier
            if (i == 0 && firstFocus != null) mod = mod.focusRequester(firstFocus)
            CreditCard(tile, mod) { onClick(tile) }
        }
    }
    Spacer(Modifier.height(8.dp))
}

@Composable
private fun CreditCard(tile: PersonCreditTile, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Card(
        onClick = onClick,
        colors = CardDefaults.colors(
            containerColor = KhouchColors.Bg2,
            contentColor = KhouchColors.Fg,
            focusedContainerColor = KhouchColors.Bg3,
        ),
        border = KhouchCardBorder(),
        glow = com.khouch.tv.ui.common.KhouchCardGlow(),
        modifier = modifier.width(140.dp),
    ) {
        Column {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(2f / 3f)
                    .clip(RoundedCornerShape(topStart = 8.dp, topEnd = 8.dp)),
            ) {
                com.khouch.tv.ui.common.PosterImage(
                    url = tile.poster ?: tile.icon,
                    title = tile.name,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            Text(
                tile.name,
                color = KhouchColors.Fg,
                fontSize = 14.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
            )
            tile.character?.takeIf { it.isNotBlank() }?.let { ch ->
                Text(
                    "as $ch",
                    color = KhouchColors.FgDim,
                    fontSize = 14.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 0.dp),
                )
            }
            Spacer(Modifier.height(6.dp))
        }
    }
}

@Composable
private fun ElsewhereStrip(
    items: List<com.khouch.tv.data.model.TmdbCard>,
    firstFocus: FocusRequester?,
    onClick: (com.khouch.tv.data.model.TmdbCard) -> Unit,
) {
    LazyRow(
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        contentPadding = PaddingValues(horizontal = SIDE_PAD),
        modifier = Modifier.trapHorizontalFocus(),
    ) {
        itemsIndexed(items, key = { _, it -> "${it.kind}:${it.tmdbId}" }) { i, c ->
            val mod = if (i == 0 && firstFocus != null) Modifier.focusRequester(firstFocus) else Modifier
            Card(
                onClick = { onClick(c) },
                colors = CardDefaults.colors(
                    containerColor = KhouchColors.Bg2,
                    contentColor = KhouchColors.Fg,
                    focusedContainerColor = KhouchColors.Bg3,
                ),
                border = KhouchCardBorder(),
                glow = com.khouch.tv.ui.common.KhouchCardGlow(),
                modifier = mod.width(140.dp),
            ) {
                Column {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(2f / 3f)
                            .clip(RoundedCornerShape(topStart = 8.dp, topEnd = 8.dp)),
                    ) {
                        com.khouch.tv.ui.common.PosterImage(url = c.poster, title = c.title, modifier = Modifier.fillMaxSize())
                        if (c.notify) {
                            Text(
                                "Notifying",
                                color = KhouchColors.Fg,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier
                                    .align(Alignment.TopStart)
                                    .padding(6.dp)
                                    .background(androidx.compose.ui.graphics.Color(0xB8000000), RoundedCornerShape(3.dp))
                                    .padding(horizontal = 6.dp, vertical = 2.dp),
                            )
                        }
                    }
                    Text(
                        c.title,
                        color = KhouchColors.Fg,
                        fontSize = 14.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                    )
                    Text(
                        listOfNotNull(c.year, c.character?.takeIf { it.isNotBlank() }?.let { "as $it" }).joinToString(" \u00B7 "),
                        color = KhouchColors.FgDim,
                        fontSize = 14.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 8.dp),
                    )
                    Spacer(Modifier.height(6.dp))
                }
            }
        }
    }
    Spacer(Modifier.height(8.dp))
}
