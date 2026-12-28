package com.gtnhrts.rts.ui.page.storage;

import java.util.List;
import java.util.Objects;

/** Neutral read-only workspace list; inaccessible/unknown workspaces expose no internal detail. */
public final class StorageWorkspaceView {
    public record Workspace(String id, String name, boolean readable, boolean readOnly, String permissionSummary) {
        public Workspace {
            if (id == null || id.isBlank() || name == null) throw new IllegalArgumentException("workspace identity");
            permissionSummary = permissionSummary == null ? "" : permissionSummary;
        }
    }

    public record Snapshot(String revision, List<Workspace> workspaces, String currentId, boolean available) {
        public Snapshot {
            Objects.requireNonNull(revision, "revision");
            workspaces = List.copyOf(Objects.requireNonNull(workspaces, "workspaces"));
            for (Workspace workspace : workspaces) Objects.requireNonNull(workspace, "workspace");
            currentId = currentId == null ? "" : currentId;
        }
    }

    @FunctionalInterface
    public interface Source { Snapshot read(); }

    private final Source source;
    private Snapshot snapshot = new Snapshot("", List.of(), "", true);
    private boolean unavailable;

    public StorageWorkspaceView(Source source) { this.source = Objects.requireNonNull(source, "source"); }

    public Snapshot refresh() {
        Snapshot next;
        try { next = source.read(); } catch (RuntimeException failure) { next = null; }
        if (next == null) { unavailable = true; return snapshot; }
        snapshot = next;
        unavailable = !next.available();
        return snapshot;
    }

    public Snapshot snapshot() { return snapshot; }
    public boolean unavailable() { return unavailable; }
    public List<Workspace> visible(StorageViewState state) {
        if (unavailable) return List.of();
        String permissionFilter = state == null ? "" : state.filter(StorageViewState.FILTER_PERMISSION);
        List<Workspace> rows = new java.util.ArrayList<>();
        for (Workspace workspace : snapshot.workspaces()) {
            if (!permissionFilter.isEmpty() && !permissionFilter.equals(workspace.permissionSummary())) continue;
            rows.add(workspace);
        }
        return List.copyOf(rows);
    }
    public Workspace find(String id) {
        for (Workspace workspace : snapshot.workspaces()) if (workspace.id().equals(id)) return workspace;
        return null;
    }
    public Workspace selected(StorageViewState state) {
        Workspace workspace = state == null ? null : find(state.selectedWorkspaceId());
        return workspace != null && workspace.readable() && !unavailable ? workspace : null;
    }
    public String placeholderKey() {
        if (unavailable) return "rts.ui.storage.catalog.unavailable";
        return snapshot.workspaces().isEmpty() ? "rts.ui.storage.workspace.none" : "";
    }
    public static String workspaceReasonKey(Workspace workspace) {
        if (workspace == null) return "rts.ui.storage.workspace.none";
        return workspace.readable() ? "" : "rts.ui.storage.permission.unknown";
    }
    public void retainSelection(StorageViewState state) {
        if (state == null) return;
        Workspace selected = find(state.selectedWorkspaceId());
        if (!state.selectedWorkspaceId().isEmpty() && (selected == null || !selected.readable() || unavailable))
            state.select(StorageViewState.SELECT_WORKSPACE, "", Math.max(0L, state.lastTick()));
    }
}
