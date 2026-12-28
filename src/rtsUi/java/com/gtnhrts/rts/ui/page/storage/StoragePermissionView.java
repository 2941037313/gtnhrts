package com.gtnhrts.rts.ui.page.storage;

import java.util.List;
import java.util.Objects;

/** Read-only permission facts. Missing/blank-source facts never default to allowed. */
public final class StoragePermissionView {
    public enum Status { ALLOWED, DENIED, UNKNOWN }

    public record Permission(String id, String workspaceId, String subject, String permissionKey, Status status,
            String source, boolean pending, boolean canGrant, boolean canRevoke) {
        public Permission {
            if (id == null || id.isBlank() || workspaceId == null || workspaceId.isBlank()
                    || subject == null || subject.isBlank() || permissionKey == null || permissionKey.isBlank())
                throw new IllegalArgumentException("permission identity required");
            Objects.requireNonNull(status, "status");
            source = source == null ? "" : source;
        }
    }

    public record Snapshot(String revision, List<Permission> permissions, boolean available) {
        public Snapshot {
            Objects.requireNonNull(revision, "revision");
            permissions = List.copyOf(Objects.requireNonNull(permissions, "permissions"));
            for (Permission permission : permissions) Objects.requireNonNull(permission, "permission");
        }
    }

    @FunctionalInterface
    public interface Source { Snapshot read(); }

    private final Source source;
    private Snapshot snapshot = new Snapshot("", List.of(), true);
    private boolean unavailable;

    public StoragePermissionView(Source source) { this.source = Objects.requireNonNull(source, "source"); }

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
    public List<Permission> all() { return unavailable ? List.of() : snapshot.permissions(); }
    public List<Permission> forWorkspace(String workspaceId) {
        if (unavailable || workspaceId == null) return List.of();
        return snapshot.permissions().stream().filter(p -> p.workspaceId().equals(workspaceId)).toList();
    }
    public Permission find(String workspaceId, String subject, String permissionKey) {
        if (unavailable || workspaceId == null || permissionKey == null) return null;
        for (Permission permission : snapshot.permissions()) {
            if (permission.workspaceId().equals(workspaceId)
                    && (subject == null || permission.subject().equals(subject))
                    && permission.permissionKey().equals(permissionKey)) return permission;
        }
        return null;
    }
    public Status statusFor(String workspaceId, String permissionKey) {
        Permission permission = find(workspaceId, null, permissionKey);
        return permission == null || permission.source().isBlank() ? Status.UNKNOWN : permission.status();
    }
    public boolean allows(String workspaceId, String permissionKey) {
        Permission permission = find(workspaceId, null, permissionKey);
        return permission != null && !permission.pending() && !permission.source().isBlank()
                && permission.status() == Status.ALLOWED;
    }
    public boolean pending(String workspaceId, String permissionKey) {
        Permission permission = find(workspaceId, null, permissionKey);
        return permission != null && permission.pending();
    }
    public static String statusKey(Status status) {
        return switch (status) {
            case ALLOWED -> "rts.ui.storage.policy.allow";
            case DENIED -> "rts.ui.storage.permission.denied";
            case UNKNOWN -> "rts.ui.storage.permission.unknown";
        };
    }
    public static String permissionStatusKey(Permission permission) {
        if (permission == null || permission.source().isBlank()) return "rts.ui.storage.permission.unknown";
        return switch (permission.status()) {
            case ALLOWED -> "rts.ui.storage.policy.allow";
            case DENIED -> "rts.ui.storage.permission.denied";
            case UNKNOWN -> "rts.ui.storage.permission.unknown";
        };
    }
}
