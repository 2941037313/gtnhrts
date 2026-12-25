package com.gtnhrts.rts.automation.input;

import com.gtnhrts.rts.api.nav.ControlLease;
import com.gtnhrts.rts.api.nav.ControlOwner;
import com.gtnhrts.rts.api.nav.InputEvent;
import com.gtnhrts.rts.api.nav.InputOwner;
import com.gtnhrts.rts.api.nav.PlayerControl;
import com.gtnhrts.rts.api.nav.SyntheticInputPort;
import com.gtnhrts.rts.api.world.WorldQuery;
import java.util.Objects;
import java.util.function.Predicate;

/**
 * Composition/forwarding facade for main: injects neutral input sinks, forwards physical events
 * and owner-route changes, and exposes the sole SyntheticInputPort. No Minecraft/Forge class is
 * referenced here; the host adapter binds real threads/keybindings/view sinks outside this package.
 */
public final class InputBridgeService implements PhysicalInputListener {
    private final PlayerControl control;
    private final InputBridgeDiagnostics diagnostics;
    private final MutableOwnerSource ownerSource = new MutableOwnerSource();
    private final InputBridge bridge;
    private final PlayerTakeoverController takeover;

    public InputBridgeService(InputBridgeConfig config, WorldQuery world, PlayerControl control,
            SyntheticKeySender.KeySink keySink, SyntheticMouseSender.MouseSink mouseSink,
            SyntheticLookSender.LookSink lookSink, Predicate<InputEvent> automatedWindowEsc) {
        this.control = Objects.requireNonNull(control, "control");
        Objects.requireNonNull(world, "world");
        Objects.requireNonNull(config, "config");
        this.diagnostics = new InputBridgeDiagnostics();
        this.bridge = InputBridge.create(config, world, ownerSource, keySink, mouseSink, lookSink, diagnostics);
        this.takeover = new PlayerTakeoverController(control, bridge, diagnostics, new ImeYieldPolicy(),
                automatedWindowEsc);
    }

    public InputBridgeService(InputBridgeConfig config, WorldQuery world, PlayerControl control,
            SyntheticKeySender.KeySink keySink, SyntheticMouseSender.MouseSink mouseSink,
            SyntheticLookSender.LookSink lookSink) {
        this(config, world, control, keySink, mouseSink, lookSink, event -> false);
    }

    public SyntheticInputPort syntheticInput() {
        return bridge;
    }

    public InputBridge bridge() {
        return bridge;
    }

    public InputOwnerSource ownerSource() {
        return ownerSource;
    }

    public InputBridgeDiagnostics diagnostics() {
        return diagnostics;
    }

    public PlayerTakeoverController takeover() {
        return takeover;
    }

    @Override
    public void onPhysicalInput(InputEvent event) {
        takeover.onPhysicalInput(event);
    }

    /** Main reports the current P107 route snapshot; absent/null means unavailable (fail-closed). */
    public void onOwnerChanged(InputRouteView view) {
        InputRouteView normalized = view == null ? InputRouteView.unavailable() : view;
        ownerSource.set(normalized);
        if (normalized.available() && normalized.owner() == InputOwner.WORLD) {
            return;
        }
        if (control.owner() == ControlOwner.AUTO) {
            Long leaseId = null;
            long revision = 0L;
            try {
                ControlLease lease = control.state() == null ? null : control.state().lease();
                if (lease != null) {
                    leaseId = lease.leaseId();
                    revision = lease.worldRevision();
                }
            } catch (RuntimeException ignored) {
                // Diagnostic remains best-effort.
            }
            diagnostics.recordError(InputBridgeDiagnostics.OWNERSHIP_CONFLICT, normalized.tick(), null,
                    normalized.available() ? normalized.owner() : null, leaseId, revision, "owner-change");
        }
        bridge.releaseAll("owner-change");
    }

    public void onOwnerChanged(InputOwner owner, long epoch, long tick) {
        onOwnerChanged(owner == null ? InputRouteView.unavailable() : InputRouteView.of(owner, epoch, tick));
    }

    /** Main calls once per tick; any denied guard releases synthetic keys immediately. */
    public GuardVerdict onTick(long tick) {
        return bridge.onTick(tick, control);
    }

    private static final class MutableOwnerSource implements InputOwnerSource {
        private volatile InputRouteView view = InputRouteView.unavailable();

        @Override
        public InputRouteView current() {
            return view;
        }

        void set(InputRouteView next) {
            this.view = next;
        }
    }
}
