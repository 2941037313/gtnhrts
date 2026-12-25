package com.gtnhrts.production.execution.gui;

import com.gtnhrts.FailureLog;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * One client dispatch (including an existing rapid crafting burst) owns all its vanilla
 * transaction numbers until the next client tick observes their replies. Protocol callbacks
 * only compare identity tokens and packet fields. Acceptance alone never credits an item.
 */
public final class ClickReceipts {
    public enum Outcome { NOT_SENT, PENDING, CONFIRMED, REJECTED, UNKNOWN }
    static final int TIMEOUT = 120;
    private static final ClickReceipts live = new ClickReceipts();
    private static volatile Thread dispatcher;
    private static long serial;

    private record Click(int slot, int button, int mode) {}
    private final Map<Short, Click> sent = new LinkedHashMap<>();
    private Object connection, container;
    private int window, age, accepted;
    // 迟回执自动关闭连点，连续几次正常确认后再恢复。无论是否连点都等完整回执。
    private int slowWindow;
    private java.lang.ref.WeakReference<Object> lastLink = new java.lang.ref.WeakReference<>(null);

    synchronized boolean allowBurst(Object link) {
        return lastLink.get() != link || slowWindow == 0;
    }
    private long id;
    private Short rejectedAction;
    private Click armed;
    private boolean overlay;
    private Outcome state = Outcome.NOT_SENT;

    public static ClickReceipts live() { return live; }
    public static void enterDispatch() { dispatcher = Thread.currentThread(); }
    public static void leaveDispatch() { dispatcher = null; }
    public static boolean dispatching() { return dispatcher == Thread.currentThread(); }

    // Never keep a monitor across windowClick or a call into a mod.
    synchronized boolean arm(Object link, Object owner, int number, int slot, int button, int mode) {
        if (state == Outcome.NOT_SENT) {
            connection = link;
            container = owner;
            window = number;
            id = ++serial;
            state = Outcome.PENDING;
        }
        if (state != Outcome.PENDING || armed != null || connection != link || container != owner || window != number) {
            if (state == Outcome.PENDING) state = Outcome.UNKNOWN;
            return false;
        }
        armed = new Click(slot, button, mode);
        return true;
    }

    // Native NEI issues its own windowClicks in one synchronous call. Capture only those
    // C0E packets and let the normal tick barrier wait for the entire burst afterwards.
    public synchronized void beginOverlay(Object link, Object owner, int number) {
        if (overlay || state != Outcome.NOT_SENT || link == null || owner == null || number <= 0)
            throw new Hold("NEI 填格窗口或上一组点击尚未确认");
        connection = link;
        container = owner;
        window = number;
        overlay = true;
    }

    public synchronized boolean endOverlay() {
        overlay = false;
        if (state == Outcome.NOT_SENT) {
            connection = container = null;
            window = -1;
            return false; // A native handler may use a custom packet instead.
        }
        if (state != Outcome.PENDING) throw new Hold("NEI 填格回执异常，请核对合成格");
        return true;
    }

    public synchronized void sent(Object link, int number, int slot, int button, int mode, short action) {
        if (overlay) {
            if (connection != link || number != window || slot < 0 || !arm(link, container, number, slot, button, mode)) {
                if (state != Outcome.REJECTED) state = Outcome.UNKNOWN;
                return;
            }
        }
        if (armed == null || state != Outcome.PENDING || connection != link || number != window
                || armed.slot != slot || armed.button != button || armed.mode != mode) return;
        if (sent.containsKey(action)) state = Outcome.UNKNOWN;
        else sent.put(action, armed);
        armed = null;
    }

    synchronized boolean finishSend(boolean returned) {
        if (!returned || armed != null) state = Outcome.UNKNOWN;
        armed = null;
        return state == Outcome.PENDING;
    }

    public synchronized void confirmed(Object link, int number, short action, boolean ok) {
        if (state != Outcome.PENDING || connection != link || window != number) return;
        if (sent.get(action) == null) return;
        // Keep the key until settlement, even when an identical reply arrives twice.
        sent.put(action, null);
        if (ok) accepted++;
        else {
            rejectedAction = action;
            state = Outcome.REJECTED;
        }
    }

    public synchronized Outcome poll(Object link, Object owner, int number) {
        if (state == Outcome.PENDING) {
            if (connection != link || container != owner || window != number || armed != null) state = Outcome.UNKNOWN;
            else if (!sent.isEmpty() && accepted == sent.size()) {
                if (lastLink.get() != link) {
                    slowWindow = 0;
                    lastLink = new java.lang.ref.WeakReference<>(link);
                }
                slowWindow = age >= 5 ? 4 : Math.max(0, slowWindow - 1);
                state = Outcome.CONFIRMED;
            }
            else if (++age >= TIMEOUT) state = Outcome.UNKNOWN;
        }
        return state;
    }

    synchronized boolean canContinue() { return state == Outcome.PENDING; }

    /** 收到所有回复也要等 tick 核对原窗口，再允许恢复或重新规划。 */
    public synchronized boolean unsettled() {
        return overlay || state == Outcome.PENDING || state == Outcome.UNKNOWN || state == Outcome.REJECTED;
    }

    public synchronized boolean owns(Object owner) {
        return owner != null && owner == container && state != Outcome.NOT_SENT;
    }

    public synchronized String detail() {
        return "action=" + id + " window=" + window + " transactions=" + sent.keySet()
                + " accepted=" + accepted + "/" + sent.size() + " age=" + age
                + (rejectedAction == null ? "" : " rejected=" + rejectedAction);
    }

    public synchronized void reset() {
        if (state != Outcome.NOT_SENT) {
            FailureLog.event("CLICK_" + (state == Outcome.PENDING ? Outcome.UNKNOWN : state) + " " + detail());
        }
        overlay = false;
        connection = container = armed = null;
        rejectedAction = null;
        id = 0;
        window = -1;
        sent.clear();
        age = accepted = 0;
        state = Outcome.NOT_SENT;
    }

    /** Unwinds only the current automation step. The tick boundary retains the production order. */
    public static final class Hold extends RuntimeException {
        public Hold(String reason) { super(reason, null, false, false); }
    }
}
