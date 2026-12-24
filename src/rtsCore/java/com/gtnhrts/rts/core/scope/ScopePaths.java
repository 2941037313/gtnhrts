package com.gtnhrts.rts.core.scope;

import com.gtnhrts.rts.api.data.DataKey;
import com.gtnhrts.rts.api.data.ScopeId;
import com.gtnhrts.rts.api.data.ScopeKey;
import com.gtnhrts.rts.api.data.ScopeKind;
import com.gtnhrts.rts.core.store.KindSpec;
import java.nio.file.Path;
import java.util.Objects;

/** Pure path construction from validated keys; data root is always the authority. */
public final class ScopePaths {

    private ScopePaths() {}

    public static Path data(DataRoot root, DataKey key) {
        return data(root, key, null);
    }

    public static Path data(DataRoot root, DataKey key, KindSpec spec) {
        Objects.requireNonNull(root, "root");
        Objects.requireNonNull(key, "key");
        ScopeKey scope = ScopeKey.of(key.scope());
        String kind = key.kind();
        String file = key.name() + ".rtsd";
        String scopeDir = scope.value();
        if (spec != null && spec.moduleNamespace()) {
            scopeDir = "modules/" + safe(spec.ownerModule()) + "/" + scopeDir;
        }
        boolean dimensioned = spec != null && spec.dimensioned();
        String dim = dimensioned ? "/d" + key.dimension() : "";
        String relative;
        if (key.scope().kind() == ScopeKind.GLOBAL) {
            relative = "global/" + kind + "/" + file;
        } else if (key.scope().kind() == ScopeKind.PLAYER) {
            relative = scopeDir + dim + "/" + kind + "/" + file;
        } else {
            relative = scopeDir + dim + "/" + kind + "/" + file;
        }
        return checked(root, relative);
    }

    public static Path backup(DataRoot root, DataKey key, int dataVersion, String utc, String checksum) {
        Objects.requireNonNull(root, "root");
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(utc, "utc");
        String sha8 = checksum == null ? "00000000" : checksum.replace("sha256:", "");
        sha8 = sha8.length() >= 8 ? sha8.substring(0, 8) : "00000000";
        String relative = "backups/" + ScopeKey.of(key.scope()).value() + "/" + key.kind() + "/" + key.name()
                + "/" + dataVersion + "-" + utc + "-" + sha8 + ".bak";
        return checked(root, relative);
    }

    public static String backupRelative(DataRoot root, DataKey key, int dataVersion, String utc, String checksum) {
        return root.directory().relativize(backup(root, key, dataVersion, utc, checksum)).toString().replace('\\', '/');
    }

    public static Path quarantine(DataRoot root, DataKey key, String utc, String sha8) {
        Objects.requireNonNull(root, "root");
        Objects.requireNonNull(key, "key");
        String relative = "quarantine/" + ScopeKey.of(key.scope()).value() + "/" + key.kind() + "/" + key.name()
                + "/" + utc + "-" + sha8 + ".rtsd";
        return checked(root, relative);
    }

    public static Path wal(DataRoot root, ScopeId scope, String changeSetId) {
        return checked(root, "journal/data/" + ScopeKey.of(scope).value() + "/" + safeSegment(changeSetId) + ".wal");
    }

    public static Path stagedDir(DataRoot root, String changeSetId) {
        return checked(root, "journal/data/staged/" + safeSegment(changeSetId));
    }

    public static Path intentLog(DataRoot root, ScopeId scope) {
        return checked(root, "journal/intent/" + ScopeKey.of(scope).value() + "/intents.log");
    }

    public static Path checked(DataRoot root, String relative) {
        Objects.requireNonNull(root, "root");
        Objects.requireNonNull(relative, "relative");
        if (relative.startsWith("/") || relative.startsWith("\\") || relative.contains("\\")
                || relative.contains(":")) {
            throw new IllegalArgumentException("relative path must use simple forward slashes");
        }
        Path candidate = root.directory().resolve(relative).normalize();
        if (!candidate.startsWith(root.directory()) || candidate.equals(root.directory())) {
            throw new IllegalArgumentException("path escapes data root");
        }
        return candidate;
    }

    private static String safe(String text) {
        if (text == null || text.isEmpty() || !text.matches("[a-z0-9_-]+")) {
            throw new IllegalArgumentException("invalid module namespace segment");
        }
        return text;
    }

    static String safeSegment(String text) {
        if (text == null || !text.matches("[A-Za-z0-9._-]{1,64}") || text.equals(".") || text.equals("..")) {
            throw new IllegalArgumentException("invalid identifier segment");
        }
        return text;
    }
}
