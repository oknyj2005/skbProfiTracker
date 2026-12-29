package com.skbprofitracker.events.publishers

import com.skbprofitracker.capture.RiftBossRun
import com.skbprofitracker.environment.ConnectionState
import com.skbprofitracker.environment.TrackingEnvironment
import com.skbprofitracker.environment.TrackingScopeChanged
import com.skbprofitracker.events.EventBus
import com.skbprofitracker.events.models.ClientTickEvent
import com.skbprofitracker.tracker.ActivityBucket
import com.skbprofitracker.tracker.BucketLedger
import com.skbprofitracker.utils.ChatUtils.removeFormatting
import com.skbprofitracker.utils.TabListAndScoreboardUtils

object RiftBossPublisher {
    private val runs = ConnectionState(::RiftBossRun)
    private val cancellation = Regex("^(?:SLAYER QUEST (?:FAILED|CANCEL(?:L)?ED)!|You (?:have )?cancel(?:l)?ed your Slayer Quest[.!])$", RegexOption.IGNORE_CASE)

    fun init() {
        EventBus.subscribe(TrackingScopeChanged::class) { runs.clear() }
        EventBus.subscribeCapture(ClientTickEvent::class) { event ->
            val scope = TrackingEnvironment.captureScope ?: return@subscribeCapture
            if (ActivityBucket.isInRift()) runs.forScope(scope).observe(event.scoreboardLines)
            else runs.clear()
        }
    }

    fun onServerChat(message: String) {
        val scope = TrackingEnvironment.captureScope ?: return
        if (!ActivityBucket.isInRift()) return
        val text = message.removeFormatting().trim()
        when {
            text == "SLAYER QUEST STARTED!" -> runs.forScope(scope).start()
            text == "SLAYER QUEST COMPLETE!" -> {
                val run = runs.forScope(scope)
                run.observe(TabListAndScoreboardUtils.getUnformattedScoreboardLines())
                val tier = run.complete(System.currentTimeMillis()) ?: return
                if (!ActivityBucket.isPaused) BucketLedger.addRiftBossKill(scope, tier)
            }
            cancellation.matches(text) -> runs.get(scope)?.end()
        }
    }
}
