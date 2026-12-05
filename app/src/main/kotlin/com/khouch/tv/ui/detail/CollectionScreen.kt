package com.khouch.tv.ui.detail

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.tv.material3.Surface
import androidx.tv.material3.SurfaceDefaults
import androidx.tv.material3.Text
import coil3.compose.AsyncImage
import com.khouch.tv.data.model.CollectionDetail
import com.khouch.tv.data.model.HomeItem
import com.khouch.tv.data.repo.KhouchRepository
import com.khouch.tv.ui.common.KeepVisibleScroll
import com.khouch.tv.ui.common.TV_BACKDROP_SIZE
import com.khouch.tv.ui.common.tmdbSize
import com.khouch.tv.ui.common.trapHorizontalFocus
import com.khouch.tv.ui.home.PosterTile
import com.khouch.tv.ui.theme.KhouchColors
import com.khouch.tv.ui.theme.TvDimens
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.koin.androidx.compose.koinViewModel
import org.koin.core.parameter.parametersOf

class CollectionViewModel(
    private val repo: KhouchRepository,
    private val collectionId: Long,
) : ViewModel() {
    private val _data = MutableStateFlow<CollectionDetail?>(null)
    val data = _data.asStateFlow()
    private val _failed = MutableStateFlow(false)
    val failed = _failed.asStateFlow()
    // 404: nothing in it is visible to this profile (e.g. a kid profile); Retry can't help.
    private val _empty = MutableStateFlow(false)
    val empty = _empty.asStateFlow()

    init { load() }

    fun load() {
        _failed.value = false
        viewModelScope.launch {
            runCatching { repo.collectionDetail(collectionId) }
                .onSuccess { _data.value = it }
                .onFailure {
                    _empty.value = (it as? retrofit2.HttpException)?.code() == 404
                    _failed.value = true
                }
        }
    }
}

/** "1 · 2001" above each tile: the place in the release order (the server sends that order). */
internal fun collectionCaption(index: Int, year: String?): String =
    listOfNotNull("${index + 1}", year?.take(4)?.takeIf { it.isNotBlank() }).joinToString("  ·  ")

/**
 * One TMDB collection (Harry Potter, MCU...): backdrop header, then its titles
 * in release order on one row. OK opens the title's detail; BACK from there
 * lands on the same tile.
 */
@Composable
fun CollectionScreen(
    collectionId: Long,
    fallbackName: String,
    onOpenTitle: (id: Int) -> Unit,
    onBack: () -> Unit,
) {
    val vm: CollectionViewModel = koinViewModel { parametersOf(collectionId) }
    val data by vm.data.collectAsState()
    val failed by vm.failed.collectAsState()
    val empty by vm.empty.collectAsState()
    androidx.activity.compose.BackHandler { onBack() }
    // The title last opened: BACK from its detail focuses it again (saveable,
    // this entry leaves composition while the detail is on top).
    var lastIndex by rememberSaveable { mutableStateOf(0) }
    val items = data?.items.orEmpty()
    val requesters = remember(items.size) { List(items.size) { FocusRequester() } }
    val retryFocus = remember { FocusRequester() }
    LaunchedEffect(items.size) {
        if (items.isEmpty()) return@LaunchedEffect
        val target = requesters[lastIndex.coerceIn(0, items.size - 1)]
        for (attempt in 0 until 10) {
            withFrameNanos {}
            if (runCatching { target.requestFocus() }.isSuccess) return@LaunchedEffect
        }
    }
    LaunchedEffect(failed) {
        if (failed && !empty) { withFrameNanos {}; runCatching { retryFocus.requestFocus() } }
    }

    Surface(
        modifier = Modifier.fillMaxSize(),
        colors = SurfaceDefaults.colors(containerColor = KhouchColors.Bg, contentColor = KhouchColors.Fg),
    ) {
        Box(Modifier.fillMaxSize()) {
            val backdrop = data?.backdrop.tmdbSize(TV_BACKDROP_SIZE)
            if (!backdrop.isNullOrBlank()) {
                AsyncImage(
                    model = backdrop,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxWidth().height(330.dp),
                )
            }
            Box(
                Modifier.fillMaxWidth().height(330.dp).background(
                    Brush.verticalGradient(0f to KhouchColors.Bg.copy(alpha = 0.6f), 0.55f to KhouchColors.Bg.copy(alpha = 0.8f), 1f to KhouchColors.Bg),
                ),
            )
            KeepVisibleScroll { restore ->
                LazyColumn(contentPadding = PaddingValues(top = TvDimens.SafeV + 24.dp, bottom = TvDimens.SafeV)) {
                    item("header") {
                        Column(Modifier.padding(horizontal = TvDimens.SafeH)) {
                            Text(
                                data?.name?.takeIf { it.isNotBlank() } ?: fallbackName,
                                color = KhouchColors.Fg,
                                fontSize = 34.sp,
                                style = com.khouch.tv.ui.theme.KhouchDisplay,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            val d = data
                            if (d != null) {
                                val years = listOfNotNull(d.firstYear, d.lastYear).distinct().joinToString("–")
                                val n = items.size
                                Spacer(Modifier.height(6.dp))
                                Text(
                                    listOf("$n ${if (n == 1) "title" else "titles"}", years).filter { it.isNotBlank() }.joinToString("  ·  "),
                                    color = KhouchColors.FgDim,
                                    fontSize = 16.sp,
                                )
                                d.overview?.takeIf { it.isNotBlank() }?.let {
                                    Spacer(Modifier.height(10.dp))
                                    Text(
                                        it,
                                        color = KhouchColors.Fg,
                                        fontSize = 15.sp,
                                        lineHeight = 21.sp,
                                        maxLines = 3,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.widthIn(max = 640.dp),
                                    )
                                }
                            }
                            Spacer(Modifier.height(12.dp))
                        }
                    }
                    when {
                        failed && empty && data == null -> item("empty") {
                            Text(
                                "Nothing in this collection for this profile.",
                                color = KhouchColors.FgDim,
                                fontSize = 16.sp,
                                modifier = Modifier.padding(horizontal = TvDimens.SafeH),
                            )
                        }
                        failed && data == null -> item("error") {
                            Column(Modifier.padding(horizontal = TvDimens.SafeH)) {
                                Text("Couldn't load this collection.", color = KhouchColors.Fg, fontSize = 16.sp)
                                Spacer(Modifier.height(12.dp))
                                androidx.tv.material3.Button(
                                    onClick = { vm.load() },
                                    colors = com.khouch.tv.ui.common.primaryButtonColors(),
                                    border = com.khouch.tv.ui.common.primaryButtonBorder(),
                                    modifier = Modifier.focusRequester(retryFocus),
                                ) { Text("Retry", fontSize = 15.sp, modifier = Modifier.padding(horizontal = 12.dp)) }
                            }
                        }
                        data == null -> item("loading") {
                            Text("Loading…", color = KhouchColors.FgDim, fontSize = 16.sp, modifier = Modifier.padding(horizontal = TvDimens.SafeH))
                        }
                        else -> item("titles") {
                            restore {
                                LazyRow(
                                    contentPadding = PaddingValues(horizontal = TvDimens.SafeH, vertical = 16.dp),
                                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                                    modifier = Modifier.trapHorizontalFocus(),
                                ) {
                                    itemsIndexed(items, key = { _, it -> it.id }) { i, it ->
                                        Column(horizontalAlignment = Alignment.Start) {
                                            Text(
                                                collectionCaption(i, it.year),
                                                color = KhouchColors.FgDim,
                                                fontSize = 14.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                modifier = Modifier.padding(bottom = 10.dp, start = 2.dp),
                                            )
                                            PosterTile(
                                                item = HomeItem(id = it.id, name = it.name, icon = it.icon, poster = it.poster, year = it.year, srcMode = "movie"),
                                                onClick = { lastIndex = i; onOpenTitle(it.id.toInt()) },
                                                width = 160.dp,
                                                modifier = Modifier.focusRequester(requesters[i]),
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
