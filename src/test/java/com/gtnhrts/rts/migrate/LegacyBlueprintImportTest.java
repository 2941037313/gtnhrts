package com.gtnhrts.rts.migrate;
import static org.junit.jupiter.api.Assertions.*;
import com.gtnhrts.rts.api.migrate.ImportMode;
import com.gtnhrts.rts.architect.migrate.BlueprintLibraryImporter;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
final class LegacyBlueprintImportTest {
    @Test void knownArchiveIsReferenceOnlyAndCorruptFileIsNeverOverwritten(@TempDir Path dir) throws Exception {
        Path good = LegacyImportTestSupport.file(dir, "blueprints/good.json", "{\"name\":\"old\"}");
        Path bad = LegacyImportTestSupport.file(dir, "blueprints/bad.nbt", "not-gzip");
        byte[] badBefore = java.nio.file.Files.readAllBytes(bad);
        LegacyImportTestSupport.Ctx ctx = LegacyImportTestSupport.ctx(dir);
        var s = new BlueprintLibraryImporter().apply(ctx, LegacyImportTestSupport.decision(ImportMode.APPLY));
        assertEquals(2, s.records()); assertEquals(1, s.accepted()); assertEquals(1, s.skipped());
        assertEquals(1, ctx.writes);
        assertTrue(ctx.puts.values().toString().contains("readOnlyCopy=false|anchorImported=false|buildOrderCreated=false"));
        assertTrue(s.diagnostics().stream().anyMatch(d -> d.messageKey().contains("blueprintSkipped")));
        assertArrayEquals(badBefore, java.nio.file.Files.readAllBytes(bad));
        assertEquals("{\"name\":\"old\"}", java.nio.file.Files.readString(good));
    }
}
