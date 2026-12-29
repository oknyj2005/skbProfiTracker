package com.skbprofitracker.events.publishers

import com.skbprofitracker.capture.SlayerDropAnnouncements
import com.skbprofitracker.environment.ConnectionState
import com.skbprofitracker.environment.TrackingEnvironment
import com.skbprofitracker.tracker.ActivityBucket
import com.skbprofitracker.utils.ChatUtils.removeFormatting
import com.skbprofitracker.utils.CommonUtils

object SlayerDropPublisher {
    private val announcements = ConnectionState(::SlayerDropAnnouncements)
    internal var wearingHelmet: () -> Boolean = { false }

    fun onServerChat(sequence: Long, message: String) {
        val scope = TrackingEnvironment.captureScope ?: return
        val receivedAt = System.currentTimeMillis()
        CommonUtils.runWithCatching("Failed to track a Slayer drop") {
            val text = message.removeFormatting()
            val parser = announcements.forScope(scope)
            val drop = parser.receive(sequence, text)
            if (drop != null) {
                val drops = PickupSettlement.session(scope).drops
                if (ActivityBucket.isPaused) drops.ignorePausedAnnouncement(drop.key, receivedAt)
                else drops.announce(drop, receivedAt, wearingHelmet(), text)
            } else {
                val result = parser.result(sequence, text) ?: return@runWithCatching
                PickupSettlement.session(scope).drops.outcome(result, receivedAt, ActivityBucket.isPaused)
            }
        }
    }
}
