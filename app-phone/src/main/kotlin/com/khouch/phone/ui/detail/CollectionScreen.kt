package com.khouch.phone.ui.detail

import com.khouch.fonts.display
import com.khouch.phone.ui.common.isWide
import com.khouch.phone.ui.common.formWidth
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import coil3.compose.AsyncImage
import com.khouch.core.data.model.CollectionDetail
import com.khouch.core.data.model.CollectionItem
import com.khouch.core.data.repo.KhouchRepository
import com.khouch.core.util.tmdbSize
import com.khouch.phone.ui.common.CertBadge
import com.khouch.phone.ui.common.ErrorState
import com.khouch.phone.ui.common.PosterImage
import com.khouch.phone.ui.home.collectionMeta
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.koin.androidx.compose.koinViewModel
import org.koin.core.parameter.parametersOf

class CollectionViewModel(private val repo: KhouchRepository, private val id: Long) : ViewModel() {
    private val _detail = MutableStateFlow<CollectionDetail?>(null)
    val detail = _detail.asStateFlow()
    private val _error = MutableStateFlow<String?>(null)
    val error = _error.asStateFlow()

    fun load() {
        if (_detail.value != null) return
        _error.value = null
        viewModelScope.launch {
            runCatching { repo.collectionDetail(id) }
                .onSuccess { _detail.value = it }
                .onFailure {
                    _error.value = if (com.khouch.core.playback.PlaybackErrorPolicy.apiErrorStatus(it) == 404)
                        "Nothing from this collection is available."
                    else com.khouch.core.util.friendlyError(it)
                }
        }
    }
}

/** A TMDB collection (Narnia, Harry Potter...): its titles in release order. */
@Composable
fun CollectionScreen(
    collectionId: Long,
    fallbackName: String,
    onOpenTitle: (id: Int, name: String) -> Unit,
    onBack: () -> Unit,
) {
    val vm: CollectionViewModel = koinViewModel { parametersOf(collectionId) }
    val detail by vm.detail.collectAsState()
    val error by vm.error.collectAsState()
    LaunchedEffect(collectionId) { vm.load() }
    BackHandler { onBack() }

    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        val d = detail
        when {
            d != null -> CollectionBody(d, fallbackName, onOpenTitle)
            error != null -> ErrorState(error!!, onRetry = { vm.load() }, modifier = Modifier.align(Alignment.Center))
            else -> CircularProgressIndicator(Modifier.align(Alignment.Center), color = MaterialTheme.colorScheme.primary)
        }
    }
}

@Composable
private fun CollectionBody(d: CollectionDetail, fallbackName: String, onOpenTitle: (Int, String) -> Unit) {
    LazyColumn(contentPadding = PaddingValues(bottom = 24.dp)) {
        item("header") {
            val wide = com.khouch.phone.ui.common.LocalWidthClass.current.isWide
            // Tablet: 16:9 capped to half the window height.
            Box(Modifier.fillMaxWidth().then(if (wide) Modifier.height(com.khouch.phone.ui.common.detailBackdropHeight()) else Modifier.aspectRatio(16f / 9f))) {
                val art = (d.backdrop ?: d.poster).tmdbSize("w1280")
                if (art != null) {
                    AsyncImage(
                        model = art,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                Box(
                    Modifier.fillMaxSize().background(
                        Brush.verticalGradient(
                            0f to Color.Transparent,
                            0.6f to Color(0x88000000),
                            1f to MaterialTheme.colorScheme.background,
                        ),
                    ),
                )
                com.khouch.phone.cast.CastButton(
                    Modifier.align(Alignment.TopEnd).statusBarsPadding().padding(4.dp),
                )
            }
            Column(Modifier.padding(horizontal = 16.dp).then(if (wide) Modifier.widthIn(max = com.khouch.phone.ui.common.ReadableTextWidth) else Modifier)) {
                Text(
                    d.name.ifBlank { fallbackName },
                    style = MaterialTheme.typography.headlineSmall.display(),
                    color = MaterialTheme.colorScheme.onBackground,
                )
                val meta = collectionMeta(d.items.size, d.firstYear, d.lastYear)
                if (meta.isNotBlank()) {
                    Spacer(Modifier.height(4.dp))
                    Text(meta, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                d.overview?.takeIf { it.isNotBlank() }?.let {
                    Spacer(Modifier.height(10.dp))
                    Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
                }
                Spacer(Modifier.height(12.dp))
            }
        }
        itemsIndexed(d.items, key = { _, it -> it.id }) { i, item ->
            // Tablet: rows capped at the form width instead of spanning the screen.
            Box(Modifier.formWidth()) {
                CollectionTitleRow(i + 1, item) { onOpenTitle(item.id.toInt(), item.name) }
            }
        }
    }
}

@Composable
private fun CollectionTitleRow(n: Int, item: CollectionItem, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            "$n",
            fontSize = 22.sp,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(32.dp),
        )
        PosterImage(
            url = (item.poster ?: item.icon).tmdbSize("w342"),
            title = item.name,
            modifier = Modifier
                .width(72.dp)
                .aspectRatio(2f / 3f)
                .clip(RoundedCornerShape(6.dp))
                .background(MaterialTheme.colorScheme.surface),
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                item.name,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(4.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                item.year?.takeIf { it.isNotBlank() }?.let {
                    Text(it.take(4), fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.width(8.dp))
                }
                item.usCert?.let { CertBadge(it); Spacer(Modifier.width(8.dp)) }
                item.rating?.let { r ->
                    Icon(Icons.Default.Star, null, Modifier.size(15.dp), tint = Color(0xFFD4A544))
                    Spacer(Modifier.width(3.dp))
                    Text("%.1f".format(r), fontSize = 14.sp, color = Color(0xFFD4A544))
                }
            }
        }
    }
}
