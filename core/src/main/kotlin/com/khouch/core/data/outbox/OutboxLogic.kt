package com.khouch.core.data.outbox

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

// Durable "write outbox" for playback bookkeeping that must survive being
// offline (e.g. watching a downloaded movie with no signal): the latest
// progress per title plus recents / play-event / last-episode writes.
// Everything here is pure; OutboxStore persists it and KhouchRepository
// flushes it.

@Serializable
data class PendingProgress(
    val profileId: String,
    val mode: String,
    val id: Long,
    val p: Double,
    val d: Double,
    val t: Long,
    val attempts: Int = 0,
) {
    val key: String get() = "$mode:$id"
}

@Serializable
data class PendingEvent(
    val profileId: String,
    val kind: String, // KIND_RECENT | KIND_PLAY | KIND_LAST_EPISODE
    // For KIND_LAST_EPISODE `mode` carries the series id and `id` the episode id.
    val mode: String,
    val id: Long,
    val t: Long,
    val attempts: Int = 0,
    // KIND_LAST_EPISODE only: season of the episode (0 = unknown).
    val season: Int = 0,
)

@Serializable
data class OutboxData(
    // Profile the session cookie currently belongs to, kept in sync by the
    // repository (cleared the moment a profile switch / logout starts). Used
    // only to TAG entries queued before a bootstrap has run; never to post.
    val lastProfileId: String = "",
    val progress: List<PendingProgress> = emptyList(),
    val events: List<PendingEvent> = emptyList(),
) {
    val isEmpty: Boolean get() = progress.isEmpty() && events.isEmpty()
}

enum class PostDecision { POST, DROP }

object OutboxLogic {
    const val KIND_RECENT = "recent"
    const val KIND_PLAY = "play"
    const val KIND_LAST_EPISODE = "lastEpisode"

    const val MIN_POSITION_SECS = 5.0
    const val MAX_EVENTS = 300
    const val MAX_RECENTS = 100

    // The server deletes progress outside [30 s, 95 % of d] (finished / barely
    // started), so an absent key is only worth (re)creating inside that range.
    const val ABSENT_MIN_P = 30.0
    const val COMPLETE_FRACTION = 0.95

    // Phone vs server clocks can differ; only a server value newer by more
    // than this counts as "clearly newer".
    const val SKEW_TOLERANCE_MS = 10 * 60_000L

    const val MAX_ATTEMPTS = 20
    const val TTL_MS = 7 * 24 * 3_600_000L
    const val PLAY_EVENT_MAX_AGE_MS = 24 * 3_600_000L

    // Newest wins per (profile, mode:id). Live and sub-5 s positions are
    // never queued (same gate as postProgressDetached).
    fun addProgress(data: OutboxData, e: PendingProgress): OutboxData {
        if (e.mode == "live" || e.p < MIN_POSITION_SECS) return data
        val existing = data.progress.firstOrNull { sameKey(it, e) }
        if (existing != null && existing.t > e.t) return data
        return data.copy(progress = data.progress.filterNot { sameKey(it, e) } + e)
    }

    // Deduped per (profile, kind, mode, id), newest timestamp kept; oldest
    // dropped beyond MAX_EVENTS.
    fun addEvent(data: OutboxData, e: PendingEvent): OutboxData {
        val kept = data.events.filterNot { sameEvent(it, e) && it.t <= e.t }
        if (kept.any { sameEvent(it, e) }) return data // a newer one already queued
        return data.copy(events = (kept + e).sortedBy { it.t }.takeLast(MAX_EVENTS))
    }

    // A successful post at time `t` supersedes any queued progress for the key
    // that is not newer.
    fun clearProgressUpTo(data: OutboxData, profileId: String, mode: String, id: Long, t: Long): OutboxData =
        data.copy(progress = data.progress.filterNot {
            it.profileId == profileId && it.mode == mode && it.id == id && it.t <= t
        })

    fun clearEvent(data: OutboxData, e: PendingEvent): OutboxData =
        data.copy(events = data.events.filterNot { sameEvent(it, e) && it.t <= e.t })

    fun forProfile(data: OutboxData, profileId: String): OutboxData = data.copy(
        progress = data.progress.filter { it.profileId == profileId },
        events = data.events.filter { it.profileId == profileId },
    )

    // `t` of a server progress entry (long or string); null when the key is
    // absent or unparseable.
    fun serverT(raw: JsonElement?): Long? = runCatching {
        raw?.jsonObject?.get("t")?.jsonPrimitive?.contentOrNull?.toDoubleOrNull()?.toLong()
    }.getOrNull()

    // Shared by decide() and mergeProgress() so they can't disagree. An absent
    // key is (re)created only inside the keep range, and not when the server
    // shows the title was played later than our entry (lastPlayed newer than
    // e.t) or marked it watched (it was finished / cleared elsewhere).
    // Otherwise accepted as a documented tradeoff.
    //
    // A server lastPlayed that is just OUR replayed play event (posted by this
    // device, at server time ~ when we posted it) is not evidence of another
    // device: `ownPlayPostedAt[key]` (local ms of our own successful play post)
    // masks it. Skew tolerance applies like decide().
    fun absentKeyAllowed(
        e: PendingProgress,
        lastPlayed: JsonElement?,
        watched: List<String>,
        ownPlayPostedAt: Map<String, Long> = emptyMap(),
    ): Boolean {
        if (!inAbsentRange(e.p, e.d)) return false
        val lp = lastPlayedT(lastPlayed, e.mode, e.id)
        if (lp != null && lp > e.t + SKEW_TOLERANCE_MS) {
            val own = ownPlayPostedAt[e.key]
            val ours = own != null && lp <= own + SKEW_TOLERANCE_MS
            if (!ours) return false
        }
        // `watched` entries are "mode:id" strings.
        if (watched.any { it == e.key }) return false
        return true
    }

    // lastPlayed is `{ mode: { id: ts } }` with mixed-type leaves.
    fun lastPlayedT(lastPlayed: JsonElement?, mode: String, id: Long): Long? = runCatching {
        val leaf = lastPlayed?.jsonObject?.get(mode)?.jsonObject?.get(id.toString())
        (leaf as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull()?.toLong()
            ?: leaf?.jsonObject?.get("t")?.jsonPrimitive?.contentOrNull?.toDoubleOrNull()?.toLong()
    }.getOrNull()

    fun inAbsentRange(p: Double, d: Double): Boolean =
        p >= ABSENT_MIN_P && (d <= 0.0 || p < d * COMPLETE_FRACTION)

    // Whether to post a pending entry. `serverProgress` MUST be a real
    // snapshot from a successful bootstrap this process session.
    //  - already landed this session (postedT >= t): drop
    //  - server has the key: post unless the server value is newer by more
    //    than the skew tolerance (then it is clearly newer: drop)
    //  - server lacks the key: post only inside the range the server would
    //    keep (it deletes finished / barely-started entries anyway)
    fun decide(
        e: PendingProgress,
        serverProgress: Map<String, JsonElement>,
        postedT: Long = 0L,
        lastPlayed: JsonElement? = null,
        watched: List<String> = emptyList(),
        ownPlayPostedAt: Map<String, Long> = emptyMap(),
    ): PostDecision {
        if (postedT >= e.t) return PostDecision.DROP
        val raw = serverProgress[e.key]
        if (raw == null) {
            return if (absentKeyAllowed(e, lastPlayed, watched, ownPlayPostedAt)) PostDecision.POST else PostDecision.DROP
        }
        val sT = serverT(raw) ?: return PostDecision.POST
        return if (e.t >= sT - SKEW_TOLERANCE_MS) PostDecision.POST else PostDecision.DROP
    }

    // Overlay pending progress onto a freshly re-read server progress map so
    // the UI keeps the local position until the flush lands. Does not
    // resurrect entries the server deleted: an absent key is only overlaid for
    // an entry queued in THIS process and inside the keep range.
    fun mergeProgress(
        server: Map<String, JsonElement>,
        data: OutboxData,
        profileId: String,
        queuedThisSession: Set<String> = emptySet(),
        lastPlayed: JsonElement? = null,
        watched: List<String> = emptyList(),
        ownPlayPostedAt: Map<String, Long> = emptyMap(),
    ): Map<String, JsonElement> {
        val pending = data.progress.filter { it.profileId == profileId }
        if (pending.isEmpty()) return server
        val out = server.toMutableMap()
        for (e in pending) {
            val raw = server[e.key]
            val overlay = if (raw == null) {
                e.key in queuedThisSession && absentKeyAllowed(e, lastPlayed, watched, ownPlayPostedAt)
            } else {
                e.t > (serverT(raw) ?: Long.MIN_VALUE)
            }
            if (overlay) {
                out[e.key] = JsonObject(mapOf(
                    "p" to JsonPrimitive(e.p),
                    "d" to JsonPrimitive(e.d),
                    "t" to JsonPrimitive(e.t),
                ))
            }
        }
        return out
    }

    // Pending recent events, oldest first, each moved to the front.
    fun mergeRecents(
        server: Map<String, List<Long>>,
        data: OutboxData,
        profileId: String,
    ): Map<String, List<Long>> {
        val pending = data.events
            .filter { it.profileId == profileId && it.kind == KIND_RECENT }
            .sortedBy { it.t }
        if (pending.isEmpty()) return server
        val out = server.toMutableMap()
        for (e in pending) {
            val cur = out[e.mode].orEmpty()
            out[e.mode] = (listOf(e.id) + cur.filter { it != e.id }).take(MAX_RECENTS)
        }
        return out
    }

    fun mergeLastEpisode(
        server: Map<String, JsonElement>,
        data: OutboxData,
        profileId: String,
    ): Map<String, JsonElement> {
        val pending = data.events
            .filter { it.profileId == profileId && it.kind == KIND_LAST_EPISODE }
            .sortedBy { it.t }
        if (pending.isEmpty()) return server
        val out = server.toMutableMap()
        for (e in pending) out[e.mode] = lastEpisodeEntry(e.id, e.season, e.t)
        return out
    }

    // The server keeps, per show, the lastEpisode entry with the newest `when`,
    // so replayed entries must carry the original time (and season when known).
    fun lastEpisodeEntry(episodeId: Long, season: Int, whenMs: Long): JsonObject {
        val m = mutableMapOf<String, JsonElement>(
            "episode_id" to JsonPrimitive(episodeId.toString()),
            "when" to JsonPrimitive(whenMs),
        )
        if (season > 0) m["season"] = JsonPrimitive(season)
        return JsonObject(m)
    }

    fun pendingRecentModes(data: OutboxData, profileId: String): Set<String> =
        data.events.filter { it.profileId == profileId && it.kind == KIND_RECENT }.map { it.mode }.toSet()

    // Only 400 / 422 (the request itself is invalid) can never succeed.
    // 401, 403, 404, 408, 413, 429, 5xx and network errors are all transient.
    fun isPermanentFailure(status: Int): Boolean = status == 400 || status == 422

    // Drop entries past the TTL (any profile).
    fun prune(data: OutboxData, now: Long): OutboxData = data.copy(
        progress = data.progress.filter { now - it.t <= TTL_MS && it.attempts < MAX_ATTEMPTS },
        events = data.events.filter { now - it.t <= TTL_MS && it.attempts < MAX_ATTEMPTS },
    )

    fun isStalePlay(e: PendingEvent, now: Long): Boolean =
        e.kind == KIND_PLAY && now - e.t > PLAY_EVENT_MAX_AGE_MS

    // Count one failed (HTTP-level) attempt; the entry is dropped at MAX_ATTEMPTS.
    fun bumpProgress(data: OutboxData, e: PendingProgress): OutboxData = data.copy(
        progress = data.progress.mapNotNull {
            if (sameKey(it, e) && it.t == e.t) {
                if (it.attempts + 1 >= MAX_ATTEMPTS) null else it.copy(attempts = it.attempts + 1)
            } else it
        },
    )

    fun bumpEvent(data: OutboxData, e: PendingEvent): OutboxData = data.copy(
        events = data.events.mapNotNull {
            if (sameEvent(it, e) && it.t == e.t) {
                if (it.attempts + 1 >= MAX_ATTEMPTS) null else it.copy(attempts = it.attempts + 1)
            } else it
        },
    )

    private fun sameKey(a: PendingProgress, b: PendingProgress) =
        a.profileId == b.profileId && a.mode == b.mode && a.id == b.id

    private fun sameEvent(a: PendingEvent, b: PendingEvent) =
        a.profileId == b.profileId && a.kind == b.kind && a.mode == b.mode && a.id == b.id
}

// Throttle for self-initiated bootstraps (flush needing a snapshot): at most
// one per interval, doubling after failures up to maxIntervalMs.
class SelfBootstrapGate(
    private val minIntervalMs: Long = 30_000L,
    private val maxIntervalMs: Long = 600_000L,
) {
    private var last = Long.MIN_VALUE / 2
    private var interval = minIntervalMs

    @Synchronized fun tryAcquire(now: Long): Boolean {
        if (now - last < interval) return false
        last = now
        return true
    }

    @Synchronized fun report(success: Boolean) {
        interval = if (success) minIntervalMs else minOf(interval * 2, maxIntervalMs)
    }

    @Synchronized fun reset() {
        last = Long.MIN_VALUE / 2
        interval = minIntervalMs
    }
}
