package com.gtnhrts.rts.migrate;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.core.migrate.ImportCodec;
import com.gtnhrts.rts.core.migrate.FileSnapshot;
import com.gtnhrts.rts.core.migrate.SourceScanner;
import com.gtnhrts.rts.core.store.NioStoreFileOps;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.zip.GZIPOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Synthetic gzip-NBT-like fixture stays opaque and unchanged; actual NBT mapping belongs to P144. */
final class LegacyNbtReadTest {
    @Test
    void binaryNbtLikeFixtureIsNeverParsedOrModifiedByCoreFramework(@TempDir Path temp) throws Exception {
        Path root = temp.resolve("rtsbuilding-blueprints");
        Path blueprint = root.resolve("legacy/floor1.nbt");
        Files.createDirectories(blueprint.getParent());
        // Gzip magic + a small opaque binary payload; no live world or real player archive is accessed.
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (GZIPOutputStream gzip = new GZIPOutputStream(bytes)) {
            gzip.write(new byte[] {10, 0, 1, 0, 4, 'n', 'a', 'm', 'e', 0, 3, 'f', 'o', 'o', 0});
        }
        byte[] binary = bytes.toByteArray();
        Files.write(blueprint, binary);
        FileTime mtime = Files.getLastModifiedTime(blueprint);
        SourceScanner scanner = new SourceScanner(new NioStoreFileOps());
        SourceScanner.ScanOutcome outcome = scanner.scan(root);
        assertEquals(1, outcome.files().size());
        FileSnapshot snapshot = outcome.files().get(0);
        assertEquals("legacy/floor1.nbt", snapshot.relativePath());
        assertEquals(binary.length, snapshot.bytes());
        assertEquals(ImportCodec.sha256(binary), snapshot.sha256());
        assertEquals((byte) 0x1f, scanner.read(root, snapshot.relativePath())[0]);
        assertEquals((byte) 0x8b, scanner.read(root, snapshot.relativePath())[1]);
        assertArrayEquals(binary, Files.readAllBytes(blueprint));
        assertEquals(mtime, Files.getLastModifiedTime(blueprint));
        assertEquals(0L, snapshot.mtimeMillis());
        assertFalse(new String(binary, java.nio.charset.StandardCharsets.ISO_8859_1).contains("Hello from P143"));
    }
}
