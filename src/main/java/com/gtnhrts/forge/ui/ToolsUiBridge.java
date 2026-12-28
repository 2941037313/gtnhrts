package com.gtnhrts.forge.ui;

import com.gtnhrts.rts.addons.exploration.scan.VisibleOreFinder;
import com.gtnhrts.rts.api.exploration.ScanScope;
import com.gtnhrts.rts.api.interact.InteractionTarget;
import com.gtnhrts.rts.api.module.ModuleId;
import com.gtnhrts.rts.api.module.ModuleState;
import com.gtnhrts.rts.api.nav.MoveKind;
import com.gtnhrts.rts.api.nav.MovementPolicy;
import com.gtnhrts.rts.api.nav.NavigationRequest;
import com.gtnhrts.rts.api.nav.Path;
import com.gtnhrts.rts.api.world.*;
import com.gtnhrts.rts.automation.AutomationModule;
import com.gtnhrts.rts.automation.nav.world.NavPlanningFacade;
import com.gtnhrts.rts.automation.world.BlockStateKeys;
import com.gtnhrts.rts.automation.world.ForgeWorldReadSource;
import com.gtnhrts.rts.core.module.registry.ModuleRegistry;
import com.gtnhrts.rts.core.runtime.GenerationSource;
import com.gtnhrts.rts.core.runtime.MainThread;
import com.gtnhrts.rts.ui.commander.ToolsPage;
import com.gtnhrts.rts.ui.commander.ToolsPage.Nearby;
import com.gtnhrts.rts.ui.commander.ToolsPage.Target;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.Set;

/** Local inspection only: no chunk loads, mining requests, path execution or control acquisition. */
final class ToolsUiBridge implements ToolsPage.Source {
    private static final ModuleId AUTOMATION = new ModuleId(AutomationModule.ID);
    private static final MovementPolicy PREVIEW = new MovementPolicy(EnumSet.allOf(MoveKind.class),
            512, 30, 0, 40, 1.5, true);
    private final ModuleRegistry modules;

    static ToolsPage create(ModuleRegistry modules) { return new ToolsPage(new ToolsUiBridge(modules)); }
    private ToolsUiBridge(ModuleRegistry modules) { this.modules = modules; }

    @Override public boolean available() {
        return modules.status(AUTOMATION).filter(s -> s.state() == ModuleState.ENABLED).isPresent()
                && modules.services().find(WorldQuery.class).isPresent()
                && modules.services().find(MainThread.class).isPresent();
    }

    @Override public boolean canPlan() {
        return available() && modules.services().find(NavPlanningFacade.class).isPresent()
                && modules.services().find(GenerationSource.class).isPresent();
    }

    @Override public Nearby scan(int dimension, boolean ores, Target routeTo) {
        if (!available()) throw new IllegalStateException("world query unavailable");
        var services = modules.services();
        services.require(MainThread.class).assertMainThread("tools.scan");
        WorldPos feet = new ForgeWorldReadSource().readPlayer().orElseThrow().feet();
        if (feet.dimension() != dimension) throw new IllegalStateException("dimension changed");
        var snapshot = services.require(WorldQuery.class).snapshot(new ViewScope(dimension, feet, ToolsPage.RADIUS));
        if (snapshot.dimension() != dimension || !feet.equals(snapshot.player().feet())) {
            throw new IllegalStateException("world changed");
        }
        boolean plan = routeTo != null && canPlan();
        return inspect(snapshot, ores, routeTo, plan ? services.require(NavPlanningFacade.class) : null,
                plan ? services.require(GenerationSource.class).current().value() : 0);
    }

    static Nearby inspect(WorldSnapshot snapshot, boolean ores, Target routeTo, NavPlanningFacade planner, long generation) {
        BlockPos feet = snapshot.player().feet().pos();
        int r = ToolsPage.RADIUS;
        var box = new ScanScope(feet.x() - r, feet.y() - r, feet.z() - r, feet.x() + r, feet.y() + r, feet.z() + r);
        var states = new HashMap<BlockPos, String>();
        for (BlockView block : snapshot.blocks()) states.put(block.pos(), block.stateKey());
        // Use the same exposure test for both tabs. In particular, never reveal a fully enclosed ore.
        var finder = new VisibleOreFinder(b -> !b.tags().contains(BlockStateKeys.TAG_AIR)
                && !b.blockId().equals(BlockStateKeys.AIR) && !b.tags().contains(BlockStateKeys.TAG_LIQUID)
                && (!ores || oreId(b.blockId())));
        var targets = finder.visibleOres(snapshot, box).stream()
                .map(hit -> new Target(hit.pos(), hit.oreKey(), states.get(hit.pos()), hit.exposedFaces().iterator().next()))
                .sorted(Comparator.comparingInt(t -> distanceSquared(feet, t.pos()))).toList();
        var confidence = snapshot.observation().confidence();
        boolean partial = confidence != Confidence.OBSERVED && confidence != Confidence.CONFIRMED
                || snapshot.blocks().stream().anyMatch(b -> !b.loaded());
        Path route = null;
        if (planner != null && !partial && routeTo != null && targets.contains(routeTo)) {
            var target = new InteractionTarget(new WorldPos(snapshot.dimension(), routeTo.pos()),
                    routeTo.face(), routeTo.block(), Set.of(), 4000);
            var request = new NavigationRequest("tools.preview", generation, snapshot, snapshot.player().feet(), target, PREVIEW);
            route = planner.compileAndPlan(snapshot, request);
        }
        return new Nearby(feet, snapshot.tick(), partial, targets, route);
    }

    // Conservative registry IDs only. A GT block ID and its state are not proof of a mineral species.
    private static boolean oreId(String id) {
        return id.endsWith("_ore") || id.equals("gregtech:gt.blockores") || id.equals("gregtech:gt.blockores2");
    }

    private static int distanceSquared(BlockPos a, BlockPos b) {
        int x = a.x() - b.x(), y = a.y() - b.y(), z = a.z() - b.z();
        return x * x + y * y + z * z;
    }
}
