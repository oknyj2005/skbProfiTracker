package com.skbprofitracker.capture

import com.skbprofitracker.tracker.SlayerType
import java.util.Locale

internal data class SlayerDrop(val slayer: SlayerType, val key: String, val amount: Long)

/** The packet hook delivers personal system messages in order on the client thread. */
internal class SlayerDropAnnouncements {
    private var lastDropSequence = 0L

    fun receive(sequence: Long, text: String): SlayerDrop? {
        if (sequence <= lastDropSequence) return null
        val drop = parse(text.trim()) ?: return null
        lastDropSequence = sequence
        return drop
    }

    data class Outcome(val key: String, val deleted: Boolean, val amount: Long?)

    fun result(sequence: Long, text: String): Outcome? {
        if (sequence <= lastDropSequence) return null
        val match = helmet.matchEntire(text.trim()) ?: return null
        val deleted = match.groupValues[1] == "WOMP WOMP"
        if (deleted != (match.groupValues[2] == "DELETED")) return null
        val name = match.groupValues[4]
        val key = bossRewards[name]?.key ?: name.uppercase(Locale.ROOT).replace(' ', '_').takeIf { it in fragmentTypes }
            ?: return null
        val count = match.groupValues[3].ifEmpty { match.groupValues[5] }
        val quantity = if (count.isEmpty()) null else amount(count) ?: return null
        lastDropSequence = sequence
        return Outcome(key, deleted, quantity)
    }

    companion object {
        private val helmet = Regex(
            """(JACKPOT|WOMP WOMP)! (?:You|Your High Class Archfiend Helmet) just (DOUBLED|DELETED) (?:an? |([\d,]+)x )?(.+?)(?: x([\d,]+))?!""",
        )

        private class BossReward(val slayer: SlayerType, val key: String)

        private val bossRewards = mapOf(
            // A full inventory may leave only the personal drop notice and an unquantified
            // "all items" stash receipt. Keep shared rewards (e.g. Paragon Shard) out.
            "Severed Hand" to BossReward(SlayerType.REVENANT, "SEVERED_HAND"),
            "Shredded Sinew" to BossReward(SlayerType.REVENANT, "SHARD_OF_THE_SHREDDED"),
            "Scythe Blade" to BossReward(SlayerType.REVENANT, "SCYTHE_BLADE"),
            "Warden Heart" to BossReward(SlayerType.REVENANT, "WARDEN_HEART"),
            "Beheaded Horror" to BossReward(SlayerType.REVENANT, "BEHEADED_HORROR"),
            "Revenant Catalyst" to BossReward(SlayerType.REVENANT, "REVENANT_CATALYST"),
            "Undead Catalyst" to BossReward(SlayerType.REVENANT, "UNDEAD_CATALYST"),
            "Festering Maggot" to BossReward(SlayerType.REVENANT, "FESTERING_MAGGOT"),
            "Revenant Shard" to BossReward(SlayerType.REVENANT, "SHARD_REVENANT"),
            "Smite VI" to BossReward(SlayerType.REVENANT, "ENCHANTMENT_SMITE_6"),
            "◆ Snake Rune I" to BossReward(SlayerType.REVENANT, "SNAKE_RUNE;1"),
            "Revenant Viscera" to BossReward(SlayerType.REVENANT, "REVENANT_VISCERA"),
            "Foul Flesh" to BossReward(SlayerType.REVENANT, "FOUL_FLESH"),
            "Pointy Eye" to BossReward(SlayerType.SVEN, "POINTY_EYE"),
            "Ever Regenerating Heart" to BossReward(SlayerType.SVEN, "EVER_REGENERATING_HEART"),
            "Packmaster Shard" to BossReward(SlayerType.SVEN, "SHARD_PACKMASTER"),
            "High Class Archfiend Dice" to BossReward(SlayerType.INFERNO, "HIGH_CLASS_ARCHFIEND_DICE"),
        )
        private val fragmentTypes = SlayerType.entries.filter { it != SlayerType.RIFTSTALKER }
            .associateBy { "${it.name}_FRAGMENT" }
        private val sources = bossRewards.values.associate { it.key to it.slayer } + fragmentTypes
        private val bossNotice = Regex(
            """(?:(?:CRAZY |VERY )?RARE|INSANE) DROP! \((?:(\d[\d,]*)x )?([^()]+)\)( \(\+[^()]+ Magic Find\))?""",
        )
        private val fragmentNotice = Regex(
            """RARE DROP! (?:(\d[\d,]*)x )?([A-Za-z]+ Fragment) \([\d,.]+% Chance\)""",
        )

        fun usesAnnouncement(key: String): Boolean = key in sources

        fun verifiedSource(key: String, slice: String?): SlayerType? =
            sources[key]?.takeIf { it.questName == slice }

        private fun parse(text: String): SlayerDrop? {
            bossNotice.matchEntire(text)?.let { match ->
                val reward = bossRewards[match.groupValues[2]] ?: return null
                val amount = amount(match.groupValues[1]) ?: return null
                return SlayerDrop(reward.slayer, reward.key, amount)
            }
            val match = fragmentNotice.matchEntire(text) ?: return null
            val key = match.groupValues[2].uppercase(Locale.ROOT).replace(' ', '_')
            val slayer = fragmentTypes[key] ?: return null
            val amount = amount(match.groupValues[1]) ?: return null
            return SlayerDrop(slayer, key, amount)
        }

        private fun amount(text: String): Long? =
            text.ifEmpty { "1" }.replace(",", "").toLongOrNull()?.takeIf { it > 0 }
    }
}
