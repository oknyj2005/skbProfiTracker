package com.skbprofitracker.utils;

import net.minecraft.client.gui.screens.Screen;

public final class GuiUtils {
    public static final GuiUtils INSTANCE = new GuiUtils();

    public String getCurrentChestName(Screen screen) { return getCurrentChestName(); }
    public boolean isInChest(Screen screen) { return screen != null; }
    public boolean isInSacksGui(String title) { return isInSacksGui(); }
    public String getCurrentChestName() {
        return null;
    }

    public Screen getBlockingScreen() {
        return null;
    }

    public boolean isInSacksGui() {
        return false;
    }
}
