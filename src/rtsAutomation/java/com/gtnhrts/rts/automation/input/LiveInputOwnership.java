package com.gtnhrts.rts.automation.input;

import com.gtnhrts.rts.api.nav.ControlOwner;
import com.gtnhrts.rts.api.nav.InputEvent;
import com.gtnhrts.rts.api.nav.InputOwner;
import com.gtnhrts.rts.api.nav.PlayerControl;
import com.gtnhrts.rts.api.nav.SyntheticInputPort;
import com.gtnhrts.rts.api.world.WorldQuery;
import com.gtnhrts.rts.core.runtime.TickListener;
import com.gtnhrts.rts.core.runtime.TickPipeline;
import java.util.Objects;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * Installable production component for the P044 input stack. It composes
 * {@link InputBridgeService} (bridge + {@link PlayerTakeoverController} + diagnostics) and owns the
 * per-tick routing refresh that the neutral bridge deliberately does not do on its own:
 *
 * <ul>
 *   <li>Every tick publishes a fresh {@link InputRouteView} (freshness is at most 2 ticks, enforced
 *       by the bridge guard). The route owner is supplied by the host; null means "no world layer"
 *       and fail-closes synthetic input.</li>
 *   <li>The bridge guard tick runs when there is synthetic state to protect (anything held) or a
 *       live AUTO lease to validate. Idle AUTO-without-lease ticks are not guarded: P044 reports a
 *       missing lease as {@code RTS-INT-014 lease-missing}, which would otherwise flood the
 *       diagnostics on every idle tick. Fail-closed behavior is preserved because every
 *       {@code send} re-runs the guard, every held state is guarded on the following tick and route
 *       changes go through {@link InputBridgeService#onOwnerChanged(InputRouteView)}.</li>
 * </ul>
 *
 * <p>Installation is explicit: W7 registers {@link #syntheticInput()}, {@link #ownerSource()} and
 * {@link #diagnostics()} as services and either lets the Forge host drive the tick or calls
 * {@link #install(TickHook)} / {@link #install(TickPipeline)}. {@link #tick(long)} is idempotent
 * per tick, so a Forge ClientTickEvent driver and a TickPipeline driver can coexist without
 * double-advancing state. Nothing here re-arms automation, opens/closes windows or sends clicks;
 * {@link #rearmAfterPlayer(long)} exists only for an explicit W7/UI action (P key, order start).</p>
 */
public final class LiveInputOwnership implements TickListener {
    public static final String NAME = "automation.input";
    public static final String RELEASE_INPUT_DISPOSE = "input-dispose";

    /** Minimal registration seam matching the TickPipeline add/remove contract. */
    public interface TickHook {
        void add(TickListener listener);

        boolean remove(String name);
    }

    private final InputBridgeService service;
    private final PlayerControl control;
    private final Supplier<InputOwner> routeOwner;
    private InputOwner publishedOwner;
    private long routeEpoch;
    private long lastTick = -1L;
    private GuardVerdict lastVerdict = GuardVerdict.allow();
    private TickHook tickHook;
    private boolean disposed;

    public LiveInputOwnership(InputBridgeConfig config, WorldQuery world, PlayerControl control,
            SyntheticKeySender.KeySink keySink, SyntheticMouseSender.MouseSink mouseSink,
            SyntheticLookSender.LookSink lookSink, Supplier<InputOwner> routeOwner,
            Predicate<InputEvent> automatedWindowEsc) {
        this.control = Objects.requireNonNull(control, "control");
        this.routeOwner = Objects.requireNonNull(routeOwner, "routeOwner");
        this.service = new InputBridgeService(config, world, control, keySink, mouseSink, lookSink,
                automatedWindowEsc == null ? event -> false : automatedWindowEsc);
    }

    public LiveInputOwnership(InputBridgeConfig config, WorldQuery world, PlayerControl control,
            SyntheticKeySender.KeySink keySink, SyntheticMouseSender.MouseSink mouseSink,
            SyntheticLookSender.LookSink lookSink, Supplier<InputOwner> routeOwner) {
        this(config, world, control, keySink, mouseSink, lookSink, routeOwner, event -> false);
    }

    /** The sole {@link SyntheticInputPort} instance (P044 bridge). Register it as a service. */
    public SyntheticInputPort syntheticInput() {
        return service.syntheticInput();
    }

    /** Read-only route snapshot source. Register it as a service. */
    public InputOwnerSource ownerSource() {
        return service.ownerSource();
    }

    public InputBridgeDiagnostics diagnostics() {
        return service.diagnostics();
    }

    public InputBridgeService service() {
        return service;
    }

    /** The P044 bridge (pressed registry/withheld lease for diagnostics; ports go through the API). */
    public InputBridge bridge() {
        return service.bridge();
    }

    public PlayerTakeoverController takeover() {
        return service.takeover();
    }

    public PlayerControl control() {
        return control;
    }

    @Override
    public String name() {
        return NAME;
    }

    /** Forwards an observed physical world event to the takeover controller. */
    public void onPhysicalInput(InputEvent event) {
        service.onPhysicalInput(event);
    }

    @Override
    public void onTick(long tick) {
        tick(tick);
    }

    /**
     * Refreshes the route view and runs the guard when needed. Idempotent for a given tick value so
     * both the Forge host tick and an external TickPipeline hook can call it safely.
     */
    public GuardVerdict tick(long tick) {
        if (disposed) {
            return lastVerdict;
        }
        long safeTick = Math.max(0L, tick);
        if (safeTick == lastTick) {
            return lastVerdict;
        }
        lastTick = safeTick;
        publishRoute(safeTick);
        if (guardNeeded()) {
            lastVerdict = service.onTick(safeTick);
        }
        return lastVerdict;
    }

    public long lastTick() {
        return lastTick;
    }

    public GuardVerdict lastVerdict() {
        return lastVerdict;
    }

    /** Releases every synthetic key/button; never changes ownership or re-arms automation. */
    public void releaseAll(String reason) {
        service.syntheticInput().releaseAll(reason);
    }

    /**
     * Explicit player-requested re-arm (W7's P key / "start order" action). Never called by the
     * input layer itself and never resumes a previous task: it only lets P019 move PLAYER or
     * WAITING_PLAYER back to AUTO, after which the scheduler must re-check and acquire a new lease.
     *
     * @return true when the control owner is AUTO afterwards
     */
    public boolean rearmAfterPlayer(long tick) {
        if (disposed) {
            return false;
        }
        ControlOwner owner = control.owner();
        if (owner != ControlOwner.PLAYER && owner != ControlOwner.WAITING_PLAYER) {
            return false;
        }
        control.requestAutoAfterPlayer(Math.max(0L, tick));
        if (control.owner() != ControlOwner.AUTO) {
            return false;
        }
        service.onOwnerChanged(resolveRoute(Math.max(0L, tick)));
        return true;
    }

    /** Registers this component as a tick listener; dispose() removes it again. */
    public void install(TickHook hook) {
        Objects.requireNonNull(hook, "hook");
        if (disposed) {
            throw new IllegalStateException("input ownership is disposed");
        }
        if (this.tickHook == hook) {
            return;
        }
        if (this.tickHook != null) {
            throw new IllegalStateException("input ownership is already installed");
        }
        hook.add(this);
        this.tickHook = hook;
    }

    /** Convenience overload for W7's TickPipeline (add(TickListener) / remove(name)). */
    public void install(TickPipeline pipeline) {
        Objects.requireNonNull(pipeline, "pipeline");
        install(new TickHook() {
            @Override
            public void add(TickListener listener) {
                pipeline.add(listener);
            }

            @Override
            public boolean remove(String name) {
                return pipeline.remove(name);
            }
        });
    }

    public boolean installedExternally() {
        return tickHook != null;
    }

    /**
     * Re-publishes the current route owner immediately without advancing the tick or running the
     * guard. The Forge host calls this when a window opens/closes (GuiOpenEvent fires before
     * {@code Minecraft.currentScreen} flips), so the route the next scheduler tick observes already
     * reflects the new screen state. The view tick never moves backwards.
     */
    public void refreshRoute(long tick) {
        if (disposed) {
            return;
        }
        publishRoute(Math.max(Math.max(0L, tick), lastTick));
    }

    /**
     * Fails closed and releases synthetic state. Removes the tick hook, marks the route unavailable
     * and releases everything; does not resume automation. W7 is responsible for stopping the
     * scheduler/module as well.
     */
    public void dispose() {
        if (disposed) {
            return;
        }
        disposed = true;
        TickHook hook = tickHook;
        tickHook = null;
        if (hook != null) {
            try {
                hook.remove(NAME);
            } catch (RuntimeException ignored) {
                // Removal failure must not keep synthetic input alive.
            }
        }
        try {
            service.onOwnerChanged((InputRouteView) null);
        } catch (RuntimeException ignored) {
            // Still release below.
        }
        service.syntheticInput().releaseAll(RELEASE_INPUT_DISPOSE);
    }

    private boolean guardNeeded() {
        if (!service.bridge().registry().isEmpty()) {
            return true;
        }
        try {
            if (control.owner() != ControlOwner.AUTO) {
                return false;
            }
            return control.state() != null && control.state().lease() != null;
        } catch (RuntimeException unavailable) {
            return true;
        }
    }

    private void publishRoute(long tick) {
        InputOwner owner = resolveOwner();
        if (owner == null) {
            if (publishedOwner != null) {
                publishedOwner = null;
                service.onOwnerChanged((InputRouteView) null);
            }
            return;
        }
        if (publishedOwner != owner) {
            publishedOwner = owner;
            routeEpoch++;
        }
        service.onOwnerChanged(InputRouteView.of(owner, routeEpoch, tick));
    }

    private InputRouteView resolveRoute(long tick) {
        InputOwner owner = resolveOwner();
        if (owner == null) {
            return null;
        }
        return InputRouteView.of(owner, routeEpoch, tick);
    }

    private InputOwner resolveOwner() {
        try {
            return routeOwner.get();
        } catch (RuntimeException unavailable) {
            return null;
        }
    }
}
