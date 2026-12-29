package com.rtsforeman.ui.host;

import com.cleanroommc.modularui.api.IMuiScreen;
import com.cleanroommc.modularui.factory.ClientGUI;
import com.rtsforeman.ui.screen.RtsWindowScreen;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiScreen;

/**
 * The one and only RTS window host: at most one ModularUI2 screen is open at a time.
 *
 * <p>Opening goes exclusively through {@link ClientGUI#open(com.cleanroommc.modularui.screen.ModularScreen)}
 * (never {@code Minecraft.displayGuiScreen} directly). Closing goes through
 * {@code ModularScreen.close(true)}, which makes ModularUI2 pop the GUI; {@code RtsWindowScreen#onClose}
 * calls {@link #onScreenClosed(RtsWindowScreen)} and the state is cleared. ESC and any other way of
 * leaving the screen also clear the state through that callback, and {@link #reconcile(Minecraft)}
 * is an additional safety net run every tick.</p>
 *
 * <p>Why the live check matters: {@code InputMode.current(mc)} asks {@link #current()} first and
 * reports {@code RTS_PANEL} while it is non-null. If we blindly returned the cached field, ESC
 * would leave the HUD hidden and the mouse routed as a panel forever. Therefore {@link #current()}
 * only returns the cached window while {@code mc.currentScreen} is an {@code IMuiScreen} whose
 * {@code getScreen()} is exactly our {@link RtsWindowScreen}; otherwise it drops the state and
 * returns null.</p>
 */
public final class SingleWindowHost implements UiHost {

    /** Process-wide singleton; obtain it through {@link UiHosts#get()}. */
    public static final SingleWindowHost INSTANCE = new SingleWindowHost();

    private UiWindow current;

    private SingleWindowHost() {}

    /**
     * Close any window we own, then open a fresh ModularUI2 screen for {@code request}.
     *
     * <p>The old window is closed first so ModularUI2 never has two of our wrappers on its stack.
     * If opening fails (no Minecraft, or the wrapper did not become {@code currentScreen}) no
     * stale state is kept.</p>
     */
    @Override
    public void open(WindowRequest request) {
        if (request == null) return;
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null) return;
        close();
        RtsWindowScreen screen = RtsWindowScreen.create(request);
        ClientGUI.open(screen);
        IMuiScreen wrapper = screen.getScreenWrapper();
        UiWindow window = new UiWindow(request, screen, wrapper);
        if (!isShowing(window, mc)) {
            // ModularUI2 refused (or something else replaced the screen immediately): stay closed.
            window.markClosed();
            return;
        }
        current = window;
    }

    /**
     * Close the window we own. Only touches Minecraft's current screen when that screen really is
     * our wrapper, so a stale handle can never close an unrelated GUI (chat, inventory, another
     * mod's screen). The cached state is cleared unconditionally.
     */
    @Override
    public void close() {
        UiWindow window = current;
        current = null;
        if (window == null) return;
        window.markClosed();
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || !isShowing(window, mc)) return;
        try {
            window.screen()
                .close(true);
        } catch (Throwable ignored) {
            // Last resort: only force-close if our wrapper is still the screen on display.
            if (isShowing(window, mc)) {
                try {
                    ClientGUI.close();
                } catch (Throwable ignoredToo) {}
            }
        }
    }

    /**
     * The currently shown window, validated against {@code mc.currentScreen}. Drops (and returns
     * null for) a cached window that Minecraft is no longer showing.
     */
    @Override
    public UiWindow current() {
        UiWindow window = current;
        if (window == null) return null;
        if (!isShowing(window, Minecraft.getMinecraft())) {
            drop(window);
            return null;
        }
        return window;
    }

    /** Per-tick safety net: forget the cached window once Minecraft no longer shows it. */
    @Override
    public void reconcile(Minecraft mc) {
        UiWindow window = current;
        if (window == null) return;
        if (!isShowing(window, mc)) drop(window);
    }

    /**
     * Internal callback from {@code RtsWindowScreen#onClose()}. Only clears the state when the
     * closing screen is the window we currently track, so the close of an old screen during a
     * close-then-open sequence cannot wipe the new window. Not meant to be called by other code.
     */
    public void onScreenClosed(RtsWindowScreen screen) {
        UiWindow window = current;
        if (window != null && window.screen() == screen) drop(window);
    }

    /** Package-private live check used by {@link UiWindow#isOpen()}. */
    boolean isShowing(UiWindow window) {
        return isShowing(window, Minecraft.getMinecraft());
    }

    private void drop(UiWindow window) {
        if (window == null) return;
        if (current == window) current = null;
        window.markClosed();
    }

    /**
     * True iff {@code mc.currentScreen} is a ModularUI2 screen wrapper whose {@code getScreen()}
     * is our screen. Mirrors {@code ModularScreen.getCurrent()} but pins it to this window.
     */
    private static boolean isShowing(UiWindow window, Minecraft mc) {
        if (window == null || mc == null) return false;
        GuiScreen screen = mc.currentScreen;
        if (!(screen instanceof IMuiScreen)) return false;
        return ((IMuiScreen) screen).getScreen() == window.screen();
    }
}
