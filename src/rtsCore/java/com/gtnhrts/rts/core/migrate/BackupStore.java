package com.gtnhrts.rts.core.migrate;

import com.gtnhrts.rts.core.store.StoreFileOps;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;

/** Immutable copies of legacy sources under backups/imports/<importId>/files plus a JSON manifest. */
public final class BackupStore {
    private static final Pattern IMPORT_ID = Pattern.compile("[A-Za-z0-9._-]{1,64}");
    private final Path backupsRoot;
    private final StoreFileOps ops;
    public BackupStore(Path backupsRoot, StoreFileOps ops) {
        this.backupsRoot = Objects.requireNonNull(backupsRoot, "backupsRoot").toAbsolutePath().normalize();
        this.ops = Objects.requireNonNull(ops, "ops");
    }
    public Path backupSources(String importId, Path sourceRoot, List<FileSnapshot> snapshots) throws IOException {
        Path base;
        try { base = checkedDirectory(importId); }
        catch (IllegalArgumentException invalid) { throw new IOException("invalid importId"); }
        Objects.requireNonNull(sourceRoot, "sourceRoot");
        Objects.requireNonNull(snapshots, "snapshots");
        Path root = sourceRoot.toAbsolutePath().normalize();
        requireNotSymlink(root, "symlink refused");
        Path filesRoot = base.resolve("files").normalize();
        if (!filesRoot.startsWith(base) || filesRoot.equals(base)) throw new IOException("unsafe backup path");
        List<Prepared> prepared = new ArrayList<>();
        for (FileSnapshot snapshot : snapshots) {
            if (snapshot == null) continue;
            String rel = snapshot.relativePath();
            // Keep the legacy skip semantics for non-relative/malformed snapshot names, but never read them.
            if (!safeRelative(rel)) continue;
            Path source = root.resolve(rel).normalize();
            if (!source.startsWith(root) || source.equals(root)) continue;
            Path target = filesRoot.resolve(rel).normalize();
            if (!target.startsWith(filesRoot) || target.equals(filesRoot)) continue;
            // Refuse every existing symlink component rather than relying on a lexical path only.
            Path current = root;
            for (String part : rel.split("/")) {
                current = current.resolve(part);
                requireNotSymlink(current, "symlink refused");
            }
            requireSafeBackupTarget(base, filesRoot, rel, target);
            prepared.add(new Prepared(snapshot, rel, source, target));
        }
        StringBuilder manifest = new StringBuilder("{\"importId\":\"").append(importId).append("\",\"files\":[");
        boolean first = true;
        for (Prepared p : prepared) {
            FileSnapshot snapshot = p.snapshot();
            String rel = p.relativePath();
            byte[] bytes;
            try { bytes = ops.readAllBytes(p.source()); }
            catch (IOException | RuntimeException failure) { throw new IOException("source unavailable"); }
            if (bytes == null || bytes.length != snapshot.bytes() || !ImportCodec.sha256(bytes).equals(snapshot.sha256())) {
                throw new IOException("source changed while backing up");
            }
            Path target = p.target();
            // Re-check immediately before writing in case an existing component changed.
            requireSafeBackupTarget(base, filesRoot, rel, target);
            try {
                ops.createDirectories(target.getParent());
                ops.writeNew(target, bytes);
                ops.forceFile(target);
            } catch (IOException | RuntimeException failure) { throw new IOException("backup write failed"); }
            if (!first) manifest.append(',');
            first = false;
            manifest.append("{\"path\":\"").append(escape(rel)).append("\",\"bytes\":").append(bytes.length)
                    .append(",\"sha256\":\"").append(snapshot.sha256()).append("\"}");
        }
        manifest.append("]}");
        Path manifestPath = base.resolve("manifest.json");
        try {
            requireNotSymlink(base, "unsafe backup path");
            requireNotSymlink(manifestPath, "unsafe backup path");
            ops.createDirectories(base);
            ops.writeNew(manifestPath, manifest.toString().getBytes(StandardCharsets.UTF_8));
            ops.forceFile(manifestPath);
        } catch (IOException failure) {
            if ("unsafe backup path".equals(failure.getMessage())) throw failure;
            throw new IOException("backup write failed");
        } catch (RuntimeException failure) { throw new IOException("backup write failed"); }
        return base;
    }
    /** Returns the normalized direct-child backup directory; invalid ids/links are rejected with a path-free message. */
    public Path directory(String importId) {
        Path base = checkedDirectory(importId);
        try { requireNotSymlink(base, "unsafe backup path"); }
        catch (IOException failure) { throw new IllegalArgumentException(failure.getMessage()); }
        return base;
    }
    public String manifest(String importId) throws IOException {
        Path base;
        try { base = checkedDirectory(importId); }
        catch (IllegalArgumentException invalid) { throw new IOException("invalid importId"); }
        try {
            requireNotSymlink(base, "unsafe backup path");
            Path manifestPath = base.resolve("manifest.json").normalize();
            if (!manifestPath.startsWith(base)) throw new IOException("unsafe backup path");
            requireNotSymlink(manifestPath, "unsafe backup path");
            return new String(ops.readAllBytes(manifestPath), StandardCharsets.UTF_8);
        } catch (IOException failure) {
            if ("unsafe backup path".equals(failure.getMessage())) throw failure;
            throw new IOException("manifest unavailable");
        } catch (RuntimeException failure) { throw new IOException("manifest unavailable"); }
    }
    private Path checkedDirectory(String importId) {
        if (importId == null || importId.length() > 64 || !IMPORT_ID.matcher(importId).matches()
                || importId.equals(".") || importId.equals("..") || importId.endsWith(".")) throw new IllegalArgumentException("invalid importId");
        Path base = backupsRoot.resolve(importId).normalize();
        if (!base.startsWith(backupsRoot) || base.equals(backupsRoot) || !backupsRoot.equals(base.getParent())) throw new IllegalArgumentException("backup escapes root");
        return base;
    }
    private void requireNotSymlink(Path path, String message) throws IOException {
        final boolean link;
        try { link = ops.isSymbolicLink(path); } catch (IOException | RuntimeException failure) { throw new IOException(message); }
        if (link) throw new IOException(message);
    }
    private void requireSafeBackupTarget(Path base, Path filesRoot, String rel, Path target) throws IOException {
        requireNotSymlink(base, "unsafe backup path");
        requireNotSymlink(filesRoot, "unsafe backup path");
        Path current = filesRoot;
        for (String part : rel.split("/")) {
            current = current.resolve(part);
            requireNotSymlink(current, "unsafe backup path");
        }
        if (!current.normalize().equals(target)) throw new IOException("unsafe backup path");
    }
    private static boolean safeRelative(String rel) {
        if (rel == null || rel.isEmpty() || rel.charAt(0) == '/' || rel.indexOf('\\') >= 0 || rel.indexOf(':') >= 0) return false;
        for (int i = 0; i < rel.length(); i++) if (Character.isISOControl(rel.charAt(i))) return false;
        for (String part : rel.split("/", -1)) if (part.isEmpty() || part.equals(".") || part.equals("..")) return false;
        return true;
    }
    private record Prepared(FileSnapshot snapshot, String relativePath, Path source, Path target) { }
    private static String escape(String value) {
        return value.replace("\\", "\\\\").replace("\"", "\\\"");
    }
}
