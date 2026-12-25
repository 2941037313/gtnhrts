package com.gtnhrts.ui.hud;

import com.gtnhrts.RtsConfig;
import com.gtnhrts.building.topdown.client.controller.ClientRtsController;
import com.gtnhrts.compat.nei.NeiBridge;
import com.gtnhrts.ui.glass.AngelicaHudHook;
import com.gtnhrts.ui.glass.UiPrewarmer;
import com.gtnhrts.ui.island.MuoniumIslandBridge;
import com.gtnhrts.ui.island.RtsDynamicIsland;
import com.gtnhrts.ui.screen.Builder3DHud;
import com.gtnhrts.ui.screen.LiquidCommanderScreen;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.TickEvent;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiScreen;
import net.minecraftforge.client.event.GuiScreenEvent;
import net.minecraftforge.client.event.RenderGameOverlayEvent;
import org.lwjgl.input.Mouse;

/** Forge、Angelica 和可交互 GUI 共用同一个任务浮窗。 */
public final class RtsHudOverlay {
    private static final HudFrame FRAME = new HudFrame();

    @SubscribeEvent
    public void onRenderTick(TickEvent.RenderTickEvent event) {
        if (event.phase == TickEvent.Phase.START) FRAME.begin();
    }

    /** 仅当尚未以明确提示音调发布过时，才将待处理的 HUD 提示排入灵动岛！ */
    public static void drainGlobalToastToIsland(long nowMs) {
        Builder3DHud.GlobalToastBus.ToastEntry entry = Builder3DHud.GlobalToastBus.pollEntry();
        if (entry == null) return;
        String lastTone = MuoniumIslandBridge.getLastPublishedTone();
        long sinceLastMs = nowMs - MuoniumIslandBridge.getLastPublishedAtMs();
        boolean activeNonInfo = RtsDynamicIsland.get().hasActiveNotice(nowMs)
                && lastTone != null && !"info".equals(lastTone);
        if (LayoutPolicy.shouldPublishGlobalToastToIsland(
                entry.message, entry.alreadyOnIsland, activeNonInfo, sinceLastMs)) {
            String resolvedTone = LayoutPolicy.resolveToastTone(entry.tone, entry.message);
            MuoniumIslandBridge.publishNotice("GTNH-RTS", entry.message, resolvedTone);
        }
    }

    /** 在 HUDCaching 合成完成后由 Angelica 2.2+ 的 {@code ClientEventType.POST_RENDER_HUD} 调用。 */
    public static void onAngelicaPostRenderHud() {
        render(HudFrame.Source.ANGELICA, null);
    }

    /**
     * 当 {@link LiquidCommanderScreen} 打开时，隐藏原版 Minecraft 底部与中心的杂乱 HUD
     * （快捷栏、生命值、饥饿值、护甲值、经验条、准星），防止其透过 NEI 底部搜索栏
     * 或半透明液态玻璃控制台透出。
     */
    @SubscribeEvent
    public void onRenderOverlayPre(RenderGameOverlayEvent.Pre event) {
        if (event == null || event.type == null) return;
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || !(mc.currentScreen instanceof LiquidCommanderScreen)) return;
        switch (event.type) {
            case HOTBAR:
            case HEALTH:
            case FOOD:
            case ARMOR:
            case EXPERIENCE:
            case AIR:
            case JUMPBAR:
            case HEALTHMOUNT:
            case CROSSHAIRS:
            case BOSSHEALTH:
                event.setCanceled(true);
                break;
            default:
                break;
        }
    }

    @SubscribeEvent
    public void onRenderOverlay(RenderGameOverlayEvent.Post event) {
        if (event.type != RenderGameOverlayEvent.ElementType.TEXT) return;
        render(HudFrame.Source.FORGE, null);
    }

    private static boolean visible(Minecraft mc) {
        return RtsConfig.showHud && mc != null && mc.theWorld != null && mc.thePlayer != null
                && !mc.gameSettings.hideGUI && !mc.gameSettings.showDebugInfo
                && !ClientRtsController.get().isEnabled();
    }

    private static void render(HudFrame.Source source, GuiScreen gui) {
        if (!UiPrewarmer.isGpuPrewarmComplete()) UiPrewarmer.tickGpuUploadBudgeted(1_500_000L);
        Minecraft mc = Minecraft.getMinecraft();
        if (!visible(mc) || mc.currentScreen != gui || (gui != null && shouldSuppressIslandOnGui(gui))) return;
        if (!FRAME.claim(source, AngelicaHudHook.isHudCacheOverrideActive())) return;
        if (gui == null) drainGlobalToastToIsland(System.currentTimeMillis());
        RtsDynamicIsland.get().renderHud(mc, gui != null);
    }

    /**
     * 纯 Java 无头安全（headless-safe）的布局与白名单策略辅助类（零 {@code net.minecraft.*} 引用）。
     */
    public static final class LayoutPolicy {
        private LayoutPolicy() {}

        /**
         * 打开 GUI 界面时显示灵动岛的严格白名单判定：
         * 仅允许在原版聊天栏、原版暂停菜单，或隐藏了 NEI 的原版背包界面上显示。
         */
        public static boolean shouldSuppressForGui(boolean guiIsNull, boolean isChat, boolean isPauseMenu,
                                                   boolean isVanillaInventory, boolean neiVisible) {
            if (guiIsNull) return true;
            if (isChat || isPauseMenu) return false;
            if (isVanillaInventory) return neiVisible;
            return true;
        }

        /**
         * 防止当某条提示已经发布至灵动岛（或在同一 tick 窗口内刚刚发布过 {@code "err"}/{@code "ok"}/{@code "warn"}
         * 等非 info 通知）时，被 {@link RtsHudOverlay} 重复以 {@code "info"} 级别再次发布。
         */
        public static boolean shouldPublishGlobalToastToIsland(String message,
                                                               boolean alreadyOnIsland,
                                                               boolean islandHasActiveNonInfoNotice,
                                                               long msSinceLastIslandPublish) {
            if (message == null || message.trim().isEmpty()) return false;
            if (alreadyOnIsland) return false;
            if (islandHasActiveNonInfoNotice && msSinceLastIslandPublish >= 0L && msSinceLastIslandPublish < 600L) {
                return false;
            }
            return true;
        }

        public static String resolveToastTone(String explicitTone, String message) {
            if (explicitTone != null && !explicitTone.isEmpty() && !"info".equals(explicitTone)) {
                return explicitTone;
            }
            if (message != null) {
                String lo = message.toLowerCase(java.util.Locale.ROOT);
                if (message.contains("失败") || message.contains("错误") || message.contains("急停")
                        || message.contains("超时")
                        || lo.contains("fail") || lo.contains("error") || lo.contains("cannot")
                        || lo.contains("timeout") || lo.contains("emergency")) {
                    return "err";
                }
                if (message.contains("缺少") || message.contains("暂停") || message.contains("不足")
                        || message.contains("警告") || message.contains("停止") || message.contains("取消")
                        || lo.contains("missing") || lo.contains("warn") || lo.contains("pause")
                        || lo.contains("stop") || lo.contains("cancel") || lo.contains("lack")
                        || lo.contains("insufficient")) {
                    return "warn";
                }
                if (message.contains("已完成") || message.contains("成功") || message.contains("已恢复")
                        || message.contains("已启动") || message.contains("已加入")
                        || lo.contains("complete") || lo.contains("done") || lo.contains("success")
                        || lo.contains("start") || lo.contains("queue") || lo.contains("resumed")) {
                    return "ok";
                }
            }
            return "info";
        }
    }

    /**
     * 严格白名单：任务浮窗仅允许在原版聊天栏、暂停菜单，或隐藏了 NEI 的原版背包上显示。
     * 所有第三方全屏 Mod GUI（GTNH Planner、BetterQuesting、JourneyMap、魔导手册、
     * AE2/机器容器界面、NEI 配方视图、指挥台、Builder3D）均会自动隐藏灵动岛，绝不遮挡顶部工具栏。
     */
    public static boolean shouldSuppressIslandOnGui(GuiScreen gui) {
        if (gui == null) return LayoutPolicy.shouldSuppressForGui(true, false, false, false, true);
        boolean isChat = gui instanceof net.minecraft.client.gui.GuiChat;
        boolean isPause = gui instanceof net.minecraft.client.gui.GuiIngameMenu;
        boolean isInv = gui instanceof net.minecraft.client.gui.inventory.GuiInventory;
        boolean neiVis = true;
        if (isInv) {
            try {
                neiVis = NeiBridge.isNeiVisible();
            } catch (Throwable ignored) {
                neiVis = true;
            }
        }
        return LayoutPolicy.shouldSuppressForGui(false, isChat, isPause, isInv, neiVis);
    }

    @SubscribeEvent
    public void onGuiDrawPost(GuiScreenEvent.DrawScreenEvent.Post event) {
        if (event != null && event.gui != null) render(HudFrame.Source.GUI, event.gui);
    }

    /** 由 {@code MixinGuiScreen} 在 {@code GuiScreen.handleMouseInput} 头部（HEAD）调用，将鼠标点击路由至灵动岛卡片。 */
    public static boolean handleGuiScreenMouseClick(GuiScreen gui) {
        if (!RtsConfig.showHud || gui == null) return false;
        if (shouldSuppressIslandOnGui(gui)) return false;
        if (!Mouse.getEventButtonState()) return false; // 仅在鼠标按键按下时触发
        int button = Mouse.getEventButton();
        if (button != 0 && button != 1) return false;
        Minecraft mc = Minecraft.getMinecraft();
        if (!visible(mc) || mc.currentScreen != gui || gui.width <= 0 || gui.height <= 0) return false;
        int mcMx = Mouse.getEventX() * gui.width / Math.max(1, mc.displayWidth);
        int mcMy = gui.height - Mouse.getEventY() * gui.height / Math.max(1, mc.displayHeight) - 1;
        return RtsDynamicIsland.get().handleMouseClick(mcMx, mcMy, button);
    }
}
