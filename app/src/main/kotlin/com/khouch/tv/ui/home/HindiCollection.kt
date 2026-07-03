package com.khouch.tv.ui.home

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewModelScope
import androidx.tv.material3.Card
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.Text
import com.khouch.tv.data.model.CollectionResponse
import com.khouch.tv.data.repo.KhouchRepository
import com.khouch.tv.ui.theme.KhouchColors
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.koin.androidx.compose.koinViewModel

class HindiCollectionViewModel(internal val repo: KhouchRepository) : ViewModel() {
    // Movies / Series sub-toggle, defaulting to Movies. Distinct from
    // MainScreen's top-level mode ("hindi") — this drives which language
    // collection we fetch AND how tiles route into the detail screens.
    private val _subMode = MutableStateFlow("movie")
    val subMode = _subMode.asStateFlow()

    private val _collection = MutableStateFlow<CollectionResponse?>(null)
    val collection = _collection.asStateFlow()
    private val _loading = MutableStateFlow(true)
    val loading = _loading.asStateFlow()
    private val _error = MutableStateFlow<String?>(null)
    val error = _error.asStateFlow()

    fun setSubMode(mode: String) {
        if (mode == _subMode.value) return
        _subMode.value = mode
        load()
    }

    fun load() {
        val mode = _subMode.value
        viewModelScope.launch {
            _loading.value = true
            runCatching { repo.collection("hindi", mode) }
                .onSuccess { _collection.value = it; _error.value = null }
                .onFailure { _error.value = "Couldn't load — ${it.message}" }
            _loading.value = false
            // Prewarm the other sub-mode so flipping the toggle is
            // instant (repo.collection is 5-min cache-backed).
            val other = if (mode == "movie") "series" else "movie"
            launch { runCatching { repo.collection("hindi", other) } }
        }
    }
}

@Composable
fun HindiCollection(
    onPlay: (mode: String, id: Int) -> Unit,
    onOpenDetail: (mode: String, id: Int) -> Unit,
) {
    val vm: HindiCollectionViewModel = koinViewModel()
    val subMode by vm.subMode.collectAsState()
    val collection by vm.collection.collectAsState()
    val loading by vm.loading.collectAsState()
    val error by vm.error.collectAsState()

    // Reload on every RESUME (and on sub-mode change via setSubMode) so
    // navigating back from a detail picks up state changes. Cache-backed
    // so an unchanged collection returns without a network round-trip.
    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(lifecycleOwner) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            vm.load()
        }
    }

    val railFocus = remember { FocusRequester() }
    LaunchedEffect(subMode, collection?.rails?.size) {
        if ((collection?.rails?.size ?: 0) > 0) runCatching { railFocus.requestFocus() }
    }

    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    val backScope = androidx.compose.runtime.rememberCoroutineScope()
    val scrolled by remember(listState) {
        androidx.compose.runtime.derivedStateOf {
            listState.firstVisibleItemIndex > 0 ||
                listState.firstVisibleItemScrollOffset > 0
        }
    }
    BackHandler(enabled = scrolled) {
        backScope.launch { listState.scrollToItem(0) }
    }

    LazyColumn(
        state = listState,
        contentPadding = PaddingValues(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(28.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        item("subtoggle") {
            SubModeToggle(subMode = subMode, onSelect = { vm.setSubMode(it) })
        }

        val payload = collection
        if (payload == null && loading) {
            item("loading") {
                Box(
                    modifier = Modifier.fillMaxWidth().padding(48.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text("Loading Hindi ${subMode}s…", color = KhouchColors.FgDim)
                }
            }
        } else if (error != null && payload == null) {
            item("error") {
                Box(
                    modifier = Modifier.fillMaxWidth().padding(48.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(error.orEmpty(), color = KhouchColors.Accent)
                }
            }
        } else if (payload != null && payload.rails.isEmpty()) {
            item("empty") {
                Box(
                    modifier = Modifier.fillMaxWidth().padding(48.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        "No Hindi ${subMode}s available.",
                        color = KhouchColors.FgDim,
                        fontSize = 13.sp,
                    )
                }
            }
        } else if (payload != null) {
            itemsIndexed(payload.rails) { idx, rail ->
                RailView(
                    rail = rail,
                    focusRequester = if (idx == 0) railFocus else null,
                    // CRITICAL: route the tile through the sub-toggle's
                    // mode (movie / series), NOT "hindi", so NavGraph's
                    // onOpenDetail when-branch knows which detail screen
                    // to open.
                    onClick = { onOpenDetail(subMode, it.id) },
                )
            }
        }
    }
}

// Movies / Series sub-toggle. Two focusable chips styled like
// MainScreen's ModeChip — Accent fill when selected, white focus.
@Composable
private fun SubModeToggle(subMode: String, onSelect: (String) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(start = 24.dp, top = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        SubModeChip("movie", "Movies", subMode, onSelect)
        SubModeChip("series", "Series", subMode, onSelect)
    }
}

@Composable
private fun SubModeChip(
    id: String,
    label: String,
    activeMode: String,
    onSelect: (String) -> Unit,
) {
    val isActive = id == activeMode
    Card(
        onClick = { onSelect(id) },
        colors = CardDefaults.colors(
            containerColor = if (isActive) KhouchColors.Accent else Color.Transparent,
            contentColor = if (isActive) Color.White else KhouchColors.FgDim,
            focusedContainerColor = if (isActive) KhouchColors.Accent else KhouchColors.Bg3,
            focusedContentColor = Color.White,
        ),
        border = com.khouch.tv.ui.common.KhouchCardBorder(corner = 18.dp),
    ) {
        Text(
            label,
            fontSize = 14.sp,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
        )
    }
}

// Local LazyListScope.itemsIndexed for our Rail type — HomeRails' copy
// is private to that file, so mirror the small helper here.
private inline fun androidx.compose.foundation.lazy.LazyListScope.itemsIndexed(
    items: List<com.khouch.tv.data.model.HomeRail>,
    crossinline content: @Composable (Int, com.khouch.tv.data.model.HomeRail) -> Unit,
) {
    items(items.size, key = { i -> "hrail:" + items[i].title }) { i ->
        content(i, items[i])
    }
}
