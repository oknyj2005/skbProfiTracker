package com.skbprofitracker.events

import com.skbprofitracker.environment.TrackingEnvironment
import com.skbprofitracker.events.models.ActionBarEvent
import com.skbprofitracker.events.models.ChatEvent
import com.skbprofitracker.events.models.ClientTickEvent
import com.skbprofitracker.events.models.GameClosedEvent
import com.skbprofitracker.events.models.GuiClosedEvent
import com.skbprofitracker.events.models.WorldChangedEvent
import com.skbprofitracker.utils.Debug
import com.skbprofitracker.utils.ChatUtils.getUnformattedString
import kotlin.reflect.KClass
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.client.gui.screens.inventory.AbstractSignEditScreen
import net.minecraft.client.gui.screens.ChatScreen
import net.minecraft.client.gui.screens.inventory.InventoryScreen
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLevelEvents as ClientWorldEvents

object EventBus {
    private val subscribers = mutableMapOf<KClass<*>, MutableList<(Any) -> Unit>>()
    private val captureEvents = mutableSetOf<KClass<*>>()

    fun publish(event: Any) {
        if (event::class in captureEvents) TrackingEnvironment.refresh()
        // Chat handlers run inside the packet handler: an exception escaping from here makes
        // vanilla drop the connection ("Failed to handle packet ... disconnecting"), so every
        // subscriber is isolated and only logged.
        subscribers[event::class]?.forEach { handler ->
            try {
                handler(event)
            } catch (t: Throwable) {
                Debug.log("[event] ${event::class.simpleName} handler failed: ${t.message}")
                t.printStackTrace()
            }
        }
    }

    fun <T : Any> subscribe(eventType: KClass<T>, callback: (T) -> Unit) {
        val callbacks = subscribers.getOrPut(eventType) { mutableListOf() }
        callbacks.add(callback as (Any) -> Unit)
    }

    fun <T : Any> subscribeCapture(eventType: KClass<T>, callback: (T) -> Unit) {
        captureEvents.add(eventType)
        subscribe(eventType) { event ->
            if (!Minecraft.getInstance().isSameThread) return@subscribe
            val scope = TrackingEnvironment.captureScope ?: return@subscribe
            if (event !is GuiClosedEvent || event.openedOn == scope) callback(event)
        }
    }

    fun init() {
        ClientReceiveMessageEvents.ALLOW_GAME.register { message, isOverlay ->
            val unformatted = message.getUnformattedString()
            if (isOverlay) {
                publish(ActionBarEvent(unformatted))
            } else {
                publish(ChatEvent(message, unformatted))
            }
            true
        }

        ScreenEvents.AFTER_INIT.register { _, screen, _, _ ->
            val openedOn = TrackingEnvironment.scope
            ScreenEvents.remove(screen).register {
                val guiName = when (screen) {
                    is ChatScreen -> "Chat"
                    is InventoryScreen -> "Inventory"
                    is AbstractContainerScreen<*> -> screen.title.getUnformattedString()
                    else -> screen.title.getUnformattedString().takeIf { it.contains("sack", ignoreCase = true) }
                        ?: screen.javaClass.getSimpleName()
                }
                publish(GuiClosedEvent(guiName, openedOn, screen is AbstractSignEditScreen))
            }

        }

        ClientTickEvents.END_CLIENT_TICK.register { client ->
            publish(ClientTickEvent(client))
        }

        ClientLifecycleEvents.CLIENT_STOPPING.register {
            publish(GameClosedEvent())
        }

        ClientWorldEvents.AFTER_CLIENT_LEVEL_CHANGE.register { mc, world ->
            publish(WorldChangedEvent(mc, world))
        }
    }
}
