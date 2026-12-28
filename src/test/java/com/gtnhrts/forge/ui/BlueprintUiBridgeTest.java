package com.gtnhrts.forge.ui;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.blueprint.BlueprintCell;
import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.build.BlockIdentity;
import com.gtnhrts.rts.api.core.*;
import com.gtnhrts.rts.api.module.ModuleId;
import com.gtnhrts.rts.archcore.blueprint.model.BlueprintBuilder;
import com.gtnhrts.rts.archcore.projection.ProjectionDeriver;
import com.gtnhrts.rts.archcore.projection.ProjectionReason;
import com.gtnhrts.rts.archcore.projection.ProjectionWorld;
import com.gtnhrts.rts.archcore.structure.StructureTemplateRegistry;
import com.gtnhrts.rts.architect.blueprint.library.BlueprintLibraryService;
import com.gtnhrts.rts.architect.blueprint.library.BlueprintLibraryStore;
import com.gtnhrts.rts.architect.projection.ProjectionPreview;
import com.gtnhrts.rts.architect.projection.ProjectionRenderService;
import com.gtnhrts.rts.core.command.CommandRegistry;
import com.gtnhrts.rts.core.command.CommandRegistryImpl;
import com.gtnhrts.rts.core.module.registry.ServiceRegistryImpl;
import com.gtnhrts.rts.core.scope.DataRoot;
import com.gtnhrts.rts.core.store.*;
import java.nio.file.Path;
import java.time.Clock;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class BlueprintUiBridgeTest {
    private final ModuleId owner = new ModuleId("architect");
    private final ServiceRegistryImpl services = new ServiceRegistryImpl(event -> {});
    private final CommandRegistry registry = new CommandRegistryImpl(event -> {});
    private final ProjectionPreview preview = new ProjectionPreview(new ProjectionDeriver(), Optional.empty());
    private final GridPos pivot = new GridPos(8, 70, -3);
    private boolean loaded = true;
    private final ProjectionWorld world = new ProjectionWorld() {
        @Override public int dimension() { return -1; }
        @Override public long worldRevision() { return 9; }
        @Override public boolean chunkLoaded(GridPos pos) { return loaded; }
        @Override public BlockIdentity blockAt(GridPos pos) { return new BlockIdentity("minecraft:air", 0, null); }
        @Override public boolean isReplaceable(GridPos pos) { return false; }
        @Override public boolean configObservable(GridPos pos) { return false; }
        @Override public Map<String, String> configAt(GridPos pos) { return Map.of(); }
    };
    private BlueprintUiBridge.Target target = new BlueprintUiBridge.Target(pivot, world);
    private final BlueprintUiBridge bridge;

    BlueprintUiBridgeTest() {
        services.register(CommandRegistry.class, registry, new ModuleId("core"));
        services.register(ProjectionPreview.class, preview, owner);
        services.register(ProjectionRenderService.class, new ProjectionRenderService(), owner);
        services.register(StructureTemplateRegistry.class, StructureTemplateRegistry.builtin(), owner);
        bridge = new BlueprintUiBridge(services, () -> target);
    }

    private CommandResult invoke(Map<String, String> args) {
        var id = CommandId.of(UUID.randomUUID());
        var command = new RtsCommand(id, "build.project", args, CommandOrigin.PLAYER_UI, "ui");
        var context = new CommandContext(id, command.origin(), command.actor(), 12L, Map.of());
        return registry.find(command.name()).orElseThrow().handler().handle(context, command);
    }

    private static Map<String, String> start(String id) {
        return Map.of("action", "start", "blueprintId", id, "anchorRef", "crosshair");
    }

    @Test void templatesUseControllerAnchorAndNeverBecomeWorkOrders() {
        bridge.refresh();
        assertTrue(bridge.previewEnabled());
        assertEquals(Set.of("build.project"), registry.names());
        assertEquals(5, bridge.read().blueprints().size());
        String id = "template:gt.ebf";
        assertTrue(invoke(start(id)).accepted());
        var first = preview.currentModel().orElseThrow();
        assertEquals(-1, first.dimension());
        assertEquals("CONTROLLER", first.cells().get(pivot).role().name());
        assertFalse(first.materialKnown());
        assertTrue(first.cells().values().stream().allMatch(c -> c.reason() == ProjectionReason.PROTECTION_UNKNOWN));
        assertTrue(bridge.read().plans().isEmpty());
        var slots = bridge.read().projections().get(0).materials();
        assertEquals(first.cells().size(), slots.stream().mapToLong(m -> m.required()).sum());
        assertTrue(slots.stream().anyMatch(m -> m.materialKey().endsWith(".COIL") && m.required() == 2));
        target = new BlueprintUiBridge.Target(null, world);
        assertFalse(invoke(start(id)).accepted());
        assertTrue(invoke(Map.of("action", "start", "blueprintId", id, "anchorRef", "rotate",
                "projectionId", first.planId())).accepted());
        var second = preview.currentModel().orElseThrow();
        assertNotEquals(first.cells().keySet(), second.cells().keySet());
        assertEquals("CONTROLLER", second.cells().get(pivot).role().name());
        assertFalse(invoke(Map.of("action", "stop", "projectionId", first.planId())).accepted());
        assertSame(second, preview.currentModel().orElseThrow());
        assertTrue(invoke(Map.of("action", "stop", "projectionId", second.planId())).accepted());
        assertTrue(preview.currentModel().isEmpty());
        assertTrue(bridge.read().projections().isEmpty());
    }

    @Test void storedBlueprintCountsNonAirBlocksAndRejectsUnloadedOrForgedTargets(@TempDir Path dir) {
        var kinds = new KindRegistry();
        for (var spec : Kinds.all()) kinds.register(spec);
        var store = new DataStoreImpl(DataRoot.of(dir), kinds, new NioStoreFileOps(), Clock.systemUTC(), event -> {}, "ui-test");
        var library = new BlueprintLibraryService(new BlueprintLibraryStore(store), Clock.systemUTC(), event -> {});
        services.register(BlueprintLibraryService.class, library, owner);
        var builder = new BlueprintBuilder().name("Wall").sourceName("wall.json").sourceHash("wall-hash")
                .size(3, 1, 1).pivot(new GridPos(1, 0, 0));
        for (int i = 0; i < 3; i++) builder.cell(new BlueprintCell(new GridPos(i, 0, 0),
                i == 2 ? "minecraft:air" : "minecraft:wool", i == 2 ? 0 : 4, Map.of(), Map.of(), Map.of(), List.of()));
        var added = library.add(builder.build(), "Wall", "", List.of(), null, null);
        assertTrue(added.ok(), added.detail());
        String id = added.value().meta().assetId();
        bridge.refresh();
        loaded = false;
        assertFalse(invoke(start(id)).accepted());
        loaded = true;
        assertFalse(invoke(start("missing")).accepted());
        assertFalse(invoke(Map.of("action", "start", "blueprintId", id, "anchorRef", "crosshair", "x", "123")).accepted());
        assertTrue(preview.currentModel().isEmpty());
        assertTrue(invoke(start(id)).accepted());
        assertEquals(Set.of(pivot, new GridPos(7, 70, -3)), preview.currentModel().orElseThrow().cells().keySet());
        var materials = bridge.read().projections().get(0).materials();
        assertEquals(1, materials.size());
        assertEquals("minecraft:wool:4", materials.get(0).materialKey());
        assertEquals(2, materials.get(0).required());
        assertFalse(materials.get(0).shortage());
        bridge.reset();
        assertTrue(preview.currentModel().isEmpty());
        assertTrue(bridge.read().blueprints().isEmpty());
    }
}
