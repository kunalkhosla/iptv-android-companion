package com.khouch.tv.playback

import com.khouch.tv.data.model.AudioTrack

// Panel VOD audio-track contract (iptv-webui docs/AUDIO_TRACKS.md):
//  - /api/stream's transcode URL carries the server's default pick as &ap=N
//    (e.g. the title's original language) and the response says which in
//    `audioTrack`;
//  - a USER pick that differs from the current track is sent as an explicit
//    &at=k (0 included) appended to the transcode URL. The server lets the
//    last &at win over &ap.
//  - older servers send neither: the menu starts on track 0 as before.
// Pure logic; a copy of :core's com.khouch.core.playback.AudioSelection (keep in step).
object AudioSelection {
    private val AP = Regex("""[?&]ap=(\d+)""")
    private val AT = Regex("""[?&]at=(\d+)""")

    /**
     * The server's pick for a transcode: the URL's `&at` / `&ap`, else a
     * non-zero `audioTrack` field. Null when unknown: a first play of an
     * uncached title carries neither and reports `audioTrack: 0`, but the
     * server may restart that transcode on another track once ffmpeg has read
     * the file (ask /api/tracks for its `currentTrack`). Older servers: null.
     */
    fun serverPick(audioTrack: Int?, transcodeUrl: String?): Int? {
        transcodeUrl?.let { u -> (AT.findAll(u).lastOrNull() ?: AP.find(u))?.groupValues?.get(1)?.toIntOrNull() }?.let { return it }
        return audioTrack?.takeIf { it > 0 }
    }

    /** The file's own default track (what direct play decodes), 0 when unknown. */
    fun fileDefault(tracks: List<AudioTrack>): Int =
        tracks.firstOrNull { it.default }?.index ?: tracks.firstOrNull()?.index ?: 0

    /**
     * The track the Audio menu highlights: the user's explicit pick, else on
     * a transcode the server's pick (else the running transcode's
     * `currentTrack` from /api/tracks), else (direct play) the file default.
     */
    fun current(explicit: Int?, serverPick: Int?, onTranscode: Boolean, fileDefault: Int = 0, transcodeCurrent: Int? = null): Int =
        explicit ?: if (onTranscode) (serverPick ?: transcodeCurrent ?: 0) else fileDefault

    /** A transcode whose track only the server knows yet: re-ask /api/tracks once for `currentTrack`. */
    fun shouldAskCurrent(explicit: Int?, serverPick: Int?, onTranscode: Boolean): Boolean =
        explicit == null && serverPick == null && onTranscode

    /**
     * Direct play: the audio track ExoPlayer actually selected, as the file's
     * audio ordinal (the index /api/tracks and &at use): the position of the
     * selected group among the player's audio groups, in file order. Null
     * when nothing is selected yet.
     */
    fun selectedOrdinal(audioGroupSelected: List<Boolean>): Int? =
        audioGroupSelected.indexOf(true).takeIf { it >= 0 }

    /**
     * Direct play's highlighted track: ExoPlayer's selected ordinal, trusted
     * only when the player sees exactly as many audio groups as /api/tracks
     * lists (then group order = file order). Otherwise (a group was dropped
     * as unsupported, or the list is not in yet) the file default. Track
     * languages are not cross-checked: ExoPlayer normalises tags ("hi") while
     * the server reports the file's ("hin").
     */
    fun directTrack(ordinal: Int?, groupCount: Int, tracksSize: Int, fileDefault: Int): Int =
        if (ordinal != null && groupCount > 0 && groupCount == tracksSize && ordinal < tracksSize) ordinal else fileDefault

    /** A user pick re-plays only when it differs from what is playing now. */
    fun isChange(picked: Int, current: Int): Boolean = picked != current

    /** Any explicit pick goes through the transcoder (direct play cannot choose a track). */
    fun forcesTranscode(explicit: Int?): Boolean = explicit != null

    /** Suffix for the signed transcode URL: &at=k for an explicit pick (0 included), else nothing. */
    fun suffix(explicit: Int?): String = if (explicit != null && explicit >= 0) "&at=$explicit" else ""
}
