package com.gtnhrts.rts.migrate;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.core.migrate.ImportCodec;
import com.gtnhrts.rts.core.migrate.LegacyPaths;
import com.gtnhrts.rts.core.migrate.SourceScanner;
import com.gtnhrts.rts.core.store.NioStoreFileOps;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Read-only synthetic compressed legacy archive compatibility; no real save/world is loaded. */
final class LegacyArchiveReadTest {
    @Test
    void compressedArchiveIsSnapshottedAsRawReadOnlyBytes(@TempDir Path temp) throws Exception {
        Path root = temp.resolve("config/gtnhrts");
        Path archive = root.resolve("queues/legacy.json.gz");
        Files.createDirectories(archive.getParent());
        byte[] json = "{\"dataVersion\":1,\"queues\":[]}".getBytes(StandardCharsets.UTF_8);
        ByteArrayOutputStream compressed = new ByteArrayOutputStream();
        try (GZIPOutputStream gzip = new GZIPOutputStream(compressed)) { gzip.write(json); }
        byte[] archiveBytes = compressed.toByteArray();
        Files.write(archive, archiveBytes);
        FileTime mtime = Files.getLastModifiedTime(archive);
        SourceScanner scanner = new SourceScanner(new NioStoreFileOps());
        SourceScanner.ScanOutcome outcome = scanner.scan(root);
        assertTrue(outcome.warnings().isEmpty());
        assertEquals(1, outcome.files().size());
        assertEquals("queues/legacy.json.gz", outcome.files().get(0).relativePath());
        assertEquals(archiveBytes.length, outcome.files().get(0).bytes());
        assertEquals(ImportCodec.sha256(archiveBytes), outcome.files().get(0).sha256());
        assertArrayEquals(archiveBytes, scanner.read(root, "queues/legacy.json.gz"));
        assertArrayEquals(archiveBytes, Files.readAllBytes(archive));
        assertEquals(mtime, Files.getLastModifiedTime(archive));
        byte[] decoded;
        try (GZIPInputStream input = new GZIPInputStream(new java.io.ByteArrayInputStream(scanner.read(root, "queues/legacy.json.gz")))) {
            decoded = input.readAllBytes();
        }
        assertArrayEquals(json, decoded);
        assertEquals(1, ImportCodec.jsonDataVersion(new String(decoded, StandardCharsets.UTF_8)));
        assertThrows(java.io.IOException.class, () -> scanner.read(root, "../outside"));
    }
    @Test
    void diagnosticLogsAreExplicitlyNotMigrationData() {
        assertTrue(LegacyPaths.isDiagnosticLogOnly(Path.of("game/logs/gtnhrts/r2.log")));
        assertTrue(LegacyPaths.isDiagnosticLogOnly(Path.of("game/logs/rtsbuilding-dev/queue.log")));
        assertFalse(LegacyPaths.isDiagnosticLogOnly(Path.of("game/config/gtnhrts/queues/a.json")));
        assertFalse(LegacyPaths.dataRoots(Path.of("game")).stream().anyMatch(p -> p.toString().replace('\\', '/').contains("logs")));
    }
}
