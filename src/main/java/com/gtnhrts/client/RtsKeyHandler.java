package com.gtnhrts.client;

import com.gtnhrts.RtsConfig;
import com.gtnhrts.execution.TaskManager;
import com.gtnhrts.ui.island.MuoniumIslandBridge;
import com.gtnhrts.ui.screen.LiquidCommanderScreen;
import com.rtsbuilding.rtsbuilding.client.bootstrap.ClientKeyMappings;
import com.rtsbuilding.rtsbuilding.client.controller.ClientRtsController;
import cpw.mods.fml.client.registry.ClientRegistry;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.InputEvent;
import net.minecraft.client.Minecraft;
import net.minecraft.client.settings.KeyBinding;
import net.minecraft.util.EnumChatFormatting;
import org.lwjgl.input.Keyboard;

/**
 * Registers GTNH RTS Auto-Crafting keybindings with zero conflict against Hcrab/RTSbuilding
 * (which owns [G] for Top-Down RTS Building mode and [P] for Pin Quick Slot inside RTS mode).
 */
public final class RtsKeyHandler {
    private static final String CATEGORY = "key.categories.gtnhrts";

    /** Opens GTNH Multi-Stage Auto-Crafting Commander ([B], leaving [G] natively for RTS Building!). */
    public static final KeyBinding KEY_OPEN_RTS =
            new KeyBinding("key.gtnhrts.open_rts", Keyboard.KEY_B, CATEGORY);
    /** Opens GTNH OreSim + SeedCracker + Seed-Mining panel ([O], matching oHfok/oresim). */
    public static final KeyBinding KEY_OPEN_ORESIM =
            new KeyBinding("key.gtnhrts.open_oresim", Keyboard.KEY_O, CATEGORY);
    public static final KeyBinding KEY_PRODUCE_HOVER =
            new KeyBinding("key.gtnhrts.nei_produce", Keyboard.KEY_K, CATEGORY);
    public static final KeyBinding KEY_STOP_ALL =
            new KeyBinding("key.gtnhrts.stop_all", Keyboard.KEY_P, CATEGORY);
    public static final KeyBinding KEY_TOGGLE_HUD =
            new KeyBinding("key.gtnhrts.toggle_hud", Keyboard.KEY_H, CATEGORY);

    public static void registerKeyBindings() {
        ClientRegistry.registerKeyBinding(KEY_OPEN_RTS);
        ClientRegistry.registerKeyBinding(KEY_OPEN_ORESIM);
        ClientRegistry.registerKeyBinding(KEY_PRODUCE_HOVER);
        ClientRegistry.registerKeyBinding(KEY_STOP_ALL);
        ClientRegistry.registerKeyBinding(KEY_TOGGLE_HUD);
    }

    public static int getOpenRtsKeyCode() {
        return KEY_OPEN_RTS.getKeyCode();
    }

    public static int getProduceKeyCode() {
        return KEY_PRODUCE_HOVER.getKeyCode();
    }

    /** Formats a live user KeyBinding name safely (works in headless tests and with custom options.txt binds). */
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

    @SubscribeEvent
    public void onKeyInput(InputEvent.KeyInputEvent event) {
        Minecraft mc = Minecraft.getMinecraft();
        if (KEY_OPEN_RTS.isPressed()) {
            if (mc.currentScreen == null && mc.thePlayer != null) {
                // If the user rebound open_rts to F1, vanilla Minecraft also toggles hideGUI — restore HUD cleanly!
                if (KEY_OPEN_RTS.getKeyCode() == Keyboard.KEY_F1 && mc.gameSettings != null) {
                    mc.gameSettings.hideGUI = false;
                }
                // Opens the unified Liquid Glass GTNH-RTS Commander Console
                mc.displayGuiScreen(new LiquidCommanderScreen(LiquidCommanderScreen.Route.HOME));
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
            // Bug #15: F6 / KEY_STOP_ALL toggles Pause <-> Resume (Shift+F6 performs hard stop/cancel!)
            if (net.minecraft.client.gui.GuiScreen.isShiftKeyDown()) {
                boolean hasQueuedBuildOrDemo = (com.gtnhrts.projection.ProjectionManager.get().isAutoBuildEnabled()
                        && !com.gtnhrts.projection.ProjectionManager.get().isEmpty())
                        || (com.gtnhrts.projection.DemolitionManager.get().isAutoDemolishEnabled()
                        && !com.gtnhrts.projection.DemolitionManager.get().isEmpty());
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
