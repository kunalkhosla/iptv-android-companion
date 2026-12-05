package com.khouch.phone.ui.movienight

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.khouch.core.data.model.MovieNightOptions
import com.khouch.core.data.model.MovieNightRequest
import com.khouch.core.data.model.NightPick
import com.khouch.core.data.repo.KhouchRepository
import com.khouch.core.util.tmdbSize
import com.khouch.fonts.display
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.koin.androidx.compose.koinViewModel

data class MovieNightState(
    val options: MovieNightOptions? = null,
    val profiles: Set<String> = emptySet(),
    val runtime: Int? = null,
    val language: String? = null,
    val picks: List<NightPick>? = null,
    val shown: List<Long> = emptyList(),
    val busy: Boolean = false,
    val error: String? = null,
)

/** Kept by the nav entry, so Back from a picked film's page shows the same three. */
class MovieNightViewModel(private val repo: KhouchRepository) : ViewModel() {
    private val _state = MutableStateFlow(MovieNightState())
    val state = _state.asStateFlow()

    init { load() }

    fun load() {
        viewModelScope.launch {
            try {
                val o = repo.movieNightOptions()
                _state.update { it.copy(options = o, profiles = setOfNotNull(o.active), error = null) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _state.update { it.copy(error = "Couldn't load movie night.") }
            }
        }
    }

    // A changed choice voids the picks and what has been shown.
    private fun choose(change: (MovieNightState) -> MovieNightState) =
        _state.update { change(it).copy(picks = null, shown = emptyList(), error = null) }

    fun toggleProfile(id: String) = choose { it.copy(profiles = if (id in it.profiles) it.profiles - id else it.profiles + id) }
    fun setRuntime(m: Int?) = choose { it.copy(runtime = m) }
    fun setLanguage(code: String?) = choose { it.copy(language = code) }

    fun pick() {
        val s = _state.value
        if (s.busy || s.profiles.isEmpty()) return
        _state.update { it.copy(busy = true, error = null) }
        viewModelScope.launch {
            try {
                val r = repo.movieNight(MovieNightRequest(s.profiles.toList(), s.runtime, s.language, s.shown))
                _state.update { cur ->
                    // The choices changed while this was in flight: drop the answer.
                    if (cur.profiles != s.profiles || cur.runtime != s.runtime || cur.language != s.language) cur.copy(busy = false)
                    else cur.copy(busy = false, picks = r.picks, shown = (if (r.wrapped) emptyList() else s.shown) + r.picks.map { it.id })
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _state.update { it.copy(busy = false, error = "Couldn't pick films just now.") }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun MovieNightScreen(onOpenMovie: (Long, String) -> Unit, onBack: () -> Unit) {
    val vm: MovieNightViewModel = koinViewModel()
    val s by vm.state.collectAsState()
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Movie night", style = MaterialTheme.typography.titleLarge.display()) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.Default.ArrowBack, contentDescription = "Back") } },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            )
        },
        containerColor = MaterialTheme.colorScheme.background,
    ) { pv ->
        Box(Modifier.fillMaxSize().padding(pv), contentAlignment = Alignment.TopCenter) {
            Column(
                Modifier.widthIn(max = 640.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val o = s.options
                if (o == null) {
                    Text(s.error ?: "Loading…", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (s.error != null) Button(onClick = { vm.load() }) { Text("Retry") }
                    return@Column
                }
                Label("Who's watching")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (p in o.profiles) FilterChip(selected = p.id in s.profiles, onClick = { vm.toggleProfile(p.id) }, label = { Text(p.nick) })
                }
                Label("Length")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (m in listOf<Int?>(null) + o.runtimes) {
                        FilterChip(selected = s.runtime == m, onClick = { vm.setRuntime(m) }, label = { Text(if (m == null) "Any" else "Under $m min") })
                    }
                }
                Label("Language")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = s.language == null, onClick = { vm.setLanguage(null) }, label = { Text("Any") })
                    for (l in o.languages) FilterChip(selected = s.language == l.code, onClick = { vm.setLanguage(l.code) }, label = { Text(l.label) })
                }
                Button(onClick = { vm.pick() }, enabled = !s.busy && s.profiles.isNotEmpty(), modifier = Modifier.fillMaxWidth()) {
                    Text(if (s.busy) "Picking…" else if (s.picks.isNullOrEmpty()) "Pick three" else "Three others")
                }
                s.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                if (s.picks?.isEmpty() == true) {
                    Text("Nothing fits. Try a longer runtime or any language.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                val picks = s.picks.orEmpty()
                if (picks.isNotEmpty()) {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        for (p in picks) PickTile(p, Modifier.weight(1f)) { onOpenMovie(p.id, p.name) }
                        repeat(3 - picks.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
        }
    }
}

@Composable
private fun Label(text: String) =
    Text(text, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp))

@Composable
private fun PickTile(p: NightPick, modifier: Modifier, onClick: () -> Unit) {
    Column(modifier.clickable(onClick = onClick)) {
        Box(Modifier.fillMaxWidth().aspectRatio(2f / 3f).clip(RoundedCornerShape(6.dp))) {
            com.khouch.phone.ui.common.PosterImage(url = p.poster.tmdbSize("w342"), title = p.name, modifier = Modifier.fillMaxSize())
        }
        Text(p.name, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurface)
        Text(
            listOfNotNull(p.runtime?.let { "$it min" }, p.usCert, p.rating?.let { "★ $it" }).joinToString(" · "),
            fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2,
        )
    }
}
