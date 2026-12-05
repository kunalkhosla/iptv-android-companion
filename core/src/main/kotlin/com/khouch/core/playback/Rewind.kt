package com.khouch.core.playback

// Playback speed + rewind live TV (catch-up). Pure; the TV app carries a copy
// (com.khouch.tv.playback.Rewind) - keep in sync. Server: iptv-webui docs/CATCHUP.md.

object PlaybackSpeeds {
    val options = listOf(0.75f, 1f, 1.25f, 1.5f)

    fun label(v: Float): String = when (v) {
        0.75f -> "0.75x"
        1.25f -> "1.25x"
        1.5f -> "1.5x"
        else -> "1x"
    }

    /** One preset up / down, clamped. */
    fun step(v: Float, dir: Int): Float {
        val i = options.indexOf(v).let { if (it < 0) 1 else it }
        return options[(i + dir).coerceIn(0, options.lastIndex)]
    }

    /** OK on the row: the next preset, wrapping. */
    fun cycle(v: Float): Float = options[(options.indexOf(v).let { if (it < 0) 1 else it } + 1) % options.size]

    // Bitstream (passthrough) audio ignores the player's speed: those need a
    // decoded-audio source (the server's stereo transcode) at other than 1x.
    private val bitstream = listOf("audio/ac3", "audio/eac3", "audio/eac3-joc", "audio/vnd.dts", "audio/vnd.dts.hd", "audio/true-hd")
    fun needsPcm(speed: Float, audioMime: String?): Boolean = speed != 1f && audioMime != null && audioMime in bitstream
}

/** Speed carried from one episode to the next of the same series, read once. */
object SpeedCarry {
    private var series = 0
    private var speed = 1f

    fun put(seriesId: Int, value: Float) {
        series = seriesId
        speed = value
    }

    fun take(seriesId: Int): Float {
        val v = if (seriesId > 0 && seriesId == series) speed else 1f
        series = 0
        speed = 1f
        return v
    }
}

object RewindRules {
    /** Closer to now than this is just "live" (matches the server). */
    const val LIVE_EDGE_SECS = 20L

    fun archiveSecs(tvArchive: Int, days: Int): Long =
        if (tvArchive <= 0) 0L else days.coerceIn(1, 14) * 86_400L

    fun clamp(target: Long, now: Long, archiveSecs: Long): Long =
        target.coerceIn(now - archiveSecs + 60, now)

    fun isLive(target: Long, now: Long): Boolean = target > now - LIVE_EDGE_SECS

    /** Timeline step for a held LEFT / RIGHT. */
    fun scrubStepSecs(repeatCount: Int): Long = when {
        repeatCount > 24 -> 1_800L
        repeatCount > 8 -> 300L
        else -> 60L
    }

    /** A stretch ran out at [position]: rejoin live (true) or ask for the next one. */
    fun endedGoesLive(position: Long, now: Long, playedSecs: Long): Boolean =
        position > now - 90 || playedSecs < 30
}
