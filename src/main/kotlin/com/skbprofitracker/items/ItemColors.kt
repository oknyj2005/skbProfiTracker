package com.skbprofitracker.items

import com.skbprofitracker.environment.TrackingEnvironment
import com.skbprofitracker.utils.CommonUtils
import com.skbprofitracker.utils.ItemUtils
import com.skbprofitracker.utils.data.PersistentDataManager
import net.minecraft.world.item.ItemStack

/**
 * Remembers the rarity colour of every item key the player has ever picked up.
 *
 * Feesh ships a table where every display name already carries its rarity prefix; we
 * generate our table from NEU names, so the colour has to be captured from the hover
 * lore at pickup time and persisted, otherwise the overlay looks monochrome.
 */
object ItemColors {
    private const val DEFAULT = "§f"
    internal var revision = 0L
        private set

    fun learn(entry: ItemTable.Entry, stack: ItemStack) {
        if (entry.color != null) return
        val scope = TrackingEnvironment.captureScope ?: return
        val colors = PersistentDataManager.activeData?.itemColors ?: return
        if (colors.containsKey(entry.key)) return
        CommonUtils.runWithCatching("Failed to learn item color for ${entry.key}") {
            val prefix = ItemUtils.getRarityPrefix(stack) ?: return@runWithCatching
            colors[entry.key] = prefix
            revision++
            PersistentDataManager.markDirty(scope.env)
        }
    }

    fun get(key: String): String =
        ItemTable.getByKey(key)?.color
            ?: PersistentDataManager.itemColor(key)
            ?: DEFAULT
}
