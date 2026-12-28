package com.gtnhrts.rts.automation.production.lp;

import com.gtnhrts.rts.autocore.production.lp.LpOrderFile;
import java.util.*;

/**
 * Neutral order-file store. The host supplies an atomic write+readback implementation; this class
 * never uses java.io/nio, never overwrites another order and exposes no delete operation.
 */
public final class LpOrderFileStore {
    public interface AtomicFiles {
        /** Null means absent; implementation must atomically write then read back. */
        String read(String ref);
        boolean writeReadBack(String ref, String content);
    }
    public record Result(boolean ok, String code, boolean readBack) { }
    private final AtomicFiles files;
    public LpOrderFileStore(AtomicFiles files) { this.files = Objects.requireNonNull(files, "files"); }
    public Result write(LpOrderFile file, String ref) {
        Objects.requireNonNull(file, "file");
        if (ref == null || ref.isBlank() || ref.length() > 512 || ref.chars().anyMatch(Character::isISOControl)) return new Result(false, "RTS-EXEC-021", false);
        try {
            String existing = files.read(ref);
            String content = file.encode();
            if (existing != null) {
                if (!existing.equals(content)) return new Result(false, "RTS-EXEC-021", false);
                return new Result(true, "", true);
            }
            boolean written = files.writeReadBack(ref, content);
            if (!written) return new Result(false, "RTS-EXEC-021", false);
            String readBack = files.read(ref);
            return content.equals(readBack) ? new Result(true, "", true) : new Result(false, "RTS-EXEC-021", false);
        } catch (RuntimeException unavailable) { return new Result(false, "RTS-EXEC-021", false); }
    }
    public Optional<LpOrderFile> read(String ref) {
        if (ref == null || ref.isBlank()) return Optional.empty();
        try { String text = files.read(ref); return text == null ? Optional.empty() : Optional.of(LpOrderFile.parse(text)); }
        catch (RuntimeException unavailable) { return Optional.empty(); }
    }
}
