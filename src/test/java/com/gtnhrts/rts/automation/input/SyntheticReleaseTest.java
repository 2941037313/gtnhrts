package com.gtnhrts.rts.automation.input;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.core.TaskId;
import com.gtnhrts.rts.api.nav.ControlLease;
import com.gtnhrts.rts.api.nav.InputEvent;
import com.gtnhrts.rts.api.nav.InputKind;
import com.gtnhrts.rts.api.nav.InputOwner;
import com.gtnhrts.rts.api.world.ViewScope;
import com.gtnhrts.rts.api.world.WorldQuery;
import com.gtnhrts.rts.api.world.WorldSnapshot;
import com.gtnhrts.rts.core.control.ControlStateMachine;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

/**
 * Additive sink contract: releasing a synthetic key/button must never clear an input the player is
 * physically holding, and a physical release (handled by vanilla) still clears it. Look changes are
 * bounded, yaw-normalized and pitch-clamped; no GUI click is involved.
 */
final class SyntheticReleaseTest {
    private static final TaskId TASK = TaskId.parse("00000000-0000-0000-0000-000000000044");
    private static final int KEY_W = 17;
    private static final int KEY_SNEAK = 42;

    @Test
    void additiveTruthTableAndKeySinkKeepPhysicalHold() {
        assertFalse(AdditiveInputSinks.additive(false, false));
        assertTrue(AdditiveInputSinks.additive(true, false));
        assertTrue(AdditiveInputSinks.additive(false, true));
        assertTrue(AdditiveInputSinks.additive(true, true));

        Map<Integer, Boolean> state = new LinkedHashMap<>();
        List<String> writes = new ArrayList<>();
        AdditiveInputSinks.KeyBindWriter writer = (code, down) -> {
            state.put(code, down);
            writes.add(code + "=" + down);
        };
        AtomicBoolean physicalW = new AtomicBoolean(false);
        SyntheticKeySender.KeySink sink = AdditiveInputSinks.keySink(writer, code -> code == KEY_W && physicalW.get());

        // Synthetic press with no physical hold.
        sink.setKeyDown(KEY_W, true);
        assertEquals(Boolean.TRUE, state.get(KEY_W));

        // Player starts physically holding W; a synthetic release must NOT clear the binding.
        physicalW.set(true);
        sink.setKeyDown(KEY_W, false);
        assertEquals(Boolean.TRUE, state.get(KEY_W), "synthetic release must not clear a physical hold");
        assertEquals("17=true", writes.get(writes.size() - 1));

        // Vanilla's own physical release clears the binding (not routed through the synthetic sink).
        writer.setKeyDown(KEY_W, false);
        assertEquals(Boolean.FALSE, state.get(KEY_W));

        // Synthetic press while physically held stays pressed across a synthetic release.
        physicalW.set(true);
        sink.setKeyDown(KEY_W, true);
        sink.setKeyDown(KEY_W, false);
        assertEquals(Boolean.TRUE, state.get(KEY_W));

        // A key without a physical hold is released normally.
        sink.setKeyDown(KEY_SNEAK, true);
        assertEquals(Boolean.TRUE, state.get(KEY_SNEAK));
        sink.setKeyDown(KEY_SNEAK, false);
        assertEquals(Boolean.FALSE, state.get(KEY_SNEAK));

        // A throwing physical probe degrades to "not held" so releases cannot leave a stuck key.
        SyntheticKeySender.KeySink broken = AdditiveInputSinks.keySink(writer, code -> {
            throw new IllegalStateException("keyboard not created");
        });
        broken.setKeyDown(KEY_SNEAK, false);
        assertEquals(Boolean.FALSE, state.get(KEY_SNEAK));
    }

    @Test
    void bridgeReleaseAllIsAdditiveOverHeldPhysicalKeysAndButtons() {
        PhysicalInputPolicy policy = PhysicalInputPolicy.of(Set.of(KEY_W, KEY_SNEAK), Set.of(48, 34, 25), Set.of(1));
        TestWorld world = new TestWorld();
        AtomicReference<InputRouteView> route = new AtomicReference<>(InputRouteView.of(InputOwner.WORLD, 1L, 2L));
        ControlStateMachine control = new ControlStateMachine(7L);
        ControlLease lease = control.acquireAuto(TASK, 0L);
        assertNotNull(lease);

        Map<Integer, Boolean> state = new LinkedHashMap<>();
        AdditiveInputSinks.KeyBindWriter writer = (code, down) -> state.put(code, down);
        AtomicBoolean physicalW = new AtomicBoolean(false);
        AtomicBoolean physicalRight = new AtomicBoolean(false);
        double[] view = {0.0d, 0.0d};
        InputBridge bridge = InputBridge.create(policy.bridgeConfig(() -> true), world, route::get,
                AdditiveInputSinks.keySink(writer, code -> code == KEY_W && physicalW.get()),
                AdditiveInputSinks.mouseSink(writer, button -> button == 1 && physicalRight.get()),
                AdditiveInputSinks.lookSink(new AdditiveInputSinks.LookTarget() {
                    @Override
                    public double yaw() {
                        return view[0];
                    }

                    @Override
                    public double pitch() {
                        return view[1];
                    }

                    @Override
                    public void set(double nextYaw, double nextPitch) {
                        view[0] = nextYaw;
                        view[1] = nextPitch;
                    }
                }),
                new InputBridgeDiagnostics());

        // Synthetic W press at tick 2; then the player physically holds W and the action ends
        // normally (a non-withholding release, so the same lease stays usable).
        assertTrue(bridge.send(key(2L, KEY_W), control));
        assertTrue(bridge.pressedKeys().contains(KEY_W));
        physicalW.set(true);
        bridge.releaseAll("path-complete");
        assertEquals(Boolean.TRUE, state.get(KEY_W), "bridge releaseAll keeps the physically held W pressed");
        assertTrue(bridge.registry().isEmpty());
        assertTrue(bridge.pressedKeys().isEmpty());

        // Steady-state: sneak is not physically held, so its synthetic release clears it.
        route.set(InputRouteView.of(InputOwner.WORLD, 1L, 3L));
        assertTrue(bridge.send(key(3L, KEY_SNEAK), control));
        assertEquals(Boolean.TRUE, state.get(KEY_SNEAK));
        bridge.releaseAll("path-complete");
        assertEquals(Boolean.FALSE, state.get(KEY_SNEAK));
        assertEquals(Boolean.TRUE, state.get(KEY_W), "unrelated release does not touch the physical hold");

        // Mouse: right button held physically survives a synthetic release; left button clears.
        route.set(InputRouteView.of(InputOwner.WORLD, 1L, 4L));
        assertTrue(bridge.send(new InputEvent(4L, InputKind.MOUSE_BUTTON, InputOwner.WORLD, 2, 1, 0.0d, 0.0d, true),
                control));
        assertEquals(Boolean.TRUE, state.get(AdditiveInputSinks.USE_BINDING_CODE));
        physicalRight.set(true);
        bridge.releaseAll("path-complete");
        assertEquals(Boolean.TRUE, state.get(AdditiveInputSinks.USE_BINDING_CODE),
                "releaseAll keeps a physically held use button pressed");
        assertTrue(bridge.registry().isEmpty());

        route.set(InputRouteView.of(InputOwner.WORLD, 1L, 5L));
        assertTrue(bridge.send(new InputEvent(5L, InputKind.MOUSE_BUTTON, InputOwner.WORLD, 1, 0, 0.0d, 0.0d, true),
                control));
        assertEquals(Boolean.TRUE, state.get(AdditiveInputSinks.ATTACK_BINDING_CODE));
        bridge.releaseAll("path-complete");
        assertEquals(Boolean.FALSE, state.get(AdditiveInputSinks.ATTACK_BINDING_CODE));

        // Look through the bridge is clamped by the sender and applied to the target view.
        route.set(InputRouteView.of(InputOwner.WORLD, 1L, 6L));
        assertTrue(bridge.send(new InputEvent(6L, InputKind.MOUSE_MOVE, InputOwner.WORLD, 0, 0, 30.0d, -20.0d, true),
                control));
        assertEquals(30.0d, view[0], 1e-9);
        assertEquals(-20.0d, view[1], 1e-9);
    }

    @Test
    void mouseAndLookSinksStayAdditiveBoundedAndClamped() {
        Map<Integer, Boolean> state = new LinkedHashMap<>();
        AdditiveInputSinks.KeyBindWriter writer = (code, down) -> state.put(code, down);
        AtomicBoolean physicalLeft = new AtomicBoolean(false);
        SyntheticMouseSender.MouseSink sink = AdditiveInputSinks.mouseSink(writer,
                button -> button == 0 && physicalLeft.get());

        sink.setButtonDown(0, true);
        assertEquals(Boolean.TRUE, state.get(AdditiveInputSinks.ATTACK_BINDING_CODE));
        physicalLeft.set(true);
        sink.setButtonDown(0, false);
        assertEquals(Boolean.TRUE, state.get(AdditiveInputSinks.ATTACK_BINDING_CODE),
                "physical left-click hold survives synthetic release");
        writer.setKeyDown(AdditiveInputSinks.ATTACK_BINDING_CODE, false);
        assertEquals(Boolean.FALSE, state.get(AdditiveInputSinks.ATTACK_BINDING_CODE));

        sink.setButtonDown(1, true);
        assertEquals(Boolean.TRUE, state.get(AdditiveInputSinks.USE_BINDING_CODE));
        sink.setButtonDown(1, false);
        assertEquals(Boolean.FALSE, state.get(AdditiveInputSinks.USE_BINDING_CODE));

        assertEquals(AdditiveInputSinks.ATTACK_BINDING_CODE, AdditiveInputSinks.bindingCodeForButton(0));
        assertEquals(AdditiveInputSinks.USE_BINDING_CODE, AdditiveInputSinks.bindingCodeForButton(1));
        assertThrows(IllegalArgumentException.class, () -> AdditiveInputSinks.bindingCodeForButton(2));

        double[] view = {170.0d, 80.0d};
        AdditiveInputSinks.LookTarget target = new AdditiveInputSinks.LookTarget() {
            @Override
            public double yaw() {
                return view[0];
            }

            @Override
            public double pitch() {
                return view[1];
            }

            @Override
            public void set(double yaw, double pitch) {
                view[0] = yaw;
                view[1] = pitch;
            }
        };
        SyntheticLookSender sender = new SyntheticLookSender(30.0d, 20.0d, AdditiveInputSinks.lookSink(target));
        sender.apply(90.0d, 90.0d); // sender clamps deltas to +30/+20: yaw 200 -> -160, pitch 100 -> 90
        assertEquals(-160.0d, view[0], 1e-9);
        assertEquals(90.0d, view[1], 1e-9);
        sender.apply(-90.0d, -90.0d); // yaw -190 -> 170, pitch 70
        assertEquals(170.0d, view[0], 1e-9);
        assertEquals(70.0d, view[1], 1e-9);

        assertEquals(-170.0d, AdditiveInputSinks.normalizeYaw(190.0d), 1e-9);
        assertEquals(170.0d, AdditiveInputSinks.normalizeYaw(-190.0d), 1e-9);
        assertEquals(-180.0d, AdditiveInputSinks.normalizeYaw(540.0d), 1e-9);
        assertEquals(90.0d, AdditiveInputSinks.clampPitch(120.0d), 1e-9);
        assertEquals(-90.0d, AdditiveInputSinks.clampPitch(-120.0d), 1e-9);
    }

    private static InputEvent key(long tick, int keyCode) {
        return new InputEvent(tick, InputKind.KEY, InputOwner.WORLD, keyCode, 0, 0.0d, 0.0d, true);
    }

    private static final class TestWorld implements WorldQuery {
        @Override
        public long revision() {
            return 7L;
        }

        @Override
        public WorldSnapshot snapshot(ViewScope scope) {
            throw new UnsupportedOperationException("input tests only read the world revision");
        }
    }
}
