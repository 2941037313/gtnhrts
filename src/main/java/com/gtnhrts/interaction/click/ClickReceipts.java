package com.gtnhrts.interaction.click;

import com.gtnhrts.FailureLog;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;

/**
 * One client dispatch (including an existing rapid crafting burst) owns all its vanilla
 * transaction numbers until the next client tick observes their replies. Protocol callbacks
 * only compare identity tokens and packet fields. Acceptance alone never credits an item.
 */
public final class ClickReceipts {
    public enum Outcome { NOT_SENT, PENDING, CONFIRMED, RESYNCED, REJECTED, UNKNOWN }
    public static final int TIMEOUT = 120;
    private static final ClickReceipts live = new ClickReceipts();
    private static volatile Thread dispatcher;
    private static long serial;

    private record Click(int slot, int button, int mode) {}
    private final Map<Short, Click> sent = new LinkedHashMap<>();
    // confirmed() clears the pending entry, but a later window change still needs the last slot.
    private Click lastSent;
    // The last prediction for each touched slot (including cursor -1) wins in a burst.
    private final Map<Integer, BooleanSupplier> expected = new LinkedHashMap<>();
    private boolean changed, windowApplied, cursorApplied;
    private Confirmation confirmation;

    /** A cancelled or timed-out dispatch can never certify a local prediction. */
    public static final class Confirmation {
        private volatile boolean settled;
        private volatile boolean accepted;
        private int storageShift = -1;
        // 只有整窗和光标均已通过核对，才对外提供服务端纠正后的实际移动量。
        void storageShift(int amount) { storageShift = amount; }
        public int storageShift() { return settled && !accepted ? storageShift : -1; }
        private Confirmation() {}
        public boolean settled() { return settled; }
        public boolean accepted() { return accepted; }
    }

    public synchronized Confirmation confirmation(Object owner) {
        if (!owns(owner) || (state != Outcome.PENDING && state != Outcome.REJECTED)) return null;
        if (confirmation == null) confirmation = new Confirmation();
        return confirmation;
    }
    private Object connection, container;
    private int window, age, accepted;
    // 迟回执自动关闭连点，连续几次正常确认后再恢复。无论是否连点都等完整回执。
    private int slowWindow, consecutiveSlow;
    private java.lang.ref.WeakReference<Object> lastLink = new java.lang.ref.WeakReference<>(null);

    synchronized boolean allowBurst(Object link) {
        return lastLink.get() != link || slowWindow == 0;
    }
    private long id;
    private Short rejectedAction;
    private Click refused;

    public synchronized boolean resyncedPickup(Object link, Object owner, int number, int slot, Confirmation batch) {
        return link != null && batch != null && confirmation == batch && sent.size() == 1
                && rejectedPickups(link, owner, number) && new Click(slot, 0, 0).equals(refused);
    }

    /** 整窗和光标均已更新，且本次只点过这一格。交给收货动作按背包实收重选。 */
    public synchronized boolean resyncedShift(Object link, Object owner, int number, int slot) {
        return state == Outcome.REJECTED && link != null && sent.size() == 1
                && canReturnCursor(link, owner, number)
                && new Click(slot, 0, GuiClickDriver.MODE_SHIFT_CLICK).equals(refused);
    }
    private Click armed;
    private boolean overlay, specialClick;
    private boolean lostWindow;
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
        else {
            specialClick |= overlay || mode != GuiClickDriver.MODE_PICKUP;
            sent.put(action, armed);
            lastSent = armed;
        }
        armed = null;
    }

    synchronized boolean finishSend(boolean returned) {
        if (!returned || armed != null) state = Outcome.UNKNOWN;
        armed = null;
        return state == Outcome.PENDING;
    }

    synchronized void expect(int slot, BooleanSupplier matches, boolean moved) {
        expected.put(slot, matches);
        changed |= moved;
    }

    /** 只补充本次已点击的原料格。拆分光标和其余槽位仍各自精确核对。 */
    public synchronized void allowConsumedInput(Object owner, int slot, BooleanSupplier consumed) {
        if (!dispatching() || !owns(owner) || overlay || armed != null || slot < 0
                || (state != Outcome.PENDING && state != Outcome.REJECTED)) return;
        expected.computeIfPresent(slot, (index, exact) -> () -> exact.getAsBoolean() || consumed.getAsBoolean());
    }

    // 1.7.10 runs slotClick before comparing the predicted result. On a mismatch
    // it sends S32(false), S30 (whole window), then S2F(-1, -1) (cursor).
    public synchronized void windowApplied(Object link, Object owner, int number) {
        if (state == Outcome.REJECTED && connection == link && container == owner && window == number) {
            windowApplied = true;
            cursorApplied = false;
        }
    }

    public synchronized void cursorApplied(Object link, Object owner) {
        if (state == Outcome.REJECTED && windowApplied && connection == link && container == owner)
            cursorApplied = true;
    }

    public synchronized void confirmed(Object link, int number, short action, boolean ok) {
        if (state != Outcome.PENDING || connection != link || window != number) return;
        if (sent.get(action) == null) return;
        // Keep the key until settlement, even when an identical reply arrives twice.
        if (!ok) refused = sent.get(action);
        sent.put(action, null);
        if (ok) accepted++;
        else {
            lastLink = new java.lang.ref.WeakReference<>(link);
            consecutiveSlow = 0;
            slowWindow = 4;
            rejectedAction = action;
            age = 0;
            state = Outcome.REJECTED;
        }
    }

    public Outcome poll(Object link, Object owner, int number) {
        List<BooleanSupplier> checks;
        long dispatch;
        synchronized (this) {
            if (state != Outcome.REJECTED) return pollAccepted(link, owner, number);
            if (connection != link || container != owner || window != number || armed != null)
                return state = Outcome.UNKNOWN;
            if (!changed || !expected.containsKey(-1)) return Outcome.REJECTED;
            if (!cursorApplied) return ++age < TIMEOUT ? Outcome.PENDING : (state = Outcome.UNKNOWN);
            dispatch = id;
            checks = List.copyOf(expected.values());
        }
        // Read mod slots on the client tick, never in a packet callback or under the lock.
        boolean matches;
        try {
            matches = checks.stream().allMatch(BooleanSupplier::getAsBoolean);
        } catch (RuntimeException | LinkageError invalidSlot) {
            matches = false;
        }
        synchronized (this) {
            if (id != dispatch || state != Outcome.REJECTED || !cursorApplied) return Outcome.UNKNOWN;
            expected.clear();
            if (!matches) return Outcome.REJECTED;
            if (confirmation != null) confirmation.settled = true;
            return state = Outcome.RESYNCED;
        }
    }

    private Outcome pollAccepted(Object link, Object owner, int number) {
        if (state == Outcome.PENDING) {
            if (connection != link || container != owner || window != number || armed != null) {
                // Only a window transition observed here can authorize recovery. A failed
                // send or unrelated Hold must not consume an earlier accepted click.
                lostWindow = connection == link && armed == null && !overlay
                        && !sent.isEmpty() && rejectedAction == null;
                state = Outcome.UNKNOWN;
            } else if (!sent.isEmpty() && accepted == sent.size()) {
                if (lastLink.get() != link) {
                    slowWindow = consecutiveSlow = 0;
                    lastLink = new java.lang.ref.WeakReference<>(link);
                }
                if (age >= 8) {
                    consecutiveSlow = Math.min(2, consecutiveSlow + 1);
                    if (consecutiveSlow == 2) slowWindow = Math.max(2, slowWindow);
                } else {
                    consecutiveSlow = 0;
                    slowWindow = Math.max(0, slowWindow - 1);
                }
                if (confirmation != null) {
                    confirmation.accepted = true;
                    confirmation.settled = true;
                }
                state = Outcome.CONFIRMED;
            }
            else if (++age >= TIMEOUT) state = Outcome.UNKNOWN;
        }
        return state;
    }

    synchronized boolean canContinue() { return state == Outcome.PENDING; }

    synchronized boolean rejected() { return state == Outcome.REJECTED; }

    /** 收到所有回复也要等 tick 核对原窗口，再允许恢复或重新规划。 */
    public synchronized boolean unsettled() {
        return overlay || state == Outcome.PENDING || state == Outcome.UNKNOWN || state == Outcome.REJECTED;
    }

    public synchronized String failureReason(Object link, Object owner, int number) {
        if (state == Outcome.REJECTED) return "服务器重同步后槽位或光标与预期不符，请核对物品";
        if (connection != link) return "点击后服务器连接已切换，未确认物品转移";
        if (window != number) return "物品转移时窗口已切换（" + window + " → " + number + "），已停止后续点击";
        if (container != owner) return "物品转移时原窗口已被替换，已停止后续点击";
        if (age >= TIMEOUT) return "等待服务器确认物品转移超时（" + accepted + "/" + sent.size() + "），已停止后续点击";
        return "未能核对本次点击与服务器回执，已停止后续点击";
    }

    /**
     * 当且仅当本次点击批次在当前网络连接上已收到全部服务端 {@code S32(accepted=true)} 确认且无任何拒绝，
     * 仅因随后容器窗口关闭/变化导致常规 {@link #poll} 返回 {@link Outcome#UNKNOWN} 时返回 {@code true}。
     */
    public synchronized boolean allAcceptedOnSameConnection(Object link) {
        return lostWindow && state == Outcome.UNKNOWN && link != null && connection == link && accepted == sent.size();
    }

    /** 原窗只发过这一笔 Shift，仍缺 S32。只能重开对账，不能据此核销。 */
    public synchronized boolean lostShift(Object link, Object owner, int number, int slot) {
        return lostWindow && state == Outcome.UNKNOWN && link != null && connection == link
                && container == owner && window == number && sent.size() == 1
                && sent.containsValue(new Click(slot, 0, GuiClickDriver.MODE_SHIFT_CLICK));
    }

    public synchronized boolean allAcceptedOnSameConnection(Object link, Confirmation batch) {
        return batch != null && confirmation == batch && allAcceptedOnSameConnection(link);
    }

    /** A refusal is usable only after the original window AND its cursor were replaced by the server.
     * Never treat a timeout or a local prediction as a withdrawal receipt. */
    public synchronized boolean canReturnCursor(Object link, Object owner, int number) {
        return !overlay && armed == null && (state == Outcome.NOT_SENT
                || state == Outcome.REJECTED && windowApplied && cursorApplied
                && connection == link && container == owner && window == number);
    }

    public synchronized boolean owns(Object owner) {
        return owner != null && owner == container && state != Outcome.NOT_SENT;
    }

    public synchronized boolean rejectedPickups(Object link, Object owner, int number) {
        return state == Outcome.REJECTED && !specialClick && canReturnCursor(link, owner, number);
    }

    public synchronized String detail() {
        return "action=" + id + " window=" + window + " transactions=" + sent.keySet()
                + " accepted=" + accepted + "/" + sent.size() + " age=" + age
                + (rejectedAction == null ? "" : " rejected=" + rejectedAction);
    }

    /** 换窗后当前容器往往已是玩家背包。只记原窗口类型与实际发出的槽位操作。 */
    public synchronized String reviewDetail() {
        return detail() + " source=" + (container == null ? "-" : container.getClass().getSimpleName())
                + " last=" + lastSent + (refused == null ? "" : " refused=" + refused)
                + " windowApplied=" + windowApplied + " cursorApplied=" + cursorApplied;
    }

    public synchronized void reset() {
        if (state != Outcome.NOT_SENT) {
            FailureLog.event("CLICK_" + (state == Outcome.PENDING ? Outcome.UNKNOWN : state) + " " + detail());
        }
        overlay = false;
        connection = container = armed = null;
        rejectedAction = null;
        refused = null;
        id = 0;
        window = -1;
        sent.clear();
        lastSent = null;
        expected.clear();
        confirmation = null;
        lostWindow = false;
        changed = windowApplied = cursorApplied = specialClick = false;
        age = accepted = 0;
        state = Outcome.NOT_SENT;
    }

    /** Unwinds only the current automation step. The tick boundary retains the production order. */
    public static final class Hold extends RuntimeException {
        public Hold(String reason) { super(reason, null, false, false); }
    }
}
