package com.gtnhrts.rts.ui.commander;

import com.gtnhrts.rts.api.ui.Overlay;
import com.gtnhrts.rts.api.ui.OverlayKind;
import com.gtnhrts.rts.api.ui.PageId;
import com.gtnhrts.rts.api.ui.Rect;
import com.gtnhrts.rts.ui.core.runtime.UiRuntime;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/** Owns confirmation overlays only as SCREEN_MODAL metadata; P113 draws them. */
public final class CommanderDialogs {
    public record ConfirmRequest(String id, String titleKey, String messageKey, String actionId, boolean dangerous) {
        public ConfirmRequest { Objects.requireNonNull(id); Objects.requireNonNull(titleKey); Objects.requireNonNull(messageKey); Objects.requireNonNull(actionId); if (id.isEmpty() || titleKey.isEmpty() || messageKey.isEmpty() || actionId.isEmpty()) throw new IllegalArgumentException("dialog fields"); }
    }
    private static final class Entry {
        final ConfirmRequest request; final PageId owner; boolean resolved; boolean confirmed; boolean delivered;
        Entry(ConfirmRequest r, PageId o) { request = r; owner = o; }
    }
    private final UiRuntime runtime; private final Map<String,Entry> entries = new LinkedHashMap<>();
    public CommanderDialogs(UiRuntime runtime) { this.runtime = Objects.requireNonNull(runtime); }
    public synchronized String request(PageId owner, ConfirmRequest request) {
        Objects.requireNonNull(owner); Objects.requireNonNull(request);
        if (entries.containsKey(request.id())) throw new IllegalArgumentException("dialog id already used");
        LinkedHashMap<String,Object> data = new LinkedHashMap<>();
        data.put("titleKey", request.titleKey()); data.put("messageKey", request.messageKey()); data.put("actionId", request.actionId());
        data.put("dangerous", request.dangerous()); data.put("requiresConfirm", true);
        Overlay overlay = new Overlay("confirm:" + request.id(), OverlayKind.SCREEN_MODAL, owner, true, false,
                new Rect(120, 80, 240, 110), 1000.0d, data);
        if (!runtime.publishOverlay(overlay)) throw new IllegalStateException("dialog overlay rejected");
        entries.put(request.id(), new Entry(request, owner)); return request.id();
    }
    public synchronized boolean confirm(String id) { Entry e = entries.get(id); if (e == null || e.resolved) return false; e.resolved = true; e.confirmed = true; runtime.removeOverlay("confirm:" + id); return true; }
    public synchronized boolean cancel(String id) { Entry e = entries.get(id); if (e == null || e.resolved) return false; e.resolved = true; runtime.removeOverlay("confirm:" + id); return true; }
    /** Returns the confirmation exactly once; repeated clicks/confirms never redeliver it. */
    public synchronized Optional<ConfirmRequest> takeConfirmed(String id) {
        Entry e = entries.get(id); if (e == null || !e.confirmed || e.delivered) return Optional.empty(); e.delivered = true; return Optional.of(e.request);
    }
    public synchronized boolean isOpen(String id) { Entry e = entries.get(id); return e != null && !e.resolved; }
    public synchronized boolean isResolved(String id) { Entry e = entries.get(id); return e != null && e.resolved; }
    /** True after confirm() until the owning page/actions takes the one-shot confirmation. */
    public synchronized boolean isConfirmed(String id) { Entry e = entries.get(id); return e != null && e.confirmed && !e.delivered; }
    /** Cancelled/unknown/closed dialogs can never deliver a confirmation; used to clear page-local waits. */
    public synchronized boolean isCancelled(String id) { Entry e = entries.get(id); return e == null || (e.resolved && !e.confirmed); }
    public synchronized int openCount() { int n = 0; for (Entry e : entries.values()) if (!e.resolved) n++; return n; }
    public synchronized void closeAll() { for (String id : entries.keySet()) { Entry e = entries.get(id); if (!e.resolved) { e.resolved = true; runtime.removeOverlay("confirm:" + id); } } }
}
