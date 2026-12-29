import com.google.gson.Gson
import com.skbprofitracker.capture.PickupSettlementEngine
import com.skbprofitracker.capture.NonLootDeliveries
import com.skbprofitracker.capture.PurchaseDelivery
import com.skbprofitracker.capture.SlayerCoinFlow
import com.skbprofitracker.capture.SlayerDrop
import com.skbprofitracker.capture.SlayerDropAnnouncements
import com.skbprofitracker.capture.SnapshotBaseline
import com.skbprofitracker.environment.ConnectionEnvironment
import com.skbprofitracker.environment.ConnectionState
import com.skbprofitracker.environment.Environment
import com.skbprofitracker.environment.TrackingScope
import com.skbprofitracker.tracker.GlaciteTravel
import com.skbprofitracker.tracker.ResetConfirmation
import com.skbprofitracker.tracker.SlayerType
import com.skbprofitracker.utils.data.EnvironmentLedgers
import com.skbprofitracker.utils.data.SkbData
import com.skbprofitracker.utils.data.replaceLedgerFile
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.security.MessageDigest
import java.util.HexFormat
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

fun runEnvironmentChecks(expect: (String, Any?, Any?) -> Unit) {
    println("Connection and delayed event isolation")
    for (initial in listOf(40L, 50L, 70L)) inTemporaryDirectory { directory ->
        val history = File(directory, "boss_history.json")
        val name = "Inferno Demonlord"
        val executor = Executors.newSingleThreadExecutor()
        try {
            val gson = Gson()
            history.writeText("""{"Inferno Demonlord":50}""")
            val store = EnvironmentLedgers(directory, gson, executor, ::saveError)
            val data = checkNotNull(store.data(Environment.MAIN))
            data.slayerTypeBucket(name).totalBosses = initial
            store.migrateMainOnce(100) { false }
            val expected = maxOf(50L, initial)
            expect("migration never reduces $initial", data.slayerTypeBucket(name).totalBosses, expected)
            expect("record history digest even without increases $initial", data.importedBossHistoryHash, digest(history))
            store.finish(200)
            expect("confirmed history removed $initial", history.exists(), false)
            data.slayerTypeBucket(name).totalBosses += 10
            store.markDirty(Environment.MAIN, 300)
            store.finish(400)
            val next = EnvironmentLedgers(directory, gson, executor, ::saveError)
            next.migrateMainOnce(500) { false }
            expect("restart retains new kills $initial", next.data(Environment.MAIN)?.slayerTypes?.get(name)?.totalBosses, expected + 10)
            next.finish(600)
        } finally {
            executor.shutdownNow()
        }
    }
    for (invalid in listOf("{}", """{"Inferno Demonlord":-1}""", """{"Unknown":10}""", "{bad")) {
        inTemporaryDirectory { directory ->
            val history = File(directory, "boss_history.json").apply { writeText(invalid) }
            val worker = Executors.newSingleThreadExecutor()
            try {
                val store = EnvironmentLedgers(directory, Gson(), worker, { _, _ -> })
                store.migrateMainOnce(100) { false }
                store.finish(200)
                expect("preserve invalid history $invalid", history.exists(), true)
                expect("no digest for invalid history $invalid", store.data(Environment.MAIN)?.importedBossHistoryHash, null)
            } finally { worker.shutdownNow() }
        }
    }
    val connection = ConnectionEnvironment<Any>()
    val proxy = Any()
    val main = Any()
    val classify = ConnectionEnvironment.Companion::classifyAddress
    expect("normalized official MAIN", classify(" MC.HYPIXEL.NET.:25565 "), Environment.MAIN)
    expect("bare official MAIN", classify("hypixel.net"), Environment.MAIN)
    expect("official ALPHA subdomain", classify("play.Alpha.Hypixel.Net.:25565"), Environment.ALPHA)
    expect("official ALPHA host", classify("alpha.hypixel.net"), Environment.ALPHA)
    expect("lookalike suffix is a proxy", classify("alpha.hypixel.net.example.org"), Environment.UNKNOWN)
    expect("lookalike prefix is a proxy", classify("fakealpha.hypixel.net"), Environment.UNKNOWN)
    val relay = Any()
    val relayed = ConnectionEnvironment<Any>()
    relayed.connect(relay, " HYPIXEL-1.XUEGAO123.XYZ.:25565 ", 1_000)
    expect("confirmed MAIN relay still waits for SkyBlock", relayed.env, Environment.UNKNOWN)
    relayed.observeSidebar(relay, "HYPIXEL", "www.hypixel.net", 1_050)
    relayed.observeSidebar(relay, "SKYBLOCK", null, 1_100)
    expect("relay lobby and empty sidebar cannot unlock tracking", relayed.scope, null)
    relayed.observeSidebar(relay, "SKYBLOCK", "www.hypixel.net", 1_200)
    val relayScope = relayed.scope
    expect("raw SkyBlock footer unlocks the confirmed MAIN relay", relayScope?.env, Environment.MAIN)
    relayed.connect(relay, null, 1_250)
    expect("relay reconfiguration keeps the original connection scope", relayed.scope, relayScope)
    relayed.observeSidebar(relay, "SKYBLOCK", "alpha.hypixel.net", 1_300)
    relayed.observeSidebar(relay, "SKYBLOCK", "www.hypixel.net", 1_300)
    expect("a later footer in the same tick cannot restore booking after conflict", relayed.scope, null)
    for (address in listOf("hypixel-1.xuegao123.xyz.example.org", "hypixel-1.xuegao123.xyz:25566")) {
        val unknown = Any()
        relayed.connect(unknown, address, 1_350)
        relayed.observeSidebar(unknown, "SKYBLOCK", "www.hypixel.net", 1_400)
        expect("unknown endpoint remains locked: $address", relayed.env, Environment.UNKNOWN)
    }
    connection.connect(proxy, "proxy.example.org", 1_000)
    connection.observeSidebar(proxy, "HYPIXEL", "www.hypixel.net", 1_100)
    connection.observeSidebar(proxy, "SKYBLOCK LOBBY", "alpha.hypixel.net", 1_200)
    connection.observeSidebar(proxy, "SKYBLOCK", null, 60_000)
    connection.observeSidebar(proxy, "SKYBLOCK", "www.hypixel.net", 65_000)
    connection.observeSidebar(proxy, "SKYBLOCK", "IP: alpha.hypixel.net", 68_000)
    connection.observeSidebar(Any(), "SKYBLOCK", "alpha.hypixel.net", 69_000)
    expect("lobby, foreign scoreboard, timeout and lookalike footer leave proxy locked", connection.scope, null)
    val deliveries = ConnectionState(::NonLootDeliveries)
    val holds = ConnectionState { PickupSettlementEngine<String, Int, String>() }
    val coinFlow = ConnectionState(::SlayerCoinFlow)
    expect("unconfirmed connection has no event state", deliveries.get(connection.scope), null)

    val inventory = SnapshotBaseline<Map<String, Int>>()
    val wallet = SnapshotBaseline<Long>()
    connection.observeSidebar(proxy, "SKYBLOCK Ⓑ", "alpha.hypixel.net", 70_000)
    val alpha = checkNotNull(connection.scope)
    expect("precise SkyBlock footer locks proxy to ALPHA", alpha.env, Environment.ALPHA)
    expect("events in a sack window before lock are outside the confirmed interval", 69_999L < connection.confirmedAt, true)
    expect("first confirmed inventory frame only seeds its baseline", inventory.advance(mapOf("GEM" to 64)), null)
    expect("first confirmed wallet frame only seeds its baseline", wallet.advance(45_600L), null)
    expect("next confirmed inventory frame has a previous snapshot", inventory.advance(mapOf("GEM" to 65))?.get("GEM"), 64)
    expect("next confirmed wallet frame has a previous snapshot", wallet.advance(45_601L), 45_600L)

    deliveries.forScope(alpha).record(setOf("GEM"), 2, 70_200, canEnterSack = true)
    holds.forScope(alpha).queueInventory("GEM", 4, 70_300, "alpha")
    coinFlow.forScope(alpha).apply {
        start(70_200)
        observeSlice("Inferno Demonlord")
        walletDebit(45_600.toBigDecimal(), 70_300)
    }
    val transfer = GlaciteTravel.Transfer(GlaciteTravel.Region.DWARVEN_MINES, 70_500, 70_000, 70_000, "mining", 60_000)
    connection.connect(proxy, "proxy.example.org", 70_500) // Configuration INIT
    connection.connect(proxy, "proxy.example.org", 70_600) // Play INIT
    connection.connect(proxy, "proxy.example.org", 70_650) // Play JOIN
    expect("same underlying connection retains the Alpha scope on reconfiguration", connection.scope, alpha)
    expect("purchase exclusion survives reconfiguration", deliveries.get(connection.scope)?.takeInventory("GEM", 4, 70_500), 2)
    val gains = mutableListOf<Triple<String, Int, Long>>()
    holds.get(connection.scope)?.settleInventory(71_500) { g, _ -> gains.add(Triple(g.key, g.amount, g.at)) }
    expect("inventory retains observation time", gains, listOf(Triple("GEM", 4, 70_300L)))
    val settled = mutableListOf<SlayerCoinFlow.Settlement>()
    coinFlow.get(connection.scope)?.settle(73_000, settled::add)
    expect("wallet settlement survives reconfiguration", settled.single().charge.coins.toLong(), 45_600L)

    val reset = ResetConfirmation<Pair<String, TrackingScope>>()
    val oldReset = reset.request("Mining" to alpha, ResetConfirmation.Method.OVERLAY_TOTAL, 71_000)
    expect("configuration disconnect clears its own connection", connection.disconnect(proxy), true)
    expect("disconnect leaves no capture scope", connection.scope, null)
    connection.connect(main, "mc.hypixel.net", 74_000)
    val mainScope = checkNotNull(connection.scope)
    expect("old disconnect cannot clear the new connection", connection.disconnect(proxy), false)
    expect("MAIN remains active after old disconnect", connection.scope, mainScope)
    expect("new connection cannot consume earlier purchase state", deliveries.get(connection.scope), null)
    connection.observeSidebar(main, "SKYBLOCK", "alpha.hypixel.net", 74_100)
    expect("opposite reliable signal enters CONFLICT before booking", connection.env, Environment.CONFLICT)
    connection.connect(main, "mc.hypixel.net", 74_200)
    expect("phase callbacks cannot unlock a conflicted connection", connection.scope, null)
    val nextAlpha = Any()
    connection.connect(nextAlpha, "alpha.hypixel.net", 74_300)
    val nextAlphaScope = connection.scope
    connection.observeSidebar(nextAlpha, "SKYBLOCK", "www.hypixel.net", 74_400)
    expect("Alpha locks from connection start and ignores the shared www footer", connection.scope, nextAlphaScope)
    expect("Alpha connection evidence predates the initial sidebar", connection.confirmedAt, 74_300L)
    expect("old reset link does not match a reconnected Alpha",
        reset.confirm(oldReset, 74_500)?.second == connection.scope, false)
    expect("old Glacite transfer is invalid after reconnect", alpha == connection.scope, false)
    expect("Glacite transfer is creditable on its original connection",
        transfer.arrival("Glacite Mineshafts", "", 73_000) to transfer.secondsToCredit(73_000),
        GlaciteTravel.Arrival.CONFIRMED to 3L)

    println("Temporary ledger saves")
    inTemporaryDirectory { directory ->
        val gson = Gson()
        val mainFile = File(directory, "data.json")
        val alphaFile = File(directory, "alpha_data.json")
        val history = File(directory, "boss_history.json")
        mainFile.writeText("""{ "priceMode": "INSTA_SELL", "viewMode": "TOTAL", "mining": {"sessionItems": {"GEM": 19}, "totalItems": {"GEM": 50}} }""")
        history.writeText("""{"Inferno Demonlord":12}""")
        val before = digest(mainFile)
        val writes = mutableListOf<String>()
        val executor = Executors.newSingleThreadExecutor()
        try {
            val store = EnvironmentLedgers(directory, gson, executor, ::saveError) { file, json ->
                writes += file.name
                replaceLedgerFile(file, json)
            }
            expect("startup clears MAIN session in memory", store.data(Environment.MAIN)?.mining?.sessionItems, emptyMap<String, Long>())
            expect("startup preserves MAIN totals", store.data(Environment.MAIN)?.mining?.totalItems?.get("GEM"), 50L)
            expect("MAIN starts with the session view in memory", store.data(Environment.MAIN)?.viewMode, "SESSION")
            expect("startup and no-op save create no Alpha file", store.finish(70_000), emptySet<File>())
            expect("untouched Alpha file is absent", alphaFile.exists(), false)
            expect("unknown and conflict have no writable data",
                store.data(Environment.UNKNOWN) to store.data(Environment.CONFLICT), null to null)

            // Reuse the Alpha scope captured above. Its same-connection rejoin kept the queued
            // Sack and transfer eligible, and the real writer will only receive the Alpha target.
            val alphaData = checkNotNull(store.data(alpha.env))
            val mining = alphaData.miningTypeBucket("Mining")
            mining.sessionItems["GEM"] = 3
            mining.totalItems["GEM"] = 3
            mining.sessionElapsedSeconds = transfer.secondsToCredit(73_000)
            mining.totalElapsedSeconds = mining.sessionElapsedSeconds
            alphaData.priceMode = "SELL_OFFER"
            alphaData.miningFilter = "Mining"
            alphaData.nucleusTiming = true
            store.markDirty(alpha.env, 73_000)
            val backups = store.finish(73_100)
            expect("Alpha-only MAIN writer calls", writes.count { it == "data.json" }, 0)
            expect("Alpha-only MAIN SHA-256", digest(mainFile), before)
            expect("Alpha-only MAIN history remains on disk", history.exists(), true)
            expect("new Alpha and untouched MAIN are excluded from backups", backups.map { it.name }, emptyList<String>())
            val reloaded = EnvironmentLedgers(directory, gson, executor, ::saveError).data(Environment.ALPHA)
            expect("reload Alpha Sack quantity", reloaded?.miningTypes?.get("Mining")?.totalItems?.get("GEM"), 3L)
            expect("reload Alpha Glacite seconds", reloaded?.miningTypes?.get("Mining")?.totalElapsedSeconds, 3L)
            expect("reload Alpha preferences", reloaded?.miningFilter to reloaded?.nucleusTiming, "Mining" to true)
        } finally {
            executor.shutdownNow()
        }
    }

    inTemporaryDirectory { directory ->
        val gson = Gson()
        val mainFile = File(directory, "data.json")
        val alphaFile = File(directory, "alpha_data.json")
        val history = File(directory, "boss_history.json")
        mainFile.writeText("{}")
        alphaFile.writeText("{}")
        history.writeText("""{"Inferno Demonlord":12}""")
        val writes = mutableListOf<Pair<String, Long?>>()
        val queued = CountDownLatch(1)
        val release = CountDownLatch(1)
        val executor = Executors.newSingleThreadExecutor()
        try {
            executor.execute {
                queued.countDown()
                check(release.await(10, TimeUnit.SECONDS))
            }
            check(queued.await(10, TimeUnit.SECONDS))
            val store = EnvironmentLedgers(directory, gson, executor, ::saveError) { file, json ->
                val snapshot = gson.fromJson(json, SkbData::class.java)
                writes += file.name to snapshot.miningTypes["Mining"]?.sessionItems?.get("GEM")
                replaceLedgerFile(file, json)
            }
            val alphaData = checkNotNull(store.data(Environment.ALPHA))
            val alphaMining = alphaData.miningTypeBucket("Mining")
            alphaMining.sessionItems["GEM"] = 2
            alphaMining.totalItems["GEM"] = 2
            alphaData.priceMode = "SELL_OFFER"
            alphaData.viewMode = "TOTAL"
            alphaData.miningFilter = "Mining"
            alphaData.slayerFilter = "Inferno Demonlord"
            alphaData.nucleusTiming = true
            store.markDirty(Environment.ALPHA, 0)
            store.enqueueDue(1_000)

            store.migrateMainOnce(1_100) { false }
            expect("import file stays until the MAIN snapshot succeeds", history.exists(), true)
            val mainData = checkNotNull(store.data(Environment.MAIN))
            val mainMining = mainData.miningTypeBucket("Mining")
            mainMining.sessionItems["GEM"] = 9
            mainMining.totalItems["GEM"] = 9
            mainData.priceMode = "INSTA_SELL"
            mainData.viewMode = "SESSION"
            mainData.miningFilter = "Corpse"
            mainData.slayerFilter = "Revenant Horror"
            store.markDirty(Environment.MAIN, 1_200)
            store.enqueueDue(2_200)

            val reconnectedAlpha = checkNotNull(store.data(Environment.ALPHA))
            expect("switching back to Alpha restores that run's selected view", reconnectedAlpha.viewMode, "TOTAL")
            expect("same-run Alpha session survives changing environments", reconnectedAlpha.miningTypes["Mining"]?.sessionItems?.get("GEM"), 2L)
            reconnectedAlpha.miningTypeBucket("Mining").clearSession()
            store.markDirty(Environment.ALPHA, 2_300)
            release.countDown()
            val backups = store.finish(2_400)
            expect("queued switch and exit preserve each immutable snapshot in order", writes,
                listOf("alpha_data.json" to 2L, "data.json" to 9L, "alpha_data.json" to null))
            expect("only pre-existing written ledgers are backed up", backups.map { it.name }.toSet(),
                setOf("data.json", "alpha_data.json"))
            expect("MAIN boss history removed after successful snapshot", history.exists(), false)

            val finalMain = gson.fromJson(mainFile.readText(), SkbData::class.java)
            val finalAlpha = gson.fromJson(alphaFile.readText(), SkbData::class.java)
            expect("MAIN reset isolation with same item key", finalMain.miningTypes["Mining"]?.sessionItems?.get("GEM"), 9L)
            expect("Alpha slice reset stays cleared", finalAlpha.miningTypes["Mining"]?.sessionItems, emptyMap<String, Long>())
            expect("Alpha session reset retains its own Total", finalAlpha.miningTypes["Mining"]?.totalItems?.get("GEM"), 2L)
            expect("imported MAIN boss count survives reload", finalMain.slayerTypes["Inferno Demonlord"]?.totalBosses, 12L)
            expect("MAIN preferences survive Alpha reset",
                listOf(finalMain.priceMode, finalMain.viewMode, finalMain.miningFilter, finalMain.slayerFilter, finalMain.nucleusTiming),
                listOf("INSTA_SELL", "SESSION", "Corpse", "Revenant Horror", false))
            expect("Alpha preferences survive its slice reset",
                listOf(finalAlpha.priceMode, finalAlpha.viewMode, finalAlpha.miningFilter, finalAlpha.slayerFilter, finalAlpha.nucleusTiming),
                listOf("SELL_OFFER", "TOTAL", "Mining", "Inferno Demonlord", true))
            val reopened = EnvironmentLedgers(directory, gson, executor, ::saveError)
            expect("Alpha starts in the session view after restart", reopened.data(Environment.ALPHA)?.viewMode, "SESSION")
            val beforeReopen = digest(alphaFile)
            reopened.finish(2_500)
            expect("startup view reset does not write the existing Alpha file", digest(alphaFile), beforeReopen)
        } finally {
            release.countDown()
            executor.shutdownNow()
        }
    }

    inTemporaryDirectory { directory ->
        val mainFile = File(directory, "data.json")
        val history = File(directory, "boss_history.json")
        mainFile.writeText("{}")
        history.writeText("""{"Inferno Demonlord":12}""")
        val errors = mutableListOf<String>()
        val executor = Executors.newSingleThreadExecutor()
        try {
            var attempts = 0
            val store = EnvironmentLedgers(directory, Gson(), executor, { operation, _ -> errors += operation }) { file, json ->
                expect("history is still present when attempting MAIN save", history.isFile, true)
                if (++attempts == 1) throw IOException("simulated write failure")
                replaceLedgerFile(file, json)
            }
            store.migrateMainOnce(0) { false }
            store.enqueueDue(1_000)
            store.finish(1_100)
            expect("failed MAIN write is retried at exit", attempts, 2)
            expect("only the failed attempt reported an error", errors, listOf("write data.json"))
            expect("history is removed after the successful retry", history.exists(), false)
        } finally {
            executor.shutdownNow()
        }
    }

    inTemporaryDirectory { directory ->
        val mainFile = File(directory, "data.json").apply { writeText("{broken") }
        val history = File(directory, "boss_history.json").apply { writeText("{}") }
        val before = digest(mainFile)
        val writes = mutableListOf<String>()
        val errors = mutableListOf<String>()
        val executor = Executors.newSingleThreadExecutor()
        try {
            val store = EnvironmentLedgers(directory, Gson(), executor, { operation, _ -> errors += operation }) { file, json ->
                writes += file.name
                replaceLedgerFile(file, json)
            }
            expect("damaged MAIN ledger is unavailable", store.data(Environment.MAIN), null)
            store.migrateMainOnce(1_000) { error("Damaged MAIN ledger cannot be migrated") }
            store.markDirty(Environment.MAIN, 1_000)
            store.markDirty(Environment.ALPHA, 1_000)
            store.finish(2_000)
            expect("healthy Alpha ledger can still save", writes, listOf("alpha_data.json"))
            expect("damaged MAIN bytes survive attempts to edit and migrate", digest(mainFile), before)
            expect("damaged MAIN's import file stays available", history.isFile, true)
            expect("damaged ledger reports a load error", errors, listOf("read data.json"))
        } finally {
            executor.shutdownNow()
        }
    }
}

fun runSlayerDropReplay(expect: (String, Any?, Any?) -> Unit) {
    println("Slayer drop announcements")
    val shard = "VERY RARE DROP! (Packmaster Shard) (+155\uE01A Magic Find)"
    val shardDrop = SlayerDrop(SlayerType.SVEN, "SHARD_PACKMASTER", 1L)
    val fragment = "RARE DROP! Sven Fragment (1.5% Chance)"
    val pointy = "CRAZY RARE DROP! (Pointy Eye) (+155\uE01A Magic Find)"
    val heart = "CRAZY RARE DROP! (Ever Regenerating Heart) (+155\uE01A Magic Find)"
    val highDice = "CRAZY RARE DROP! (High Class Archfiend Dice) (+140\uE01A Magic Find)"
    val diceDrop = SlayerDrop(SlayerType.INFERNO, "HIGH_CLASS_ARCHFIEND_DICE", 1L)
    val refund = "[Bazaar] Cancelled! Refunded 1x Packmaster Shard from cancelling Sell Offer!"
    val connection = ConnectionState(::SlayerDropAnnouncements)
    val main = TrackingScope(Environment.MAIN, 1)
    val alpha = TrackingScope(Environment.ALPHA, 2)
    inTemporaryDirectory { directory ->
        val gson = Gson()
        val executor = Executors.newSingleThreadExecutor()
        try {
            val store = EnvironmentLedgers(directory, gson, executor, ::saveError)
            fun receive(sequence: Long, text: String, time: Long, scope: TrackingScope = main): SlayerDrop? {
                val drop = connection.forScope(scope).receive(sequence, text) ?: return null
                val data = checkNotNull(store.data(scope.env))
                data.slayerTypeBucket(drop.slayer.questName).recordItem(drop.key, drop.amount, inSession = true)
                store.markDirty(scope.env, time)
                return drop
            }

            // Dec 9, 16:29:38 to 16:50:28. Four distinct notices used identical text.
            expect("first Shard booked on announcement", receive(1, shard, 0), shardDrop)
            expect("same packet sequence is idempotent", receive(1, shard, 0), null)
            expect("Cocoon notice has no item credit", receive(2, "YOU COCOONED YOUR SLAYER BOSS", 95_000), null)
            expect("client value alert has no item credit", receive(3, "+ Packmaster Shard +7.33M", 96_000), null)
            expect("Cocoon Shard booked before task completion", receive(4, shard, 96_000), shardDrop)
            expect("selling the Shard does not book another", receive(5,
                "[Bazaar] Sell Offer Setup! 1x Packmaster Shard for 11,235,710 coins.", 99_000), null)
            expect("delayed completion does not change the drop", receive(6, "SLAYER QUEST COMPLETE!", 101_900), null)
            expect("later identical Shard is independent", receive(7, shard, 1_056_000), shardDrop)
            expect("fourth Shard works without a completion or a quest snapshot", receive(8, shard, 1_226_000), shardDrop)
            for ((index, time) in listOf(1_240_000L, 1_243_000L, 1_247_000L, 1_250_000L).withIndex()) {
                expect("refund ${index + 1} has no item credit", receive(9L + index, refund, time), null)
            }
            expect("refund still parses as a purchase delivery", PurchaseDelivery.parse(refund), PurchaseDelivery("Packmaster Shard", 1, true))
            expect("replaying an older packet cannot change later entries", receive(4, shard, 1_251_000), null)

            expect("Pointy Eye booked directly", receive(13, pointy, 1_252_000), SlayerDrop(SlayerType.SVEN, "POINTY_EYE", 1L))
            expect("Ever Regenerating Heart booked directly", receive(14, heart, 1_253_000), SlayerDrop(SlayerType.SVEN, "EVER_REGENERATING_HEART", 1L))
            expect("a second Heart is another reward", receive(15, heart, 1_254_000), SlayerDrop(SlayerType.SVEN, "EVER_REGENERATING_HEART", 1L))
            expect("Sven Fragment booked independently from the main boss", receive(16, fragment, 1_255_000),
                SlayerDrop(SlayerType.SVEN, "SVEN_FRAGMENT", 1L))
            val otherFragments = mapOf(
                "Revenant" to (SlayerType.REVENANT to "REVENANT_FRAGMENT"),
                "Tarantula" to (SlayerType.TARANTULA to "TARANTULA_FRAGMENT"),
                "Voidgloom" to (SlayerType.VOIDGLOOM to "VOIDGLOOM_FRAGMENT"),
                "Inferno" to (SlayerType.INFERNO to "INFERNO_FRAGMENT"),
            )
            for ((index, entry) in otherFragments.entries.withIndex()) {
                val (name, expected) = entry
                expect("$name Fragment belongs to its announced Slayer", receive(17L + index,
                    "RARE DROP! $name Fragment (0.5% Chance)", 1_256_000L + index),
                    SlayerDrop(expected.first, expected.second, 1L))
            }
            expect("explicit fragment quantity is honored", receive(21, "RARE DROP! 2x Sven Fragment (1.5% Chance)", 1_257_000),
                SlayerDrop(SlayerType.SVEN, "SVEN_FRAGMENT", 2L))
            expect("client chat repeat markers do not become drop quantities", receive(22, "$shard (x2)", 1_258_000), null)
            expect("quoted player chat cannot pass the announcement parser", receive(23, "Party > OtherPlayer: $shard", 1_259_000), null)
            expect("unknown fragment stays on its existing route", receive(24, "RARE DROP! Divan Fragment (1.5% Chance)", 1_260_000), null)
            expect("archived Blaze dice notice credits loot without a pickup", receive(25, highDice, 1_260_010), diceDrop)
            expect("same dice packet is counted once", receive(25, highDice, 1_260_011), null)
            expect("copied dice announcement never adds loot", receive(26, "Party > OtherPlayer: $highDice", 1_260_020), null)
            expect("separate identical dice notices are independent", receive(27, highDice, 1_260_030), diceDrop)
            expect("dice notice without a Magic Find suffix", receive(
                28, "CRAZY RARE DROP! (High Class Archfiend Dice)", 1_260_040,
            ), diceDrop)

            val expectedSven = mapOf("SHARD_PACKMASTER" to 4L, "POINTY_EYE" to 1L,
                "EVER_REGENERATING_HEART" to 2L, "SVEN_FRAGMENT" to 3L)
            val sven = checkNotNull(store.data(main.env)).slayerTypeBucket(SlayerType.SVEN.questName)
            expect("replay records four Shards in Session", sven.sessionItems, expectedSven)
            expect("replay records four Shards in Total", sven.totalItems, expectedSven)
            val inferno = checkNotNull(store.data(main.env)).slayerTypeBucket(SlayerType.INFERNO.questName)
            expect("dice is credited only to Inferno", inferno.sessionItems[diceDrop.key] to inferno.totalItems[diceDrop.key], 3L to 3L)
            expect("dice is absent from the Sven slice", sven.totalItems[diceDrop.key], null)
            for (key in expectedSven.keys + otherFragments.values.map { it.second } + diceDrop.key) {
                expect("physical movement cannot add $key", SlayerDropAnnouncements.usesAnnouncement(key), true)
            }
            for (key in listOf("WOLF_TOOTH", "SOUL_OF_THE_OMEGA", "DIVAN_FRAGMENT", "ARCHFIEND_DICE")) {
                expect("$key stays on the existing pickup route", SlayerDropAnnouncements.usesAnnouncement(key), false)
            }
            store.finish(1_261_000)
            val mainFile = File(directory, "data.json")
            val mainHash = digest(mainFile)
            expect("a new connection accepts the same event number in Alpha", receive(1, shard, 1_262_000, alpha), shardDrop)
            store.finish(1_263_000)
            expect("Alpha drop leaves the verified MAIN file intact", digest(mainFile), mainHash)
            val reopened = EnvironmentLedgers(directory, gson, executor, ::saveError)
            expect("saved MAIN Sven totals survive reload",
                reopened.data(main.env)?.slayerTypes?.get(SlayerType.SVEN.questName)?.totalItems, expectedSven)
            expect("saved Alpha Sven total contains only its own Shard",
                reopened.data(alpha.env)?.slayerTypes?.get(SlayerType.SVEN.questName)?.totalItems, mapOf("SHARD_PACKMASTER" to 1L))
        } finally {
            executor.shutdownNow()
        }
    }
}

private fun saveError(operation: String, ex: Exception) {
    error("Unexpected ledger error during $operation: $ex")
}

private fun digest(file: File): String =
    HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(file.readBytes()))

private fun inTemporaryDirectory(run: (File) -> Unit) {
    val directory = Files.createTempDirectory("skb-ledgers-sim-").toFile()
    try {
        run(directory)
    } finally {
        check(directory.deleteRecursively())
    }
}
