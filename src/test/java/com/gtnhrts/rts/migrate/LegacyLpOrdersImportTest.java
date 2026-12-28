package com.gtnhrts.rts.migrate;
import static org.junit.jupiter.api.Assertions.*;
import com.gtnhrts.rts.api.migrate.ImportMode;
import com.gtnhrts.rts.automation.migrate.LpOrderImporter;
import java.nio.file.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
final class LegacyLpOrdersImportTest {
    @Test void orderIsOnlyReferenceNeedsAttentionAndSecretsAreRedacted(@TempDir Path dir) throws Exception {
        Path old = LegacyImportTestSupport.file(dir, "lp_orders.order", "request=crystal\npassword=supersecret\namount=64");
        byte[] before = Files.readAllBytes(old);
        LegacyImportTestSupport.Ctx ctx = LegacyImportTestSupport.ctx(dir);
        var s = new LpOrderImporter().apply(ctx, LegacyImportTestSupport.decision(ImportMode.APPLY));
        assertEquals(1, s.records()); assertEquals(1, s.accepted());
        assertTrue(s.diagnostics().stream().anyMatch(d -> d.messageKey().contains("lpOrderNeedsAttention")));
        String text = ctx.puts.values().toString();
        assertFalse(text.contains("supersecret"));
        assertArrayEquals(before, Files.readAllBytes(old), "old .order is neither deleted nor changed");
    }
}
