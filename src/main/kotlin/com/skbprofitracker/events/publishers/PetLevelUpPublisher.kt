package com.skbprofitracker.events.publishers

import com.skbprofitracker.events.EventBus
import com.skbprofitracker.events.models.ChatEvent
import com.skbprofitracker.events.models.PetLevelUpEvent
import com.skbprofitracker.utils.CommonUtils
import com.skbprofitracker.utils.ChatUtils.getFormattedString
import com.skbprofitracker.utils.ChatUtils.removeFormatting
import com.skbprofitracker.utils.WorldUtils

object PetLevelUpPublisher {
    // §aYour §5Ender Dragon §aleveled up to level §981§a!
    // Your Rose Dragon leveled up to level 100!
    private val PATTERN = Regex("^§aYour (.*?) §aleveled up to level (.*?)§a\\!$")
    private val PET_WITH_MAX_LEVEL_200 = listOf("Golden Dragon", "Rose Dragon", "Jade Dragon") // Exception: Ender Dragon

    fun init() {
        EventBus.subscribeCapture(ChatEvent::class, ::onChat)
    }

    private fun onChat(event: ChatEvent) {
        val text = event.unformattedText
        if (!text.startsWith("Your ") ||
            !(text.endsWith(" leveled up to level 100!") || text.endsWith(" leveled up to level 200!"))
        ) return
        if (!WorldUtils.isInSkyblock()) return

        CommonUtils.runWithCatching("Failed to handle pet level up.") {
            val matchResult = PATTERN.matchEntire(event.message.getFormattedString()) ?: return@onChat
            val petDisplayName = matchResult.groupValues[1]
            if (petDisplayName.isNullOrBlank()) return@onChat
   
            val petLevel = matchResult.groupValues[2].removeFormatting().toIntOrNull() ?: return@onChat
            val petName = petDisplayName.removeFormatting()
            val isPetWithMaxLevel200 = PET_WITH_MAX_LEVEL_200.any { petName.contains(it) }

            if (isPetWithMaxLevel200 && petLevel != 200) return@onChat
            if (!isPetWithMaxLevel200 && petLevel != 100) return@onChat

            EventBus.publish(
                PetLevelUpEvent(
                    petName = petName,
                    petDisplayName = petDisplayName,
                    level = petLevel
                )
            )
        }
    }
}
