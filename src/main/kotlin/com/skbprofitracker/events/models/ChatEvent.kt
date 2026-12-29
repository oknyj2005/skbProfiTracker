package com.skbprofitracker.events.models

import net.minecraft.network.chat.Component

/**
 * Called when a chat message is received, even if it got cancelled by another listener/mod.
 * @param message The message component received.
 * @param unformattedText The unformatted text of the message.
 */
class ChatEvent(val message: Component, val unformattedText: String)
