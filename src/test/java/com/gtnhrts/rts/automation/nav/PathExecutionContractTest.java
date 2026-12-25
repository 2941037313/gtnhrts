package com.gtnhrts.rts.automation.nav;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.core.TaskId;
import com.gtnhrts.rts.api.nav.InputEvent;
import com.gtnhrts.rts.api.nav.InputKind;
import com.gtnhrts.rts.api.interact.InteractionTarget;
import com.gtnhrts.rts.api.nav.MoveKind;
import com.gtnhrts.rts.api.nav.MovementPolicy;
import com.gtnhrts.rts.api.nav.NavigationHandle;
import com.gtnhrts.rts.api.nav.NavigationRequest;
import com.gtnhrts.rts.api.nav.NavigationService;
import com.gtnhrts.rts.api.nav.NavigationStatus;
import com.gtnhrts.rts.api.nav.Path;
import com.gtnhrts.rts.api.nav.PathNode;
import com.gtnhrts.rts.api.nav.PlayerControl;
import com.gtnhrts.rts.api.nav.StandingSpot;
import com.gtnhrts.rts.api.nav.SyntheticInputPort;
import com.gtnhrts.rts.api.world.BlockFace;
import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.api.world.BlockView;
import com.gtnhrts.rts.api.world.Confidence;
import com.gtnhrts.rts.api.world.Observation;
import com.gtnhrts.rts.api.world.PlayerView;
import com.gtnhrts.rts.api.world.ViewScope;
import com.gtnhrts.rts.api.world.WorldPos;
import com.gtnhrts.rts.api.world.WorldQuery;
import com.gtnhrts.rts.api.world.WorldSnapshot;
import com.gtnhrts.rts.core.control.ControlStateMachine;
import com.gtnhrts.rts.automation.input.InputOwnerSource;
import com.gtnhrts.rts.automation.input.InputRouteView;
import com.gtnhrts.rts.automation.nav.exec.PathExecutionConfig;
import com.gtnhrts.rts.automation.nav.exec.PathExecutionDiagnostics;
import com.gtnhrts.rts.automation.nav.exec.PathExecutionService;
import com.gtnhrts.rts.automation.nav.exec.PathHandle;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

public final class PathExecutionContractTest {
    private static final TaskId TASK = TaskId.parse("00000000-0000-0000-0000-000000000045");
    private static final WorldPos START = pos(0, 64, 0);
    private static final WorldPos FINAL = pos(0, 64, 1);
    private static final BlockPos TARGET = new BlockPos(1, 64, 0);

    @Test
    void flightAndInvalidPathFailAtStartWithoutAnyInput() {
        Fixture f = new Fixture(START, TARGET, 7L);
        f.acquire();
        MovementPolicy policy = policy(2, 40, 1.5d);
        NavigationRequest request = f.request("flight", 1L, policy);
        Path fly = f.planningPath("flight", 1L, 7L, List.of(f.node(START, MoveKind.WALK, 0), f.node(pos(1, 65, 0), MoveKind.FLY, 2)),
                f.standingSpot(FINAL));
        NavigationHandle handle = f.service.start(request, fly);
        assertEquals(NavigationStatus.FAILED, handle.status());
        assertEquals(PathExecutionDiagnostics.UNSUPPORTED_FLIGHT, handle.currentPath().diagnosticCode());
        assertTrue(f.input.events.isEmpty());
        handle.tick();
        assertTrue(f.input.events.isEmpty());

        Fixture emptyFixture = new Fixture(START, TARGET, 7L);
        emptyFixture.acquire();
        Path empty = emptyFixture.planningPath("empty", 1L, 7L, List.of(), emptyFixture.standingSpot(FINAL));
        NavigationHandle emptyHandle = emptyFixture.service.start(emptyFixture.request("empty", 1L, policy), empty);
        assertEquals(NavigationStatus.FAILED, emptyHandle.status());
        assertEquals(PathExecutionDiagnostics.NO_PATH, emptyHandle.currentPath().diagnosticCode());

        Fixture bad = new Fixture(START, TARGET, 7L);
        bad.acquire();
        Path valid = bad.planningPath("id", 2L, 7L, bad.nodes(), bad.standingSpot(FINAL));
        NavigationHandle generation = bad.service.start(bad.request("id", 1L, policy), valid);
        assertEquals(NavigationStatus.FAILED, generation.status());
        assertEquals(PathExecutionDiagnostics.STALE, generation.currentPath().diagnosticCode());

        Fixture wrongTarget = new Fixture(START, TARGET, 7L);
        wrongTarget.acquire();
        NavigationRequest wrongTargetRequest = new NavigationRequest("wt", 1L, wrongTarget.initialSnapshot, START,
                new InteractionTarget(new WorldPos(0, new BlockPos(9, 64, 9)),
                        BlockFace.WEST, "test:machine", java.util.Set.of(), 4500L), policy);
        Path wt = wrongTarget.planningPath("wt", 1L, 7L, wrongTarget.nodes(), wrongTarget.standingSpot(FINAL));
        NavigationHandle wrongTargetHandle = wrongTarget.service.start(wrongTargetRequest, wt);
        assertEquals(NavigationStatus.FAILED, wrongTargetHandle.status());
        assertEquals(PathExecutionDiagnostics.STALE, wrongTargetHandle.currentPath().diagnosticCode());
        assertTrue(wrongTarget.input.events.isEmpty());
    }

    @Test
    void validPathMovesAtStandingWithoutClaimingAnyWindowOpen() {
        Fixture f = new Fixture(START, TARGET, 7L);
        f.acquire();
        NavigationRequest request = f.request("walk", 1L, policy(2, 40, 1.5d));
        Path path = f.planningPath("nav:walk:1", 1L, 7L, f.nodes(), f.standingSpot(FINAL));
        PathHandle handle = f.service.start(request, path);
        assertEquals(NavigationStatus.PLANNED, handle.status());
        assertTrue(handle.currentPath().nodes().equals(path.nodes()));
        handle.tick();
        assertEquals(NavigationStatus.MOVING, handle.status());
        assertFalse(f.input.events.isEmpty());
        assertTrue(f.input.events.stream().allMatch(e -> e.synthetic() && e.owner() == com.gtnhrts.rts.api.nav.InputOwner.WORLD
                && (e.kind() == InputKind.KEY || e.kind() == InputKind.MOUSE_MOVE)));
        assertTrue(f.input.events.stream().anyMatch(e -> e.kind() == InputKind.KEY && e.keyCode() == f.config.forwardKey()));
        assertTrue(f.input.events.stream().noneMatch(e -> e.kind() == InputKind.MOUSE_BUTTON
                || e.kind() == InputKind.CHAR || e.kind() == InputKind.TEXT || e.kind() == InputKind.SCROLL));

        f.moveFeet(FINAL, 2L);
        handle.tick();
        assertEquals(NavigationStatus.AT_STANDING, handle.status(), handle.currentPath().diagnosticCode());
        assertNull(handle.currentPath().diagnosticCode());
        assertTrue(f.input.releaseAllReasons.contains("at-standing"));
        assertEquals(NavigationStatus.AT_STANDING, handle.currentPath().status());
        assertEquals(path.generation(), handle.currentPath().generation());
        assertEquals(path.nodes(), handle.currentPath().nodes());
        assertEquals(path.worldRevision(), handle.currentPath().worldRevision());
        assertEquals(TARGET, f.target.pos().pos());
        int countAtStanding = f.input.events.size();
        handle.tick();
        assertEquals(NavigationStatus.AT_STANDING, handle.status());
        assertEquals(countAtStanding, f.input.events.size(), "terminal ticks are no-ops");
    }

    @Test
    void requestIdIsIdempotentForSamePathAndRejectsDifferentPathWith018() {
        Fixture f = new Fixture(START, TARGET, 7L);
        f.acquire();
        MovementPolicy policy = policy(2, 40, 1.5d);
        NavigationRequest request = f.request("same", 1L, policy);
        Path path = f.planningPath("nav:same:1", 1L, 7L, f.nodes(), f.standingSpot(FINAL));
        PathHandle first = f.service.start(request, path);
        assertTrue(first == f.service.start(request, path));
        Path different = f.planningPath("nav:same:1-other", 1L, 7L,
                List.of(f.node(START, MoveKind.WALK, 0), f.node(pos(0, 64, 2), MoveKind.WALK, 2)),
                f.standingSpot(FINAL));
        NavigationHandle rejected = f.service.start(request, different);
        assertEquals(NavigationStatus.FAILED, rejected.status());
        assertEquals(PathExecutionDiagnostics.REUSE_CONFLICT, rejected.currentPath().diagnosticCode());
        assertTrue(f.input.events.isEmpty());
        assertEquals(first, f.service.handle("same").orElseThrow());
        assertTrue(f.diagnostics.entries().stream().anyMatch(e -> e.code().equals("RTS-INT-018")));
    }

    public static WorldPos pos(int x, int y, int z) {
        return new WorldPos(0, new BlockPos(x, y, z));
    }

    public static MovementPolicy policy(int maxRecalculations, int stuckTicks, double maxDeviation) {
        return new MovementPolicy(java.util.EnumSet.allOf(MoveKind.class), 2000, 250L, maxRecalculations,
                stuckTicks, maxDeviation, true);
    }

    public static final class FakeInput implements SyntheticInputPort {
        public final List<InputEvent> events = new ArrayList<>();
        public final List<String> releaseAllReasons = new ArrayList<>();
        public boolean accept = true;

        @Override
        public boolean send(InputEvent event, PlayerControl control) {
            if (!accept) return false;
            events.add(event);
            return true;
        }

        @Override
        public void releaseAll(String reason) {
            releaseAllReasons.add(reason);
        }
    }

    public static final class PlannerStub implements NavigationService {
        public final Deque<Path> results = new ArrayDeque<>();
        public int planCalls;
        public NavigationRequest lastRequest;

        @Override
        public Path plan(NavigationRequest request) {
            planCalls++;
            lastRequest = request;
            return results.isEmpty() ? null : results.removeFirst();
        }

        @Override
        public NavigationHandle start(NavigationRequest request, Path path) {
            throw new UnsupportedOperationException("planner stub only plans");
        }

        @Override
        public void cancel(String requestId) {
            throw new UnsupportedOperationException("planner stub only plans");
        }
    }

    public static final class Fixture implements WorldQuery {
        public final WorldPos start;
        public final BlockPos targetPos;
        public long revision;
        public final InteractionTarget target;
        public final PathExecutionConfig config = PathExecutionConfig.standard(10, 12, 14, () -> true);
        public final ControlStateMachine control;
        public com.gtnhrts.rts.api.nav.ControlLease lease;
        public final AtomicReference<InputRouteView> route = new AtomicReference<>(InputRouteView.unavailable());
        public final InputOwnerSource ownerSource = route::get;
        public final FakeInput input = new FakeInput();
        public final PlannerStub planner = new PlannerStub();
        public final PathExecutionDiagnostics diagnostics = new PathExecutionDiagnostics();
        public final WorldSnapshot initialSnapshot;
        public WorldSnapshot current;
        public final PathExecutionService service;

        public Fixture(WorldPos start, BlockPos targetPos, long revision) {
            this.start = start;
            this.targetPos = targetPos;
            this.revision = revision;
            this.target = new InteractionTarget(new WorldPos(0, targetPos), BlockFace.WEST,
                    "test:machine", java.util.Set.of(), 4500L);
            this.control = new ControlStateMachine(revision);
            this.initialSnapshot = buildSnapshot(start, targetPos, revision, 1L);
            this.current = initialSnapshot;
            this.service = new PathExecutionService(config, control, this, ownerSource, input, planner, diagnostics);
        }

        public void acquire() {
            this.lease = control.acquireAuto(TASK, 1L);
            assertNotNull(lease);
            route.set(InputRouteView.of(com.gtnhrts.rts.api.nav.InputOwner.WORLD, 1L, 1L));
        }

        public void owner(com.gtnhrts.rts.api.nav.InputOwner owner, long tick) {
            route.set(InputRouteView.of(owner, 1L, tick));
        }

        public NavigationRequest request(String id, long generation, MovementPolicy policy) {
            return new NavigationRequest(id, generation, initialSnapshot, start, target, policy);
        }

        public PathNode node(WorldPos pos, MoveKind move, int ticks) {
            return new PathNode(pos, move, ticks, 0.0d);
        }

        public List<PathNode> nodes() {
            return List.of(node(start, MoveKind.WALK, 0), node(new WorldPos(0, new BlockPos(0, 64, 1)), MoveKind.WALK, 1));
        }

        public StandingSpot standingSpot(WorldPos feet) {
            double eyeX = feet.pos().x() + 0.5d;
            double eyeY = feet.pos().y() + config.eyeHeight();
            double eyeZ = feet.pos().z() + 0.5d;
            double aimX = targetPos.x() + 0.5d;
            double aimY = targetPos.y() + 0.5d;
            double aimZ = targetPos.z() + 0.5d;
            double dx = aimX - eyeX;
            double dy = aimY - eyeY;
            double dz = aimZ - eyeZ;
            double reach = Math.sqrt(dx * dx + dy * dy + dz * dz);
            return new StandingSpot(feet, BlockFace.EAST, aimX, aimY, aimZ, reach, 0.0d);
        }

        public Path planningPath(String pathId, long generation, long worldRevision, List<PathNode> nodes,
                StandingSpot spot) {
            Observation observation = new Observation(1L, worldRevision, "test", Confidence.OBSERVED);
            return new Path(pathId, generation, worldRevision, NavigationStatus.PLANNED, nodes, spot, target,
                    observation, null);
        }

        public void moveFeet(WorldPos feet, long tick) {
            current = buildSnapshot(feet, targetPos, revision, tick);
        }

        public void moveFeetWithoutTarget(WorldPos feet, long tick) {
            Map<BlockPos, BlockView> without = blocks(feet, targetPos, revision, tick);
            without.remove(targetPos);
            current = snapshot(feet, revision, tick, new ArrayList<>(without.values()));
        }

        public void moveFeetWithObstacle(WorldPos feet, BlockPos obstacle, long tick) {
            Map<BlockPos, BlockView> blocks = blocks(feet, targetPos, revision, tick);
            blocks.put(obstacle, block(obstacle, "test:wall", true, false, false, true));
            current = snapshot(feet, revision, tick, new ArrayList<>(blocks.values()));
        }

        public WorldSnapshot buildSnapshot(WorldPos feet, BlockPos target, long worldRevision, long tick) {
            return snapshot(feet, worldRevision, tick, new ArrayList<>(blocks(feet, target, worldRevision, tick).values()));
        }

        public Map<BlockPos, BlockView> blocks(WorldPos feet, BlockPos target, long worldRevision, long tick) {
            Map<BlockPos, BlockView> blocks = new LinkedHashMap<>();
            int minX = Math.min(feet.pos().x(), target == null ? feet.pos().x() : target.x()) - 1;
            int maxX = Math.max(feet.pos().x(), target == null ? feet.pos().x() : target.x()) + 1;
            int minZ = Math.min(feet.pos().z(), target == null ? feet.pos().z() : target.z()) - 1;
            int maxZ = Math.max(feet.pos().z(), target == null ? feet.pos().z() : target.z()) + 1;
            for (int x = minX; x <= maxX; x++) {
                for (int z = minZ; z <= maxZ; z++) {
                    for (int y = feet.pos().y() - 1; y <= feet.pos().y() + 2; y++) {
                        BlockPos pos = new BlockPos(x, y, z);
                        if (pos.equals(target)) {
                            blocks.put(pos, block(pos, "test:machine", true, false, true, false));
                        } else if (y == feet.pos().y() - 1) {
                            blocks.put(pos, block(pos, "test:ground", true, false, true, false));
                        } else {
                            blocks.put(pos, block(pos, "minecraft:air", true, true, false, false));
                        }
                    }
                }
            }
            return blocks;
        }

        public BlockView block(BlockPos pos, String id, boolean loaded, boolean passable, boolean standable,
                boolean blocksSight) {
            return new BlockView(pos, id, "", loaded, passable, standable, blocksSight, false, false,
                    java.util.Set.of(), new Observation(1L, revision, "test", Confidence.OBSERVED));
        }

        public WorldSnapshot snapshot(WorldPos feet, long worldRevision, long tick, List<BlockView> blocks) {
            Observation observation = new Observation(tick, worldRevision, "test", Confidence.OBSERVED);
            PlayerView player = new PlayerView(new WorldPos(0, new BlockPos(feet.pos().x(), feet.pos().y() + 1,
                    feet.pos().z())), feet, BlockFace.EAST, true, false, 0L);
            return new WorldSnapshot(worldRevision, 0, tick, observation, player, blocks, List.of());
        }

        @Override
        public WorldSnapshot snapshot(ViewScope scope) {
            return current;
        }

        @Override
        public long revision() {
            return revision;
        }
    }
}
