package com.gtnhrts.rts.automation.storage.modded;

import static org.junit.jupiter.api.Assertions.*;
import com.gtnhrts.rts.api.interact.WindowIdentity;
import com.gtnhrts.rts.api.world.*;
import java.util.*;
import org.junit.jupiter.api.Test;

final class ModdedWindowGuardTest {
    private static WindowIdentity window(String type) { return new WindowIdentity(new WorldPos(0, new BlockPos(1, 2, 3)), type, 7, 11, 27, "digest"); }
    @Test void everyModdedAndUnknownWindowIsUnclickableWithStableGuardCode() {
        for (String type : List.of("drawer", "gt.tank", "gt.machine", "backpack", "modded.inventory", "modded.fluid", "modded.future", "ae2.terminal", "lp.request_table", "", "vanilla.chest.evil")) {
            var decision = ModdedWindowGuard.classify(window(type));
            assertFalse(decision.clickable(), type); assertEquals("RTS-INT-016", decision.code()); assertNull(decision.messageKey());
        }
        var nullIdentity = ModdedWindowGuard.classify(null); assertFalse(nullIdentity.clickable()); assertEquals("RTS-INT-016", nullIdentity.code()); assertNull(nullIdentity.messageKey());
    }
    @Test void onlyExplicitVanillaWhitelistPassesAndGuardNeverMutatesIdentity() {
        for (String type : List.of("vanilla.chest", "vanilla.trapped_chest", "vanilla.double_chest", "vanilla.hopper", "vanilla.furnace", "vanilla.crafting_table")) {
            WindowIdentity identity = window(type); var decision = ModdedWindowGuard.classify(identity);
            assertTrue(decision.clickable(), type); assertNull(decision.code()); assertNull(decision.messageKey()); assertEquals("digest", identity.layoutDigest()); assertEquals(11, identity.openSeq());
        }
        assertThrows(IllegalArgumentException.class, () -> new ModdedWindowGuard.GuardDecision(false, "RTS-INT-016", "display"));
        assertThrows(IllegalArgumentException.class, () -> new ModdedWindowGuard.GuardDecision(true, "RTS-INT-016", null));
    }
}
