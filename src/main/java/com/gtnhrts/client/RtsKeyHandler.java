package com.gtnhrts.client;

import com.gtnhrts.RtsConfig;
import com.gtnhrts.features.lootgames.PuzzleController;
import com.gtnhrts.building.projection.DemolitionManager;
import com.gtnhrts.building.projection.ProjectionManager;
import com.gtnhrts.building.topdown.client.bootstrap.ClientKeyMappings;
import com.gtnhrts.building.topdown.client.controller.ClientRtsController;
import com.gtnhrts.production.execution.TaskManager;
import com.gtnhrts.ui.island.MuoniumIslandBridge;
import com.gtnhrts.ui.screen.LiquidCommanderScreen;
import cpw.mods.fml.client.registry.ClientRegistry;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.InputEvent;
import net.minecraft.client.Minecraft;
import net.minecraft.client.settings.KeyBinding;
import net.minecraft.util.EnumChatFormatting;
import org.lwjgl.input.Keyboard;

/**
 * 注册 GTNH RTS 自动合成快捷键，并与 Hcrab/RTSbuilding 保持零冲突
 * （后者占用 [G] 键开启俯视角 RTS 建造模式，并在 RTS 模式内使用 [P] 键固定快捷栏槽位）。
 */
public final class RtsKeyHandler {
    private static final String CATEGORY = "key.categories.gtnhrts";

    /** 打开 GTNH 多阶段自动合成指挥官界面（默认 [B] 键，将 [G] 键原封不动留给 RTS 建造模式！）。 */
    public static final KeyBinding KEY_OPEN_RTS =
            new KeyBinding("key.gtnhrts.open_rts", Keyboard.KEY_B, CATEGORY);
    /** 打开 GTNH OreSim + SeedCracker + 种子导引挖矿面板（默认 [O] 键，与 oHfok/oresim 保持一致）。 */
    public static final KeyBinding KEY_OPEN_ORESIM =
            new KeyBinding("key.gtnhrts.open_oresim", Keyboard.KEY_O, CATEGORY);
    public static final KeyBinding KEY_PRODUCE_HOVER =
            new KeyBinding("key.gtnhrts.nei_produce", Keyboard.KEY_K, CATEGORY);
    public static final KeyBinding KEY_PUZZLE_HINTS =
            new KeyBinding("key.gtnhrts.puzzle_hints", Keyboard.KEY_L, CATEGORY);
    public static final KeyBinding KEY_STOP_ALL =
            new KeyBinding("key.gtnhrts.stop_all", Keyboard.KEY_P, CATEGORY);
    public static final KeyBinding KEY_TOGGLE_HUD =
            new KeyBinding("key.gtnhrts.toggle_hud", Keyboard.KEY_H, CATEGORY);
    public static final KeyBinding KEY_SKIP_STORAGE =
            new KeyBinding("key.gtnhrts.skip_storage", Keyboard.KEY_END, CATEGORY);
    public static final KeyBinding KEY_EXCLUDE_STORAGE =
            new KeyBinding("key.gtnhrts.exclude_storage", Keyboard.KEY_DELETE, CATEGORY);

    public static void registerKeyBindings() {
        ClientRegistry.registerKeyBinding(KEY_OPEN_RTS);
        ClientRegistry.registerKeyBinding(KEY_OPEN_ORESIM);
        ClientRegistry.registerKeyBinding(KEY_PRODUCE_HOVER);
        ClientRegistry.registerKeyBinding(KEY_STOP_ALL);
        ClientRegistry.registerKeyBinding(KEY_PUZZLE_HINTS);
        ClientRegistry.registerKeyBinding(KEY_TOGGLE_HUD);
        ClientRegistry.registerKeyBinding(KEY_SKIP_STORAGE);
        ClientRegistry.registerKeyBinding(KEY_EXCLUDE_STORAGE);
    }

    public static int getOpenRtsKeyCode() {
        return KEY_OPEN_RTS.getKeyCode();
    }

    public static int getProduceKeyCode() {
        return KEY_PRODUCE_HOVER.getKeyCode();
    }

    /** 安全格式化用户当前绑定的快捷键名称（兼容无头测试与自定义 options.txt 按键绑定）。 */
    public static String keyLabel(KeyBinding kb, String fallback) {
        if (kb == null) return fallback;
        try {
            int code = kb.getKeyCode();
            if (code == 0) return fallback;
            if (code < 0) return "M" + (code + 101);
            String name = Keyboard.getKeyName(code);
            return (name != null && !name.isEmpty()) ? name : fallback;
        } catch (Throwable ignored) {
            return fallback;
        }
    }

    public static String openRtsKeyLabel() { return keyLabel(KEY_OPEN_RTS, "B"); }
    public static String openOreSimKeyLabel() { return keyLabel(KEY_OPEN_ORESIM, "O"); }
    public static String stopAllKeyLabel() { return keyLabel(KEY_STOP_ALL, "P"); }
    public static String toggleHudKeyLabel() { return keyLabel(KEY_TOGGLE_HUD, "H"); }
    public static String builderKeyLabel() { return keyLabel(ClientKeyMappings.TOGGLE_RTS, "G"); }

    public static String inspectionKeys() {
        String unbound = RtsI18n.zhEn("未绑定", "Unbound");
        return "[" + keyLabel(KEY_SKIP_STORAGE, unbound) + "] " + RtsI18n.zhEn("本次跳过", "Skip once")
                + " · [" + keyLabel(KEY_EXCLUDE_STORAGE, unbound) + "] " + RtsI18n.zhEn("移出工作区", "Remove from workspace");
    }

    // 直接处理本次按下，不能延迟消费 KeyBinding.isPressed() 中积压的次数。
    static boolean inspectionKey(Minecraft mc, int code) {
        if (mc == null || !mc.inGameHasFocus || mc.currentScreen != null || mc.thePlayer == null || AutoInputGuard.watchLocked
                || code == Keyboard.KEY_NONE || code == KEY_STOP_ALL.getKeyCode()
                || ClientRtsController.get().isEnabled()) return false;
        if (code == KEY_SKIP_STORAGE.getKeyCode()) return TaskManager.get().skipInspection(mc, false);
        return code == KEY_EXCLUDE_STORAGE.getKeyCode() && TaskManager.get().skipInspection(mc, true);
    }

    @SubscribeEvent
    public void onKeyInput(InputEvent.KeyInputEvent event) {
        Minecraft mc = Minecraft.getMinecraft();
        // K 在容器里由 NEI 处理，世界中控制解谜。直接匹配当前按下事件，避免同键绑定和重复事件反复切换。
        if (mc.currentScreen == null && mc.thePlayer != null && !ClientRtsController.get().isEnabled()
                && Keyboard.getEventKeyState() && !Keyboard.isRepeatEvent() && Keyboard.getEventKey() != Keyboard.KEY_NONE) {
            if (inspectionKey(mc, Keyboard.getEventKey())) return;
            if (Keyboard.getEventKey() == KEY_PRODUCE_HOVER.getKeyCode()) {
                String message = PuzzleController.get().toggle();
                TaskManager.get().setNotice(message);
                MuoniumIslandBridge.publishNotice(RtsI18n.zhEn("解谜", "Puzzles"), message, "info");
                return;
            }
            if (Keyboard.getEventKey() == KEY_PUZZLE_HINTS.getKeyCode()) {
                RtsConfig.puzzleHints = !RtsConfig.puzzleHints;
                RtsConfig.save();
                String message = RtsConfig.puzzleHints ? RtsI18n.zhEn("棋盘提示已开", "Puzzle hints on")
                        : RtsI18n.zhEn("棋盘提示已关", "Puzzle hints off");
                TaskManager.get().setNotice(message);
                MuoniumIslandBridge.publishNotice(RtsI18n.zhEn("解谜", "Puzzles"), message, "info");
                return;
            }
        }
        if (KEY_OPEN_RTS.isPressed()) {
            if (mc.currentScreen == null && mc.thePlayer != null) {
                // 若用户将 open_rts 改绑到了 F1，原版 Minecraft 会同时切换 hideGUI —— 此处干净地恢复 HUD 显示！
                if (KEY_OPEN_RTS.getKeyCode() == Keyboard.KEY_F1 && mc.gameSettings != null) {
                    mc.gameSettings.hideGUI = false;
                }
                // 打开统一的液态玻璃风格 GTNH-RTS 指挥官控制台
                mc.displayGuiScreen(new LiquidCommanderScreen());
            }
        }
        if (KEY_OPEN_ORESIM.isPressed()) {
            if (mc.currentScreen == null && mc.thePlayer != null && !ClientRtsController.get().isEnabled()) {
                if (KEY_OPEN_ORESIM.getKeyCode() == Keyboard.KEY_F1 && mc.gameSettings != null) {
                    mc.gameSettings.hideGUI = false;
                }
                mc.displayGuiScreen(new LiquidCommanderScreen(LiquidCommanderScreen.Route.ORESIM));
            }
        }
        if (KEY_STOP_ALL.isPressed()) {
            // 暂停键默认是 P，玩家可改键。按住 Shift 再按该键会取消任务。
            if (net.minecraft.client.gui.GuiScreen.isShiftKeyDown()) {
                boolean hasQueuedBuildOrDemo = (ProjectionManager.get().isAutoBuildEnabled()
                        && !ProjectionManager.get().isEmpty())
                        || (DemolitionManager.get().isAutoDemolishEnabled()
                        && !DemolitionManager.get().isEmpty());
                if (TaskManager.get().isAutoControlActive()
                        || TaskManager.get().hasPausedOrSuspendedJob()
                        || hasQueuedBuildOrDemo) {
                    TaskManager.get().stopAll(true);
                    MuoniumIslandBridge.publishNotice(
                            RtsI18n.zhEn("一键急停", "Emergency Stop"),
                            RtsI18n.zhEn("全部自动化与建造已强制停止", "All automation and building forcefully stopped"),
                            "err");
                }
            } else {
                TaskManager.get().togglePauseOrStopFromHotkey();
            }
        }
        if (KEY_TOGGLE_HUD.isPressed()) {
            if (!ClientRtsController.get().isEnabled()) {
                RtsConfig.showHud = !RtsConfig.showHud;
                RtsConfig.save();
                MuoniumIslandBridge.publishNotice(
                        RtsI18n.zhEn("HUD 状态", "HUD Status"),
                        RtsConfig.showHud ? RtsI18n.zhEn("已开启", "Enabled") : RtsI18n.zhEn("已隐藏", "Hidden"),
                        "info");
                TaskManager.sendChat(EnumChatFormatting.GRAY + RtsI18n.tr(
                        RtsConfig.showHud ? "chat.gtnhrts.hud_enabled" : "chat.gtnhrts.hud_hidden",
                        RtsConfig.showHud ? "[GTNH-RTS] HUD enabled." : "[GTNH-RTS] HUD hidden."));
            }
        }
    }
}
