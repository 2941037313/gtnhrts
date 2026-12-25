package com.gtnhrts.rts.automation.nav.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.nav.InputEvent;
import com.gtnhrts.rts.api.nav.InputKind;
import com.gtnhrts.rts.api.nav.InputOwner;
import com.gtnhrts.rts.api.nav.MoveKind;
import com.gtnhrts.rts.api.nav.NavigationRequest;
import com.gtnhrts.rts.api.nav.NavigationStatus;
import com.gtnhrts.rts.api.nav.Path;
import com.gtnhrts.rts.api.nav.PathNode;
import com.gtnhrts.rts.api.world.BlockFace;
import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.api.world.WorldPos;
import com.gtnhrts.rts.automation.nav.PathExecutionContractTest;
import com.gtnhrts.rts.automation.nav.PathExecutionContractTest.Fixture;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

final class PathExecutorMovementTest {
    private static final WorldPos START = PathExecutionContractTest.pos(0, 64, 0);

    @Test
    void driversMapAllSupportedMovesToBoundedKeysAndLookOnly() {
        Fixture fixture = new Fixture(START, new BlockPos(3, 64, 0), 7L);
        PathExecutionConfig config = fixture.config;
        MoveInputPlanner planner = new MoveInputPlanner();
        PathNode walk = node(1, 64, 0, MoveKind.WALK);
        MoveInputPlanner.MoveIntent walkIntent = planner.plan(walk, START, BlockFace.NORTH, config);
        assertEquals(Set.of(10), walkIntent.keys());
        assertEquals(15.0d, walkIntent.yawDelta());
        assertEquals(0.0d, walkIntent.pitchDelta());

        MoveInputPlanner.MoveIntent jump = planner.plan(node(1, 65, 0, MoveKind.JUMP), START, BlockFace.NORTH, config);
        assertEquals(Set.of(10, 12), jump.keys());
        assertEquals(15.0d, jump.yawDelta());
        assertEquals(-15.0d, jump.pitchDelta());
        MoveInputPlanner.MoveIntent fall = planner.plan(node(1, 63, 0, MoveKind.FALL), START, BlockFace.NORTH, config);
        assertEquals(Set.of(10), fall.keys());
        assertEquals(15.0d, fall.pitchDelta());
        MoveInputPlanner.MoveIntent up = planner.plan(node(0, 65, 0, MoveKind.LADDER), START, BlockFace.NORTH, config);
        assertEquals(Set.of(10, 12), up.keys());
        assertEquals(0.0d, up.yawDelta());
        assertEquals(-15.0d, up.pitchDelta());
        MoveInputPlanner.MoveIntent down = planner.plan(node(0, 63, 0, MoveKind.LADDER), START, BlockFace.NORTH, config);
        assertEquals(Set.of(10, 14), down.keys());
        MoveInputPlanner.MoveIntent door = planner.plan(node(1, 64, 0, MoveKind.DOOR), START, BlockFace.NORTH, config);
        assertEquals(Set.of(10), door.keys(), "door traversal never presses use/right-click");
        MoveInputPlanner.MoveIntent swim = planner.plan(node(1, 65, 0, MoveKind.SWIM), START, BlockFace.NORTH, config);
        assertEquals(Set.of(10, 12), swim.keys());
        MoveInputPlanner.MoveIntent at = planner.plan(walk, new WorldPos(0, new BlockPos(1, 64, 0)), BlockFace.NORTH,
                config);
        assertTrue(at.keys().isEmpty());
        assertEquals(0.0d, at.yawDelta());
        assertThrows(IllegalArgumentException.class, () -> planner.plan(node(1, 64, 0, MoveKind.FLY), START,
                BlockFace.NORTH, config));
    }

    @Test
    void moveControllerUsesSignedForwardJumpAndLookOnlyThenReleasesExtras() {
        Fixture fixture = new Fixture(START, new BlockPos(3, 64, 0), 7L);
        MoveController controller = new MoveController(fixture.config, fixture.input);
        MoveInputPlanner.MoveIntent jump = new MoveInputPlanner.MoveIntent(Set.of(10, 12), 15.0d, -15.0d);
        assertTrue(controller.apply(jump, 2L, fixture.control));
        assertEquals(3, fixture.input.events.size());
        InputEvent first = fixture.input.events.get(0);
        InputEvent second = fixture.input.events.get(1);
        InputEvent look = fixture.input.events.get(2);
        assertEquals(InputKind.KEY, first.kind());
        assertEquals(10, first.keyCode());
        assertEquals(12, second.keyCode());
        assertEquals(InputKind.MOUSE_MOVE, look.kind());
        assertEquals(15.0d, look.cursorX());
        assertEquals(-15.0d, look.cursorY());
        for (InputEvent event : fixture.input.events) {
            assertTrue(event.synthetic());
            assertEquals(InputOwner.WORLD, event.owner());
            assertEquals(2L, event.tick());
            assertTrue(event.kind() == InputKind.KEY || event.kind() == InputKind.MOUSE_MOVE);
            assertFalse(event.kind() == InputKind.MOUSE_BUTTON || event.kind() == InputKind.CHAR
                    || event.kind() == InputKind.TEXT || event.kind() == InputKind.SCROLL);
        }
        assertEquals(Set.of(10, 12), controller.pressedKeys());

        // WALK desired only forward: jump must be released with signed negative key before look.
        MoveInputPlanner.MoveIntent walk = new MoveInputPlanner.MoveIntent(Set.of(10), 15.0d, 0.0d);
        assertTrue(controller.apply(walk, 3L, fixture.control));
        List<InputEvent> tick3 = fixture.input.events.stream().filter(e -> e.tick() == 3L).toList();
        assertEquals(2, tick3.size());
        assertEquals(-12, tick3.get(0).keyCode());
        assertEquals(InputKind.MOUSE_MOVE, tick3.get(1).kind());
        assertEquals(Set.of(10), controller.pressedKeys());

        assertTrue(controller.apply(MoveInputPlanner.MoveIntent.empty(), 4L, fixture.control));
        List<InputEvent> tick4 = fixture.input.events.stream().filter(e -> e.tick() == 4L).toList();
        assertEquals(1, tick4.size());
        assertEquals(-10, tick4.get(0).keyCode());
        assertTrue(controller.pressedKeys().isEmpty());
        controller.releaseAll("cleanup");
        assertEquals(List.of("cleanup"), fixture.input.releaseAllReasons);
        assertTrue(controller.pressedKeys().isEmpty());
    }

    @Test
    void doorNodeOnlySendsForwardNeverRightClickAndReachesStanding() {
        WorldPos finalFeet = PathExecutionContractTest.pos(1, 64, 0);
        BlockPos target = new BlockPos(2, 64, 0);
        Fixture f = new Fixture(START, target, 7L);
        f.acquire();
        NavigationRequest request = f.request("door-path", 1L, PathExecutionContractTest.policy(1, 40, 1.5d));
        Path path = f.planningPath("nav:door-path:1", 1L, 7L,
                List.of(f.node(START, MoveKind.WALK, 0), f.node(finalFeet, MoveKind.DOOR, 1)),
                f.standingSpot(finalFeet));
        PathHandle handle = f.service.start(request, path);
        handle.tick();
        assertEquals(NavigationStatus.MOVING, handle.status());
        assertTrue(f.input.events.stream().allMatch(e -> e.synthetic() && e.kind() == InputKind.KEY
                || e.kind() == InputKind.MOUSE_MOVE));
        assertTrue(f.input.events.stream().noneMatch(e -> e.kind() == InputKind.MOUSE_BUTTON
                || e.kind() == InputKind.CHAR || e.kind() == InputKind.TEXT || e.kind() == InputKind.SCROLL));
        List<Integer> positiveKeys = f.input.events.stream().filter(e -> e.kind() == InputKind.KEY && e.keyCode() > 0)
                .map(InputEvent::keyCode).toList();
        assertEquals(List.of(f.config.forwardKey()), positiveKeys, "DOOR never sends jump/sneak/use/right click");
        f.moveFeet(finalFeet, 2L);
        handle.tick();
        assertEquals(NavigationStatus.AT_STANDING, handle.status(), handle.currentPath().diagnosticCode());
        assertTrue(f.input.releaseAllReasons.contains("at-standing"));
    }

    private static PathNode node(int x, int y, int z, MoveKind move) {
        return new PathNode(PathExecutionContractTest.pos(x, y, z), move, 1, 0.0d);
    }
}
