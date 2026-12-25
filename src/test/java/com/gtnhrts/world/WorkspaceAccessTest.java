package com.gtnhrts.world;

import com.gtnhrts.production.lines.ProductionLine;
import com.gtnhrts.production.lines.ProductionLineStore;
import com.gtnhrts.world.MultiblockBinding.Kind;
import com.gtnhrts.world.MultiblockBinding.Port;
import com.gtnhrts.world.StorageAccessConfig.TransferMode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class WorkspaceAccessTest {
    private final BlockPos3 a = new BlockPos3(1, 64, 2);
    private final BlockPos3 b = new BlockPos3(2, 64, 2);

    @Test void batchAllowCountsDoubleChestOnceAndKeepsTransferLimitsAndVetoes(@TempDir Path dir) {
        var file = dir.resolve("batch.properties").toFile();
        var rules = StorageAccessConfig.createIsolatedForTest(file);
        rules.setFilterMode(StorageAccessConfig.StorageFilterMode.WHITELIST);
        rules.rememberChestPartner(a, b);
        rules.setTransferMode(a, TransferMode.FETCH_ONLY);
        rules.addBlacklistBlock(a.up());
        int rev = rules.getRevision();
        assertEquals(1, rules.allowUnlisted(List.of(WorldStation.storage(a, "左"), WorldStation.storage(b, "右"),
                WorldStation.storage(a.up(), "已禁止"), WorldStation.waterSource(a.up(2))), a));
        assertEquals(rev + 1, rules.getRevision());
        var saved = StorageAccessConfig.createIsolatedForTest(file);
        assertTrue(saved.isStorageReadable(a, a));
        assertTrue(saved.isStorageReadable(b, a));
        assertFalse(saved.isStorageWritable(a, a));
        assertTrue(saved.isManuallyBlocked(a.up()));
        assertFalse(saved.isInStorageWhitelist(a.up()));
    }

    @Test void removalSurvivesReloadAndDoesNotGrantLegacyWritePermission(@TempDir Path dir) {
        var file = dir.resolve("old.properties");
        String old = "mode=WHITELIST\nwhitelistBlocks=1,64,2\nnoDeposit=1,64,2\n";
        assertDoesNotThrow(() -> Files.writeString(file, old));
        var cfg = StorageAccessConfig.createIsolatedForTest(file.toFile());
        assertTrue(cfg.isStorageReadable(a, a));
        assertFalse(cfg.isStorageReadable(b, b));
        cfg.rememberChestPartner(a,b);
        cfg.setRemoved(List.of(a), true, true);
        cfg = StorageAccessConfig.createIsolatedForTest(file.toFile());
        assertTrue(cfg.removed(b, true));
        assertFalse(cfg.isStorageReadable(a, a));
        assertTrue(cfg.isStationPermitted(a, a));
        cfg.rememberChestPartner(a, b);
        cfg.setRemoved(List.of(b), true, false);
        assertTrue(cfg.isStorageReadable(a, a));
        assertFalse(cfg.isStorageWritable(a, a));
        assertEquals(TransferMode.FETCH_ONLY, cfg.transferMode(a));
        assertFalse(cfg.isStorageReadable(b, b));
        assertEquals(old, assertDoesNotThrow(() -> Files.readString(dir.resolve("old.properties.pre-workspace.bak"))));
    }

    @Test void restoringMergedChestDoesNotClearEarlierRestrictionOnOtherHalf(@TempDir Path dir) throws Exception {
        var file = dir.resolve("settings");
        Files.writeString(file, "blacklistBlocks=2,64,2\n");
        var cfg = StorageAccessConfig.createIsolatedForTest(file.toFile());
        cfg.setRemoved(List.of(a), true, true);
        cfg.rememberChestPartner(a, b);
        assertTrue(cfg.removed(b, true));
        cfg.setRemoved(List.of(b), true, false);
        assertFalse(cfg.removed(a, true));
        assertTrue(cfg.isInStorageBlacklist(b));
        assertFalse(cfg.isStorageReadable(a, a));
        cfg.setRemoved(List.of(a), true, false);
        assertTrue(cfg.isStorageReadable(b, b));
    }

    @Test void emptyMachineDraftCanCorrectPortsWithoutPublishingExtraLine(@TempDir Path dir) {
        var cfg = StorageAccessConfig.createIsolatedForTest(dir.resolve("settings").toFile());
        var draft = new com.gtnhrts.production.lines.FacilityDraft("ports", "ports", a, null);
        var binding = new MultiblockBinding(5, Map.of(b, new Port(Kind.FLUID_IN, 42)), Set.of(Kind.FLUID_IN));
        assertFalse(draft.validate(List.of(), p -> null, p -> true).ok);
        draft.correct(a, null, binding);
        assertTrue(draft.validate(List.of(), p -> null, p -> true).ok);
        assertTrue(draft.build().automaticMachine());
        assertNull(cfg.binding(a));
        assertTrue(cfg.applyCheckedBindings(draft.corrections));
        assertEquals(binding, cfg.binding(a));
        var edits = Map.of(a, new MultiblockBinding.Change(binding, null),
                b.up(), new MultiblockBinding.Change(binding, null));
        assertFalse(cfg.applyCheckedBindings(edits));
        assertEquals(binding, cfg.binding(a));
        assertTrue(cfg.applyCheckedBindings(Map.of(a, new MultiblockBinding.Change(binding, null))));
        assertNull(cfg.binding(a));
        draft.correct(a, binding, null);
        assertTrue(draft.corrections.isEmpty());
    }

    @Test void linePortsHonorOldDirectionOnEitherHalfOfDoubleChest(@TempDir Path dir) {
        var rules = StorageAccessConfig.createIsolatedForTest(dir.resolve("ports").toFile());
        rules.setTransferMode(a, TransferMode.FETCH_ONLY);
        rules.rememberChestPartner(a, b);
        assertFalse(rules.isAvailableForPort(b, true));
        assertTrue(rules.isAvailableForPort(b, false));
        rules.setTransferMode(b, TransferMode.DEPOSIT_ONLY);
        assertTrue(rules.isAvailableForPort(a, true));
        assertFalse(rules.isAvailableForPort(a, false));
        rules.setRemoved(List.of(b), true, true);
        assertFalse(rules.isAvailableForPort(a, true));
    }

    @Test void excludedAreaAlsoAppliesToNewDevicesAndCanBeCut(@TempDir Path dir) {
        var cfg = StorageAccessConfig.createIsolatedForTest(dir.resolve("rules").toFile());
        var region = new PassiveBlacklistStore.Region("bedroom", 0, 62, 1, 10, 65, 4);
        cfg.setRemovedArea(region, false, true);
        assertFalse(cfg.isStationPermitted(a, a));
        assertTrue(cfg.isStorageReadable(a, a));
        cfg.setRemoved(List.of(a), false, false);
        assertTrue(cfg.isStationPermitted(a, a));
        assertFalse(cfg.isStationPermitted(b, b));
        cfg.setRemovedArea(region, false, false);
        assertTrue(cfg.isStationPermitted(b, b));
        cfg.setWorkRadius(16);
        assertFalse(cfg.isStationPermitted(a, a.offset(17,0,0)));
        assertFalse(cfg.isStorageReadable(a,a.offset(17,0,0)));
    }

    @Test void pausingKeepsPortsProtectedEvenAfterReload(@TempDir Path dir) {
        var file = dir.resolve("lines").toFile();
        var output = ProductionLine.PortBinding.generic(b, ProductionLine.PortRole.OUTPUT_PORT);
        var line = ProductionLine.singleMachineProxy("test","test",a,List.of(),List.of(output),null).withEnabled(false);
        ProductionLineStore.saveToFile(file, Map.of(line.id, line), Map.of());
        Map<String, ProductionLine> restored = new HashMap<>();
        ProductionLineStore.loadFromFile(file,restored,new HashMap<>());
        var paused = restored.get(line.id);
        assertTrue(paused.blocksPublicMachineAt(a));
        assertTrue(paused.blocksPublicStorageFetchAt(b));
        assertTrue(paused.blocksPublicDepositAt(b));
        assertTrue(paused.conflictsWithBinding(b,null,false));
        assertFalse(paused.withEnabled(true).blocksPublicMachineAt(a));
    }

    @Test void partialOverridePreservesUntouchedSidesAndBatchConflictsAreAtomic(@TempDir Path dir) {
        var cfg = StorageAccessConfig.createIsolatedForTest(dir.resolve("settings").toFile());
        var override = new MultiblockBinding(8, Map.of(a, new Port(Kind.ITEM_OUT, 42)),Set.of(Kind.ITEM_OUT));
        var copy = MultiblockBinding.decode(override.encode());
        assertEquals(override, copy);
        var input = new LinkedHashSet<>(Set.of(b));
        copy.apply(Kind.ITEM_IN, input);
        assertEquals(Set.of(b), input);
        copy.apply(Kind.ITEM_OUT, input);
        assertEquals(Set.of(a), input);
        var other = new MultiblockBinding(9, Map.of(a, new Port(Kind.FLUID_IN, 88)), Set.of(Kind.FLUID_IN));
        assertFalse(cfg.setBindings(Map.of(b, override, b.up(), other)));
        assertTrue(cfg.bindings().isEmpty());
        assertTrue(cfg.setBindings(Map.of(b, override, b.up(), override)));
        assertEquals(1,cfg.otherBindingCount(b,a));
    }
}
