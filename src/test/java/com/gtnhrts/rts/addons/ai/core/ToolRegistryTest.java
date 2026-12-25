package com.gtnhrts.rts.addons.ai.core;

import static org.junit.jupiter.api.Assertions.*;
import com.gtnhrts.rts.api.ext.ai.*;
import java.util.Map;
import org.junit.jupiter.api.Test;
final class ToolRegistryTest {
    @Test void realP025AuthorizationOwnerNamespaceAndConflicts() {
        ToolRegistry r = AiTestFixtures.registry();
        assertEquals(4, r.all().size());
        assertFalse(r.register(AiToolSpec.of("ai.read", "ai", ToolRisk.READ_ONLY, Map.of())));
        assertFalse(r.register(AiToolSpec.of("exploration.read", "exploration", ToolRisk.READ_ONLY, Map.of())));
        assertFalse(r.register(AiToolSpec.of("ai.read", "exploration", ToolRisk.READ_ONLY, Map.of())));
        assertFalse(r.register(AiToolSpec.of("other.read", "other", ToolRisk.READ_ONLY, Map.of())));
        assertEquals(4, r.all().size());
        assertTrue(r.denialCodes().contains("RTS-PERM-001"));
        assertTrue(r.denialCodes().contains("RTS-PERM-002"));
        assertFalse(new ToolRegistry().register(AiToolSpec.of("ai.read", "ai", ToolRisk.READ_ONLY, Map.of())));
        assertThrows(IllegalArgumentException.class, () -> new AiToolSpec("ai.bad", "ai", ToolRisk.MUTATING, false, Map.of()));
    }
}
