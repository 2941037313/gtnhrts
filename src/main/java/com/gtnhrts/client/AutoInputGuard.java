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

    private LockedMouseHelper lockedMouseHelper;
    private boolean stopKeyWasDown;
    private boolean unlockChordWasDown;

    public static void setWatchLocked(boolean enable) {
        watchLocked = enable;
        Minecraft mc = Minecraft.getMinecraft();
        if (mc != null && enable) {
            mc.gameSettings.pauseOnLostFocus = false;
            mc.inGameHasFocus = false;
            if (Mouse.isCreated() && Mouse.isGrabbed()) {
                Mouse.setGrabbed(false);
            }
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

    /** Pure-Java headless-testable screen interactivity classifier (zero Minecraft class references, Bug #1). */
    public static final class ScreenLockPolicy {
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

    private static boolean isExemptGui(GuiScreen gui) {
        return isUserInteractiveGui(Minecraft.getMinecraft(), gui);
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

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public void onClientTick(TickEvent.ClientTickEvent event) {
        Minecraft mc = Minecraft.getMinecraft();
        syncMouseHelper(mc);
        if (mc == null || event.phase != TickEvent.Phase.START) return;

        if (watchLocked) {
            mc.gameSettings.pauseOnLostFocus = false;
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
                watchLocked = false;
                unlockChordWasDown = true;
                TaskManager.sendChat(EnumChatFormatting.YELLOW + "[GTNH-RTS] 屏幕视角锁定已解除，现在可以正常移动视角。");
                return;
            }
            unlockChordWasDown = chord;

            // Bug #1: Screen lock ONLY blocks camera rotation & in-world clicks;
            // allow clicking/interacting with NEI, inventory, BetterQuesting, mod GUIs, and RTS screens!
            if (mc.currentScreen == null) {
                if (Mouse.isCreated()) {
                    while (Mouse.next()) {
                        // discard raw in-world mouse movement/clicks while camera is locked
                    }
                }
            } else if (!isUserInteractiveGui(mc, mc.currentScreen) && TaskManager.get().isAutoControlActive()) {
                if (Mouse.isCreated()) {
                    while (Mouse.next()) {
                        // only guard an actively bot-driven server container GUI
                    }
                }
            }
            return;
        }
        unlockChordWasDown = false;

        boolean autoActive = TaskManager.get().isAutoControlActive();
        if (!autoActive) {
            stopKeyWasDown = false;
            return;
        }

        // Allow [P / F6] pause/stop toggle even while an automated chest/machine GUI is open
        int stopCode = RtsKeyHandler.KEY_STOP_ALL.getKeyCode();
        boolean stopDown = stopCode > 0 && Keyboard.isCreated() && Keyboard.isKeyDown(stopCode);
        if (stopDown && !stopKeyWasDown && mc.currentScreen != null && !isUserInteractiveGui(mc, mc.currentScreen)) {
            TaskManager.get().togglePauseOrStopFromHotkey();
            stopKeyWasDown = true;
            return;
        }
        stopKeyWasDown = stopDown;

        // Only drain mouse events when a bot-owned server container is visibly open on screen;
        // never block NEI, inventory, quest GUIs, or mod GUIs!
        if (mc.currentScreen != null && !isUserInteractiveGui(mc, mc.currentScreen) && Mouse.isCreated()) {
            while (Mouse.next()) {
                // Consume physical mouse clicks, drags, and scroll events on bot-owned server containers
            }
        }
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
