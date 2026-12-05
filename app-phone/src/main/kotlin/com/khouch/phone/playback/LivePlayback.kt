package com.khouch.phone.playback

import android.content.Context
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.hls.playlist.DefaultHlsPlaylistTracker
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy

// ExoPlayer tuning for LIVE playback (transcoded live and panel-direct HLS).
// The server keeps an 80 s HLS window (20 x 4 s segments) and self-heals ffmpeg
// stalls within ~25 s, so the client sits ~25 s behind the edge, never speeds
// up to catch the edge, retries loads patiently and treats 4xx as final (the
// recovery ladder in PlaybackErrorPolicy owns those). Copy of the TV
// LivePlayback.kt (app module); keep the two in sync.
object LivePlayback {
    const val TARGET_OFFSET_MS = 25_000L
    const val MIN_OFFSET_MS = 15_000L
    const val MAX_OFFSET_MS = 45_000L
    const val LOAD_RETRIES = 8
    const val RETRY_DELAY_CAP_MS = 5_000L
    // Server stall watchdog is 25 s ~ 6 x the 4 s segment target duration.
    const val PLAYLIST_STUCK_COEFFICIENT = 6.0
    const val CONNECT_TIMEOUT_MS = 15_000
    const val READ_TIMEOUT_MS = 20_000

    // Delay before load retry number `errorCount` (1-based): 1 s, 2 s ... capped
    // at 5 s. 404/408 are retried (the live transcode answers 404 while ffmpeg
    // respawns or the window rolls). Other 4xx are never retried in-loader
    // (410 = displaced, 429/458 = provider slot busy, 401/403 = auth);
    // TIME_UNSET surfaces those to the recovery policy instead.
    fun retryDelayMs(errorCount: Int, httpStatus: Int): Long {
        if (httpStatus in 400..499 && httpStatus != 404 && httpStatus != 408) return C.TIME_UNSET
        return (1_000L * errorCount.coerceAtLeast(1)).coerceAtMost(RETRY_DELAY_CAP_MS)
    }

    class Policy : DefaultLoadErrorHandlingPolicy(LOAD_RETRIES) {
        override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
            val base = super.getRetryDelayMsFor(loadErrorInfo)
            if (base == C.TIME_UNSET) return C.TIME_UNSET
            val status = (loadErrorInfo.exception as? HttpDataSource.InvalidResponseCodeException)
                ?.responseCode ?: 0
            return retryDelayMs(loadErrorInfo.errorCount, status)
        }
    }

    fun isHls(url: String): Boolean = url.substringBefore('?').substringBefore('#')
        .endsWith(".m3u8", ignoreCase = true)

    fun liveMediaItem(url: String): MediaItem = MediaItem.Builder()
        .setUri(Uri.parse(url))
        .setLiveConfiguration(
            MediaItem.LiveConfiguration.Builder()
                .setTargetOffsetMs(TARGET_OFFSET_MS)
                .setMinOffsetMs(MIN_OFFSET_MS)
                .setMaxOffsetMs(MAX_OFFSET_MS)
                .setMinPlaybackSpeed(1.0f)
                .setMaxPlaybackSpeed(1.0f)
                .build(),
        )
        .build()

    // A growing VOD transcode playlist looks "live" to ExoPlayer; keep the
    // default live speed control from nudging it to 1.03x for the whole movie.
    fun vodTranscodeMediaItem(url: String): MediaItem = MediaItem.Builder()
        .setUri(Uri.parse(url))
        .setLiveConfiguration(
            MediaItem.LiveConfiguration.Builder()
                .setMinPlaybackSpeed(1.0f)
                .setMaxPlaybackSpeed(1.0f)
                .build(),
        )
        .build()

    // Longer timeouts + cross-protocol redirects (an http panel redirecting to
    // https). Used only for live.
    fun dataSourceFactory(): DefaultHttpDataSource.Factory = DefaultHttpDataSource.Factory()
        .setConnectTimeoutMs(CONNECT_TIMEOUT_MS)
        .setReadTimeoutMs(READ_TIMEOUT_MS)
        .setAllowCrossProtocolRedirects(true)

    // Rewind: a growing server transcode. The first manifest request can take
    // several seconds (the server is opening the archive), so live timeouts.
    fun catchupMediaSource(url: String): MediaSource =
        // The server holds the first manifest up to 30 s.
        HlsMediaSource.Factory(dataSourceFactory().setReadTimeoutMs(40_000)).createMediaSource(vodTranscodeMediaItem(url))

    fun mediaSource(context: Context, url: String): MediaSource {
        val item = liveMediaItem(url)
        val dsf = dataSourceFactory()
        val policy = Policy()
        return if (isHls(url)) {
            HlsMediaSource.Factory(dsf)
                .setLoadErrorHandlingPolicy(policy)
                .setPlaylistTrackerFactory { hlsDsf, errPolicy, parserFactory ->
                    DefaultHlsPlaylistTracker(hlsDsf, errPolicy, parserFactory, PLAYLIST_STUCK_COEFFICIENT)
                }
                .createMediaSource(item)
        } else {
            DefaultMediaSourceFactory(context)
                .setDataSourceFactory(dsf)
                .setLoadErrorHandlingPolicy(policy)
                .createMediaSource(item)
        }
    }
}
