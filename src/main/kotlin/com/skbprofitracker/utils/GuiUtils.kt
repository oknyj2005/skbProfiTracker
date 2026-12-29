package com.skbprofitracker.utils

import com.skbprofitracker.SkbMod
import com.skbprofitracker.utils.ChatUtils.getUnformattedString
import net.minecraft.client.gui.screens.ChatScreen
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.gui.screens.inventory.InventoryScreen
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen

object GuiUtils {
    fun getBlockingScreen() = SkbMod.mc.getScreenCompat().takeUnless { it is ChatScreen }

    fun isInChest() = isInChest(getBlockingScreen())
    fun isInChest(screen: Screen?) =
        screen is AbstractContainerScreen<*> && screen !is InventoryScreen

    fun getCurrentChestName() = getCurrentChestName(getBlockingScreen())
    fun getCurrentChestName(screen: Screen?) = screen?.title?.getUnformattedString()

    fun isInSacksGui() = isInSacksGui(getCurrentChestName())
    fun isInSacksGui(title: String?): Boolean {
        if (title == null) return false
        // "Sack of Sacks" is the one the Insert inventory button lives in, and it matches neither
        // of the old shapes, so deposits made from it were never recorded.
        return title.contains("sack", ignoreCase = true)
    }
}
