package com.skbprofitracker.events.models

import com.skbprofitracker.utils.TabListAndScoreboardUtils
import net.minecraft.client.Minecraft

data class ClientTickEvent(val mc: Minecraft) {
    val scoreboardLines: List<String> get() = TabListAndScoreboardUtils.getUnformattedScoreboardLines(mc)
}
