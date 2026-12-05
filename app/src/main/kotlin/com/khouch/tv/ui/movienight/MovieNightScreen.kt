package com.khouch.tv.ui.movienight

import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.tv.material3.Card
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.Surface
import androidx.tv.material3.SurfaceDefaults
import androidx.tv.material3.Text
import com.khouch.tv.data.model.MovieNightOptions
import com.khouch.tv.data.model.MovieNightRequest
import com.khouch.tv.data.model.NightPick
import com.khouch.tv.data.repo.KhouchRepository
import com.khouch.tv.ui.common.KeepVisibleScroll
import com.khouch.tv.ui.common.PanelImage
import com.khouch.tv.ui.common.trapHorizontalFocus
import com.khouch.tv.ui.notify.ActionCard
import com.khouch.tv.ui.notify.FocusOnOpen
import com.khouch.tv.ui.theme.KhouchColors
import com.khouch.tv.ui.theme.TvDimens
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

/** Kept by the nav entry, so BACK from a picked film's page shows the same three. */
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

@Composable
fun MovieNightScreen(onOpenMovie: (Long) -> Unit, onBack: () -> Unit) {
    val vm: MovieNightViewModel = koinViewModel()
    val s by vm.state.collectAsState()
    val first = remember { FocusRequester() }
    // The film opened from here: BACK from its page returns to its card.
    var opened by rememberSaveable { mutableStateOf<Long?>(null) }
    val openedFocus = remember { FocusRequester() }
    BackHandler { onBack() }
    Surface(modifier = Modifier.fillMaxSize(), colors = SurfaceDefaults.colors(containerColor = KhouchColors.Bg, contentColor = KhouchColors.Fg)) {
        KeepVisibleScroll { restore ->
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = TvDimens.SafeH, vertical = TvDimens.SafeV),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text("Movie night", fontSize = 28.sp, style = com.khouch.tv.ui.theme.KhouchDisplay)
                val o = s.options
                if (o == null) {
                    Text(s.error ?: "Loading…", color = KhouchColors.FgDim, fontSize = 16.sp)
                    if (s.error != null) ActionCard("Retry", Modifier.focusRequester(first)) { vm.load() }
                    FocusOnOpen(first, s.error)
                    return@Column
                }
                ChoiceRow("Who's watching", restore) {
                    items(o.profiles, key = { it.id }) { p ->
                        ActionCard(p.nick, if (p == o.profiles.first()) Modifier.focusRequester(first) else Modifier, primary = p.id in s.profiles) {
                            vm.toggleProfile(p.id)
                        }
                    }
                }
                ChoiceRow("Length", restore) {
                    items(listOf<Int?>(null) + o.runtimes) { m ->
                        ActionCard(if (m == null) "Any" else "Under $m min", primary = s.runtime == m) { vm.setRuntime(m) }
                    }
                }
                ChoiceRow("Language", restore) {
                    items(listOf<Pair<String?, String>>(null to "Any") + o.languages.map { it.code to it.label }) { (code, label) ->
                        ActionCard(label, primary = s.language == code) { vm.setLanguage(code) }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    ActionCard(
                        when {
                            s.busy -> "Picking…"
                            s.picks.isNullOrEmpty() -> "Pick three"
                            else -> "Three others"
                        },
                        primary = true,
                    ) { vm.pick() }
                    val note = s.error ?: when {
                        s.profiles.isEmpty() -> "Choose who's watching."
                        s.picks?.isEmpty() == true -> "Nothing fits. Try a longer runtime or any language."
                        else -> null
                    }
                    if (note != null) Text(note, color = KhouchColors.FgDim, fontSize = 15.sp)
                }
                val picks = s.picks.orEmpty()
                if (picks.isNotEmpty()) {
                    Spacer(Modifier.height(4.dp))
                    Row(Modifier.trapHorizontalFocus(), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                        for (p in picks) {
                            PickCard(p, if (p.id == opened) Modifier.focusRequester(openedFocus) else Modifier) {
                                opened = p.id
                                onOpenMovie(p.id)
                            }
                        }
                    }
                }
                val returning = remember { opened != null && s.picks?.any { it.id == opened } == true }
                FocusOnOpen(if (returning) openedFocus else first, o.profiles.size)
            }
        }
    }
}

@Composable
private fun ChoiceRow(
    label: String,
    // Horizontal rows keep the platform's scroll rule, not the page's vertical one.
    restore: @Composable (@Composable () -> Unit) -> Unit,
    chips: androidx.compose.foundation.lazy.LazyListScope.() -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, fontSize = 15.sp, color = KhouchColors.FgDim, modifier = Modifier.width(140.dp))
        restore {
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(4.dp),
                modifier = Modifier.trapHorizontalFocus(), content = chips,
            )
        }
    }
}

@Composable
private fun PickCard(p: NightPick, modifier: Modifier, onClick: () -> Unit) {
    Card(
        onClick = onClick,
        colors = CardDefaults.colors(containerColor = KhouchColors.Bg2, contentColor = KhouchColors.Fg, focusedContainerColor = KhouchColors.Bg3, focusedContentColor = KhouchColors.Fg),
        border = com.khouch.tv.ui.common.KhouchCardBorder(),
        scale = com.khouch.tv.ui.common.KhouchCardScale(1.05f),
        modifier = modifier.width(150.dp),
    ) {
        Column {
            Box(Modifier.fillMaxWidth().aspectRatio(2f / 3f).clip(RoundedCornerShape(8.dp)).background(KhouchColors.Bg3)) {
                PanelImage(url = p.poster, fallbackText = p.name, modifier = Modifier.fillMaxSize())
            }
            Column(Modifier.padding(8.dp)) {
                Text(p.name, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    listOfNotNull(p.runtime?.let { "$it min" }, p.usCert, p.rating?.let { "★ $it" }).joinToString(" · "),
                    fontSize = 11.sp, color = KhouchColors.FgDim, maxLines = 1,
                )
            }
        }
    }
}
