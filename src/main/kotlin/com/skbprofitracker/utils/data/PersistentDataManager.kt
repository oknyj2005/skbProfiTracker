package com.skbprofitracker.utils.data

import com.skbprofitracker.SkbMod
import com.skbprofitracker.environment.Environment
import com.skbprofitracker.environment.TrackingEnvironment
import com.skbprofitracker.environment.TrackingScopeChanged
import com.skbprofitracker.events.EventBus
import com.skbprofitracker.events.models.ClientTickEvent
import com.skbprofitracker.events.models.GameClosedEvent
import com.skbprofitracker.utils.CommonUtils
import com.skbprofitracker.utils.FileUtils
import com.skbprofitracker.utils.gui.SkbGui
import com.skbprofitracker.utils.enums.Alignment
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.reflect.TypeToken
import net.fabricmc.loader.api.FabricLoader
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.concurrent.Executors
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

object PersistentDataManager {
    private val configDir: File = FabricLoader.getInstance().configDir.toFile()
    private val skbprofitrackerConfigDir: File = File(configDir, "skbprofitracker")

    private const val MAX_BACKUPS = 20
    private val backupDir = File(skbprofitrackerConfigDir, "backup")
    private val overlayCoordsFile = File(skbprofitrackerConfigDir, "overlayCoordsData.json")
    private var overlayCoordsData: MutableMap<String, OverlayCoordsData> = mutableMapOf()
    private val overlaySaveLock = Any()

    private lateinit var ledgers: EnvironmentLedgers
    val activeData: SkbData?
        get() = TrackingEnvironment.scope?.env?.let(ledgers::data)

    fun itemColor(key: String): String? {
        val env = TrackingEnvironment.scope?.env ?: return null
        return ledgers.data(env)?.itemColors?.get(key)
            ?: if (env == Environment.ALPHA) ledgers.data(Environment.MAIN)?.itemColors?.get(key) else null
    }

    private val gson: Gson = GsonBuilder()
        .setPrettyPrinting()
        .create()
        
    private val executor = Executors.newSingleThreadExecutor { task ->
        Thread(task, "Skb-Data-Saver").apply { isDaemon = true }
    }

    fun init() {
        ledgers = EnvironmentLedgers(skbprofitrackerConfigDir, gson, executor, { operation, ex ->
            SkbMod.LOGGER.error("[Skb] Failed to $operation", ex)
        })
        loadOverlayCoordsDataFromFile()
        EventBus.subscribe(ClientTickEvent::class) { ledgers.enqueueDue(System.currentTimeMillis()) }
        EventBus.subscribe(TrackingScopeChanged::class) { ledgers.enqueueDue(System.currentTimeMillis(), force = true) }
        EventBus.subscribe(GameClosedEvent::class) {
            try {
                backupFiles(ledgers.finish(System.currentTimeMillis()))
            } finally {
                executor.shutdown()
            }
        }
    }

    fun markDirty(env: Environment) {
        check(SkbMod.mc.isSameThread && TrackingEnvironment.scope?.env == env)
        ledgers.markDirty(env, System.currentTimeMillis())
    }

    fun migrateMainOnce(migrate: (SkbData) -> Boolean) {
        check(SkbMod.mc.isSameThread && TrackingEnvironment.scope?.env == Environment.MAIN)
        ledgers.migrateMainOnce(System.currentTimeMillis(), migrate)
    }

    private fun backupFiles(filesToBackup: Set<File>) {
        if (filesToBackup.isEmpty()) return
        val dateFormat = SimpleDateFormat("yyyy-MM-dd-HHmmss")
        val zipName = "skbprofitracker-backup-${dateFormat.format(Date())}.zip"
        val zipFile = File(backupDir, zipName)
        CommonUtils.runWithCatching("Failed to backup config files") {
            backupDir.mkdirs()
            FileOutputStream(zipFile).use { fileOut ->
                ZipOutputStream(fileOut).use { zipOut ->
                    for (file in filesToBackup) {
                        CommonUtils.runWithCatching("Failed to backup config file ${file.name}") {
                            ZipEntry(file.name).let { zipOut.putNextEntry(it) }
                            FileInputStream(file).use { it.copyTo(zipOut) }
                            zipOut.closeEntry()
                        }
                    }
                }
            }
            SkbMod.LOGGER.info("[Skb] Config backup succeeded: ${zipFile.absolutePath}")
            pruneOldBackups(backupDir)
        }
    }

    private fun pruneOldBackups(backupDir: File) {
        val pattern = Regex("^skbprofitracker-backup-\\d{4}-\\d{2}-\\d{2}-\\d{6}\\.zip$")
        val backups = backupDir.listFiles()?.filter { it.isFile && pattern.matches(it.name) } ?: return
        if (backups.size <= MAX_BACKUPS) return
        val sorted = backups.sortedByDescending { it.lastModified() }
        for (oldBackup in sorted.drop(MAX_BACKUPS)) {
            CommonUtils.runWithCatching("Failed to delete old backup ${oldBackup.name}") {
                if (oldBackup.delete()) {
                    SkbMod.LOGGER.info("[Skb] Removed old backup: ${oldBackup.name}")
                } else {
                    SkbMod.LOGGER.warn("[Skb] Could not delete old backup: ${oldBackup.absolutePath}")
                }
            }
        }
    }
    
    fun getOverlayCoordsData(key: String): OverlayCoordsData {
        return overlayCoordsData[key] ?: OverlayCoordsData()
    }
    
    fun updateOverlayCoordsData(key: String, x: Int, y: Int, scale: Float, alignment: Alignment) {
        val coords = OverlayCoordsData(x, y, scale, alignment)
        if (overlayCoordsData[key] == coords) return
        overlayCoordsData[key] = coords
        val json = gson.toJson(overlayCoordsData)
        FileUtils.saveJsonTextToFileAsync(overlayCoordsFile, json, executor, overlaySaveLock, "Overlay coords")
    }

    private fun loadOverlayCoordsDataFromFile() {
        val type = object : TypeToken<Map<String, OverlayCoordsData>>() {}.type
        val loaded: Map<String, OverlayCoordsData>? = FileUtils.loadJsonFromFile(overlayCoordsFile, type, gson, "Overlay coords")
        overlayCoordsData = loaded?.toMutableMap() ?: mutableMapOf()
        SkbGui.applyOverlayCoordsToAllGuis()

        if (loaded != null) {
            SkbMod.LOGGER.info("[Skb] Loaded ${overlayCoordsData.size} overlay coordinate entries")
        }
    }
    
}
