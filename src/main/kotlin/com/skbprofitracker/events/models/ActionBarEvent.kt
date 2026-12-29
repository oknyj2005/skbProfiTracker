package com.skbprofitracker.events.models

/**
 * Called when an action bar message is received, even if it got cancelled by another listener/mod.
 * @param unformattedText The unformatted text of the message.
 */
class ActionBarEvent(val unformattedText: String)
