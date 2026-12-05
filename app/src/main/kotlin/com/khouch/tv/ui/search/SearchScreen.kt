package com.khouch.tv.ui.search

import com.khouch.tv.variants.VariantChoiceMemory
import com.khouch.tv.variants.VariantLabels

import android.app.Activity
import android.content.Intent
import android.speech.RecognizerIntent
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyHorizontalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.foundation.layout.imePadding
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.tv.material3.Card
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.Surface
import androidx.tv.material3.SurfaceDefaults
import androidx.tv.material3.Text
import com.khouch.tv.data.model.Stream
import com.khouch.tv.data.repo.KhouchRepository
import com.khouch.tv.ui.common.PanelImage
import com.khouch.tv.ui.theme.KhouchColors
import com.khouch.tv.ui.theme.TvDimens
import com.khouch.tv.ui.main.isKidProfile
import com.khouch.tv.ui.common.KhouchCardBorder
import com.khouch.tv.ui.common.KhouchCardScale
import com.khouch.tv.ui.common.focusBorder
import com.khouch.tv.ui.common.trapHorizontalFocus
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.koin.androidx.compose.koinViewModel

class SearchViewModel(private val repo: KhouchRepository) : ViewModel() {
    private val _query = MutableStateFlow("")
    val query = _query.asStateFlow()
    private val _results = MutableStateFlow<Map<String, List<Stream>>>(emptyMap())
    val results = _results.asStateFlow()
    private val _people = MutableStateFlow(com.khouch.tv.data.model.SearchPeopleResponse())
    val people = _people.asStateFlow()
    private val _busy = MutableStateFlow(false)
    val busy = _busy.asStateFlow()

    private val _failed = MutableStateFlow(false)
    val failed = _failed.asStateFlow()

    private var debounce: Job? = null

    fun setQuery(q: String) {
        _query.value = q
        debounce?.cancel()
        if (q.isBlank()) { searchJob?.cancel(); _busy.value = false; _results.value = emptyMap(); _people.value = com.khouch.tv.data.model.SearchPeopleResponse(); return }
        debounce = viewModelScope.launch {
            delay(600)
            run(q)
        }
    }

    // Restore after process death: skip the typing debounce and set
    // busy synchronously so the UI shows "Searching…" instead of a
    // false "No matches" while the results repopulate.
    fun restore(q: String) {
        if (q.isBlank()) return
        _query.value = q
        run(q)
    }

    // The running search: a newer query cancels it, so a slow older one can't
    // overwrite newer results.
    private var searchJob: Job? = null

    private fun run(q: String) {
        searchJob?.cancel()
        if (q.isBlank()) {
            _busy.value = false
            _results.value = emptyMap()
            _people.value = com.khouch.tv.data.model.SearchPeopleResponse()
            return
        }
        _busy.value = true
        searchJob = viewModelScope.launch {
            // People are extra (fetched alongside): a failure just leaves the row out.
            val pplCall = async { runCatching { repo.searchPeople(q) }.getOrNull() }
            val out = mutableMapOf<String, List<Stream>>()
            var errors = 0
            for (mode in listOf("movie", "series", "live")) {
                runCatching { repo.search(mode, q) }
                    .onSuccess { out[mode] = it.take(120) }
                    .onFailure { errors++ }
            }
            val ppl = pplCall.await() ?: com.khouch.tv.data.model.SearchPeopleResponse()
            ensureActive() // runCatching swallows cancellation: never publish a superseded query
            _failed.value = errors > 0
            _people.value = ppl
            _results.value = out
            _busy.value = false
        }
    }
}

@Composable
fun SearchScreen(
    onPlay: (mode: String, id: Int) -> Unit,
    onOpenDetail: (mode: String, id: Int) -> Unit,
    onBack: () -> Unit,
    onPerson: (name: String) -> Unit = {},
) {
    val vm: SearchViewModel = koinViewModel()
    // Local text state — decoupled from the ViewModel so every keystroke
    // only recomposes the text field, not the results grid below it.
    // Seeded from the ViewModel (which survives on the back stack) so
    // returning from a result doesn't blank the query + hide the results;
    // rememberSaveable additionally covers process death.
    var localQuery by rememberSaveable { mutableStateOf(vm.query.value) }
    val results by vm.results.collectAsState()
    val peopleRes by vm.people.collectAsState()
    val people = remember(peopleRes) { peopleRes.people.distinctBy { it.name } }
    val busy by vm.busy.collectAsState()
    val failed by vm.failed.collectAsState()
    val repo: KhouchRepository = org.koin.compose.koinInject()
    val profile by repo.profile.collectAsState()
    val kid = isKidProfile(profile)
    val fieldFocus = remember { FocusRequester() }
    val resultsFocus = remember { FocusRequester() }
    val micFocus = remember { FocusRequester() }
    // The result last opened ("mode:id"), so BACK from its detail lands on that tile
    // rather than the first one. Saveable: the Search entry leaves composition while
    // the detail is on top and NavHost hands this back on return.
    var lastOpened by rememberSaveable { mutableStateOf<String?>(null) }
    val lastOpenedFocus = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    // True only when this composition started with a retained query —
    // i.e. we came back from a result (or process death), not a fresh
    // visit. Drives whether focus goes to the field or the grid.
    val returnedWithQuery = remember { localQuery.isNotBlank() }
    LaunchedEffect(Unit) {
        // After process death the ViewModel is fresh but the saved query
        // survived — re-run the search so the results repopulate.
        if (localQuery.isNotBlank() && vm.query.value.isBlank()) vm.restore(localQuery)
        if (!returnedWithQuery) fieldFocus.requestFocus()
    }
    // Land focus on the results grid when returning with a query, so the
    // IME doesn't pop back over the retained results. Keyed on the grid
    // actually being composed: LazyColumn children are subcomposed during
    // measure, so a request fired straight from the entry effect lands on
    // an empty focus group and silently no-ops. One-shot per entry —
    // fresh typing must never have focus stolen when results appear.
    var gridFocused by remember { mutableStateOf(false) }
    val gridShown = localQuery.isNotBlank() && (people.isNotEmpty() || results.values.any { it.isNotEmpty() })
    LaunchedEffect(gridShown) {
        if (gridShown && returnedWithQuery && !gridFocused) {
            gridFocused = true
            withFrameNanos {}
            withFrameNanos {}
            // The opened tile first (it attaches once its row is composed; retry a few
            // frames), else the grid, else the field.
            var landed = false
            if (lastOpened != null) {
                for (attempt in 0 until 10) {
                    if (runCatching { lastOpenedFocus.requestFocus() }.isSuccess) { landed = true; break }
                    withFrameNanos {}
                }
            }
            if (!landed) {
                runCatching { resultsFocus.requestFocus() }
                    .onFailure { runCatching { fieldFocus.requestFocus() } }
            }
        }
    }
    // Voice submits a query with no keypress, so once its results land, move
    // focus onto the grid (same deferred, grid-composed timing as above) —
    // otherwise focus is stranded on the mic while "Searching…" shows.
    var awaitingVoiceResults by remember { mutableStateOf(false) }
    LaunchedEffect(gridShown, awaitingVoiceResults) {
        if (gridShown && awaitingVoiceResults) {
            awaitingVoiceResults = false
            withFrameNanos {}
            withFrameNanos {}
            runCatching { resultsFocus.requestFocus() }
                .onFailure { runCatching { fieldFocus.requestFocus() } }
        }
    }

    fun jumpToResults() {
        keyboard?.hide()
        runCatching { resultsFocus.requestFocus() }
    }

    // Voice search: the remote's mic (via the on-screen mic button) runs
    // Android's speech recognizer and drops the transcript into the same
    // query flow — so a spoken conversational query ("funny movies for the
    // kids") also gets the server's Claude NL-search fallback for free.
    val context = LocalContext.current
    val voiceLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val spoken = result.data
                ?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
                ?.firstOrNull()
                ?.trim()
            if (!spoken.isNullOrBlank()) {
                localQuery = spoken
                vm.setQuery(spoken)
                keyboard?.hide()
                awaitingVoiceResults = true // focus the grid once results land
            }
        }
    }
    fun startVoice() {
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PROMPT, "Speak to search")
        }
        runCatching { voiceLauncher.launch(intent) }.onFailure {
            Toast.makeText(context, "Voice search isn't available on this device", Toast.LENGTH_SHORT).show()
        }
    }
    // With the on-screen keyboard up, BACK first dismisses it and lands focus on
    // the results (or clears focus when there are none); the next BACK leaves.
    // The IME state is read from the view's current insets at BACK time: Compose's
    // WindowInsets.isImeVisible stayed true after the keyboard closed (this activity
    // isn't edge-to-edge), so BACK never left Search once the keyboard had been up.
    // (On API < 30 the compat IME flag is a heuristic; a miss only means BACK leaves
    // directly, and a visible TV IME consumes BACK itself anyway.)
    val rootView = androidx.compose.ui.platform.LocalView.current
    BackHandler {
        val imeVisible = androidx.core.view.ViewCompat.getRootWindowInsets(rootView)
            ?.isVisible(androidx.core.view.WindowInsetsCompat.Type.ime()) == true
        if (imeVisible) {
            keyboard?.hide()
            if (gridShown) runCatching { resultsFocus.requestFocus() } else focusManager.clearFocus()
        } else onBack()
    }

    Surface(
        modifier = Modifier.fillMaxSize(),
        colors = SurfaceDefaults.colors(
            containerColor = KhouchColors.Bg,
            contentColor = KhouchColors.Fg,
        ),
    ) {
        // Side padding goes on each child, not the Column: the result rails span the full
        // width (contentPadding) so tiles scroll off the screen edge, not cut at the inset.
        val side = Modifier.padding(horizontal = TvDimens.SafeH)
        Column(modifier = Modifier.fillMaxSize().imePadding().padding(vertical = TvDimens.SafeV)) {
            Text("Search", color = KhouchColors.Fg, fontSize = 26.sp, style = com.khouch.tv.ui.theme.KhouchDisplay, modifier = side)
            Spacer(Modifier.height(10.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = side.fillMaxWidth(),
            ) {
                BasicTextField(
                    value = localQuery,
                    onValueChange = { localQuery = it; vm.setQuery(it) },
                    singleLine = true,
                    textStyle = TextStyle(color = KhouchColors.Fg, fontSize = 22.sp, fontFamily = com.khouch.tv.ui.theme.Manrope, lineHeight = com.khouch.fonts.KhouchFonts.BodyLineHeight),
                    cursorBrush = SolidColor(KhouchColors.Accent),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { jumpToResults() }),
                    modifier = Modifier
                        .weight(1f)
                        .focusBorder(corner = 4.dp)
                        .background(KhouchColors.Bg3)
                        .padding(horizontal = 16.dp, vertical = 14.dp)
                        .focusRequester(fieldFocus)
                        .onPreviewKeyEvent { e ->
                            if (e.type == KeyEventType.KeyDown && e.key == Key.DirectionDown) {
                                jumpToResults(); true
                            } else if (e.type == KeyEventType.KeyDown && e.key == Key.DirectionRight) {
                                // The IME captures D-pad keys, so route right to the
                                // mic explicitly (same reason down is intercepted).
                                runCatching { micFocus.requestFocus() }; true
                            } else false
                        },
                )
                Spacer(Modifier.width(12.dp))
                Card(
                    onClick = { startVoice() },
                    colors = com.khouch.tv.ui.common.chipColors(),
                    border = com.khouch.tv.ui.common.KhouchChipBorder(),
                    modifier = Modifier.size(52.dp).focusRequester(micFocus),
                ) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text("🎤", fontSize = 22.sp)
                    }
                }
            }
            Spacer(Modifier.height(12.dp))

            when {
                busy && results.isEmpty() -> Text("Searching…", color = KhouchColors.FgDim, modifier = side)
                localQuery.isBlank() -> Text(
                    if (kid) "Type or press the mic to search movies and series."
                    else "Type or press the mic to search movies, series and live channels.",
                    color = KhouchColors.FgDim, fontSize = 14.sp, modifier = side,
                )
                failed && people.isEmpty() && results.values.all { it.isEmpty() } -> Text(
                    "Search is not available right now. Check your connection and try again.",
                    color = KhouchColors.FgDim, fontSize = 14.sp, modifier = side,
                )
                people.isEmpty() && results.values.all { it.isEmpty() } -> Text(
                    "No results for \u201C$localQuery\u201D", color = KhouchColors.FgDim, fontSize = 14.sp, modifier = side,
                )
                else -> {
                    // Saveable so an expanded "See all" grid is still expanded on return.
                    val expanded = rememberSaveable(
                        saver = listSaver(
                            save = { m -> m.filterValues { it }.keys.toList() },
                            restore = { keys -> mutableStateMapOf<String, Boolean>().apply { keys.forEach { put(it, true) } } },
                        ),
                    ) { mutableStateMapOf<String, Boolean>() }
                    val modeOrder = searchModeOrder(kid)
                    val modeLabel = mapOf("live" to "Live", "movie" to "Movies", "series" to "Series")
                    val previewCount = 8
                    LazyColumn(
                        contentPadding = PaddingValues(bottom = 48.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .focusRequester(resultsFocus)
                            .focusGroup(),
                    ) {
                        // People the query names: first when it strongly names one
                        // person, else after the title rows (before Live).
                        val peopleRow: androidx.compose.foundation.lazy.LazyListScope.() -> Unit = {
                            if (people.isNotEmpty()) {
                                item(key = "header_people") {
                                    Row(verticalAlignment = Alignment.CenterVertically, modifier = side.fillMaxWidth()) {
                                        Text("People", color = KhouchColors.Fg, fontSize = 18.sp)
                                        Text("  ·  ${people.size}", color = KhouchColors.FgDim, fontSize = 14.sp)
                                    }
                                }
                                item(key = "results_people") {
                                    LazyRow(
                                        contentPadding = PaddingValues(horizontal = TvDimens.SafeH, vertical = 10.dp),
                                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                                        modifier = Modifier.fillMaxWidth().trapHorizontalFocus(),
                                    ) {
                                        items(people, key = { it.name }) { p ->
                                            val k = "person:${p.name}"
                                            com.khouch.tv.ui.detail.CastCard(
                                                p,
                                                onClick = { lastOpened = k; onPerson(p.name) },
                                                modifier = if (lastOpened == k) Modifier.focusRequester(lastOpenedFocus) else Modifier,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        if (peopleRes.peopleFirst) peopleRow()
                        modeOrder.forEach { mode ->
                            if (mode == "live" && !peopleRes.peopleFirst) peopleRow()
                            val items = results[mode].orEmpty()
                            if (items.isEmpty()) return@forEach
                            val isExpanded = expanded[mode] == true
                            val label = modeLabel[mode] ?: mode
                            val tileH = if (mode == "live") 100.dp else TvDimens.PosterTileWidth * 1.5f
                            item(key = "header_$mode") {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = side.fillMaxWidth(),
                                ) {
                                    Text(label, color = KhouchColors.Fg, fontSize = 18.sp)
                                    Text("  ·  ${items.size}", color = KhouchColors.FgDim, fontSize = 14.sp)
                                    Spacer(Modifier.weight(1f))
                                    if (items.size > previewCount) {
                                        androidx.tv.material3.Button(
                                            onClick = { expanded[mode] = !isExpanded },
                                            colors = com.khouch.tv.ui.common.secondaryButtonColors(contentColor = KhouchColors.FgDim),
                                        ) {
                                            Text(
                                                if (isExpanded) "Show less" else "See all ${items.size}",
                                                fontSize = 14.sp,
                                            )
                                        }
                                    }
                                }
                            }
                            item(key = "results_$mode") {
                                val tileMod: (Stream) -> Modifier = { s ->
                                    if (lastOpened == "$mode:${s.id}") Modifier.focusRequester(lastOpenedFocus) else Modifier
                                }
                                val open: (Stream) -> Unit = { s ->
                                    lastOpened = "$mode:${s.id}"
                                    if (mode == "live") onPlay(mode, s.id.toInt())
                                    // The tile is the title's primary copy; a copy
                                    // picked in "Watch in" earlier this session wins.
                                    else onOpenDetail(mode, VariantChoiceMemory.resolve(mode, s.id, s.variants.map { it.id }).toInt())
                                }
                                if (isExpanded) {
                                    val expandRows = if (mode == "live") 3 else 2
                                    val cell = tileH + 20.dp
                                    LazyHorizontalGrid(
                                        rows = GridCells.Fixed(expandRows),
                                        contentPadding = PaddingValues(horizontal = TvDimens.SafeH, vertical = 10.dp),
                                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                                        verticalArrangement = Arrangement.spacedBy(12.dp),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(cell * expandRows)
                                            .trapHorizontalFocus(),
                                    ) {
                                        gridItems(items, key = { it.id }) { s -> ResultTile(s, mode, tileMod(s)) { open(s) } }
                                    }
                                } else {
                                    LazyRow(
                                        contentPadding = PaddingValues(horizontal = TvDimens.SafeH, vertical = 10.dp),
                                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(tileH + 20.dp)
                                            .trapHorizontalFocus(),
                                    ) {
                                        items(items.take(previewCount), key = { it.id }) { s ->
                                            ResultTile(s, mode, tileMod(s)) { open(s) }
                                        }
                                    }
                                }
                            }
                        }
                        if ("live" !in modeOrder && !peopleRes.peopleFirst) peopleRow()
                    }
                }
            }
        }
    }
}

@Composable
private fun ResultTile(stream: Stream, mode: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    // Live channels render as a WIDE horizontal card (logo + full name)
    // instead of a narrow poster tile — channel names ("Star Sports 1
    // Hindi HD") don't fit a 140dp 2-line clamp and got cut after a few
    // chars. Movies/series keep the 2:3 poster tile.
    if (mode == "live") {
        LiveResultTile(stream, modifier, onClick)
        return
    }
    var focused by remember { mutableStateOf(false) }
    Card(
        onClick = onClick,
        colors = CardDefaults.colors(
            containerColor = KhouchColors.Bg2,
            contentColor = KhouchColors.Fg,
            focusedContainerColor = KhouchColors.Bg3,
        ),
        border = KhouchCardBorder(corner = 10.dp),
        glow = com.khouch.tv.ui.common.KhouchCardGlow(),
        scale = KhouchCardScale(),
        modifier = modifier.width(TvDimens.PosterTileWidth).onFocusChanged { focused = it.isFocused },
    ) {
        Column {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(2f / 3f)
                    .clip(RoundedCornerShape(topStart = 8.dp, topEnd = 8.dp)),
            ) {
                // TMDB poster first, then the panel icon (often blank for
                // VOD); none / a failed load = a generated title card.
                com.khouch.tv.ui.common.PosterImage(
                    url = stream.poster ?: stream.icon,
                    title = stream.name,
                    modifier = Modifier.fillMaxSize(),
                )
                // 4K badge: the server groups language/quality copies into
                // one tile, so quality is per tile now, not in the name.
                VariantLabels.qualityBadge(stream.quality)?.let { q ->
                    Text(
                        q,
                        color = KhouchColors.OnAccent,
                        fontSize = 11.sp,
                        fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
                        letterSpacing = 0.06.em,
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(6.dp)
                            .background(
                                KhouchColors.Accent2.copy(alpha = 0.92f),
                                RoundedCornerShape(3.dp),
                            )
                            .padding(horizontal = 5.dp, vertical = 2.dp),
                    )
                }
                // Bottom band: the copy's full language name ("Hindi", a muted
                // "Likely Hindi" for a guess) and "+N versions", always shown;
                // the title joins it while focused.
                val lang = VariantLabels.tileLang(stream.langName, stream.langGuessName, stream.dubLang)
                val more = VariantLabels.moreVersions(stream.variantCount)
                if (focused || lang != null || more != null) {
                    Column(
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .fillMaxWidth()
                            // Steep scrim: the label sits over poster art and title logos.
                            .background(androidx.compose.ui.graphics.Brush.verticalGradient(listOf(androidx.compose.ui.graphics.Color.Transparent, androidx.compose.ui.graphics.Color(0xD9000000), androidx.compose.ui.graphics.Color(0xF2000000))))
                            .padding(start = 8.dp, end = 8.dp, top = 28.dp, bottom = 8.dp),
                    ) {
                        if (focused) {
                            Text(stream.name, color = androidx.compose.ui.graphics.Color.White, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        if (lang != null) {
                            Text(
                                lang.text,
                                color = if (lang.guessed) KhouchColors.FgDim else KhouchColors.Accent2,
                                fontSize = 13.sp,
                                fontWeight = if (lang.guessed) androidx.compose.ui.text.font.FontWeight.Normal else androidx.compose.ui.text.font.FontWeight.Bold,
                                fontStyle = if (lang.guessed) androidx.compose.ui.text.font.FontStyle.Italic else null,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (more != null) {
                            Text(more, color = KhouchColors.FgDim, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LiveResultTile(stream: Stream, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Card(
        onClick = onClick,
        colors = CardDefaults.colors(
            containerColor = KhouchColors.Bg2,
            contentColor = KhouchColors.Fg,
            focusedContainerColor = KhouchColors.Bg3,
        ),
        border = KhouchCardBorder(corner = 10.dp),
        glow = com.khouch.tv.ui.common.KhouchCardGlow(),
        scale = KhouchCardScale(),
        modifier = modifier.width(300.dp).height(100.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxSize().padding(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(56.dp)
                    .clip(RoundedCornerShape(6.dp)),
            ) {
                PanelImage(
                    url = stream.icon,
                    fallbackText = stream.name.take(2).uppercase(),
                    modifier = Modifier.fillMaxSize(),
                )
            }
            Spacer(Modifier.width(10.dp))
            Text(
                stream.name,
                color = KhouchColors.Fg,
                fontSize = 14.sp,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
