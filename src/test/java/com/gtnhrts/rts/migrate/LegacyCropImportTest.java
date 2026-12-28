package com.gtnhrts.rts.migrate;
import static org.junit.jupiter.api.Assertions.*;
import com.gtnhrts.rts.api.migrate.ImportMode;
import com.gtnhrts.rts.addons.crops.migrate.CropZoneImporter;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
final class LegacyCropImportTest {
    @Test void missingCropsNhPreservesConfigurationWithoutStartingAnything(@TempDir Path dir) throws Exception {
        LegacyImportTestSupport.file(dir, "crops_zones.json", "[{\"fieldId\":\"field-a\",\"origin\":\"0:1,64,1\",\"size\":\"7x7\",\"priority\":\"10\",\"species\":\"test:tomato\",\"missingMod\":true}]");
        LegacyImportTestSupport.Ctx ctx = LegacyImportTestSupport.ctx(dir);
        var s = new CropZoneImporter().apply(ctx, LegacyImportTestSupport.decision(ImportMode.APPLY));
        assertEquals(1, s.records()); assertEquals(1, s.accepted()); assertEquals(0, s.rejected());
        String text = ctx.puts.values().toString();
        assertTrue(text.contains("NEEDS_MOD_CROPSNH")); assertTrue(text.contains("autoStart=false|seedBankIsStock=false"));
        assertTrue(s.diagnostics().stream().anyMatch(d -> d.messageKey().contains("cropModMissingPreserved")));
    }
}
