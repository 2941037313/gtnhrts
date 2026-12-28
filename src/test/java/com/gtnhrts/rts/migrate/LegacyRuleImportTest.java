package com.gtnhrts.rts.migrate;
import static org.junit.jupiter.api.Assertions.*;
import com.gtnhrts.rts.api.migrate.ImportMode;
import com.gtnhrts.rts.automation.migrate.RuleImporter;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
final class LegacyRuleImportTest {
    @Test void scopedRuleWritesOnlyLocalManifestAndRejectsUnknownDimension(@TempDir Path dir) throws Exception {
        LegacyImportTestSupport.file(dir, "blacklist.json", "[{\"dimension\":\"0\",\"x\":\"1\",\"y\":\"64\",\"z\":\"2\",\"rule\":\"BLOCK\"},{\"dimension\":\"unknown\",\"x\":\"1\",\"y\":\"2\",\"z\":\"3\",\"rule\":\"BLOCK\"}]");
        LegacyImportTestSupport.Ctx ctx = LegacyImportTestSupport.ctx(dir);
        var s = new RuleImporter().apply(ctx, LegacyImportTestSupport.decision(ImportMode.APPLY));
        assertEquals(2, s.records()); assertEquals(1, s.accepted()); assertEquals(1, s.rejected()); assertEquals(2, ctx.writes);
        assertTrue(ctx.puts.values().stream().anyMatch(v -> v instanceof com.gtnhrts.rts.autocore.policy.PolicyRules),
                "real P047 PolicyRules record persisted in the archive namespace");
        assertTrue(ctx.puts.values().toString().contains("list=BLACKLIST"));
        assertTrue(ctx.puts.values().toString().contains("server=local-only"));
        assertTrue(ctx.puts.values().toString().contains("scope=solo:s_test"));
    }
}
