package com.gtnhrts.rts.ui.overlay;

import com.gtnhrts.rts.api.diag.*;
import com.gtnhrts.rts.api.ui.Overlay;
import com.gtnhrts.rts.api.ui.OverlayKind;
import java.util.*;

/** Bounded idempotent local notification queue; ERROR/persistent items stay until explicitly dismissed. */
public final class NotificationQueue {
    public static final int DEFAULT_CAPACITY = 32;
    private final int capacity;
    private final DiagnosticSink diagnostics;
    private final LinkedHashMap<String, Overlay> items = new LinkedHashMap<>();
    private boolean muted;
    private int droppedCount;
    public NotificationQueue() { this(DEFAULT_CAPACITY, null); }
    public NotificationQueue(int capacity, DiagnosticSink diagnostics) {
        if (capacity < 1 || capacity > 256) throw new IllegalArgumentException("notification capacity must be 1..256");
        this.capacity = capacity; this.diagnostics = diagnostics;
    }
    public int capacity() { return capacity; }
    public int size() { return items.size(); }
    public boolean muted() { return muted; }
    public void setMuted(boolean value) { muted = value; }
    public int droppedCount() { return droppedCount; }
    public List<Overlay> items() { return List.copyOf(items.values()); }
    public Optional<Overlay> find(String id) { return Optional.ofNullable(id == null ? null : items.get(id)); }
    public boolean publish(Overlay overlay) {
        if (overlay == null || overlay.kind() != OverlayKind.NOTIFICATION) return false;
        Overlay previous = items.get(overlay.id());
        if (previous != null) {
            if (overlay.equals(previous)) return false;
            items.put(overlay.id(), overlay); return true; // same id stays in its original insertion slot
        }
        if (items.size() >= capacity) {
            String victim = null;
            for (Map.Entry<String, Overlay> entry : items.entrySet())
                if (!persistent(entry.getValue())) { victim = entry.getKey(); break; }
            if (victim == null) victim = items.keySet().iterator().next();
            if (victim != null) { items.remove(victim); droppedCount++; diag("overflow", victim); }
        }
        items.put(overlay.id(), overlay); return true;
    }
    public static boolean persistent(Overlay overlay) {
        if (overlay == null) return false;
        Object severity = overlay.data().get("severity");
        Object persistent = overlay.data().get("persistent");
        return "ERROR".equalsIgnoreCase(String.valueOf(severity)) || Boolean.TRUE.equals(persistent);
    }
    public Optional<Overlay> dismiss(String id) {
        return id == null ? Optional.empty() : Optional.ofNullable(items.remove(id));
    }
    /** Tick-based expiry; no wall clock is consulted. ERROR/persistent items never expire automatically. */
    public List<Overlay> expire(long tick) {
        List<Overlay> removed = new ArrayList<>();
        Iterator<Map.Entry<String, Overlay>> it = items.entrySet().iterator();
        while (it.hasNext()) {
            Overlay value = it.next().getValue();
            if (persistent(value)) continue;
            long created = number(value.data().get("createdTick"));
            long ttl = number(value.data().get("ttlTicks"));
            if (ttl > 0L && tick >= created && tick - created >= ttl) { removed.add(value); it.remove(); }
        }
        return List.copyOf(removed);
    }
    private static long number(Object value) {
        if (!(value instanceof Number n)) return 0L;
        long v = n.longValue(); return v < 0L ? 0L : v;
    }
    private void diag(String reason, String droppedId) {
        if (diagnostics == null) return;
        try { diagnostics.emit(new DiagnosticEvent(0L, 0L, "ui.overlay", "RTS-UI-003", Severity.WARN,
                "rts.ui.overlay.notification.empty", "ui-overlay", Map.of("reason", reason, "dropped", droppedId,
                        "count", Integer.toString(droppedCount)), null, null)); } catch (RuntimeException ignored) { }
    }
}
