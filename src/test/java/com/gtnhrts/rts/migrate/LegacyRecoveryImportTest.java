package com.gtnhrts.rts.migrate;
import static org.junit.jupiter.api.Assertions.*;
import com.gtnhrts.rts.api.migrate.ImportMode;
import com.gtnhrts.rts.core.migrate.legacy.LegacyRecoveryCodec;
import java.nio.file.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
final class LegacyRecoveryImportTest {
    @Test void inFlightRecoveryIsOnlyNeutralReferenceNeverRunningOrReplayed(@TempDir Path dir) throws Exception {
        Path old = LegacyImportTestSupport.file(dir, "recovery.properties", "task=old-task\nstate=RUNNING\ninFlight=click-abc\naction=PLACE");
        byte[] before = Files.readAllBytes(old);
        LegacyImportTestSupport.Ctx ctx = LegacyImportTestSupport.ctx(dir);
        LegacyRecoveryCodec importer = new LegacyRecoveryCodec();
        var s = importer.apply(ctx, LegacyImportTestSupport.decision(ImportMode.APPLY));
        assertEquals(1, s.records()); assertEquals(1, s.accepted());
        String text = ctx.puts.values().toString();
        assertTrue(text.contains("legacy-recovery-reference-v1"));
        assertTrue(text.contains("mode=REFERENCE_ONLY|resume=false|replay=false"));
        assertFalse(text.contains("RUNNING")); assertFalse(text.contains("click-abc"));
        assertArrayEquals(before, Files.readAllBytes(old));
    }
}
