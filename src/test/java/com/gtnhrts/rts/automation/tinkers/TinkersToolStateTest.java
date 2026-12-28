package com.gtnhrts.rts.automation.tinkers;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.resource.ItemKey;
import java.util.List;
import org.junit.jupiter.api.Test;

/** P075 read-only tool model, optional-mod probe and diagnostic redaction. */
final class TinkersToolStateTest {
    @Test
    void toolStateExposesPartsDurabilityModifiersAndSafetyGate() {
        TinkersToolState tool = TinkersTestSupport.tool("pick-1", "pickaxe", "iron", 40);
        assertTrue(tool.safe());
        assertEquals("iron", tool.part("head").materialId());
        assertEquals("wood", tool.part("handle").materialId());
        assertEquals(40, tool.durability());
        assertEquals(100, tool.maxDurability());
        assertEquals(2, tool.freeUpgradeSlots());
        assertEquals(0, tool.modifierLevel("diamond"));

        TinkersToolState upgraded = TinkersTestSupport.withModifier(tool, "diamond", 1);
        assertEquals(1, upgraded.modifierLevel("diamond"));
        assertTrue(upgraded.hasModifier("diamond"));
        assertEquals(1, upgraded.freeUpgradeSlots());

        TinkersToolState broken = TinkersTestSupport.withDurability(tool, 0);
        assertFalse(broken.safe(), "zero durability is never a safe old tool");
        TinkersToolState noParts = new TinkersToolState(tool.toolId(), tool.itemKey(), tool.sourceSlot(),
                tool.toolClass(), List.of(), 40, 100, List.of(), 2, "hotbar", 10L, 1L);
        assertFalse(noParts.safe(), "a tool without observed parts is not guessed intact");
    }

    @Test
    void invalidOrUnconfirmedStateIsRejectedInsteadOfZeroFilled() {
        assertThrows(IllegalArgumentException.class, () -> new TinkersToolState("t", TinkersTestSupport.HEAD,
                TinkersTestSupport.SLOT, "pickaxe", List.of(
                new TinkersToolState.Part("head", "iron", TinkersTestSupport.HEAD, 0)),
                101, 100, List.of(), 0, "hotbar", 0L, 0L));
        assertThrows(IllegalArgumentException.class, () -> new TinkersToolState("t", TinkersTestSupport.HEAD,
                TinkersTestSupport.SLOT, "pickaxe", List.of(), 10, 100, List.of(), -1, "hotbar", 0L, 0L));
        assertThrows(IllegalArgumentException.class, () -> new TinkersToolState.Part("head", "iron",
                TinkersTestSupport.HEAD, -1));
        assertThrows(IllegalArgumentException.class, () -> new TinkersToolState.Modifier("diamond", -1, 0));
        assertThrows(NullPointerException.class, () -> new TinkersToolState("t", null,
                TinkersTestSupport.SLOT, "pickaxe", List.of(), 10, 100, List.of(), 0, "hotbar", 0L, 0L));
    }

    @Test
    void reflectiveProbeIsOptionalAndNeverThrowsOrClaimsVerifiedDefinitions() {
        TinkersReflectiveProbe.ProbeResult result = new TinkersReflectiveProbe(
                new ClassLoader() { }).probe();
        assertEquals(TinkersStatus.ABSENT, result.status());
        assertFalse(result.available());
        assertFalse(result.definitionsVerified(), "presence-only probe must not claim member definitions");
        assertEquals(TinkersDiagnostics.D_ABSENT, result.diagnosticKey());
        assertTrue(TinkersDiagnostics.isStableKey(result.diagnosticKey()));
    }

    @Test
    void diagnosticsRedactUnsafeTextAndKeepStableKeys() {
        String safe = TinkersDiagnostics.safeToken("../../Bad Name\nEMBER");
        assertFalse(safe.contains("\n"));
        assertFalse(safe.contains(".."));
        assertFalse(safe.contains("BAD"));
        assertTrue(safe.length() <= 96);
        assertTrue(TinkersDiagnostics.isStableKey(TinkersDiagnostics.D_RECOVERY_ATTENTION));
        assertFalse(TinkersDiagnostics.isStableKey("RTS-EXEC-029"));
        assertFalse(TinkersDiagnostics.isStableKey("raw nbt {display:...}"));
    }

    @Test
    void stationAvailabilityAndTypeConstantsAreReadOnlyFacts() {
        TinkersStation station = TinkersTestSupport.station(TinkersStationType.TOOL_STATION);
        assertTrue(station.usable());
        TinkersStation hidden = new TinkersStation(station.stationId(), station.type(), station.target(),
                false, true, station.revision());
        assertFalse(hidden.usable(), "hidden stations must never be opened");
        TinkersStation unloaded = new TinkersStation(station.stationId(), station.type(), station.target(),
                true, false, station.revision());
        assertFalse(unloaded.usable(), "unloaded stations must never be opened");
        assertTrue(TinkersStationType.TOOL_STATION.toolStation());
        assertTrue(TinkersStationType.SMELTERY.fluidStation());
        assertFalse(TinkersStationType.PART_BUILDER.toolStation());
    }
}
