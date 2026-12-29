package com.skbprofitracker.utils

import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.Screen
import net.minecraft.network.chat.Component

fun Minecraft.getScreenCompat(): Screen? {
    return gui.screen()
}

fun Minecraft.setScreenCompat(screen: Screen?) {
    if (screen == null) gui.setScreen(null) else setScreenAndShow(screen)
}

fun Minecraft.addClientChatMessageCompat(message: Component) {
    gui.hud.getChat().addClientSystemMessage(message)
}
