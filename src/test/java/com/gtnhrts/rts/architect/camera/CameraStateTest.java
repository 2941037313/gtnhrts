package com.gtnhrts.rts.architect.camera;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.api.world.BlockView;
import com.gtnhrts.rts.api.world.Confidence;
import com.gtnhrts.rts.api.world.Observation;
import com.gtnhrts.rts.api.world.PlayerView;
import com.gtnhrts.rts.api.world.WorldPos;
import com.gtnhrts.rts.api.world.WorldSnapshot;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

final class CameraStateTest {
    @Test
    void enterSavesPlayerViewOnceClampsFocusAndKeepsCameraAboveWorld() {
        CameraTestFixture f = new CameraTestFixture();
        CameraState entered = f.controller.enterTopdown(f.playerView, new GridPos(99, 64, -12), f.bounds,
                f.available(7L, 10L));
        assertEquals(CameraMode.TOPDOWN, entered.mode());
        assertTrue(entered.active());
        assertEquals(CameraState.Owner.CAMERA, entered.owner());
        assertEquals(new GridPos(10, 64, 0), entered.focus(), "focus clamped to P029 snapshot bounds");
        assertEquals(CameraState.DEFAULT_PITCH, entered.pitch());
        assertEquals(CameraState.DEFAULT_ZOOM, entered.zoomDistance());
        assertEquals(1, f.restore.savedCount());
        assertEquals(f.playerView, f.restore.saved().orElseThrow());
        assertEquals(0, f.restore.restoredCount());
        assertTrue(f.diagnostics.latest().isPresent());
        assertEquals(CameraDiagnostics.YieldReason.FOCUS_CLAMPED, f.diagnostics.latest().orElseThrow().reason());
        assertTrue(entered.position().y() >= f.bounds.minY(), "camera derived position never below world bounds");
        assertEquals(64 + 0.5d + Math.sin(Math.toRadians(entered.pitch())) * entered.zoomDistance(),
                entered.position().y(), 1e-9);

        // Repeated enter while active is idempotent and must not overwrite the original snapshot or focus.
        CameraState again = f.controller.enterTopdown(new PlayerViewRestore.Snapshot(200, -20, 2, 90.0d),
                new GridPos(1, 61, 1), f.bounds, f.available(8L, 11L));
        assertEquals(entered, again);
        assertEquals(f.playerView, f.restore.saved().orElseThrow());
        assertEquals(1, f.restore.savedCount());
        assertEquals(0, f.releaseCalls[0]);
    }

    @Test
    void exitAndPlayerViewModeRestoreExactlyOnceAndAreIdempotent() {
        CameraTestFixture f = new CameraTestFixture();
        f.controller.enterTopdown(f.playerView, new GridPos(5, 65, 5), f.bounds, f.available(7L, 10L));
        CameraState exited = f.controller.setMode(CameraMode.PLAYER_VIEW, null, null, null, null);
        assertEquals(CameraMode.PLAYER_VIEW, exited.mode());
        assertFalse(exited.active());
        assertEquals(CameraState.Owner.PLAYER, exited.owner());
        assertEquals(new GridPos(0, 0, 0), exited.focus(), "camera focus is cleared on exit");
        assertNull(exited.restoreSnapshot());
        assertFalse(f.restore.hasSaved());
        assertEquals(1, f.restore.savedCount());
        assertEquals(1, f.restore.restoredCount());
        assertEquals(List.of(f.playerView), f.restoredViews);
        assertEquals(1, f.releaseCalls[0], "input released when leaving camera ownership");
        CameraState again = f.controller.exitTopdown();
        assertEquals(exited, again);
        assertEquals(1, f.restore.restoredCount(), "second exit never re-applies old player view");
        assertEquals(1, f.releaseCalls[0]);
        assertNull(f.controller.exitTopdown().restoreSnapshot());

        // A new TOPDOWN entry after exit captures the *then-current* player view, not the old one.
        PlayerViewRestore.Snapshot newer = new PlayerViewRestore.Snapshot(270, -10, 1, 110.0d);
        CameraState reentered = f.controller.enterTopdown(newer, new GridPos(2, 63, 2), f.bounds,
                f.available(9L, 12L));
        assertEquals(CameraState.Owner.CAMERA, reentered.owner());
        assertEquals(2, f.restore.savedCount());
        assertEquals(newer, f.restore.saved().orElseThrow());
    }

    @Test
    void dimensionDeathLogoutDisconnectAndToolLeaveRestoreThenClearWithoutCrossDimensionReuse() {
        CameraTestFixture dimension = new CameraTestFixture();
        dimension.controller.enterTopdown(dimension.playerView, new GridPos(5, 65, 5), dimension.bounds,
                dimension.available(7L, 10L));
        CameraState moved = dimension.controller.onDimensionChanged(42);
        assertEquals(CameraMode.PLAYER_VIEW, moved.mode());
        assertEquals(42, moved.dimension());
        assertEquals(CameraState.Owner.PLAYER, moved.owner());
        assertEquals(new GridPos(0, 0, 0), moved.focus());
        assertEquals(1, dimension.restore.restoredCount());
        assertEquals(List.of(dimension.playerView), dimension.restoredViews);
        assertEquals(1, dimension.releaseCalls[0]);
        assertEquals(CameraDiagnostics.YieldReason.PLAYER_VIEW, dimension.diagnostics.latest().orElseThrow().reason());
        dimension.controller.enterTopdown(new PlayerViewRestore.Snapshot(30, 0, 0, null),
                new GridPos(3, 65, 3), dimension.bounds, CameraUiGate.Observation.available(42, 8L, 11L));
        assertEquals(42, dimension.controller.state().dimension());
        assertNull(dimension.controller.state().restoreSnapshot().fov());

        for (String trigger : List.of("death", "logout", "disconnect", "tool", "workbench")) {
            CameraTestFixture f = new CameraTestFixture();
            f.controller.enterTopdown(f.playerView, new GridPos(5, 65, 5), f.bounds, f.available(7L, 10L));
            CameraState result = switch (trigger) {
                case "death", "logout", "disconnect" -> f.controller.onDeathOrLogoutOrDisconnect();
                default -> f.controller.onToolOrWorkbenchLeft();
            };
            assertEquals(CameraMode.PLAYER_VIEW, result.mode(), trigger);
            assertEquals(1, f.restore.restoredCount(), trigger);
            assertEquals(List.of(f.playerView), f.restoredViews, trigger);
            assertEquals(1, f.releaseCalls[0], trigger);
            assertEquals(new GridPos(0, 0, 0), result.focus(), trigger);
            assertNull(result.restoreSnapshot(), trigger);
            f.controller.onDeathOrLogoutOrDisconnect();
            assertEquals(1, f.restore.restoredCount(), trigger + " cleanup is idempotent");
        }
    }

    @Test
    void stateValuesClampYawPitchZoomAndRejectInvalidOwnerCombinations() {
        CameraState shaped = new CameraState(CameraMode.TOPDOWN, true, 0, new GridPos(1, 2, 3), 725.0d,
                200.0d, 200.0d, CameraState.Owner.CAMERA, null);
        assertEquals(5.0d, shaped.yaw(), 1e-9);
        assertEquals(CameraState.MAX_PITCH, shaped.pitch());
        assertEquals(CameraState.MAX_ZOOM, shaped.zoomDistance());
        CameraState negative = new CameraState(CameraMode.TOPDOWN, true, 0, new GridPos(1, 2, 3), -30.0d,
                0.0d, 1.0d, CameraState.Owner.CAMERA, null);
        assertEquals(330.0d, negative.yaw(), 1e-9);
        assertEquals(CameraState.MIN_PITCH, negative.pitch());
        assertEquals(CameraState.MIN_ZOOM, negative.zoomDistance());
        CameraState ui = new CameraState(CameraMode.TOPDOWN, false, 0, new GridPos(1, 2, 3), 0, 45, 16,
                CameraState.Owner.UI, null);
        assertEquals(CameraState.Owner.UI, ui.owner());
        assertThrows(IllegalArgumentException.class, () -> new CameraState(CameraMode.PLAYER_VIEW, true, 0,
                new GridPos(0, 0, 0), 0, 45, 16, CameraState.Owner.PLAYER, null));
        assertThrows(IllegalArgumentException.class, () -> new CameraState(CameraMode.TOPDOWN, false, 0,
                new GridPos(0, 0, 0), 0, 45, 16, CameraState.Owner.CAMERA, null));
        assertEquals(CameraState.Owner.PLAYER, CameraState.initial(3).owner());
        assertEquals(3, CameraState.initial(3).dimension());
    }

    @Test
    void focusBoundsUseOnlyLoadedSnapshotCellsAndClampWithDiagnostics() {
        Observation observation = new Observation(1L, 7L, "test", Confidence.OBSERVED);
        WorldPos feet = new WorldPos(0, new BlockPos(4, 64, 4));
        List<BlockView> blocks = new ArrayList<>();
        blocks.add(new BlockView(new BlockPos(2, 60, 3), "minecraft:stone", "", true, false, true, false,
                false, false, Set.of(), observation));
        blocks.add(new BlockView(new BlockPos(8, 70, 9), "minecraft:air", "", true, true, false, false,
                false, false, Set.of(), observation));
        blocks.add(new BlockView(new BlockPos(999, 250, -999), "rts:unloaded", "", false, false, false, false,
                false, false, Set.of("rts:unloaded"), observation));
        WorldSnapshot snapshot = new WorldSnapshot(7L, 0, 1L, observation,
                new PlayerView(feet, feet, com.gtnhrts.rts.api.world.BlockFace.NORTH, true, false, 0L),
                blocks, List.of());
        CameraFocusBounds bounds = CameraFocusBounds.fromSnapshot(snapshot);
        assertEquals(new CameraFocusBounds(2, 8, 60, 70, 3, 9), bounds);
        assertEquals(new GridPos(2, 60, 3), bounds.clamp(new GridPos(-10, -10, -10)));
        assertEquals(new GridPos(8, 70, 9), bounds.clamp(new GridPos(500, 500, 500)));
        assertTrue(bounds.contains(new GridPos(4, 64, 4)));
        assertFalse(bounds.contains(new GridPos(9, 64, 4)));

        CameraTestFixture f = new CameraTestFixture();
        f.controller.enterTopdown(f.playerView, new GridPos(5, 65, 5), f.bounds, f.available(7L, 10L));
        CameraState clamped = f.controller.setFocus(new GridPos(-99, 999, 999), f.bounds);
        assertEquals(new GridPos(0, 70, 10), clamped.focus());
        assertEquals(CameraDiagnostics.YieldReason.FOCUS_CLAMPED, f.diagnostics.latest().orElseThrow().reason());
        assertEquals(0, f.restore.restoredCount());
        assertTrue(clamped.position().y() >= f.bounds.minY());
        CameraFocusBounds fallback = CameraFocusBounds.fromSnapshot(new WorldSnapshot(9L, 0, 2L, observation,
                new PlayerView(feet, feet, com.gtnhrts.rts.api.world.BlockFace.NORTH, true, false, 0L), List.of(),
                List.of()));
        assertEquals(new GridPos(4, 64, 4), fallback.clamp(new GridPos(0, 0, 0)));
    }
}

/** Shared neutral fixture for P094 tests; no Minecraft client/world/Screen is instantiated. */
final class CameraTestFixture {
    final CameraWorkspaceState workspace = new CameraWorkspaceState();
    final CameraDiagnostics diagnostics = workspace.diagnostics();
    final List<PlayerViewRestore.Snapshot> restoredViews = new ArrayList<>();
    final PlayerViewRestore restore = new PlayerViewRestore(restoredViews::add);
    final CameraFocusBounds bounds = new CameraFocusBounds(0, 10, 60, 70, 0, 10);
    final CameraUiGate gate = new CameraUiGate();
    final int[] releaseCalls = {0};
    final TopdownCameraController controller = new TopdownCameraController(workspace, restore, bounds, gate,
            () -> releaseCalls[0]++);
    final CameraInputBindings bindings = CameraInputBindings.standard();
    final CameraInputHandler handler = new CameraInputHandler(controller, bindings, gate);
    final PlayerViewRestore.Snapshot playerView = new PlayerViewRestore.Snapshot(120.0d, 15.0d, 0, null);

    CameraDiagnostics diagnostics() {
        return workspace.diagnostics();
    }

    CameraUiGate.Observation available(long revision, long tick) {
        return CameraUiGate.Observation.available(0, revision, tick);
    }

    CameraUiGate.Observation ui(long revision, long tick, boolean screen, boolean chat, boolean paused,
            boolean rtsPanel, boolean inputAvailable) {
        return CameraUiGate.Observation.ui(0, revision, tick, screen, chat, paused, rtsPanel, inputAvailable);
    }
}
