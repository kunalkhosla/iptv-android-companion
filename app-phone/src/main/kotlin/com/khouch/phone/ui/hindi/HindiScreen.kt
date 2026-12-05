package com.khouch.phone.ui.hindi

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.khouch.core.data.model.HomeRail
import com.khouch.core.data.repo.KhouchRepository
import com.khouch.phone.ui.home.HomeAction
import com.khouch.phone.ui.home.StreamCard
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.koin.androidx.compose.koinViewModel

// "Hindi" collection: server-prebuilt rails scoped to the Hindi title
// language, with a Movies/Series sub-toggle. Rails are cached per
// sub-mode so flipping the toggle back doesn't re-fetch. Tiles open
// the same movie/series detail screens as the home rails — the tile's
// mode is the sub-toggle value, NOT "hindi".
class HindiViewModel(private val repo: KhouchRepository) : ViewModel() {
    private val _subMode = MutableStateFlow("movie")
    val subMode = _subMode.asStateFlow()

    private val _rails = MutableStateFlow<Map<String, List<HomeRail>>>(emptyMap())
    val rails = _rails.asStateFlow()
    private val _loading = MutableStateFlow(false)
    val loading = _loading.asStateFlow()
    private val _error = MutableStateFlow<String?>(null)
    val error = _error.asStateFlow()

    fun setSubMode(mode: String) {
        if (_subMode.value == mode) return
        _subMode.value = mode
        load()
    }

    fun load() {
        val mode = _subMode.value
        if (_rails.value.containsKey(mode)) return
        viewModelScope.launch {
            _loading.value = true
            _error.value = null
            runCatching { repo.collection("hindi", mode) }
                // Only cache a ready response — a still-building index returns
                // ready=false with empty rails; caching that would stick a
                // blank list forever (containsKey guard blocks any refetch).
                .onSuccess { if (it.ready) _rails.value = _rails.value + (mode to it.rails) }
                .onFailure { _error.value = com.khouch.core.util.friendlyError(it) }
            _loading.value = false
        }
    }
}

@Composable
fun HindiContent(onAction: (HomeAction) -> Unit) {
    val vm: HindiViewModel = koinViewModel()
    val subMode by vm.subMode.collectAsState()
    val railsByMode by vm.rails.collectAsState()
    val loading by vm.loading.collectAsState()
    val error by vm.error.collectAsState()
    LaunchedEffect(Unit) { vm.load() }

    val rails = railsByMode[subMode]

    Column(Modifier.fillMaxSize()) {
        SubModeToggle(subMode = subMode, onSelect = vm::setSubMode)
        Box(Modifier.fillMaxSize()) {
            when {
                loading && rails == null -> CircularProgressIndicator(
                    Modifier.align(Alignment.Center),
                    color = MaterialTheme.colorScheme.primary,
                )
                rails != null -> RailList(rails = rails, mode = subMode, onAction = onAction)
                error != null -> com.khouch.phone.ui.common.ErrorState(error!!, onRetry = vm::load, modifier = Modifier.align(Alignment.Center))
                else -> Text(
                    "Nothing to show",
                    Modifier.align(Alignment.Center),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun SubModeToggle(subMode: String, onSelect: (String) -> Unit) {
    val options = listOf("Movies" to "movie", "Series" to "series")
    SingleChoiceSegmentedButtonRow(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        options.forEachIndexed { i, (label, value) ->
            SegmentedButton(
                selected = subMode == value,
                onClick = { onSelect(value) },
                shape = SegmentedButtonDefaults.itemShape(index = i, count = options.size),
            ) {
                Text(label)
            }
        }
    }
}

@Composable
private fun RailList(
    rails: List<HomeRail>,
    mode: String,
    onAction: (HomeAction) -> Unit,
) {
    LazyColumn(contentPadding = PaddingValues(bottom = 16.dp)) {
        items(rails) { rail ->
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    rail.title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onBackground,
                )
                if (rail.total > rail.items.size) {
                    Spacer(Modifier.width(8.dp))
                    Text(
                        "${rail.total}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(rail.items) { item ->
                    StreamCard(item) {
                        onAction(HomeAction.OpenDetail(mode, item.id, item.name))
                    }
                }
            }
        }
    }
}
