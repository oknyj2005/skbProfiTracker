package com.skbprofitracker.utils.data

import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.skbprofitracker.environment.Environment
import com.skbprofitracker.tracker.SlayerType
import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.security.MessageDigest
import java.util.HexFormat
import java.util.concurrent.ExecutorService

/** The client thread owns the ledgers. The writer owns only immutable snapshots. */
internal class EnvironmentLedgers(
    directory: File,
    private val gson: Gson,
    private val executor: ExecutorService,
    private val reportError: (String, Exception) -> Unit,
    private val write: (File, String) -> Unit = ::replaceLedgerFile,
) {
    private class Ledger(val file: File, val data: SkbData) {
        var dirtySince: Long? = null
        var sequence = 0L
    }

    private class Snapshot(
        val file: File,
        val sequence: Long,
        val json: String,
        val importedHistoryHash: String?,
    )

    private val history = File(directory, "boss_history.json")
    private val ledgers = buildMap {
        load(File(directory, "data.json"))?.let { put(Environment.MAIN, it) }
        load(File(directory, "alpha_data.json"))?.let { put(Environment.ALPHA, it) }
    }
    private var mainMigrated = false

    // These collections are accessed only by the single ledger writer.
    private val latestSequence = mutableMapOf<File, Long>()
    private val failed = mutableMapOf<File, Snapshot>()
    private val written = mutableSetOf<File>()
    private val backups = mutableSetOf<File>()

    fun data(env: Environment): SkbData? = ledgers[env]?.data

    fun markDirty(env: Environment, now: Long) {
        val ledger = ledgers[env] ?: return
        if (ledger.dirtySince == null) ledger.dirtySince = now
    }

    fun migrateMainOnce(now: Long, migrate: (SkbData) -> Boolean) {
        if (mainMigrated) return
        val main = data(Environment.MAIN) ?: return
        val migrated = migrate(main)
        val imported = importBossHistory(main)
        if (migrated || imported) markDirty(Environment.MAIN, now)
        mainMigrated = true
    }

    private fun importBossHistory(main: SkbData): Boolean {
        if (!history.isFile) return false
        try {
            val bytes = history.readBytes()
            val hash = sha256(bytes)
            if (main.importedBossHistoryHash == hash) {
                executor.execute { removeImportedHistory(hash) }
                return false
            }
            val type = object : TypeToken<Map<String, Long?>>() {}.type
            val counts = gson.fromJson<Map<String, Long?>>(bytes.toString(Charsets.UTF_8), type) ?: return false
            // A malformed/unknown snapshot must stay available for manual recovery.
            // Validate the whole file before touching any bucket or scheduling deletion.
            if (counts.isEmpty() || counts.any { (name, value) ->
                    value == null || value < 0 || name.isBlank() ||
                        (name !in main.slayerTypes && SlayerType.entries.none { it.questName == name })
                }) return false
            for ((typeName, bosses) in counts) {
                val current = main.slayerTypes[typeName]?.totalBosses ?: 0L
                if (bosses != null && bosses > current) main.slayerTypeBucket(typeName).totalBosses = bosses
            }
            // The digest itself is a change. persist() deletes only after a successful
            // write, and only if the file still has this exact digest.
            main.importedBossHistoryHash = hash
            return true
        } catch (ex: Exception) {
            reportError("read ${history.name}", ex)
            return false
        }
    }

    fun enqueueDue(now: Long, force: Boolean = false) {
        for ((env, ledger) in ledgers) {
            val since = ledger.dirtySince ?: continue
            if (!force && now - since < 1_000L) continue
            try {
                val snapshot = Snapshot(
                    ledger.file, ++ledger.sequence, gson.toJson(ledger.data),
                    ledger.data.importedBossHistoryHash.takeIf { env == Environment.MAIN },
                )
                executor.execute { persist(snapshot) }
                ledger.dirtySince = null
            } catch (ex: Exception) {
                reportError("queue ${ledger.file.name}", ex)
            }
        }
    }

    /** Waits behind running saves, then retries any latest failed write before returning. */
    fun finish(now: Long): Set<File> {
        enqueueDue(now, force = true)
        return executor.submit<Set<File>> {
            failed.values.toList().forEach(::persist)
            backups.toSet()
        }.get()
    }

    private fun persist(snapshot: Snapshot) {
        val file = snapshot.file
        if (snapshot.sequence < latestSequence.getOrDefault(file, 0L)) return
        latestSequence[file] = snapshot.sequence
        try {
            val existedBeforeFirstWrite = file !in written && file.isFile
            write(file, snapshot.json)
            written.add(file)
            if (existedBeforeFirstWrite) backups.add(file)
            failed.remove(file)
        } catch (ex: Exception) {
            failed[file] = snapshot
            reportError("write ${file.name}", ex)
            return
        }
        snapshot.importedHistoryHash?.let(::removeImportedHistory)
    }

    private fun removeImportedHistory(hash: String) {
        try {
            if (history.isFile && sha256(history.readBytes()) == hash) Files.deleteIfExists(history.toPath())
        } catch (ex: Exception) {
            reportError("remove ${history.name}", ex)
        }
    }

    private fun load(file: File): Ledger? {
        return try {
            val data = if (Files.notExists(file.toPath())) SkbData() else file.reader(Charsets.UTF_8).use {
                requireNotNull(gson.fromJson(it, SkbData::class.java)) { "Missing ledger object" }
            }
            data.clearSessions()
            data.viewMode = "SESSION"
            Ledger(file, data)
        } catch (ex: Exception) {
            reportError("read ${file.name}", ex)
            null
        }
    }
}

private fun sha256(bytes: ByteArray): String =
    HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))

internal fun replaceLedgerFile(file: File, json: String) {
    val directory = file.parentFile.toPath()
    Files.createDirectories(directory)
    val temp = Files.createTempFile(directory, file.name, ".tmp")
    try {
        Files.writeString(temp, json)
        try {
            Files.move(temp, file.toPath(), REPLACE_EXISTING, ATOMIC_MOVE)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(temp, file.toPath(), REPLACE_EXISTING)
        }
    } finally {
        Files.deleteIfExists(temp)
    }
}
