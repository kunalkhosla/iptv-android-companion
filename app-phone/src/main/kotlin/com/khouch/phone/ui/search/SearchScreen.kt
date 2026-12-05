package com.khouch.phone.ui.search

import com.khouch.fonts.display
import com.khouch.phone.ui.common.formWidth
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.khouch.core.util.tmdbSize
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import coil3.compose.AsyncImage
import com.khouch.core.data.model.HomeItem
import com.khouch.core.data.model.SearchAllResponse
import com.khouch.core.data.repo.KhouchRepository
import com.khouch.phone.ui.common.CertBadge
import com.khouch.core.variants.VariantLabels
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.koin.androidx.compose.koinViewModel

class SearchViewModel(internal val repo: KhouchRepository) : ViewModel() {
    private val _query = MutableStateFlow("")
    val query = _query.asStateFlow()
    private val _results = MutableStateFlow<SearchAllResponse?>(null)
    val results = _results.asStateFlow()
    private val _loading = MutableStateFlow(false)
    val loading = _loading.asStateFlow()
    private val _error = MutableStateFlow<String?>(null)
    val error = _error.asStateFlow()
    // TMDB titles the catalog lacks ("Not on Khouch yet"; the server sends none for kids).
    private val _elsewhere = MutableStateFlow<List<com.khouch.core.data.model.TmdbCard>>(emptyList())
    val elsewhere = _elsewhere.asStateFlow()

    fun retry() = setQuery(_query.value)

    private var searchJob: Job? = null

    fun setQuery(q: String) {
        _query.value = q
        searchJob?.cancel()
        _elsewhere.value = emptyList()
        if (q.trim().length < 2) {
            _results.value = null
            _error.value = null
            _loading.value = false
            return
        }
        searchJob = viewModelScope.launch {
            delay(220)  // debounce
            _loading.value = true
            _error.value = null
            runCatching { repo.searchAll(q.trim(), limit = 30) }
                .onSuccess { _results.value = it; _loading.value = false }
                .onFailure { _error.value = com.khouch.core.util.friendlyError(it); _loading.value = false }
            runCatching { repo.searchElsewhere(q.trim()) }.onSuccess { _elsewhere.value = it.results }
            runCatching { repo.loadNotifyMe() }
        }
    }

    fun clear() {
        _query.value = ""
        _results.value = null
        _elsewhere.value = emptyList()
        searchJob?.cancel()
    }
}

@Composable
fun SearchScreen(
    onResult: (mode: String, item: HomeItem) -> Unit,
    onBack: () -> Unit,
    // A "Not on Khouch yet" title that turned out to be in the catalog.
    onOpenTitle: (mode: String, id: Long, name: String) -> Unit = { _, _, _ -> },
    onPerson: (name: String) -> Unit = {},
) {
    val vm: SearchViewModel = koinViewModel()
    val query by vm.query.collectAsState()
    val results by vm.results.collectAsState()
    val elsewhereRaw by vm.elsewhere.collectAsState()
    val notifyList by vm.repo.notifyMe.collectAsState()
    val elsewhere = remember(elsewhereRaw, notifyList) { com.khouch.core.notify.NotifyLogic.withNotify(elsewhereRaw, notifyList) }
    var tmdbOpen by remember { mutableStateOf<com.khouch.core.data.model.TmdbCard?>(null) }
    tmdbOpen?.let { c ->
        com.khouch.phone.ui.notify.TmdbTitleSheet(
            seed = c,
            onOpen = { ref -> tmdbOpen = null; onOpenTitle(ref.mode, ref.id, c.title) },
            onDismiss = { tmdbOpen = null },
        )
    }
    val loading by vm.loading.collectAsState()
    val error by vm.error.collectAsState()
    BackHandler { onBack() }

    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }

    // Edge-to-edge is enabled at the activity level, so we need to
    // pad the status-bar inset ourselves — otherwise the search row
    // sits under the system clock and bleeds off the top.
    Column(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .windowInsetsPadding(
                androidx.compose.foundation.layout.WindowInsets.systemBars
            ),
    ) {
        // Search bar — single combined surface holding back arrow,
        // text input, and clear icon. The previous layout used a
        // separate IconButton sitting next to an OutlinedTextField,
        // which baseline-aligned poorly because OutlinedTextField
        // reserves space for a floating label that this UI doesn't
        // use, pushing the input lower than the back arrow.
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            color = MaterialTheme.colorScheme.surface,
            shape = RoundedCornerShape(24.dp),
        ) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onBack) {
                    Icon(
                        Icons.Default.ArrowBack, "Back",
                        tint = MaterialTheme.colorScheme.onSurface,
                    )
                }
                androidx.compose.foundation.text.BasicTextField(
                    value = query,
                    onValueChange = vm::setQuery,
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyMedium.copy(
                        color = MaterialTheme.colorScheme.onSurface,
                    ),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = {}),
                    cursorBrush = androidx.compose.ui.graphics.SolidColor(
                        MaterialTheme.colorScheme.primary,
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .focusRequester(focus)
                        .padding(vertical = 14.dp),
                    decorationBox = { inner ->
                        if (query.isEmpty()) {
                            Text(
                                "Search movies, series, channels",
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                        inner()
                    },
                )
                if (query.isNotEmpty()) {
                    IconButton(onClick = { vm.clear() }) {
                        Icon(
                            Icons.Default.Clear, "Clear",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }

        Box(Modifier.fillMaxSize()) {
            when {
                loading -> CircularProgressIndicator(
                    Modifier.align(Alignment.TopCenter).padding(top = 20.dp),
                    color = MaterialTheme.colorScheme.primary,
                )
                results == null && error != null -> com.khouch.phone.ui.common.ErrorState(error!!, onRetry = vm::retry, modifier = Modifier.align(Alignment.TopCenter))
                results == null && query.length >= 2 -> Text(
                    "Searching…",
                    Modifier.align(Alignment.TopCenter).padding(top = 20.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                results != null && results!!.movie.isEmpty() &&
                results!!.series.isEmpty() && results!!.live.isEmpty() &&
                results!!.disk.isEmpty() && results!!.people.isEmpty() && elsewhere.isEmpty() -> Text(
                    "No matches",
                    Modifier.align(Alignment.TopCenter).padding(top = 20.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                results != null -> ResultsList(results!!, onResult, onPerson, elsewhere) { tmdbOpen = it }
                else -> Text(
                    "Type to search",
                    Modifier.align(Alignment.TopCenter).padding(top = 20.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun ResultsList(
    res: SearchAllResponse,
    onResult: (String, HomeItem) -> Unit,
    onPerson: (String) -> Unit,
    elsewhere: List<com.khouch.core.data.model.TmdbCard>,
    onElsewhere: (com.khouch.core.data.model.TmdbCard) -> Unit,
) {
    LazyColumn(contentPadding = PaddingValues(bottom = 16.dp)) {
        // People the query names: first when it strongly names one person,
        // else after the title rows.
        val peopleRow: androidx.compose.foundation.lazy.LazyListScope.() -> Unit = {
            val people = res.people.distinctBy { it.name }
            if (people.isNotEmpty()) {
                item(key = "people_header") { SectionHeader("People", people.size) }
                item(key = "people") {
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        items(people, key = { it.name }) { p ->
                            com.khouch.phone.ui.detail.CastCard(p, onClick = { onPerson(p.name) })
                        }
                    }
                }
            }
        }
        if (res.peopleFirst) peopleRow()
        if (res.disk.isNotEmpty()) {
            item { SectionHeader("Disk", res.disk.size) }
            item { ResultRow(res.disk, "disk", onResult) }
        }
        if (res.movie.isNotEmpty()) {
            item { SectionHeader("Movies", res.movie.size) }
            item { ResultRow(res.movie, "movie", onResult) }
        }
        if (res.series.isNotEmpty()) {
            item { SectionHeader("Series", res.series.size) }
            item { ResultRow(res.series, "series", onResult) }
        }
        if (!res.peopleFirst) peopleRow()
        if (res.live.isNotEmpty()) {
            item { SectionHeader("Live channels", res.live.size) }
            // Tablet: channel rows centered at the form width.
            item { Box(Modifier.formWidth()) { LiveChannelList(res.live, onResult) } }
        }
        if (elsewhere.isNotEmpty()) {
            item { com.khouch.phone.ui.notify.ElsewhereRow("Not on Khouch yet", elsewhere, onElsewhere) }
        }
    }
}

@Composable
private fun SectionHeader(title: String, count: Int) {
    Row(
        Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            title,
            style = MaterialTheme.typography.titleMedium.display(),
            fontSize = 18.sp,
            color = MaterialTheme.colorScheme.onBackground,
        )
        Spacer(Modifier.width(8.dp))
        Text(
            "$count",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun ResultRow(
    items: List<HomeItem>,
    mode: String,
    onResult: (String, HomeItem) -> Unit,
) {
    LazyRow(
        contentPadding = PaddingValues(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(items) { item ->
            Column(
                Modifier
                    .width(124.dp)
                    .clickable { onResult(mode, item) },
            ) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .aspectRatio(2f / 3f)
                        .clip(RoundedCornerShape(6.dp))
                        .background(MaterialTheme.colorScheme.surface),
                ) {
                    com.khouch.phone.ui.common.PosterImage(
                        url = (item.poster ?: item.icon).tmdbSize("w342"),
                        title = item.name,
                        modifier = Modifier.fillMaxSize(),
                    )
                    item.usCert?.let { cert ->
                        Box(Modifier.align(Alignment.TopEnd).padding(4.dp)) {
                            CertBadge(cert)
                        }
                    }
                    // 4K badge: the server groups language/quality copies
                    // into one tile, so quality is per tile, not per name.
                    VariantLabels.qualityBadge(item.quality)?.let { q ->
                        Text(
                            q,
                            color = Color(0xFF14110A),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 0.06.em,
                            modifier = Modifier
                                .align(Alignment.TopStart)
                                .padding(4.dp)
                                .background(Color(0xFFD4A544).copy(alpha = 0.92f), RoundedCornerShape(3.dp))
                                .padding(horizontal = 4.dp, vertical = 2.dp),
                        )
                    }
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    item.name,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    lineHeight = 17.sp,
                )
                TileVariantLine(item)
            }
        }
    }
}

@Composable
private fun LiveChannelList(
    items: List<HomeItem>,
    onResult: (String, HomeItem) -> Unit,
) {
    Column {
        items.forEach { item ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .clickable { onResult("live", item) }
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier
                        .size(48.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(MaterialTheme.colorScheme.surface),
                ) {
                    AsyncImage(
                        model = item.icon,
                        contentDescription = item.name,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize().padding(4.dp),
                    )
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        item.name,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onBackground,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    // EPG-matched result — show the programme that put this
                    // channel in the results ("Now · FIFA World Cup 2026").
                    item.programme?.let { p ->
                        val startMs = p.startTs * 1000
                        val whenLabel = if (startMs <= System.currentTimeMillis()) "Now"
                        else java.text.SimpleDateFormat("EEE h:mm a", java.util.Locale.getDefault())
                            .format(java.util.Date(startMs))
                        Text(
                            "$whenLabel · ${p.title}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

// Under a movie/series tile: the full language name of the copy the tile
// opens ("Hindi", or a muted "Likely Hindi" for a guess) and "+N versions"
// when the title has other language/quality copies.
@Composable
private fun TileVariantLine(item: HomeItem) {
    val lang = VariantLabels.tileLang(item.langName, item.langGuessName, item.dubLang)
    val more = VariantLabels.moreVersions(item.variantCount)
    if (lang == null && more == null) return
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (lang != null) {
            Text(
                lang.text,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = if (lang.guessed) FontWeight.Normal else FontWeight.SemiBold,
                fontStyle = if (lang.guessed) androidx.compose.ui.text.font.FontStyle.Italic else null,
                color = if (lang.guessed) MaterialTheme.colorScheme.onSurfaceVariant else Color(0xFFD4A544),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
        }
        if (more != null) {
            if (lang != null) Text(" · ", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(
                more,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
