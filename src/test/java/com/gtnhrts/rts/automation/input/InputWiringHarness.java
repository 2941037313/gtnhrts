package com.gtnhrts.rts.automation.input;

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
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Headless mirror of {@code ForgeInputHost}'s composition: real P019 control, real P044 bridge,
 * real {@link LiveInputOwnership}/{@link ForgeInputAdapter} and a fake world/route probe/sinks.
 * Keep in sync with the host wiring (route owner = adapter route decision, probe = auto window).
 */
final class InputWiringHarness implements WorldQuery {
    static final TaskId TASK = TaskId.parse("00000000-0000-0000-0000-000000000044");
    static final long WORLD_REVISION = 7L;

    // Default 1.7.10 movement bindings: W/A/S/D, Space, LShift (sneak), LCtrl (sprint).
    static final int KEY_FORWARD = 17;
    static final int KEY_LEFT = 30;
    static final int KEY_BACK = 31;
    static final int KEY_RIGHT = 32;
    static final int KEY_JUMP = 57;
    static final int KEY_SNEAK = 42;
    static final int KEY_SPRINT = 29;
    // Default RTS bindings: commander B, build G, pause P.
    static final int KEY_COMMANDER = 48;
    static final int KEY_BUILD = 34;
    static final int KEY_PAUSE = 25;
    // Menu/inventory/chat keys that must never turn into manual world input.
    static final int KEY_ESCAPE = 1;
    static final int KEY_INVENTORY = 18;
    static final int KEY_CHAT = 20;
    static final int KEY_COMMAND = 53;
    static final int KEY_PLAYERLIST = 15;
    static final int KEY_DROP = 16;
    static final int KEY_PICK = 14;
    static final int KEY_HOTBAR_1 = 2;

    final AtomicBoolean mainThread = new AtomicBoolean(true);
    final ControlStateMachine control = new ControlStateMachine(WORLD_REVISION);
    final List<String> keys = new ArrayList<>();
    final List<String> buttons = new ArrayList<>();
    final List<String> looks = new ArrayList<>();
    final Set<Integer> movement;
    final Set<Integer> rts;
    final Set<Integer> blocked;
    final PhysicalInputPolicy policy;
    final LiveInputOwnership live;
    final ForgeInputAdapter adapter;
    final AtomicReference<ForgeInputAdapter> adapterRef = new AtomicReference<>();
    final AtomicBoolean autoWindowProbe = new AtomicBoolean(false);
    boolean worldPresent = true;
    long revision = WORLD_REVISION;
    long tick;
    ControlLease lease;

    InputWiringHarness() {
        this(false);
    }

    InputWiringHarness(boolean mouseMotionTakeover) {
        movement = new LinkedHashSet<>(List.of(KEY_FORWARD, KEY_LEFT, KEY_BACK, KEY_RIGHT, KEY_JUMP, KEY_SNEAK, KEY_SPRINT));
        rts = new LinkedHashSet<>(List.of(KEY_COMMANDER, KEY_BUILD, KEY_PAUSE));
        blocked = new LinkedHashSet<>(List.of(KEY_ESCAPE, KEY_INVENTORY, KEY_CHAT, KEY_COMMAND, KEY_PLAYERLIST,
                KEY_DROP, KEY_PICK, KEY_HOTBAR_1));
        policy = PhysicalInputPolicy.of(movement, rts, blocked, mouseMotionTakeover);
        live = new LiveInputOwnership(policy.bridgeConfig(mainThread::get), this, control,
                (key, down) -> keys.add((down ? "+" : "-") + key),
                (button, down) -> buttons.add((down ? "+m" : "-m") + button),
                (yaw, pitch) -> looks.add(yaw + "," + pitch),
                () -> {
                    ForgeInputAdapter current = adapterRef.get();
                    return current == null ? null : current.routeOwner(worldPresent);
                });
        adapter = new ForgeInputAdapter(policy, live, autoWindowProbe::get);
        adapterRef.set(adapter);
    }

    InputWiringHarness acquired() {
        lease = control.acquireAuto(TASK, tick);
        if (lease == null) {
            throw new AssertionError("fixture must acquire a P019 lease");
        }
        return this;
    }

    /** Sets the tick (must be non-decreasing) and runs the host tick. */
    void tick(long at) {
        tick = at;
        adapter.onTick(at);
    }

    /** Advances one tick and runs the host tick. */
    void advance() {
        tick(tick + 1);
    }

    boolean pressSyntheticKey(long at, int keyCode) {
        return live.syntheticInput().send(new InputEvent(at, InputKind.KEY, InputOwner.WORLD, keyCode, 0, 0.0d, 0.0d,
                true), control);
    }

    boolean releaseSyntheticKey(long at, int keyCode) {
        return live.syntheticInput().send(new InputEvent(at, InputKind.KEY, InputOwner.WORLD, -keyCode, 0, 0.0d, 0.0d,
                true), control);
    }

    InputBridgeDiagnostics diagnostics() {
        return live.diagnostics();
    }

    InputBridgeDiagnostics.Entry lastError() {
        List<InputBridgeDiagnostics.Entry> errors = diagnostics().errors();
        if (errors.isEmpty()) {
            throw new AssertionError("expected a diagnostic entry");
        }
        return errors.get(errors.size() - 1);
    }

    @Override
    public long revision() {
        return revision;
    }

    @Override
    public WorldSnapshot snapshot(ViewScope scope) {
        throw new UnsupportedOperationException("input tests only read the world revision");
    }
}
