package com.gtnhrts.rts.ui.ext;

import com.gtnhrts.rts.api.diag.*;
import com.gtnhrts.rts.api.ext.Contribution;
import com.gtnhrts.rts.api.ui.PageId;
import java.util.*;

/** Binds extension panels to already-hosted pages through a read-only container port; never renders. */
public final class ModulePanelHost {
    public interface PanelContainerPort {
        boolean hasHostPage(PageId page);
        boolean attach(UiPanelContribution.UiPanelId id, PageId hostPage, String titleKey, int order);
        boolean detach(UiPanelContribution.UiPanelId id);
    }
    private final UiExtensionHost host;
    private final PanelContainerPort port;
    private final DiagnosticSink diagnostics;
    private final LinkedHashMap<UiPanelContribution.UiPanelId, UiPanelContribution> attached = new LinkedHashMap<>();
    private final Map<UiPanelContribution.UiPanelId, UiPanelContribution.PanelSurface> surfaces = new LinkedHashMap<>();
    private final Set<UiPanelContribution.UiPanelId> failed = new HashSet<>();
    public ModulePanelHost(UiExtensionHost host, PanelContainerPort port, DiagnosticSink diagnostics) {
        this.host = Objects.requireNonNull(host, "host"); this.port = Objects.requireNonNull(port, "port"); this.diagnostics = diagnostics;
    }
    public void refresh() {
        LinkedHashMap<UiPanelContribution.UiPanelId, UiPanelContribution> desired = new LinkedHashMap<>();
        for (Contribution<UiPanelContribution> c : host.panels()) desired.put(c.value().id(), c.value());
        for (UiPanelContribution.UiPanelId id : new ArrayList<>(attached.keySet())) {
            if (desired.containsKey(id)) continue;
            if (!port.detach(id)) diag("panelDetachFailed", id.value());
            UiPanelContribution.PanelSurface surface = surfaces.remove(id);
            if (surface != null) { try { surface.close(); } catch (RuntimeException failure) { diag("panelCloseFailed", id.value()); } }
            attached.remove(id); failed.remove(id);
        }
        for (UiPanelContribution panel : desired.values()) {
            if (attached.containsKey(panel.id())) continue;
            try {
                if (!port.hasHostPage(panel.hostPage())) { diag("panelHostPageUnavailable", panel.id().value()); continue; }
                if (port.attach(panel.id(), panel.hostPage(), panel.titleKey(), panel.order())) attached.put(panel.id(), panel);
                else diag("panelAttachRejected", panel.id().value());
            } catch (RuntimeException failure) { diag("panelAttachFailed", panel.id().value()); }
        }
    }
    public Optional<UiPanelContribution.PanelSurface> surface(UiPanelContribution.UiPanelId id) {
        if (id == null) return Optional.empty();
        if (surfaces.containsKey(id)) return Optional.of(surfaces.get(id));
        if (failed.contains(id)) return Optional.empty();
        UiPanelContribution panel = attached.get(id);
        if (panel == null) return Optional.empty();
        try {
            UiPanelContribution.PanelSurface surface = panel.factory().create(
                    new UiPanelContribution.PanelContext(panel.owner(), panel.id(), panel.hostPage()));
            if (surface == null) throw new IllegalStateException("null panel surface");
            surfaces.put(id, surface); return Optional.of(surface);
        } catch (RuntimeException failure) { failed.add(id); diag("panelFactoryFailed", id.value()); return Optional.empty(); }
    }
    public List<UiPanelContribution.UiPanelId> activePanels() {
        List<UiPanelContribution.UiPanelId> ids = new ArrayList<>(attached.keySet());
        ids.sort(Comparator.comparingInt((UiPanelContribution.UiPanelId id) -> attached.get(id).order())
                .thenComparing(UiPanelContribution.UiPanelId::value));
        return List.copyOf(ids);
    }
    public boolean failed(UiPanelContribution.UiPanelId id) { return failed.contains(id); }
    public void close() {
        for (UiPanelContribution.PanelSurface s : surfaces.values()) { try { s.close(); } catch (RuntimeException ignored) { } }
        surfaces.clear();
        for (UiPanelContribution.UiPanelId id : new ArrayList<>(attached.keySet())) if (port.detach(id)) attached.remove(id);
    }
    private void diag(String reason, String panel) {
        if (diagnostics == null) return;
        try { diagnostics.emit(new DiagnosticEvent(0L, 0L, "ui.ext", "RTS-MOD-011", Severity.WARN,
                "rts.ui.ext.panel.empty", "ui-ext", Map.of("reason", reason, "panel", panel), null, null)); }
        catch (RuntimeException ignored) { }
    }
}
