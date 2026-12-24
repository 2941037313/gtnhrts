package com.gtnhrts.production.execution.actions;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 一次搬运可能由拿起、分堆、放回等多次原版点击组成。只跟踪这次搬运实际发出的交易号。
 * 漏斗同时改动箱子时，服务器可能拒绝其中一次点击并重发槽位。此时必须停止余下点击，等背包同步。
 */
public final class PortClickReceipt {
    private static volatile PortClickReceipt current;
    private final Object connection;
    private final int window;
    private final Set<Short> pending = ConcurrentHashMap.newKeySet();
    private volatile boolean capturing;
    private volatile boolean rejected;
    private volatile boolean sent;

    private PortClickReceipt(Object connection, int window) {
        this.connection = connection;
        this.window = window;
    }

    static PortClickReceipt begin(Object connection, int window) {
        PortClickReceipt receipt = new PortClickReceipt(connection, window);
        current = receipt;
        return receipt;
    }

    void capture(Runnable dispatch) {
        capturing = true;
        try {
            dispatch.run();
        } finally {
            capturing = false;
        }
    }

    public static boolean capturing() {
        PortClickReceipt r = current;
        return r != null && r.capturing;
    }

    public static boolean active() { return current != null; }

    public static void sent(Object connection, int window, short action) {
        PortClickReceipt r = current;
        if (r != null && r.capturing && r.connection == connection && r.window == window) {
            r.pending.add(action);
            r.sent = true;
        }
    }

    public static void confirmed(Object connection, int window, short action, boolean accepted) {
        PortClickReceipt r = current;
        if (r != null && r.connection == connection && r.window == window && r.pending.remove(action) && !accepted) {
            r.rejected = true;
        }
    }

    boolean accepted() { return sent && !rejected && pending.isEmpty(); }
    boolean waiting() { return !rejected && !pending.isEmpty(); }
    boolean rejected() { return rejected; }

    void clear() {
        if (current == this) current = null;
    }
}
