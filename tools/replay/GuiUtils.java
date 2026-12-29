package com.skbprofitracker.utils;
import net.minecraft.client.gui.screens.Screen;
import java.util.Map;
public final class GuiUtils {
    public static final GuiUtils INSTANCE = new GuiUtils();
    public static String title;
    public static Screen screen;
    public static Map<String,Integer> inventory,container;
    public static long time;
    public static long skew; public static long step;
    public static long now(){long t=time;time+=step;return t;} public static long removalTime(){return time+skew;}
    public String getCurrentChestName(Screen screen) { return getCurrentChestName(); }
    public boolean isInChest(Screen screen) { return screen != null; }
    public boolean isInSacksGui(String title) { return isInSacksGui(); }
    public String getCurrentChestName(){return title;}
    public Screen getBlockingScreen(){return screen;}
    public boolean isInChest(){return screen!=null;}
    public boolean isInSacksGui(){return title!=null && title.toLowerCase().contains("sack");}
}

