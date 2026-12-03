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
        if (watchLocked) return true;
        if (!TaskManager.get().isAutoControlActive()) return false;
        if (mc == null) return false;
        GuiScreen screen = mc.currentScreen;
        return screen == null || !isExemptGui(screen);
    }

    private static boolean isExemptGui(GuiScreen gui) {
        return com.gtnhrts.ui.screen.StandaloneQuantityPickerOverlay.isOpen()
                || gui instanceof LiquidCommanderScreen
                || gui instanceof GuiIngameMenu
                || gui instanceof GuiChat
                || (gui != null && gui.getClass().getName().startsWith("com.rtsbuilding."))
                || (gui != null && gui.getClass().getName().startsWith("codechicken.nei."));
    }

    private void syncMouseHelper(Minecraft mc) {
        if (mc == null) return;
        if (lockedMouseHelper == null) {
            lockedMouseHelper = new LockedMouseHelper();
        }
        if (mc.mouseHelper != lockedMouseHelper) {
            mc.mouseHelper = lockedMouseHelper;
        }
        lockedMouseHelper.locked = watchLocked || (TaskManager.get().isAutoControlActive() && mc.currentScreen == null);
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public void onClientTick(TickEvent.ClientTickEvent event) {
        Minecraft mc = Minecraft.getMinecraft();
        syncMouseHelper(mc);
        if (mc == null || event.phase != TickEvent.Phase.START) return;

        if (watchLocked) {
            mc.gameSettings.pauseOnLostFocus = false;
            if (mc.inGameHasFocus) {
                mc.inGameHasFocus = false;
            }
            if (Mouse.isCreated() && Mouse.isGrabbed()) {
                Mouse.setGrabbed(false);
            }
            if (mc.currentScreen instanceof GuiIngameMenu) {
                mc.displayGuiScreen(null);
            }
            // Check Ctrl+Shift+U physical emergency unlock chord before draining keyboard events
            boolean ctrl = Keyboard.isCreated()
                    && (Keyboard.isKeyDown(Keyboard.KEY_LCONTROL) || Keyboard.isKeyDown(Keyboard.KEY_RCONTROL));
            boolean shift = Keyboard.isCreated()
                    && (Keyboard.isKeyDown(Keyboard.KEY_LSHIFT) || Keyboard.isKeyDown(Keyboard.KEY_RSHIFT));
            boolean uDown = Keyboard.isCreated() && Keyboard.isKeyDown(Keyboard.KEY_U);
            boolean chord = ctrl && shift && uDown;
            if (chord && !unlockChordWasDown) {
                watchLocked = false;
                unlockChordWasDown = true;
                TaskManager.sendChat(EnumChatFormatting.YELLOW + "[GTNH-RTS] 观战锁定已解除，现在可以正常操作游戏窗口。");
                return;
            }
            unlockChordWasDown = chord;

            // Drain ALL physical mouse and keyboard events so the game window is strictly view-only
            if (Mouse.isCreated()) {
                while (Mouse.next()) {
                    // discard user mouse clicks, movement, and wheel
                }
            }
            if (Keyboard.isCreated()) {
                while (Keyboard.next()) {
                    // discard user keyboard presses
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

        // Allow [P] emergency stop even while an automated chest/machine GUI is open
        int stopCode = RtsKeyHandler.KEY_STOP_ALL.getKeyCode();
        boolean stopDown = stopCode > 0 && Keyboard.isCreated() && Keyboard.isKeyDown(stopCode);
        if (stopDown && !stopKeyWasDown && mc.currentScreen != null && !isExemptGui(mc.currentScreen)) {
            TaskManager.get().stopAll(true);
            stopKeyWasDown = true;
            return;
        }
        stopKeyWasDown = stopDown;

        // Drain LWJGL GUI mouse event buffer before GuiScreen.handleInput() runs in Minecraft.runTick()
        if (mc.currentScreen != null && !isExemptGui(mc.currentScreen) && Mouse.isCreated()) {
            while (Mouse.next()) {
                // Consume physical mouse clicks, drags, and scroll events so automated GUI clicks stay undisturbed
            }
        }
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public void onWorldMouse(MouseEvent event) {
        Minecraft mc = Minecraft.getMinecraft();
        if (watchLocked || (TaskManager.get().isAutoControlActive() && (mc == null || mc.currentScreen == null))) {
            event.setCanceled(true);
        }
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public void onGuiOpen(GuiOpenEvent event) {
        if (watchLocked && event != null && event.gui instanceof GuiIngameMenu) {
            event.setCanceled(true);
        }
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public void onRawKeyInput(InputEvent.KeyInputEvent event) {
        if (watchLocked && event != null && event.isCancelable()) {
            event.setCanceled(true);
        }
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public void onRawMouseInput(InputEvent.MouseInputEvent event) {
        if (watchLocked && event != null && event.isCancelable()) {
            event.setCanceled(true);
        }
    }
}
