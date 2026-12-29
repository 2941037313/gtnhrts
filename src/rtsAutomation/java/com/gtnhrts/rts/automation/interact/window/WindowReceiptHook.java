package com.gtnhrts.rts.automation.interact.window;

import com.gtnhrts.rts.autocore.window.ClickReceiptObserver;
import java.util.Objects;

/**
 * Read-only bridge between the Forge mixin observing {@code NetHandlerPlayClient} and an installed
 * {@link ClickReceiptObserver}. Protocol callbacks only compare packet fields and connection
 * identity; they never read a world, schedule work, send a packet or replay a click.
 *
 * <p>Two scopes keep manual clicks out of automation receipts:
 * <ul>
 *   <li><b>Dispatch</b> ({@link #beginDispatch(ClickReceiptObserver)}/{@link #endDispatch()}): a
 *       {@link ThreadLocal} set around the bridge's own {@code windowClick} call. The C0E send
 *       observation is only forwarded to this thread-local observer, so a click produced by the
 *       player, NEI or another mod is never bound to an automation op.</li>
 *   <li><b>Installed observer</b> ({@link #install(ClickReceiptObserver)}/
 *       {@link #uninstall(ClickReceiptObserver)}): server replies (S32/S30/S2F) can arrive on any
 *       later tick, so they are forwarded to the world-scoped installed observer. The observer
 *       itself validates connection identity, window id and action number, which makes replies for
 *       a previous connection, another window or a manual click harmless.</li>
 * </ul>
 * W7 installs the bridge's observer when the world window executor is created and uninstalls it on
 * world exit/disable. Installing is idempotent for the same observer.
 */
public final class WindowReceiptHook {
    private static final ThreadLocal<ClickReceiptObserver> DISPATCH = new ThreadLocal<>();
    private static volatile ClickReceiptObserver installed;

    private WindowReceiptHook() {
    }

    /** Installs the world-scoped observer for server replies; returns the previously installed one. */
    public static synchronized ClickReceiptObserver install(ClickReceiptObserver observer) {
        Objects.requireNonNull(observer, "observer");
        ClickReceiptObserver previous = installed;
        installed = observer;
        return previous;
    }

    /** Removes the installed observer only if it is still the given one. */
    public static synchronized boolean uninstall(ClickReceiptObserver observer) {
        if (observer != null && installed == observer) {
            installed = null;
            return true;
        }
        return false;
    }

    public static ClickReceiptObserver installed() {
        return installed;
    }

    /** Marks the current thread as sending a bridge click for {@code observer}. */
    public static void beginDispatch(ClickReceiptObserver observer) {
        Objects.requireNonNull(observer, "observer");
        DISPATCH.set(observer);
    }

    public static void endDispatch() {
        DISPATCH.remove();
    }

    public static boolean dispatching() {
        return DISPATCH.get() != null;
    }

    /** C0E observed in {@code addToSendQueue}; only forwarded during a bridge dispatch. */
    public static void onClickSent(Object connection, int windowId, int slot, int button, int mode, int actionNumber) {
        ClickReceiptObserver target = DISPATCH.get();
        if (target == null) return;
        try {
            target.sent(connection, windowId, slot, button, mode, actionNumber);
        } catch (RuntimeException ignored) {
            // Observation must never disturb the vanilla packet path; a failed observation simply
            // leaves the action unconfirmed and the executor times it out.
        }
    }

    /** S32 observed in {@code handleConfirmTransaction}. */
    public static void onConfirmed(Object connection, int windowId, int actionNumber, boolean accepted) {
        ClickReceiptObserver target = installed;
        if (target == null) return;
        try {
            target.confirmed(connection, windowId, actionNumber, accepted);
        } catch (RuntimeException ignored) {
        }
    }

    /** S30 observed in {@code handleWindowItems}; only the window id and slot count are retained. */
    public static void onWindowItems(Object connection, int windowId, int slotCount) {
        ClickReceiptObserver target = installed;
        if (target == null) return;
        try {
            target.windowItems(connection, windowId, slotCount);
        } catch (RuntimeException ignored) {
        }
    }

    /** S2F observed in {@code handleSetSlot}; only window/slot ids and the stack count are retained. */
    public static void onSetSlot(Object connection, int windowId, int slot, int count) {
        ClickReceiptObserver target = installed;
        if (target == null) return;
        try {
            target.setSlot(connection, windowId, slot, count);
        } catch (RuntimeException ignored) {
        }
    }
}
