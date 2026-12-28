package com.gtnhrts.rts.migrate;
import static org.junit.jupiter.api.Assertions.*;
import com.gtnhrts.rts.api.migrate.*;
import com.gtnhrts.rts.automation.migrate.FavoriteImporter;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
final class LegacyFavoriteImportTest {
    @Test void sameNameDifferentContentGetsSuffixAndMultiCandidateStaysDisabled(@TempDir Path dir) throws Exception {
        LegacyImportTestSupport.file(dir, "favorites.json", "[{\"name\":\"steel\",\"target\":\"recipe:a\"},{\"name\":\"steel\",\"target\":\"recipe:b\"}]");
        LegacyImportTestSupport.file(dir, "pins.json", "[{\"name\":\"pin\",\"target\":\"recipe:c\",\"candidates\":\"recipe:c,recipe:d\"}]");
        LegacyImportTestSupport.Ctx ctx = LegacyImportTestSupport.ctx(dir);
        ImportSummary s = new FavoriteImporter().apply(ctx, LegacyImportTestSupport.decision(ImportMode.APPLY));
        assertEquals(3, s.records()); assertEquals(2, s.accepted()); assertEquals(1, s.skipped());
        assertTrue(ctx.puts.values().toString().contains("name=steel-2"));
        assertTrue(ctx.puts.values().toString().contains("enabled=false"));
        assertTrue(s.diagnostics().stream().anyMatch(d -> d.messageKey().contains("favoriteNeedsRepair")));
    }
}
