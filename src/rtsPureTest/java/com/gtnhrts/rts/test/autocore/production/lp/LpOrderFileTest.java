package com.gtnhrts.rts.test.autocore.production.lp;

import static org.junit.jupiter.api.Assertions.*;
import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.autocore.production.lp.LpOrderFile;
import org.junit.jupiter.api.Test;

final class LpOrderFileTest {
    private LpOrderFile file() {
        return new LpOrderFile("lp_a", "world-1", "player-uuid", "i:12:minecraft:stone:0:0:", 7, new GridPos(-3, 64, 100), 1234L);
    }
    @Test void canonicalModelRoundTripsThroughEncoding() {
        LpOrderFile file = file(), decoded = LpOrderFile.parse(file.encode());
        assertEquals(file, decoded); assertTrue(decoded.matches(LpOrderStateTest.draft(7)) == false, "different order id or tick must not match");
    }
    @Test void malformedOrUnknownVersionIsRejectedWithoutGuessing() {
        String good = file().encode();
        assertThrows(IllegalArgumentException.class, () -> LpOrderFile.parse(null));
        assertThrows(IllegalArgumentException.class, () -> LpOrderFile.parse(good.replace("v1|", "v2|")));
        assertThrows(IllegalArgumentException.class, () -> LpOrderFile.parse(good + "|extra"));
        assertThrows(IllegalArgumentException.class, () -> LpOrderFile.parse("v1|%%%|x|x|x|1|1,2,3|4"));
        assertThrows(IllegalArgumentException.class, () -> new LpOrderFile("", "world", "player", "item", 1, new GridPos(0, 0, 0), 0));
        assertThrows(IllegalArgumentException.class, () -> new LpOrderFile("a", "world", "player", "item", -1, new GridPos(0, 0, 0), 0));
        assertThrows(IllegalArgumentException.class, () -> new LpOrderFile("a", "wo\nrld", "player", "item", 1, new GridPos(0, 0, 0), 0));
    }
    @Test void fileMatchesAllIdentityFieldsRemainingAndCreationTick() {
        LpOrderFile base = file();
        assertTrue(base.matches(new com.gtnhrts.rts.api.plan.LpOrder("lp_a", "world-1", "player-uuid", base.itemKey(), 7, new GridPos(-3, 64, 100), com.gtnhrts.rts.api.plan.LpOrderState.AWAITING, 1234L, 1L, "x.order")));
        assertFalse(base.matches(new com.gtnhrts.rts.api.plan.LpOrder("lp_b", "world-1", "player-uuid", base.itemKey(), 7, new GridPos(-3, 64, 100), com.gtnhrts.rts.api.plan.LpOrderState.AWAITING, 1234L, 1L, "x.order")));
        assertFalse(base.matches(new com.gtnhrts.rts.api.plan.LpOrder("lp_a", "world-1", "player-uuid", base.itemKey(), 8, new GridPos(-3, 64, 100), com.gtnhrts.rts.api.plan.LpOrderState.AWAITING, 1234L, 1L, "x.order")));
    }
    @Test void fileModelIsNeutralRtsFormatNotLegacyLpSyntaxClaim() {
        assertTrue(file().encode().startsWith("v1|")); assertEquals(8, file().encode().split("\\|", -1).length);
        for (var method : LpOrderFile.class.getDeclaredMethods()) assertFalse(method.getName().matches("delete|remove|cancel|resend|replay|write"));
    }
}
