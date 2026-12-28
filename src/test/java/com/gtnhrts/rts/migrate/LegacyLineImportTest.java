package com.gtnhrts.rts.migrate;
import static org.junit.jupiter.api.Assertions.*;
import com.gtnhrts.rts.api.migrate.*;
import com.gtnhrts.rts.automation.migrate.*;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
final class LegacyLineImportTest {
    @Test void lineNeedsReverifyAndStorageOreSimStayNonAuthoritative(@TempDir Path dir) throws Exception {
        LegacyImportTestSupport.file(dir, "line_external.json", "[{\"id\":\"line-a\",\"pos\":\"0:1,64,2\",\"mode\":\"INPUT\"}]");
        LegacyImportTestSupport.file(dir, "storage_cache.json", "[{\"label\":\"box-a\",\"position\":\"0:1,64,2\",\"count\":9999}]");
        LegacyImportTestSupport.file(dir, "oresim.json", "[{\"grade\":\"MEASURED\",\"observedAt\":\"12\",\"summary\":\"vein\",\"count\":55}]");
        LegacyImportTestSupport.Ctx ctx = LegacyImportTestSupport.ctx(dir);
        ImportSummary line = new LineImporter().apply(ctx, LegacyImportTestSupport.decision(ImportMode.APPLY));
        ImportSummary cache = new StorageCacheImporter().apply(ctx, LegacyImportTestSupport.decision(ImportMode.APPLY));
        ImportSummary ore = new OreSimImporter().apply(ctx, LegacyImportTestSupport.decision(ImportMode.APPLY));
        assertEquals("NEEDS_REVERIFY", line.diagnostics().get(0).messageKey().contains("lineNeedsReverify") ? "NEEDS_REVERIFY" : "bad");
        assertEquals(1, cache.records()); assertEquals(1, cache.accepted());
        assertTrue(cache.diagnostics().stream().anyMatch(d -> d.messageKey().contains("storageCacheStale")));
        assertEquals(1, ore.records()); assertEquals(1, ore.accepted());
        String rendered = ctx.puts.values().toString();
        assertTrue(rendered.contains("state=STALE|stockAuthority=false"));
        assertTrue(rendered.contains("grade=MEASURED_HISTORY"));
        assertTrue(rendered.contains("authoritative=false|provenBlock=false"));
        assertFalse(rendered.contains("9999")); assertFalse(rendered.contains("55"));
        assertEquals(3, ctx.writes);
    }
}
