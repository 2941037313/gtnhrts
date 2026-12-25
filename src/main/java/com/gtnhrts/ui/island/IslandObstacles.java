package com.gtnhrts.ui.island;

import com.gtnhrts.ui.glass.LiquidGlassRenderer;
import com.gtnhrts.ui.glass.UiScaleFrame;
import com.gtnhrts.ui.island.IslandLayout.Rect;
import cpw.mods.fml.common.Loader;
import net.minecraft.client.Minecraft;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

/** Resolve optional mod handles once. Bounds and visibility can change between any two frames. */
public final class IslandObstacles {
    private static final Field NOTICE_TIME = noticeTime();
    private static final JourneyMap MAP = JourneyMap.find();
    private static final Waila WAILA = Waila.find();
    private static final boolean HAS_WAILA = WAILA != null || Loader.isModLoaded("Waila");

    private IslandObstacles() {}

    static IslandLayout.Slot place(Minecraft mc, double width, double minHeight) {
        double sw = UiScaleFrame.width(), sh = UiScaleFrame.height();
        double guiScale = LiquidGlassRenderer.getScaleFactor(mc) / UiScaleFrame.dpr();
        double[] player = MuoniumIslandBridge.getLiveIslandBounds();
        Rect music = player == null ? null : new Rect(player[0], player[1], player[0] + player[2], player[1] + player[3]);
        return IslandLayout.place(sw, sh, guiScale, width, minHeight,
                MAP.bounds(sw, sh), wailaBounds(sw, sh, guiScale), music, vanillaNotice(mc));
    }

    // 1.7.10 GuiAchievement uses the same timer for the inventory tutorial and achievement popups.
    private static Field noticeTime() {
        try {
            Field field = net.minecraft.client.gui.achievement.GuiAchievement.class.getDeclaredField("field_146263_l");
            field.setAccessible(true);
            return field;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
            return null;
        }
    }

    public static Rect vanillaNotice(Minecraft mc) {
        if (NOTICE_TIME == null || mc == null || mc.guiAchievement == null || mc.thePlayer == null) return null;
        try {
            if (NOTICE_TIME.getLong(mc.guiAchievement) == 0) return null;
        } catch (IllegalAccessException | RuntimeException ignored) {
            return null;
        }
        double scale = LiquidGlassRenderer.getScaleFactor(mc) / UiScaleFrame.dpr();
        double right = UiScaleFrame.width();
        return new Rect(right - 160 * scale, 0, right, 32 * scale);
    }

    private static Rect wailaBounds(double sw, double sh, double guiScale) {
        if (!HAS_WAILA) return null;
        if (WAILA != null) {
            try {
                return WAILA.bounds(guiScale);
            } catch (ReflectiveOperationException | LinkageError | RuntimeException ignored) {}
        }
        return new Rect(sw / 4, 0, sw * .75, Math.min(sh / 4, 48 * guiScale));
    }

    private record JourneyMap(Method enabled, Method bounds, boolean installed) {
        static JourneyMap find() {
            try {
                Class<?> hud = Class.forName("journeymap.api.minimap.MiniMapHud");
                return new JourneyMap(hud.getMethod("isEnabled"), hud.getMethod("getBounds"), true);
            } catch (ReflectiveOperationException | LinkageError | RuntimeException ignored) {
                return new JourneyMap(null, null, Loader.isModLoaded("journeymap"));
            }
        }

        Rect bounds(double sw, double sh) {
            boolean showing = installed;
            int[] edges = null;
            try {
                if (enabled != null) showing = Boolean.TRUE.equals(enabled.invoke(null));
                if (showing && bounds != null) edges = (int[]) bounds.invoke(null);
            } catch (ReflectiveOperationException | LinkageError | RuntimeException ignored) {}
            return IslandLayout.minimap(showing, edges, sw, sh, UiScaleFrame.dpr());
        }
    }

    // Waila 1.19.36 draws Tooltip.{x,y,w,h} after applying OverlayConfig.scale to the GUI matrix.
    private record Waila(Method visible, Field tooltip, Field scale, Field x, Field y, Field w, Field h) {
        static Waila find() {
            try {
                String pkg = "mcp.mobius.waila.overlay.";
                Method visible = Class.forName(pkg + "OverlayRenderer").getMethod("isOverlayVisible");
                Field tip = field(Class.forName(pkg + "WailaTickHandler"), "tooltip");
                Class<?> type = tip.getType();
                return new Waila(visible, tip, Class.forName(pkg + "OverlayConfig").getField("scale"),
                        field(type, "x"), field(type, "y"), field(type, "w"), field(type, "h"));
            } catch (ReflectiveOperationException | LinkageError | RuntimeException ignored) {
                return null;
            }
        }

        private static Field field(Class<?> type, String name) throws NoSuchFieldException {
            Field result = type.getDeclaredField(name);
            result.setAccessible(true);
            return result;
        }

        Rect bounds(double guiScale) throws ReflectiveOperationException {
            if (!Boolean.TRUE.equals(visible.invoke(null))) return null;
            Object tip = tooltip.get(null);
            if (tip == null) return null;
            return IslandLayout.tooltip(x.getInt(tip), y.getInt(tip), w.getInt(tip), h.getInt(tip),
                    guiScale * scale.getFloat(null));
        }
    }
}
