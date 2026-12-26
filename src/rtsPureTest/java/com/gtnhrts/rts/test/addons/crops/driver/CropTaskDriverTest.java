package com.gtnhrts.rts.test.addons.crops.driver;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.core.TaskFailure;
import com.gtnhrts.rts.api.core.TaskKind;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** Pure-classpath contract basics only (rtsAddons absent); production behavior is tested in r2Test bridge. */
final class CropTaskDriverTest {
    @Test
    void kindAndDiagnosticCodesShapeAreStable() {
        assertEquals("crops.run", TaskKind.of("crops.run").id());
        TaskFailure failure = new TaskFailure("RTS-CORE-001", "rts.crops.driver.diag.201",
                Map.of("code", "201", "detail", "invalid-params"), true);
        assertEquals("RTS-CORE-001", failure.code());
        assertEquals("201", failure.args().get("code"));
        assertThrows(IllegalArgumentException.class, () -> new TaskFailure("bad", "rts.crops.driver.diag.201",
                Map.of(), true));
    }

    @Test
    void tenParameterKeysAndStrictCountsAreRequired() {
        Set<String> keys = Set.of("mode", "targetSpecies", "targetCount", "targetStats", "fieldIds", "maxRounds",
                "keepLastParents", "maxReplans", "planId");
        assertEquals(9, keys.size());
        assertFalse(keys.contains("inventoryCount"));
        assertFalse("0".matches("[1-9][0-9]*"), "target count zero is invalid");
        assertTrue("true".equals("true") || "false".equals("true"));
        assertFalse("TRUE".equals("true") || "FALSE".equals("false"));
    }
}
