package com.gtnhrts.production.lines;

import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.PassiveBlacklistStore;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class RemovedLinesTest {
    private final ProductionLineStore store = ProductionLineStore.get();
    private final BlockPos3 machine = new BlockPos3(3, 65, 1);
    private final BlockPos3 chest = new BlockPos3(4, 65, 1);
    private final ProductionLine proxy = ProductionLine.singleMachineProxy("proxy_1", "锻造",
            machine, List.of(), List.of(ProductionLine.PortBinding.generic(chest,
                    ProductionLine.PortRole.OUTPUT_PORT)), null);
    private final ProductionLine paused = ProductionLine.passive("passive_1", "乙烯",
            new PassiveBlacklistStore.Region("供料", 12, 61, 12, 18, 68, 14), List.of(), List.of()).withEnabled(false);

    @BeforeEach void setUp() {
        store.clearAllInMemory();
        store.putLine(proxy);
        store.putLine(paused);
    }

    @AfterEach void clear() {
        store.clearAllInMemory();
    }

    @Test void batchRemovalDoesNotScheduleArchivedLinesAndRestoreKeepsPausedState() {
        var both = List.of(proxy, paused);
        long before = store.getRevision();
        assertTrue(store.setLinesRemoved(both, true, before));
        assertEquals(before + 1, store.getRevision());
        assertEquals(both, store.getRemovedLines());
        assertTrue(store.getAllLines().isEmpty());
        assertTrue(store.forEditing().isEmpty());
        assertNull(store.machineLine(machine));
        assertFalse(store.ownsUsablePort(proxy, chest, null));
        assertEquals("proxy_2", store.nextUniqueId("proxy"));
        store.putLine(proxy.withEnabled(false));
        assertNull(store.getLine(proxy.id));
        assertTrue(store.setLinesRemoved(List.of(paused), false, store.getRevision()));
        assertFalse(store.getLine(paused.id).enabled);
        assertTrue(store.getLinesByMode(ProductionLine.Mode.PASSIVE).isEmpty());
        assertTrue(store.setLinesRemoved(List.of(proxy), false, store.getRevision()));
        assertSame(proxy, store.machineLine(machine));
        assertTrue(store.ownsUsablePort(proxy, chest, null));
        assertTrue(store.getRemovedLines().isEmpty());
    }

    @Test void staleObjectOrPendingEditCannotCausePartialMove() {
        long old = store.getRevision();
        store.putLine(paused.withEnabled(true));
        assertFalse(store.setLinesRemoved(List.of(proxy), true, old));
        assertFalse(store.setLinesRemoved(List.of(proxy, paused), true, store.getRevision()));
        store.defer(proxy.withEnabled(false));
        assertFalse(store.setLinesRemoved(List.of(proxy), true, store.getRevision()));
        assertSame(proxy, store.getLine(proxy.id));
        assertTrue(store.getRemovedLines().isEmpty());
        assertEquals(2, store.size());
    }

    @Test void oldAndNewSavesKeepActiveAndRemovedSeparate(@TempDir Path dir) throws Exception {
        var file = dir.resolve("lines.properties").toFile();
        var active = new LinkedHashMap<String, ProductionLine>();
        var archive = new LinkedHashMap<String, ProductionLine>();
        var cycles = new LinkedHashMap<String, Double>();
        java.nio.file.Files.writeString(file.toPath(), "lineCount=1\nline.0.id=original\nline.0.mode=PASSIVE\n");
        ProductionLineStore.loadFromFile(file, active, cycles, archive);
        assertEquals("original", active.get("original").name);
        assertTrue(archive.isEmpty());

        assertTrue(ProductionLineStore.saveToFile(file, active, Map.of("proxy_1:recipe", 42.0),
                Map.of(paused.id, paused, proxy.id, proxy)));
        active.clear();
        ProductionLineStore.loadFromFile(file, active, cycles, archive);
        assertEquals(List.of("original"), List.copyOf(active.keySet()));
        assertEquals(2, archive.size());
        assertFalse(archive.get(paused.id).enabled);
        assertEquals("乙烯", archive.get(paused.id).name);
        assertTrue(archive.get(paused.id).region.contains(new BlockPos3(15, 65, 13)));
        assertEquals(machine, archive.get(proxy.id).machinePos);
        assertTrue(archive.get(proxy.id).isOutputPort(chest));
        assertEquals(42.0, cycles.get("proxy_1:recipe"));
    }
}
