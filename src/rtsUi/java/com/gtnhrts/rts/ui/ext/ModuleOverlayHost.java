package com.gtnhrts.rts.ui.ext;

import com.gtnhrts.rts.api.diag.*;
import com.gtnhrts.rts.api.ext.Contribution;
import com.gtnhrts.rts.api.ui.*;
import com.gtnhrts.rts.ui.core.runtime.UiRuntime;
import com.gtnhrts.rts.ui.overlay.OverlayZOrder;
import java.util.*;

/** Publishes only legal Overlay values through P104/P107 runtime ports; no drawing or input capture. */
public final class ModuleOverlayHost {
    public interface OverlayPublisher {
        boolean publish(Overlay overlay);
        boolean remove(String id);
        int clearOwner(PageId owner);
    }
    public static final class P104OverlayPublisher implements OverlayPublisher {
        private final UiRuntime runtime;
        public P104OverlayPublisher(UiRuntime runtime) { this.runtime = Objects.requireNonNull(runtime, "runtime"); }
        @Override public boolean publish(Overlay overlay) { return runtime.publishOverlay(overlay); }
        @Override public boolean remove(String id) { return runtime.removeOverlay(id); }
        @Override public int clearOwner(PageId owner) { return runtime.clearOverlays(owner); }
    }
    private final UiExtensionHost host;
    private final OverlayPublisher publisher;
    private final DiagnosticSink diagnostics;
    private final PageId ownerPage;
    private final Map<String, Overlay> published = new LinkedHashMap<>();
    private final Set<String> failed = new LinkedHashSet<>();
    public ModuleOverlayHost(UiExtensionHost host, OverlayPublisher publisher, DiagnosticSink diagnostics) {
        this(host, publisher, diagnostics, new PageId("home"));
    }
    public ModuleOverlayHost(UiExtensionHost host, OverlayPublisher publisher, DiagnosticSink diagnostics, PageId existingOwnerPage) {
        this.host = Objects.requireNonNull(host, "host"); this.publisher = Objects.requireNonNull(publisher, "publisher");
        this.diagnostics = diagnostics; this.ownerPage = Objects.requireNonNull(existingOwnerPage, "existingOwnerPage");
    }
    public void refresh() {
        LinkedHashMap<String, UiOverlayContribution> desired = new LinkedHashMap<>();
        for (Contribution<UiOverlayContribution> c : host.overlays()) desired.put(c.value().id(), c.value());
        failed.removeIf(id -> !desired.containsKey(id));
        for (String id : new ArrayList<>(published.keySet())) {
            if (desired.containsKey(id)) continue;
            try { publisher.remove(id); } catch (RuntimeException failure) { diag("RTS-UI-003", "overlayRemoveFailed", id); }
            published.remove(id);
        }
        for (UiOverlayContribution contribution : desired.values()) {
            if (published.containsKey(contribution.id())) continue;
            if (failed.contains(contribution.id())) continue;
            try {
                Map<String, Object> data = sanitize(contribution.factory().create());
                if (data == null) { failed.add(contribution.id()); diag("RTS-MOD-010", "overlayDataRejected", contribution.id()); continue; }
                boolean modal = contribution.kind() == OverlayKind.POPUP || contribution.kind() == OverlayKind.SCREEN_MODAL;
                if (modal && contribution.passThrough()) { diag("RTS-MOD-010", "modalPassThrough", contribution.id()); continue; }
                if (contribution.passThrough() && contribution.kind() != OverlayKind.HUD) { diag("RTS-MOD-010", "passThroughOnlyHud", contribution.id()); continue; }
                Overlay overlay = new Overlay(contribution.id(), contribution.kind(), ownerPage, modal, contribution.passThrough(),
                        new Rect(0.0d, 0.0d, 0.0d, 0.0d), contribution.zOrder(), data);
                if (!OverlayZOrder.aligned(overlay)) { diag("RTS-MOD-010", "modalSlotMisaligned", contribution.id()); continue; }
                if (publisher.publish(overlay)) published.put(contribution.id(), overlay);
                else diag("RTS-UI-003", "overlayPublishRejected", contribution.id());
            } catch (RuntimeException failure) { failed.add(contribution.id()); diag("RTS-MOD-011", "overlayFactoryFailed", contribution.id()); }
        }
    }
    private static Map<String, Object> sanitize(Map<String, Object> source) {
        if (source == null) return null;
        List<String> banned = List.of("token", "secret", "password", "confirm", "chat", "exception", "playername", "position", "coords");
        Map<String, Object> copy = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : source.entrySet()) {
            if (entry.getKey() == null || entry.getKey().isBlank()) return null;
            String key = entry.getKey().toLowerCase(Locale.ROOT);
            if (key.equals("x") || key.equals("y") || key.equals("z")) return null;
            for (String word : banned) if (key.contains(word)) return null;
            Object value = entry.getValue();
            if (value == null || !(value instanceof String || value instanceof Number || value instanceof Boolean
                    || value instanceof Character || value instanceof Enum<?>)) return null;
            if (value instanceof String s && (s.indexOf('\n') >= 0 || s.indexOf('\r') >= 0)) return null;
            copy.put(entry.getKey(), value);
        }
        return copy;
    }
    public int clearOwner() {
        try { int removed = publisher.clearOwner(ownerPage); published.clear(); return removed; }
        catch (RuntimeException failure) { diag("RTS-UI-003", "overlayClearFailed", ownerPage.value()); return 0; }
    }
    public List<String> publishedIds() { return List.copyOf(published.keySet()); }
    public Optional<Overlay> find(String id) { return Optional.ofNullable(id == null ? null : published.get(id)); }
    public void close() { clearOwner(); }
    private void diag(String code, String reason, String id) {
        if (diagnostics == null) return;
        try { diagnostics.emit(new DiagnosticEvent(0L, 0L, "ui.ext", code, Severity.WARN,
                "rts.ui.ext.overlay.unsupported", "ui-ext", Map.of("reason", reason, "id", id == null ? "" : id), null, null)); }
        catch (RuntimeException ignored) { }
    }
}
