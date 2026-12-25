package com.gtnhrts.rts.test.autocore.machine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.gtnhrts.rts.api.machine.MachineSpec;
import com.gtnhrts.rts.api.plan.PlanDiagnostic;
import com.gtnhrts.rts.api.plan.PlanSeverity;
import com.gtnhrts.rts.api.recipe.RecipeKind;
import com.gtnhrts.rts.autocore.machine.MachineCatalog;
import com.gtnhrts.rts.autocore.machine.MachineCatalogBuilder;
import com.gtnhrts.rts.autocore.machine.MachineCatalogCoverage;
import com.gtnhrts.rts.autocore.machine.MachineCatalogEntry;
import com.gtnhrts.rts.autocore.machine.MachineCatalogEntry.CircuitRange;
import com.gtnhrts.rts.autocore.machine.MachineCatalogEntry.MaintenanceMode;
import com.gtnhrts.rts.autocore.machine.MachineCatalogLimits;
import com.gtnhrts.rts.autocore.machine.MachineDiagnostics;
import com.gtnhrts.rts.autocore.machine.MachinePowerKind;
import com.gtnhrts.rts.autocore.machine.MachineSignature;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class MachineCatalogModelTest {

    @Test
    void builderSortsAcceptedMachinesByMachineId() {
        MachineCatalogBuilder builder = new MachineCatalogBuilder("test", 3L);
        builder.add(entry("m2", "g2", 2, signature("block.m2")));
        builder.add(entry("m1", "g1", 1, signature("block.m1")));
        MachineCatalog catalog = builder.build();
        assertEquals(List.of("m1", "m2"), catalog.entries().stream()
                .map(MachineCatalogEntry::machineId).toList());
        assertTrue(builder.diagnostics().isEmpty());
        assertEquals(3L, catalog.revision());
        assertEquals(1, catalog.byGroup("g2").size());
    }

    @Test
    void conflictingSignatureWithdrawsBothMachineIds() {
        MachineSignature common = signature("same.block");
        MachineCatalogBuilder builder = new MachineCatalogBuilder("test", 1L);
        builder.add(entry("m1", "g1", 1, common));
        builder.add(entry("m2", "g2", 1, common));
        MachineCatalog catalog = builder.build();
        assertTrue(catalog.entries().isEmpty());
        assertEquals(2, builder.diagnostics().size());
        for (PlanDiagnostic diagnostic : builder.diagnostics()) {
            assertEquals(MachineDiagnostics.UNAVAILABLE, diagnostic.code());
            assertEquals(PlanSeverity.ERROR, diagnostic.severity());
            assertEquals("rts.automation.machine.diag.signature_conflict",
                    diagnostic.messageKey());
        }
    }

    @Test
    void duplicateMachineIdAndLimitsAreDiagnosed() {
        MachineCatalogBuilder duplicate = new MachineCatalogBuilder("test", 1L);
        duplicate.add(entry("m1", "g1", 1, signature("a")));
        duplicate.add(entry("m1", "g1", 2, signature("b")));
        assertTrue(duplicate.build().entries().isEmpty());
        assertEquals("rts.automation.machine.diag.duplicate_machine",
                duplicate.diagnostics().get(0).messageKey());

        MachineCatalogBuilder count = new MachineCatalogBuilder("test", 1L,
                new MachineCatalogLimits(1, 8, 64));
        count.add(entry("m1", "g1", 1, signature("a")));
        count.add(entry("m2", "g2", 1, signature("b")));
        assertEquals(List.of("m1"), count.build().entries().stream()
                .map(MachineCatalogEntry::machineId).toList());
        assertTrue(hasReason(count.diagnostics(), MachineDiagnostics.CATALOG_LIMIT));

        MachineCatalogBuilder groups = new MachineCatalogBuilder("test", 1L,
                new MachineCatalogLimits(8, 1, 64));
        groups.add(entry("m1", "g1", 1, signature("a")));
        groups.add(entry("m2", "g2", 1, signature("b")));
        assertEquals(List.of("m1"), groups.build().entries().stream()
                .map(MachineCatalogEntry::machineId).toList());
        assertTrue(hasReason(groups.diagnostics(), MachineDiagnostics.GROUP_LIMIT));
    }

    @Test
    void invalidTierAndOverlongCatalogIdAreRejected() {
        MachineCatalogBuilder tier = new MachineCatalogBuilder("test", 1L);
        tier.add(entry("m1", "g1", 10, signature("a")));
        assertTrue(tier.build().entries().isEmpty());
        assertEquals("rts.automation.machine.diag.invalid_machine",
                tier.diagnostics().get(0).messageKey());

        MachineCatalogBuilder catalogId = new MachineCatalogBuilder("too-long",
                1L, new MachineCatalogLimits(8, 8, 4));
        catalogId.add(entry("m1", "g1", 1, signature("a")));
        assertTrue(catalogId.build().entries().isEmpty());
        assertEquals("rts.automation.machine.diag.invalid_catalog",
                catalogId.diagnostics().get(0).messageKey());
    }

    @Test
    void coverageReportsMissingGroupsWithErrorDiagnostic() {
        MachineCatalog catalog = new MachineCatalog("test", 1L,
                List.of(entry("m1", "g1", 1, signature("a"))));
        MachineCatalogCoverage coverage = MachineCatalogCoverage.compare(List.of("g1", "g2"), catalog);
        assertFalse(coverage.complete());
        assertEquals(Set.of("g2"), coverage.missing());
        assertEquals(Set.of("g1", "g2"), coverage.expected());
        PlanDiagnostic diagnostic = coverage.diagnostics().get(0);
        assertEquals(PlanSeverity.ERROR, diagnostic.severity());
        assertEquals("rts.automation.machine.diag.uncovered_machine_group",
                diagnostic.messageKey());
        assertTrue(MachineCatalogCoverage.compare(List.of("g1"), catalog).complete());
    }

    @Test
    void entryAndCatalogInvariantsAreCheckedDefensively() {
        MachineSpec noCircuit = spec("m1", "g1", 1, 0);
        assertThrows(IllegalArgumentException.class, () -> new MachineCatalogEntry(noCircuit,
                MachinePowerKind.NONE, Set.of(), Set.of(signature("a")), false,
                MaintenanceMode.NONE, new CircuitRange(1, 24)));
        MachineSpec circuit = new MachineSpec("m2", "g2", Set.of(RecipeKind.MACHINE), 2, 0,
                false, true, 1, 1, 0, 0, 0, 0);
        assertThrows(IllegalArgumentException.class, () -> new MachineCatalogEntry(circuit,
                MachinePowerKind.NONE, Set.of(), Set.of(signature("a")), false,
                MaintenanceMode.NONE, null));
        assertThrows(IllegalArgumentException.class, () -> new MachineCatalogEntry(noCircuit,
                MachinePowerKind.NONE, Set.of(), Set.of(signature("a")), false,
                MaintenanceMode.REQUIRED, null));
        assertThrows(IllegalArgumentException.class, () -> new MachineSignature(null, null, null));
        assertThrows(IllegalArgumentException.class, () -> new MachineSignature("", null, null));
        assertThrows(IllegalArgumentException.class, () -> new MachineCatalog("", 0L, List.of()));
        assertThrows(IllegalArgumentException.class, () -> new MachineCatalog("c", 0L,
                List.of(entry("m1", "g1", 1, signature("a")), entry("m1", "g2", 1, signature("b")))));
    }

    @Test
    void lookupsAreStableAndSignatureMatchingUsesNullAsWildcard() {
        MachineCatalog catalog = new MachineCatalog("test", 1L,
                List.of(entry("m2", "g2", 2, new MachineSignature("block", null, null)),
                        entry("m1", "g1", 1, new MachineSignature("block", "m0", null))));
        assertEquals("m1", catalog.byId("m1").orElseThrow().machineId());
        assertEquals(2, catalog.byGroup("g2").size() + catalog.byGroup("g1").size());
        assertEquals(List.of("m1", "m2"), catalog.matching("block", "m0", "type").stream()
                .map(MachineCatalogEntry::machineId).toList());
        assertEquals(List.of("m2"), catalog.matching("block", "m1", "type").stream()
                .map(MachineCatalogEntry::machineId).toList());
        assertEquals(1, catalog.bySignature(new MachineSignature("block", "m0", null)).size());
        assertEquals(Set.of("g1", "g2"), catalog.groups());
    }

    private static boolean hasReason(List<PlanDiagnostic> diagnostics, String reason) {
        String key = MachineDiagnostics.KEY_PREFIX + reason;
        return diagnostics.stream().anyMatch(d -> d.messageKey().equals(key));
    }

    private static MachineSignature signature(String blockId) {
        return new MachineSignature(blockId, null, null);
    }

    private static MachineSpec spec(String id, String group, int maxTier, int maxHeatK) {
        return new MachineSpec(id, group, Set.of(RecipeKind.MACHINE), maxTier, maxHeatK,
                false, false, 0, 0, 0, 0, 0, 0);
    }

    private static MachineCatalogEntry entry(String id, String group, int maxTier,
            MachineSignature signature) {
        return new MachineCatalogEntry(spec(id, group, maxTier, 0), MachinePowerKind.NONE,
                Set.of(), Set.of(signature), false, MaintenanceMode.NONE, null);
    }
}
