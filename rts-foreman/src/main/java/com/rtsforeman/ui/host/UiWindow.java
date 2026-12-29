package com.rtsforeman.ui.host;

import com.cleanroommc.modularui.api.IMuiScreen;
import com.cleanroommc.modularui.screen.ModularScreen;

/**
 * Handle to one opened RTS window, returned by {@link UiHost#current()}.
 *
 * <p>A handle is created by {@link SingleWindowHost} right after the ModularUI2 screen was
 * displayed. It becomes closed as soon as the host notices the screen is gone (ESC, the close
 * button, another screen replacing it, or {@link UiHost#close()}). The ModularUI2 objects are
 * deliberately package-private: callers outside {@code ui.host} should treat this as an opaque
 * token with {@link #request()} and {@link #isOpen()}.</p>
 */
public final class UiWindow {

    private final WindowRequest request;
    private final ModularScreen screen;
    private final IMuiScreen wrapper;
    private boolean open = true;

    UiWindow(WindowRequest request, ModularScreen screen, IMuiScreen wrapper) {
        this.request = request;
        this.screen = screen;
        this.wrapper = wrapper;
    }

    /** The request this window was opened for; never null. */
    public WindowRequest request() {
        return request;
    }

    /**
     * True only while the host still owns this window <em>and</em> the ModularUI2 screen is really
     * the one Minecraft is showing. Closing the screen with ESC flips this to false immediately,
     * even before the next tick's {@link SingleWindowHost#reconcile(net.minecraft.client.Minecraft)}.
     */
    public boolean isOpen() {
        return open && screen != null && SingleWindowHost.INSTANCE.isShowing(this);
    }

    /** The backing ModularUI2 screen; package-private, for {@link SingleWindowHost} only. */
    ModularScreen screen() {
        return screen;
    }

    /** The GUI wrapper ModularUI2 displayed for {@link #screen()}; package-private. */
    IMuiScreen wrapper() {
        return wrapper;
    }

    /** Marks this handle permanently closed; called by the host when it drops the window. */
    void markClosed() {
        open = false;
    }

    @Override
    public String toString() {
        return "UiWindow[" + (request == null ? "?" : request.id) + " open=" + open + "]";
    }
}
