package com.skbprofitracker.events.publishers

import com.skbprofitracker.environment.TrackingScopeChanged
import com.skbprofitracker.events.EventBus
import com.skbprofitracker.events.models.ChatEvent
import com.skbprofitracker.events.models.WorldChangedEvent
import com.skbprofitracker.tracker.ActivityBucket
import com.skbprofitracker.tracker.CostLedger

/**
 * `  CRYSTAL NUCLEUS LOOT BUNDLE` followed by indented reward lines and a `▬▬▬` footer.
 *
 * Powder lines are printed in the same block but are not items, so they are skipped here.
 */
object NucleusLootPublisher {
    private val block = ChatLootBlock(
        label = "nucleus",
        slice = ActivityBucket.MINING_NUCLEUS,
        startPattern = Regex("\\s+CRYSTAL NUCLEUS LOOT BUNDLE.*"),
        skipName = { it.contains(" Powder") },
        onStart = { _, _ -> CostLedger.onNucleusOpened() },
    )

    fun init() {
        EventBus.subscribe(TrackingScopeChanged::class) { block.clear() }
        EventBus.subscribeCapture(ChatEvent::class) { block.onChat(it.unformattedText) }
        EventBus.subscribe(WorldChangedEvent::class) { block.onWorldChanged() }
    }
}
