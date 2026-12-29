package com.skbprofitracker.events.publishers

import com.skbprofitracker.capture.ExcavationRewardBlock
import com.skbprofitracker.environment.ConnectionState
import com.skbprofitracker.environment.TrackingEnvironment
import com.skbprofitracker.environment.TrackingScopeChanged
import com.skbprofitracker.events.EventBus
import com.skbprofitracker.events.models.ChatEvent
import com.skbprofitracker.events.models.GuiClosedEvent
import com.skbprofitracker.items.ItemTable
import com.skbprofitracker.utils.Debug
import com.skbprofitracker.utils.GuiUtils

internal object FossilExcavation {
    private class Rewards {
        val block = ExcavationRewardBlock()
        var closedAt: Long? = null
    }

    private val rewards = ConnectionState(::Rewards)

    fun init() {
        EventBus.subscribeCapture(ChatEvent::class) { event ->
            val scope = TrackingEnvironment.captureScope ?: return@subscribeCapture
            val now = System.currentTimeMillis()
            val (name, amount) = rewards.forScope(scope).block.accept(event.unformattedText, now) ?: return@subscribeCapture
            // Powder and essence are currencies, not items delivered to the inventory or sacks.
            if (name.endsWith(" Powder") || name.endsWith(" Essence") || amount > Int.MAX_VALUE) return@subscribeCapture
            val keys = ItemTable.getChatKeys(name)
            if (keys.isEmpty()) return@subscribeCapture
            val settlement = PickupSettlement.session(scope)
            settlement.invalidateStash()
            settlement.reconciliation.deliveries.record(keys, amount.toInt(), now, canEnterSack = true)
            Debug.decision("[excavation] exclude $name x$amount")
        }
        EventBus.subscribeCapture(GuiClosedEvent::class) {
            val scope = TrackingEnvironment.captureScope ?: return@subscribeCapture
            if (isOpen(it.guiName)) rewards.forScope(scope).closedAt = System.currentTimeMillis()
        }
        EventBus.subscribe(TrackingScopeChanged::class) { rewards.clear() }
    }

    fun isOpen(title: String? = GuiUtils.getCurrentChestName()): Boolean = ExcavationRewardBlock.isExcavator(title)

    fun justClosed(now: Long): Boolean = rewards.get(TrackingEnvironment.captureScope)?.closedAt
        ?.let { now - it in 0..ExcavationRewardBlock.RESULT_WINDOW_MS } == true

    fun hasEssenceReward(now: Long): Boolean = isOpen() || justClosed(now) || rewards.get(TrackingEnvironment.captureScope)?.block?.recentResult(now) == true
}
