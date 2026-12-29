package com.rtsforeman.legacy.production.execution.actions;

/**
 * 只观察本动作发起的原版点击与配对的服务器交易确认。普通客户端点击会立即预测背包变化，
 * 不能将这一预测当成生产完成。不会构造或修改网络包。
 */
public final class NasaClickReceipt {
    private static volatile NasaClickReceipt current;
    private final Object connection;
    private final int window, slot, button, mode;
    private boolean seen;
    private short action;
    private volatile int result; // 0=等待，1=被服务器接受，-1=拒绝

    private NasaClickReceipt(Object connection, int window, int slot, int button, int mode) {
        this.connection = connection;
        this.window = window;
        this.slot = slot;
        this.button = button;
        this.mode = mode;
    }

    static synchronized NasaClickReceipt begin(Object connection, int window, int slot, int button, int mode) {
        NasaClickReceipt ticket = new NasaClickReceipt(connection, window, slot, button, mode);
        current = ticket;
        return ticket;
    }

    public static boolean active() { return current != null; }

    public static synchronized void sent(Object handler, int window, int slot, int button, int mode, short action) {
        NasaClickReceipt t = current;
        if (t != null && t.connection == handler && !t.seen && t.window == window
                && t.slot == slot && t.button == button && t.mode == mode) {
            t.action = action;
            t.seen = true;
        }
    }

    public static synchronized void confirmed(Object handler, int window, short action, boolean accepted) {
        NasaClickReceipt t = current;
        if (t != null && t.connection == handler && t.seen && t.window == window && t.action == action && t.result == 0) {
            t.result = accepted ? 1 : -1;
        }
    }

    int result() { return result; }

    void clear() {
        synchronized (NasaClickReceipt.class) {
            if (current == this) current = null;
        }
    }
}
