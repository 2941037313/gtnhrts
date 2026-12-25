package com.gtnhrts.rts.automation.machine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.recipe.RecipeKind;
import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.api.world.TriState;
import com.gtnhrts.rts.autocore.machine.MachineCatalog;
import com.gtnhrts.rts.autocore.machine.MachineCatalogEntry;
import com.gtnhrts.rts.autocore.machine.MachineCatalogEntry.CircuitRange;
import com.gtnhrts.rts.autocore.machine.MachineCatalogEntry.MaintenanceMode;
import com.gtnhrts.rts.autocore.machine.MachinePowerKind;
import com.gtnhrts.rts.autocore.machine.MachineReading;
import com.gtnhrts.rts.autocore.machine.MachineSignature;
import com.gtnhrts.rts.automation.world.MachineObservation;
import com.gtnhrts.rts.automation.world.RawBlock;
import com.gtnhrts.rts.automation.world.RawTile;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class MachineClassifierTest {

    private static final BlockPos POS = new BlockPos(1, 64, 2);

    @Test
    void classifiesRegisteredMachineByCatalogSignatureAndProbeReading() {
        MachineCatalog catalog = MachineCatalogTable.catalog();
        MachineCatalogEntry entry = catalog.byId("gt.macerator").orElseThrow();
        MachineCatalogProvider provider = new MachineCatalogProvider(catalog);
        MachineReading reading = readingFor(entry).tier(3).powered(TriState.YES)
                .structure(TriState.YES).active(TriState.YES).build();
        MachineClassifierImpl classifier = new MachineClassifierImpl(provider,
                pos -> ProbeResult.of(pos, null, reading));

        Optional<MachineObservation> result = classifier.classify(rawBlock("gregtech:gt.blockmachines",
                "m170"), rawTile("rts.machine.type.gt.macerator"), 50L);
        assertTrue(result.isPresent());
        MachineObservation observation = result.get();
        assertEquals("gt.macerator", observation.machineId());
        assertEquals(3, observation.tier());
        assertEquals(TriState.YES, observation.formed());
        assertEquals(TriState.NO, observation.maintenanceDue());
        assertEquals(TriState.YES, observation.powered());
    }

    @Test
    void probeMachineIdCanIdentifyRegisteredMachineWithoutSignatureMatch() {
        MachineCatalog catalog = MachineCatalogTable.catalog();
        MachineCatalogEntry entry = catalog.byId("gt.macerator").orElseThrow();
        MachineClassifierImpl classifier = new MachineClassifierImpl(
                new MachineCatalogProvider(catalog),
                pos -> ProbeResult.of(pos, "gt.macerator", readingFor(entry).build()));
        Optional<MachineObservation> result = classifier.classify(
                rawBlock("mod:unknown_block", "m0"), rawTile("mod:unknown_tile"), 1L);
        assertTrue(result.isPresent());
        assertEquals("gt.macerator", result.get().machineId());
    }

    @Test
    void nonElectricBlockMachineClassificationUsesManualPowerAndNoStructureResults() {
        MachineCatalog catalog = MachineCatalogTable.catalog();
        MachineCatalogEntry entry = catalog.byId("crafting.table").orElseThrow();
        MachineReading reading = MachineReading.builder().tier(0).heatK(0).cleanroom(TriState.NO)
                .itemInSlots(9).itemOutSlots(1).fluidInSlots(0).fluidOutSlots(0)
                .fluidCaps(0, 0).active(TriState.NO).build();
        MachineClassifierImpl classifier = new MachineClassifierImpl(
                new MachineCatalogProvider(catalog), pos -> ProbeResult.of(pos, null, reading));
        Optional<MachineObservation> result = classifier.classify(
                rawBlock("minecraft:crafting_table", "m0"), rawTile("tile.crafting"), 2L);
        assertTrue(result.isPresent());
        assertEquals("crafting.table", result.get().machineId());
        assertEquals(0, result.get().tier());
        assertEquals(TriState.YES, result.get().formed());
        assertEquals(TriState.NO, result.get().maintenanceDue());
        assertEquals(TriState.YES, result.get().powered());
    }

    @Test
    void probeFailuresMissingTierUnknownIdsAndNullsReturnEmpty() {
        MachineCatalog catalog = MachineCatalogTable.catalog();
        MachineCatalogProvider provider = new MachineCatalogProvider(catalog);
        RawBlock block = rawBlock("mod:unknown", "m0");
        RawTile tile = rawTile("mod:unknown_tile");
        assertTrue(new MachineClassifierImpl(provider, pos -> ProbeResult.failed(pos, "no_tile"))
                .classify(block, tile, 1L).isEmpty());
        assertTrue(new MachineClassifierImpl(provider, pos -> ProbeResult.of(pos, null,
                MachineReading.unknown())).classify(block, tile, 1L).isEmpty());
        assertTrue(new MachineClassifierImpl(provider, pos -> ProbeResult.of(pos,
                "gt.not_registered", MachineReading.builder().tier(1).build()))
                .classify(block, tile, 1L).isEmpty());
        MachineCatalogEntry entry = catalog.byId("gt.macerator").orElseThrow();
        assertTrue(new MachineClassifierImpl(provider, pos -> ProbeResult.of(pos, "gt.macerator",
                readingFor(entry).tier(null).build())).classify(block, tile, 1L).isEmpty());
        assertTrue(new MachineClassifierImpl(provider, pos -> null).classify(block, tile, 1L).isEmpty());
        assertTrue(new MachineClassifierImpl(provider, pos -> {
            throw new IllegalStateException("probe failure");
        }).classify(block, tile, 1L).isEmpty());
        assertTrue(new MachineClassifierImpl(provider, pos -> ProbeResult.of(pos, "gt.macerator",
                readingFor(entry).build())).classify(null, tile, 1L).isEmpty());
        assertTrue(new MachineClassifierImpl(provider, pos -> ProbeResult.of(pos, "gt.macerator",
                readingFor(entry).build())).classify(block, null, 1L).isEmpty());
    }

    @Test
    void overlappingSignaturesNeedAProbeHintAndNeverGuess() {
        MachineCatalogEntry first = simpleEntry("m1", "g1",
                new MachineSignature("block.common", null, null), 1);
        MachineCatalogEntry second = simpleEntry("m2", "g2",
                new MachineSignature(null, null, "type.common"), 2);
        MachineCatalog catalog = new MachineCatalog("test", 1L, List.of(first, second));
        MachineCatalogProvider provider = new MachineCatalogProvider(catalog);
        RawBlock block = rawBlock("block.common", "m0");
        RawTile tile = rawTile("type.common");
        AtomicInteger calls = new AtomicInteger();
        MachineReading reading = MachineReading.builder().tier(2).heatK(0).cleanroom(TriState.NO)
                .itemInSlots(1).itemOutSlots(1).fluidSlots(0, 0).fluidCaps(0, 0)
                .powered(TriState.UNKNOWN).structure(TriState.YES).maintenance(TriState.NO)
                .active(TriState.NO).build();
        MachineClassifierImpl noHint = new MachineClassifierImpl(provider, pos -> {
            calls.incrementAndGet();
            return ProbeResult.of(pos, null, reading);
        });
        assertTrue(noHint.classify(block, tile, 1L).isEmpty());
        assertEquals(1, calls.get());
        MachineClassifierImpl withHint = new MachineClassifierImpl(provider,
                pos -> ProbeResult.of(pos, "m1", reading));
        assertEquals("m1", withHint.classify(block, tile, 1L).orElseThrow().machineId());
    }

    private static MachineReading.Builder readingFor(MachineCatalogEntry entry) {
        Set<Integer> circuits = null;
        if (entry.spec().circuitCapable()) {
            java.util.TreeSet<Integer> values = new java.util.TreeSet<>();
            values.add(entry.circuitRange().minConfig());
            values.add(entry.circuitRange().maxConfig());
            values.add(25);
            circuits = values;
        }
        return MachineReading.builder().tier(Math.min(3, entry.spec().maxTier()))
                .heatK(entry.spec().maxHeatK() > 0 ? 2_700 : 0)
                .cleanroom(TriState.NO).circuits(circuits)
                .itemInSlots(entry.spec().itemInSlots()).itemOutSlots(entry.spec().itemOutSlots())
                .fluidInSlots(entry.spec().fluidInSlots())
                .fluidOutSlots(entry.spec().fluidOutSlots())
                .fluidCaps(entry.spec().fluidInCapMb(), entry.spec().fluidOutCapMb())
                .powered(entry.powerKind() == MachinePowerKind.ELECTRIC
                        ? TriState.YES : TriState.UNKNOWN)
                .structure(TriState.YES).maintenance(TriState.NO).active(TriState.YES);
    }

    private static MachineCatalogEntry simpleEntry(String id, String group,
            MachineSignature signature, int maxTier) {
        return new MachineCatalogEntry(
                new com.gtnhrts.rts.api.machine.MachineSpec(id, group, Set.of(RecipeKind.MACHINE),
                        maxTier, 0, false, false, 1, 1, 0, 0, 0, 0),
                MachinePowerKind.NONE, Set.of(), Set.of(signature), false,
                MaintenanceMode.NONE, null);
    }

    private static RawBlock rawBlock(String blockId, String stateKey) {
        return new RawBlock(blockId, stateKey, false, false, false, false, false, false, Set.of());
    }

    private static RawTile rawTile(String typeId) {
        return new RawTile(POS, "block", typeId, false);
    }
}
