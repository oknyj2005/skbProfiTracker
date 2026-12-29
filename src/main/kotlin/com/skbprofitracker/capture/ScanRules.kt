package com.skbprofitracker.capture

/** What the player currently has open. */
enum class ScreenKind { NONE, SACK, CONTAINER, CUSTOM_MENU, CONVERSION, BAZAAR }

/** How a decrease of the inventory total should be treated. */
enum class RemovalVerdict {
    /** Nothing is open: the item was really spent, so charge it and credit the removal. */
    COST_AND_CREDIT,

    /** Items moved into a sack and will be reported on a `[Sacks] +` line. */
    DEPOSIT,

    /** Titled menu (drill anvil, forge, pets) or Hypixel's own menu: the item is gone for good. */
    IGNORE,
}

object ScanRules {
    internal const val POST_SACK_DEPOSIT_MS = 2_000L

    fun removalVerdict(
        screen: ScreenKind,
        msSinceSackClosed: Long = Long.MAX_VALUE,
        postSackDepositMs: Long = POST_SACK_DEPOSIT_MS,
        handSackUsedRecently: Boolean = false,
        leavingSackGui: Boolean = false,
    ): RemovalVerdict = when {
        screen == ScreenKind.BAZAAR -> RemovalVerdict.IGNORE
        leavingSackGui || screen == ScreenKind.SACK -> RemovalVerdict.DEPOSIT
        screen != ScreenKind.NONE -> RemovalVerdict.IGNORE
        msSinceSackClosed < postSackDepositMs || handSackUsedRecently -> RemovalVerdict.DEPOSIT
        else -> RemovalVerdict.COST_AND_CREDIT
    }
}
