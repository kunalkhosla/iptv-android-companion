package com.khouch.core.data.outbox

import kotlinx.serialization.json.Json
import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

// File-backed OutboxData. All access is serialized; update() is a
// read-modify-write. The in-memory cache only advances after the write
// reached disk (so memory never runs ahead of disk silently); failures are
// reported through onError. A corrupt file is kept as <name>.bak.
class OutboxStore(
    private val file: File,
    private val onError: (Throwable) -> Unit = {},
) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private var cache: OutboxData? = null

    @Synchronized
    fun load(): OutboxData {
        cache?.let { return it }
        val d = readFromDisk()
        cache = d
        return d
    }

    private fun readFromDisk(): OutboxData {
        if (!file.exists()) return OutboxData()
        return try {
            json.decodeFromString<OutboxData>(file.readText())
        } catch (e: Exception) {
            onError(e)
            runCatching { file.copyTo(File(file.parentFile, file.name + ".bak"), overwrite = true) }
            OutboxData()
        }
    }

    // Returns the resulting data (unchanged on write failure).
    @Synchronized
    fun update(transform: (OutboxData) -> OutboxData): OutboxData {
        val cur = load()
        val next = transform(cur)
        if (next == cur) return cur
        return try {
            write(next)
            cache = next
            next
        } catch (e: Exception) {
            onError(e)
            cur
        }
    }

    private fun write(data: OutboxData) {
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(json.encodeToString(OutboxData.serializer(), data))
        try {
            Files.move(tmp.toPath(), file.toPath(),
                StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (e: AtomicMoveNotSupportedException) {
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }
}
