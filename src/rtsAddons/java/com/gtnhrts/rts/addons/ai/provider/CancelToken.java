package com.gtnhrts.rts.addons.ai.provider;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;

public final class CancelToken {
    private final AtomicBoolean cancelled = new AtomicBoolean();
    private final List<Runnable> listeners = new CopyOnWriteArrayList<>();
    public boolean isCancelled() { return cancelled.get(); }
    /** Idempotent; listeners run synchronously once and exceptions are isolated. */
    public boolean cancel() {
        if (!cancelled.compareAndSet(false, true)) return false;
        for (Runnable listener : listeners) { try { listener.run(); } catch (RuntimeException ignored) {} }
        listeners.clear(); return true;
    }
    public void onCancel(Runnable listener) {
        if (listener == null) return;
        if (cancelled.get()) { try { listener.run(); } catch (RuntimeException ignored) {} return; }
        listeners.add(listener);
        if (cancelled.get()) { listeners.remove(listener); try { listener.run(); } catch (RuntimeException ignored) {} }
    }
}
