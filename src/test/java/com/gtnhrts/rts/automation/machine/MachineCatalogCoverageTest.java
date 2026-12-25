package com.gtnhrts.rts.automation.machine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.plan.PlanDiagnostic;
import com.gtnhrts.rts.api.plan.PlanSeverity;
import com.gtnhrts.rts.autocore.machine.MachineCatalog;
import com.gtnhrts.rts.autocore.machine.MachineCatalogCoverage;
import com.gtnhrts.rts.autocore.machine.MachineCatalogEntry;
import com.gtnhrts.rts.autocore.machine.MachineDiagnostics;
import com.gtnhrts.rts.autocore.machine.MachinePowerKind;
import com.gtnhrts.rts.autocore.machine.MachineTierTable;
import com.gtnhrts.rts.automation.recipe.gt.GtMachineGroupTable;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class MachineCatalogCoverageTest {

    @Test
    void frozenCatalogCoversAllPublishedRecipeMachineGroups() {
        MachineCatalog catalog = MachineCatalogTable.catalog();
        MachineCatalogCoverage coverage = MachineCatalogCoverage.compare(
                MachineCatalogTable.expectedGroups(), catalog);
        assertTrue(coverage.complete());
        assertTrue(coverage.missing().isEmpty());
        assertTrue(coverage.actual().containsAll(coverage.expected()));
        assertEquals(38, MachineCatalogTable.expectedGroups().size());
        assertTrue(coverage.diagnostics().isEmpty());
        assertEquals(MachineCatalogTable.CATALOG_ID, catalog.catalogId());
        assertEquals(MachineCatalogTable.CATALOG_REVISION, catalog.revision());
        assertTrue(catalog.entries().size() >= 38);
    }

    @Test
    void p051P052AndP053GroupsAreAllRegisteredWithSpecs() {
        MachineCatalog catalog = MachineCatalogTable.catalog();
        for (String group : List.of("crafting.table", "vanilla.furnace", "ic2.macerator",
                "ic2.compressor", "ic2.extractor", "ic2.ore_washer", "ic2.centrifuge",
                "ic2.metal_former", "ic2.block_cutter", "tinkers.smeltery",
                "railcraft.coke_oven", "gt.cokeoven", "gt.industrialcokeoven",
                "nasa.workbench", "gt.industrialchisel", "cauldron", "gt.cauldron",
                "water.source")) {
            assertFalse(catalog.byGroup(group).isEmpty(), group);
            for (MachineCatalogEntry entry : catalog.byGroup(group)) {
                assertEquals(group, entry.spec().machineGroup(), group);
                assertNotNull(entry);
            }
        }
        assertTrue(MachineCatalogTable.expectedGroups().contains("cauldron"));
        assertFalse(MachineCatalogTable.expectedGroups().contains("gt.cauldron"));
        for (GtMachineGroupTable.Entry group : GtMachineGroupTable.all()) {
            List<MachineCatalogEntry> rows = catalog.byGroup(group.machineGroup());
            assertEquals(1, rows.size(), group.machineGroup());
            assertEquals(group.machineIds(), List.of(rows.get(0).spec().machineId()));
            assertEquals(group.kind(), rows.get(0).spec().recipeKinds().iterator().next());
            assertTrue(MachineTierTable.isValid(rows.get(0).spec().maxTier()));
            assertTrue(rows.get(0).spec().circuitCapable());
            assertNotNull(rows.get(0).circuitRange());
        }
    }

    @Test
    void catalogPublishesRepresentativeCapabilitiesWithoutGuessingPorts() {
        MachineCatalog catalog = MachineCatalogTable.catalog();
        MachineCatalogEntry macerator = catalog.byId("gt.macerator").orElseThrow();
        assertEquals(MachinePowerKind.ELECTRIC, macerator.powerKind());
        assertFalse(macerator.requiresStructure());
        assertEquals(MachineCatalogEntry.MaintenanceMode.NONE, macerator.maintenanceMode());
        assertEquals(1, macerator.circuitRange().minConfig());
        assertEquals(24, macerator.circuitRange().maxConfig());

        MachineCatalogEntry furnace = catalog.byId("gt.blastfurnace").orElseThrow();
        assertTrue(furnace.requiresStructure());
        assertEquals(MachineCatalogEntry.MaintenanceMode.REQUIRED, furnace.maintenanceMode());
        assertTrue(furnace.spec().maxHeatK() > 0);

        MachineCatalogEntry cokeOven = catalog.byId("gt.cokeoven").orElseThrow();
        assertEquals(MachinePowerKind.NONE, cokeOven.powerKind());
        assertTrue(cokeOven.requiresStructure());
        assertFalse(cokeOven.spec().circuitCapable());

        MachineCatalogEntry crafting = catalog.byId("crafting.table").orElseThrow();
        assertEquals(MachinePowerKind.NONE, crafting.powerKind());
        assertTrue(MachineCatalogTable.isBlockStation(crafting));
        assertFalse(MachineCatalogTable.isKnownMachineBlock("minecraft:crafting_table"));
        assertTrue(MachineCatalogTable.isKnownMachineBlock("gregtech:gt.blockmachines"));
    }

    @Test
    void removingAGroupProducesAnExplicitCoverageError() {
        MachineCatalog complete = MachineCatalogTable.catalog();
        List<MachineCatalogEntry> filtered = new ArrayList<>();
        for (MachineCatalogEntry entry : complete.entries()) {
            if (!entry.machineId().equals("water.source")) {
                filtered.add(entry);
            }
        }
        MachineCatalog partial = new MachineCatalog("partial", 1L, filtered);
        MachineCatalogCoverage coverage = MachineCatalogCoverage.compare(
                MachineCatalogTable.expectedGroups(), partial);
        assertFalse(coverage.complete());
        assertEquals(Set.of("water.source"), coverage.missing());
        assertEquals(1, coverage.diagnostics().size());
        PlanDiagnostic diagnostic = coverage.diagnostics().get(0);
        assertEquals(MachineDiagnostics.UNAVAILABLE, diagnostic.code());
        assertEquals(PlanSeverity.ERROR, diagnostic.severity());
        assertEquals("rts.automation.machine.diag.uncovered_machine_group",
                diagnostic.messageKey());
        assertTrue(diagnostic.nodeKey().contains("water.source"));
    }

    @Test
    void providerReusesCatalogForTheSameRevision() {
        MachineCatalogProvider provider = new MachineCatalogProvider(7L);
        MachineCatalog first = provider.current();
        MachineCatalog second = provider.current();
        assertSame(first, second);
        assertEquals(7L, first.revision());
        assertEquals(7L, provider.catalogRevision());
        assertTrue(provider.coverage().complete());
        assertEquals(1L, new MachineCatalogProvider().current().revision());
    }
}
