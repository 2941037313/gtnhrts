package com.gtnhrts.client;

import com.gtnhrts.execution.TaskManager;
import com.gtnhrts.ui.screen.LiquidCommanderScreen;
import cpw.mods.fml.common.eventhandler.EventPriority;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.InputEvent;
import cpw.mods.fml.common.gameevent.TickEvent;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiChat;
import net.minecraft.client.gui.GuiIngameMenu;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.util.EnumChatFormatting;
import net.minecraft.util.MouseHelper;
import net.minecraftforge.client.event.GuiOpenEvent;
import net.minecraftforge.client.event.MouseEvent;
import org.lwjgl.input.Keyboard;
import org.lwjgl.input.Mouse;

/**
 * Locks physical user mouse/keyboard input while automated RTS production or Spectator Watch-Lock mode is active:
 * <ul>
 *   <li>Prevents Minecraft from ever grabbing ({@code Mouse.setGrabbed(true)}) or warping
 *       ({@code Mouse.setCursorPosition}) the user's OS cursor during automated GUI/world operations;</li>
 *   <li>In Watch-Lock mode ({@link #watchLocked}), makes the game window strictly view-only so clicks/keys
 *       inside the game viewport cannot interfere with automation or capture the user's mouse/keyboard
 *       (press {@code Ctrl+Shift+U} to unlock manually).</li>
 * </ul>
 */
public final class AutoInputGuard {
    /**
     * When true, the game window is in pure spectator/view-only lock mode:
     * never grabs or warps the OS mouse cursor, never pauses on lost focus,
     * and discards all physical mouse/keyboard input inside the game viewport
     * (except Ctrl+Shift+U emergency unlock).
     */
    public static volatile boolean watchLocked = false;

    private static final class LockedMouseHelper extends MouseHelper {
        volatile boolean locked;

        @Override
        public void grabMouseCursor() {
            if (watchLocked || locked) {
                if (Mouse.isCreated() && Mouse.isGrabbed()) {
                    Mouse.setGrabbed(false);
                }
                this.deltaX = 0;
                this.deltaY = 0;
                return;
            }
            super.grabMouseCursor();
        }

        @Override
        public void ungrabMouseCursor() {
            if (watchLocked || locked) {
                // CRITICAL: Do NOT call super.ungrabMouseCursor(), which calls Mouse.setCursorPosition(w/2, h/2)
                // and warps the user's OS mouse cursor every time a chest/machine GUI opens!
                if (Mouse.isCreated() && Mouse.isGrabbed()) {
                    Mouse.setGrabbed(false);
                }
                this.deltaX = 0;
                this.deltaY = 0;
                return;
            }
            super.ungrabMouseCursor();
        }

        @Override
        public void mouseXYChange() {
            if (watchLocked || locked) {
                // Drain LWJGL hardware deltas without touching OS cursor position
                if (Mouse.isCreated()) {
                    Mouse.getDX();
                    Mouse.getDY();
                }
                this.deltaX = 0;
                this.deltaY = 0;
            } else {
                super.mouseXYChange();
            }
        }
    }

    private static final ScreenLockPolicy.WatchLockPauseTracker PAUSE_FOCUS_TRACKER =
            new ScreenLockPolicy.WatchLockPauseTracker();

    private LockedMouseHelper lockedMouseHelper;
    private boolean stopKeyWasDown;
    private boolean escKeyWasDown;
    private boolean unlockChordWasDown;
    private long lastWasdHintMs;
    private long lastContainerBlockHintMs;

    public static void setWatchLocked(boolean enable) {
        Minecraft mc = Minecraft.getMinecraft();
        watchLocked = enable;
        if (mc != null && mc.gameSettings != null) {
            mc.gameSettings.pauseOnLostFocus =
                    PAUSE_FOCUS_TRACKER.onToggle(enable, mc.gameSettings.pauseOnLostFocus);
            if (enable) {
                mc.inGameHasFocus = false;
                if (Mouse.isCreated() && Mouse.isGrabbed()) {
                    Mouse.setGrabbed(false);
                }
            }
        } else if (!enable) {
            PAUSE_FOCUS_TRACKER.reset();
        }
    }

    public static boolean isMouseLocked(Minecraft mc) {
        if (watchLocked) {
            return mc == null || mc.currentScreen == null;
        }
        if (!TaskManager.get().isAutoControlActive()) return false;
        if (mc == null) return false;
        GuiScreen screen = mc.currentScreen;
        return screen == null || !isUserInteractiveGui(mc, screen);
    }

    /** Pure-Java headless-testable screen interactivity &amp; input-guard policy (zero Minecraft/LWJGL class references). */
    public static final class ScreenLockPolicy {
        public static final long WASD_HINT_COOLDOWN_MS = 5000L;

        public enum BotContainerKeyAction {
            PASS_THROUGH,
            PAUSE_OR_TOGGLE,
            HARD_STOP,
            BLOCK_CONTAINER_CLOSE
        }

        /** Pure-Java state tracker preserving the player's original {@code pauseOnLostFocus} across Watch-Lock toggles. */
        public static final class WatchLockPauseTracker {
            private Boolean savedPauseOnLostFocus;

            public synchronized boolean onToggle(boolean enable, boolean currentPauseOnLostFocus) {
                if (enable) {
                    if (savedPauseOnLostFocus == null) {
                        savedPauseOnLostFocus = Boolean.valueOf(currentPauseOnLostFocus);
                    }
                    return false;
                }
                if (savedPauseOnLostFocus != null) {
                    boolean restored = savedPauseOnLostFocus.booleanValue();
                    savedPauseOnLostFocus = null;
                    return restored;
                }
                return currentPauseOnLostFocus;
            }

            public synchronized Boolean getSaved() {
                return savedPauseOnLostFocus;
            }

            public synchronized void reset() {
                savedPauseOnLostFocus = null;
            }
        }

        private ScreenLockPolicy() {}

        public static boolean isScreenInteractive(boolean quantityOverlayOpen,
                                                  boolean isContainer,
                                                  boolean isServerWindow,
                                                  String className) {
            if (quantityOverlayOpen) return true;
            if (className == null || className.isEmpty()) return false;
            if (!isContainer) return true;
            if (className.startsWith("com.rtsbuilding.")
                    || className.startsWith("codechicken.nei.")
                    || className.endsWith(".LiquidCommanderScreen")
                    || className.equals("net.minecraft.client.gui.inventory.GuiInventory")
                    || className.equals("net.minecraft.client.gui.inventory.GuiContainerCreative")) {
                return true;
            }
            return !isServerWindow;
        }

        /**
         * Classifies physical keystrokes pressed while a bot-driven server container GUI is open:
         * Shift+Stop -> HARD_STOP, Stop or Esc -> PAUSE_OR_TOGGLE, E / other keys -> BLOCK_CONTAINER_CLOSE.
         */
        public static BotContainerKeyAction classifyBotContainerKey(int keyCode,
                                                                    int stopKeyCode,
                                                                    int invKeyCode,
                                                                    boolean shiftDown) {
            if (keyCode <= 0) return BotContainerKeyAction.BLOCK_CONTAINER_CLOSE;
            if (stopKeyCode > 0 && keyCode == stopKeyCode) {
                return shiftDown ? BotContainerKeyAction.HARD_STOP : BotContainerKeyAction.PAUSE_OR_TOGGLE;
            }
            // LWJGL KEY_ESCAPE == 1: cleanly pause instead of closing container mid-click & failing active job!
            if (keyCode == 1) {
                return BotContainerKeyAction.PAUSE_OR_TOGGLE;
            }
            if (invKeyCode > 0 && keyCode == invKeyCode) {
                return BotContainerKeyAction.BLOCK_CONTAINER_CLOSE;
            }
            return BotContainerKeyAction.BLOCK_CONTAINER_CLOSE;
        }

        /**
         * Policy for {@code MixinMinecraft.gtnhrts$allowUserInputWhilePathing}:
         * never force {@code allowUserInput = true} on GuiChat, GuiIngameMenu, GuiInventory, NEI GuiRecipe,
         * RTS screens, or any user-interactive GUI!
         */
        public static boolean shouldAllowUserInputWhilePathing(boolean baritoneActive,
                                                               boolean nativeAllowUserInput,
                                                               String className,
                                                               boolean isUserInteractive) {
            if (nativeAllowUserInput) return true;
            if (!baritoneActive) return false;
            if (isUserInteractive) return false;
            if (className == null || className.isEmpty()) return false;
            if (className.equals("net.minecraft.client.gui.GuiChat")
                    || className.equals("net.minecraft.client.gui.GuiSleepMP")
                    || className.equals("net.minecraft.client.gui.GuiIngameMenu")
                    || className.equals("net.minecraft.client.gui.inventory.GuiInventory")
                    || className.equals("net.minecraft.client.gui.inventory.GuiContainerCreative")
                    || className.startsWith("codechicken.nei.")
                    || className.contains("GuiRecipe")
                    || className.startsWith("com.rtsbuilding.")
                    || className.endsWith(".LiquidCommanderScreen")) {
                return false;
            }
            return true;
        }

        /**
         * Policy for {@code MixinKeyBinding} &amp; {@code MixinGameSettings}:
         * blocks synthetic Baritone Sneak from leaking into slot Shift-clicks in interactive GUIs (NEI/Inventory).
         */
        public static boolean shouldSuppressSyntheticKeyInGui(boolean baritoneActive,
                                                              boolean isSneakKey,
                                                              boolean hasOpenScreen,
                                                              boolean isInteractiveGui) {
            if (!baritoneActive) return true;
            return isSneakKey && hasOpenScreen && isInteractiveGui;
        }

        public static boolean shouldShowWasdAutoWalkHint(boolean autoWalking,
                                                         boolean hasOpenScreen,
                                                         boolean physicalWasdDown,
                                                         long nowMs,
                                                         long lastHintMs) {
            if (!autoWalking || hasOpenScreen || !physicalWasdDown) return false;
            return lastHintMs <= 0L || (nowMs - lastHintMs) >= WASD_HINT_COOLDOWN_MS;
        }
    }

    public static boolean isScreenInteractive(boolean quantityOverlayOpen,
                                              boolean isContainer,
                                              boolean isServerWindow,
                                              String className) {
        return ScreenLockPolicy.isScreenInteractive(quantityOverlayOpen, isContainer, isServerWindow, className);
    }

    public static boolean isUserInteractiveGui(Minecraft mc, GuiScreen gui) {
        if (com.gtnhrts.ui.screen.StandaloneQuantityPickerOverlay.isOpen()) return true;
        if (gui == null) return false;
        boolean isContainer = gui instanceof net.minecraft.client.gui.inventory.GuiContainer;
        boolean isServerWindow = false;
        if (isContainer) {
            net.minecraft.inventory.Container c = ((net.minecraft.client.gui.inventory.GuiContainer) gui).inventorySlots;
            if (c != null && c.windowId != 0
                    && (mc == null || mc.thePlayer == null || c != mc.thePlayer.inventoryContainer)) {
                isServerWindow = true;
            }
        }
        return isScreenInteractive(false, isContainer, isServerWindow, gui.getClass().getName());
    }

    /** Guard invoked by {@code MixinMinecraft} so GuiChat / GuiIngameMenu / GuiInventory / NEI GuiRecipe never leak world input. */
    public static boolean shouldAllowUserInputWhilePathing(Minecraft mc, GuiScreen screen) {
        if (screen == null) return true;
        if (screen.allowUserInput) return true;
        if (!com.gtnhrts.baritone.control.BaritoneHookBridge.isActive()) return false;
        if (screen instanceof GuiChat
                || screen instanceof GuiIngameMenu
                || screen instanceof net.minecraft.client.gui.inventory.GuiInventory
                || screen instanceof net.minecraft.client.gui.inventory.GuiContainerCreative
                || screen instanceof com.rtsbuilding.rtsbuilding.client.screen.standalone.BuilderScreen
                || screen instanceof LiquidCommanderScreen
                || isNeiRecipeHierarchy(screen.getClass())) {
            return false;
        }
        return ScreenLockPolicy.shouldAllowUserInputWhilePathing(
                true, false, screen.getClass().getName(), isUserInteractiveGui(mc, screen));
    }

    private static boolean isNeiRecipeHierarchy(Class<?> cls) {
        Class<?> cur = cls;
        while (cur != null && cur != Object.class) {
            String n = cur.getName();
            if (n.startsWith("codechicken.nei.") || n.endsWith(".GuiRecipe")) {
                return true;
            }
            cur = cur.getSuperclass();
        }
        return false;
    }

    /** Guard invoked by {@code MixinKeyBinding} &amp; {@code MixinGameSettings} to block synthetic Sneak in interactive GUIs. */
    public static boolean shouldAllowBaritoneKeyOverride(net.minecraft.client.settings.KeyBinding keyBinding) {
        if (keyBinding == null || !com.gtnhrts.baritone.control.BaritoneHookBridge.isActive()) {
            return false;
        }
        Minecraft mc = Minecraft.getMinecraft();
        if (mc != null && mc.gameSettings != null && mc.currentScreen != null) {
            boolean isSneak = (keyBinding == mc.gameSettings.keyBindSneak);
            if (ScreenLockPolicy.shouldSuppressSyntheticKeyInGui(
                    true, isSneak, true, isUserInteractiveGui(mc, mc.currentScreen))) {
                return false;
            }
        }
        return true;
    }

    /**
     * Handles a keystroke while a bot-driven server container is open (called from both ClientTickEvent
     * and {@code NeiBridge.keyTyped} so lwjgl3ify / NEI container loops can never close the container via Esc/E).
     */
    public static boolean handleBotContainerKey(Minecraft mc, int keyCode, boolean shiftDown) {
        int stopCode = RtsKeyHandler.KEY_STOP_ALL.getKeyCode();
        int invCode = (mc != null && mc.gameSettings != null)
                ? mc.gameSettings.keyBindInventory.getKeyCode() : Keyboard.KEY_E;
        ScreenLockPolicy.BotContainerKeyAction action =
                ScreenLockPolicy.classifyBotContainerKey(keyCode, stopCode, invCode, shiftDown);
        if (action == ScreenLockPolicy.BotContainerKeyAction.HARD_STOP) {
            TaskManager.get().stopAll(true);
            com.gtnhrts.ui.island.MuoniumIslandBridge.publishNotice(
                    RtsI18n.zhEn("一键急停", "Emergency Stop"),
                    RtsI18n.zhEn("全部自动化与建造已强制停止", "All automation and building forcefully stopped"),
                    "err");
            return true;
        }
        if (action == ScreenLockPolicy.BotContainerKeyAction.PAUSE_OR_TOGGLE) {
            TaskManager.get().togglePauseOrStopFromHotkey();
            if (mc != null && !TaskManager.get().isAutoControlActive()) {
                com.gtnhrts.execution.HeadlessContainerHelper.closeServerContainerSafely(mc);
            }
            return true;
        }
        return action == ScreenLockPolicy.BotContainerKeyAction.BLOCK_CONTAINER_CLOSE;
    }

    private void syncMouseHelper(Minecraft mc) {
        if (mc == null) return;
        if (lockedMouseHelper == null) {
            lockedMouseHelper = new LockedMouseHelper();
        }
        if (mc.mouseHelper != lockedMouseHelper) {
            mc.mouseHelper = lockedMouseHelper;
        }
        // Lock camera rotation & cursor-grabbing whenever watchLocked or automated in-world control is active
        lockedMouseHelper.locked = watchLocked || (TaskManager.get().isAutoControlActive() && mc.currentScreen == null);
    }

    private static boolean isPhysicalKeyDown(int keyCode) {
        return keyCode > 0 && Keyboard.isCreated() && keyCode < Keyboard.KEYBOARD_SIZE && Keyboard.isKeyDown(keyCode);
    }

    private static boolean isPhysicalWasdHeld(Minecraft mc) {
        if (mc == null || mc.gameSettings == null || !Keyboard.isCreated()) return false;
        return isPhysicalKeyDown(mc.gameSettings.keyBindForward.getKeyCode())
                || isPhysicalKeyDown(mc.gameSettings.keyBindBack.getKeyCode())
                || isPhysicalKeyDown(mc.gameSettings.keyBindLeft.getKeyCode())
                || isPhysicalKeyDown(mc.gameSettings.keyBindRight.getKeyCode());
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public void onClientTick(TickEvent.ClientTickEvent event) {
        Minecraft mc = Minecraft.getMinecraft();
        syncMouseHelper(mc);
        if (mc == null || event.phase != TickEvent.Phase.START) return;

        // Keep pauseOnLostFocus synchronized with Watch-Lock state (restores original user setting on unlock!)
        if (watchLocked) {
            if (mc.gameSettings != null) {
                mc.gameSettings.pauseOnLostFocus =
                        PAUSE_FOCUS_TRACKER.onToggle(true, mc.gameSettings.pauseOnLostFocus);
            }
            if (mc.currentScreen == null) {
                if (mc.inGameHasFocus) {
                    mc.inGameHasFocus = false;
                }
                if (Mouse.isCreated() && Mouse.isGrabbed()) {
                    Mouse.setGrabbed(false);
                }
            }
            // Check Ctrl+Shift+U physical emergency unlock chord
            boolean ctrl = Keyboard.isCreated()
                    && (Keyboard.isKeyDown(Keyboard.KEY_LCONTROL) || Keyboard.isKeyDown(Keyboard.KEY_RCONTROL));
            boolean shift = Keyboard.isCreated()
                    && (Keyboard.isKeyDown(Keyboard.KEY_LSHIFT) || Keyboard.isKeyDown(Keyboard.KEY_RSHIFT));
            boolean uDown = Keyboard.isCreated() && Keyboard.isKeyDown(Keyboard.KEY_U);
            boolean chord = ctrl && shift && uDown;
            if (chord && !unlockChordWasDown) {
                setWatchLocked(false);
                unlockChordWasDown = true;
                TaskManager.sendChat(EnumChatFormatting.YELLOW + RtsI18n.zhEn(
                        "[GTNH-RTS] 屏幕视角锁定已解除，现在可以正常移动视角。",
                        "[GTNH-RTS] Camera watch-lock released; mouse look restored."));
                return;
            }
            unlockChordWasDown = chord;

            // Screen lock ONLY blocks camera rotation & in-world clicks;
            // allow clicking/interacting with NEI, inventory, BetterQuesting, mod GUIs, and RTS screens!
            if (mc.currentScreen == null) {
                if (Mouse.isCreated()) {
                    while (Mouse.next()) {
                        // discard raw in-world mouse movement/clicks while camera is locked
                    }
                }
            }
        } else {
            unlockChordWasDown = false;
            if (PAUSE_FOCUS_TRACKER.getSaved() != null && mc.gameSettings != null) {
                mc.gameSettings.pauseOnLostFocus =
                        PAUSE_FOCUS_TRACKER.onToggle(false, mc.gameSettings.pauseOnLostFocus);
            }
        }

        boolean autoActive = TaskManager.get().isAutoControlActive();
        if (!autoActive) {
            stopKeyWasDown = false;
            escKeyWasDown = false;
            return;
        }

        // Throttled ergonomic hint when player physically holds WASD during automated Baritone walking
        if (mc.currentScreen == null && com.gtnhrts.baritone.BaritoneEngine.get().isBusy()) {
            long now = System.currentTimeMillis();
            if (ScreenLockPolicy.shouldShowWasdAutoWalkHint(
                    true, false, isPhysicalWasdHeld(mc), now, lastWasdHintMs)) {
                lastWasdHintMs = now;
                String keyLbl = RtsKeyHandler.stopAllKeyLabel();
                String hint = RtsI18n.zhEn(
                        "自动寻路进行中 · 按 [" + keyLbl + "] 暂停接管移动（Shift+" + keyLbl + " 急停）",
                        "Auto-pathing active · Press [" + keyLbl + "] to pause & take control (Shift+" + keyLbl + " hard stop)");
                com.gtnhrts.ui.island.MuoniumIslandBridge.publishNotice(
                        RtsI18n.zhEn("自动寻路中", "Auto-Pathing"),
                        RtsI18n.zhEn("按 [" + keyLbl + "] 暂停接管移动", "Press [" + keyLbl + "] to pause & take over"),
                        "info");
                com.gtnhrts.ui.screen.Builder3DHud.GlobalToastBus.postWithMeta(hint, "info", true);
            }
        }

        // Guard bot-driven server containers (chests/machines/workbenches):
        // - Shift+[P] -> hard Emergency Stop
        // - [P] or [Esc] -> non-destructive Pause (never aborts/deletes active crafting job!)
        // - [E] / stray keys & physical mouse -> swallowed so container isn't closed or mis-clicked mid-operation
        if (mc.currentScreen != null && !isUserInteractiveGui(mc, mc.currentScreen)) {
            boolean shiftHeld = Keyboard.isCreated()
                    && (Keyboard.isKeyDown(Keyboard.KEY_LSHIFT) || Keyboard.isKeyDown(Keyboard.KEY_RSHIFT));
            int stopCode = RtsKeyHandler.KEY_STOP_ALL.getKeyCode();
            int invCode = mc.gameSettings != null ? mc.gameSettings.keyBindInventory.getKeyCode() : Keyboard.KEY_E;
            boolean handledAction = false;

            if (Keyboard.isCreated()) {
                while (Keyboard.next()) {
                    if (!Keyboard.getEventKeyState()) continue;
                    int evKey = Keyboard.getEventKey();
                    ScreenLockPolicy.BotContainerKeyAction act =
                            ScreenLockPolicy.classifyBotContainerKey(evKey, stopCode, invCode, shiftHeld);
                    if (act == ScreenLockPolicy.BotContainerKeyAction.HARD_STOP
                            || act == ScreenLockPolicy.BotContainerKeyAction.PAUSE_OR_TOGGLE) {
                        handleBotContainerKey(mc, evKey, shiftHeld);
                        stopKeyWasDown = true;
                        escKeyWasDown = true;
                        handledAction = true;
                        break;
                    } else if (evKey == invCode) {
                        long now = System.currentTimeMillis();
                        if (now - lastContainerBlockHintMs >= 3000L) {
                            lastContainerBlockHintMs = now;
                            String keyLbl = RtsKeyHandler.stopAllKeyLabel();
                            String msg = RtsI18n.zhEn(
                                    "正在自动操作容器 · 按 Esc 或 [" + keyLbl + "] 可安全暂停",
                                    "Automated container operation active · Press Esc or [" + keyLbl + "] to safely pause");
                            com.gtnhrts.ui.island.MuoniumIslandBridge.publishNotice(
                                    RtsI18n.zhEn("自动操作保护", "Container Guard"), msg, "info");
                            com.gtnhrts.ui.screen.Builder3DHud.GlobalToastBus.postWithMeta(msg, "info", true);
                        }
                    }
                }
            }
            if (!handledAction) {
                boolean stopDown = isPhysicalKeyDown(stopCode);
                boolean escDown = isPhysicalKeyDown(Keyboard.KEY_ESCAPE);
                if (stopDown && !stopKeyWasDown) {
                    handleBotContainerKey(mc, stopCode, shiftHeld);
                    stopKeyWasDown = true;
                    return;
                }
                if (escDown && !escKeyWasDown) {
                    handleBotContainerKey(mc, Keyboard.KEY_ESCAPE, false);
                    escKeyWasDown = true;
                    return;
                }
                stopKeyWasDown = stopDown;
                escKeyWasDown = escDown;
            }
            if (Mouse.isCreated()) {
                while (Mouse.next()) {
                    // Consume physical mouse clicks, drags, and scroll events on bot-owned server containers
                }
            }
            return;
        }
        stopKeyWasDown = false;
        escKeyWasDown = false;
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public void onWorldMouse(MouseEvent event) {
        Minecraft mc = Minecraft.getMinecraft();
        boolean inWorld = (mc == null || mc.currentScreen == null);
        if (inWorld && (watchLocked || TaskManager.get().isAutoControlActive())) {
            event.setCanceled(true);
        }
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public void onGuiOpen(GuiOpenEvent event) {
        // Keep pauseOnLostFocus=false in watchLocked, but allow user to open NEI / Quest / Mod / Pause GUIs
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public void onRawKeyInput(InputEvent.KeyInputEvent event) {
        // Do not swallow keyboard events so user can open Inventory/NEI/Quest/Mod GUIs and type normally
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public void onRawMouseInput(InputEvent.MouseInputEvent event) {
        Minecraft mc = Minecraft.getMinecraft();
        if (watchLocked && (mc == null || mc.currentScreen == null) && event != null && event.isCancelable()) {
            event.setCanceled(true);
        }
    }
}
