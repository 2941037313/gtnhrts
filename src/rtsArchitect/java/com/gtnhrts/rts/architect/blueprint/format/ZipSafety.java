package com.gtnhrts.rts.architect.blueprint.format;

import com.gtnhrts.rts.api.blueprint.Severity;
import java.io.*;
import java.util.*;
import java.util.zip.*;

/** Bounded read-only gzip/zip handling with slip, nested archive and compression-bomb checks. */
public final class ZipSafety {
    private ZipSafety() { }
    public static final class ZipProblem extends RuntimeException {
        private static final long serialVersionUID = 1L;
        private final FormatDiagnostic diagnostic;
        ZipProblem(FormatDiagnostic diagnostic) { super(diagnostic.detail()); this.diagnostic = diagnostic; }
        public FormatDiagnostic diagnostic() { return diagnostic; }
    }
    public static boolean isGzip(byte[] data) {
        return data != null && data.length >= 2 && (data[0] & 0xff) == 0x1f && (data[1] & 0xff) == 0x8b;
    }
    public static boolean isZip(byte[] data) {
        return data != null && data.length >= 4 && data[0] == 'P' && data[1] == 'K'
                && ((data[2] == 3 && data[3] == 4) || (data[2] == 5 && data[3] == 6));
    }
    public static byte[] gzip(byte[] data) {
        if (data == null) throw new IllegalArgumentException("data required");
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            try (GZIPOutputStream gzip = new GZIPOutputStream(out)) { gzip.write(data); }
            return out.toByteArray();
        } catch (IOException failure) {
            throw new IllegalStateException("gzip write failed", failure);
        }
    }
    public static byte[] gunzip(byte[] input, FormatOptions options) {
        if (input == null || options == null) throw new IllegalArgumentException("input/options required");
        long max = options.maxUncompressedBytes();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        long total = 0L;
        try (GZIPInputStream gzip = new GZIPInputStream(new ByteArrayInputStream(input))) {
            int read;
            while ((read = gzip.read(buffer)) >= 0) {
                total += read;
                if (total > max) {
                    throw new ZipProblem(FormatDiagnostic.blocker("RTS-BLD-007", "limit_exceeded",
                            "gzip payload exceeds maxUncompressedBytes"));
                }
                if (total > 1024L && total > options.maxCompressionRatio() * input.length) {
                    throw new ZipProblem(FormatDiagnostic.blocker("RTS-BLD-009", "zip_unsafe",
                            "gzip compression ratio exceeds limit"));
                }
                out.write(buffer, 0, read);
            }
        } catch (ZipProblem problem) {
            throw problem;
        } catch (Throwable failure) {
            if (failure instanceof ThreadDeath td) throw td;
            throw new ZipProblem(FormatDiagnostic.blocker("RTS-BLD-009", "corrupt", "invalid gzip payload"));
        }
        return out.toByteArray();
    }
    public static byte[] unwrapGzipIfNeeded(byte[] input, FormatOptions options) {
        if (input == null || options == null) throw new IllegalArgumentException("input/options required");
        if (input.length > options.limits().maxBytes()) {
            throw new ZipProblem(FormatDiagnostic.blocker("RTS-BLD-007", "limit_exceeded",
                    "input exceeds BlueprintLimits.maxBytes"));
        }
        return isGzip(input) ? gunzip(input, options) : input;
    }
    /** Extracts exactly one supported plain payload from a zip; rejects traversal, multiple/nested payloads. */
    public static byte[] extractSinglePayload(byte[] archive, FormatOptions options) {
        if (archive == null || options == null) throw new IllegalArgumentException("archive/options required");
        if (archive.length > options.limits().maxBytes()) {
            throw new ZipProblem(FormatDiagnostic.blocker("RTS-BLD-007", "limit_exceeded",
                    "archive exceeds BlueprintLimits.maxBytes"));
        }
        if (!isZip(archive)) return archive;
        int entries = 0;
        long total = 0L;
        byte[] payload = null;
        String payloadName = null;
        byte[] buffer = new byte[8192];
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(archive))) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                entries++;
                if (entries > options.maxArchiveEntries()) {
                    throw new ZipProblem(FormatDiagnostic.blocker("RTS-BLD-007", "limit_exceeded",
                            "archive entry count limit exceeded"));
                }
                String rawName = entry.getName();
                boolean control = false;
                if (rawName != null) for (int i = 0; i < rawName.length(); i++) {
                    char c = rawName.charAt(i);
                    if (c < 0x20 || c == 0x7f) { control = true; break; }
                }
                if (rawName == null || rawName.isBlank() || rawName.startsWith("/") || rawName.startsWith("\\")
                        || rawName.indexOf(':') >= 0 || rawName.contains("..") || rawName.indexOf('\\') >= 0
                        || control) {
                    throw new ZipProblem(FormatDiagnostic.blocker("RTS-BLD-009", "zip_unsafe",
                            "unsafe archive entry path"));
                }
                if (entry.isDirectory()) continue;
                if (!allowedPayloadName(rawName)) continue;
                if (payload != null) {
                    throw new ZipProblem(FormatDiagnostic.blocker("RTS-BLD-009", "zip_unsafe",
                            "archive contains multiple blueprint payloads"));
                }
                if (entry.getSize() > options.maxUncompressedBytes()) {
                    throw new ZipProblem(FormatDiagnostic.blocker("RTS-BLD-007", "limit_exceeded",
                            "zip entry exceeds maxUncompressedBytes"));
                }
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                int read;
                while ((read = zip.read(buffer)) >= 0) {
                    total += read;
                    if (total > options.maxUncompressedBytes()) {
                        throw new ZipProblem(FormatDiagnostic.blocker("RTS-BLD-007", "limit_exceeded",
                                "zip uncompressed bytes limit exceeded"));
                    }
                    if (total > 1024L && total > options.maxCompressionRatio() * archive.length) {
                        throw new ZipProblem(FormatDiagnostic.blocker("RTS-BLD-009", "zip_unsafe",
                                "zip compression ratio exceeds limit"));
                    }
                    out.write(buffer, 0, read);
                }
                payload = out.toByteArray();
                payloadName = rawName;
            }
        } catch (ZipProblem problem) {
            throw problem;
        } catch (Throwable failure) {
            if (failure instanceof ThreadDeath td) throw td;
            throw new ZipProblem(FormatDiagnostic.blocker("RTS-BLD-009", "corrupt", "invalid zip archive"));
        }
        if (payload == null) {
            throw new ZipProblem(FormatDiagnostic.blocker("RTS-BLD-008", "unsupported_format",
                    "archive has no supported blueprint payload"));
        }
        if (isZip(payload)) {
            throw new ZipProblem(FormatDiagnostic.blocker("RTS-BLD-009", "zip_unsafe", "nested zip is not allowed"));
        }
        // Preserve decompression-ratio check for already inflated payload bounds.
        if (payload.length > options.maxUncompressedBytes()) {
            throw new ZipProblem(FormatDiagnostic.blocker("RTS-BLD-007", "limit_exceeded",
                    "payload exceeds maxUncompressedBytes"));
        }
        return payload;
    }
    private static boolean allowedPayloadName(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        return lower.endsWith(".schem") || lower.endsWith(".schematic") || lower.endsWith(".litematic")
                || lower.endsWith(".nbt") || lower.endsWith(".json");
    }
    public static String sanitizeFileName(String fileName) {
        if (fileName == null) return "blueprint";
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < fileName.length() && out.length() < 128; i++) {
            char c = fileName.charAt(i);
            if (c < 0x20 || c == 0x7f || c == '/' || c == '\\' || c == ':' || c == '*' || c == '?'
                    || c == '"' || c == '<' || c == '>' || c == '|') {
                out.append('_');
            } else {
                out.append(c);
            }
        }
        String cleaned = out.toString().replace("..", "_").trim();
        while (cleaned.startsWith(".") || cleaned.startsWith("_") || cleaned.startsWith(" ")) cleaned = cleaned.substring(1);
        if (cleaned.isEmpty()) return "blueprint";
        return cleaned;
    }
}
