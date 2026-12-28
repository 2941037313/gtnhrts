package com.gtnhrts.rts.architect.migrate;
import com.gtnhrts.rts.core.migrate.ImportCodec;
import java.nio.file.*;
import java.util.*;
/** Read-only bounded scanner. It never writes/copies/parses blueprints into world cells. */
public final class BlueprintFileScanner {
    public static final long MAX_BYTES = 8L * 1024L * 1024L;
    public enum Status { KNOWN_ARCHIVE, UNKNOWN_FORMAT, CORRUPT, TOO_LARGE }
    public record Entry(String relative, long bytes, String sha256, Status status) { }
    private BlueprintFileScanner() { }
    public static List<Entry> scan(Path root) {
        if (root == null) return List.of();
        Path base = root.toAbsolutePath().normalize();
        if (!Files.isDirectory(base)) return List.of();
        List<Entry> out = new ArrayList<>();
        try (var stream = Files.walk(base)) {
            for (Path p : stream.filter(Files::isRegularFile).sorted().toList()) {
                String rel = base.relativize(p).toString().replace('\\', '/');
                String low = rel.toLowerCase(Locale.ROOT);
                if (!(low.endsWith(".nbt") || low.endsWith(".json") || low.endsWith(".schem")
                        || low.endsWith(".litematic") || low.endsWith(".blueprint"))) continue;
                long size = Files.size(p);
                if (size > MAX_BYTES) { out.add(new Entry(rel, size, "", Status.TOO_LARGE)); continue; }
                byte[] bytes = Files.readAllBytes(p);
                String hash = ImportCodec.sha256(bytes);
                Status status;
                if (bytes.length == 0) status = Status.CORRUPT;
                else if (low.endsWith(".nbt")) status = (bytes[0] & 0xff) == 0x1f && (bytes[1] & 0xff) == 0x8b
                        ? Status.KNOWN_ARCHIVE : Status.CORRUPT;
                else if (low.endsWith(".json")) status = new String(bytes, java.nio.charset.StandardCharsets.UTF_8).trim().startsWith("{")
                        ? Status.KNOWN_ARCHIVE : Status.CORRUPT;
                else status = Status.UNKNOWN_FORMAT;
                out.add(new Entry(rel, size, hash, status));
            }
        } catch (Exception unreadable) { throw new IllegalStateException("blueprint-scan-unreadable", unreadable); }
        return List.copyOf(out);
    }
}
