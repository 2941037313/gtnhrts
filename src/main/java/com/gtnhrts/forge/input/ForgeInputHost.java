package com.gtnhrts.forge.input;

import com.gtnhrts.rts.api.nav.InputOwner;
import com.gtnhrts.rts.api.nav.PlayerControl;
import com.gtnhrts.rts.api.nav.SyntheticInputPort;
import com.gtnhrts.rts.api.world.WorldQuery;
import com.gtnhrts.rts.automation.input.ForgeInputAdapter;
import com.gtnhrts.rts.automation.input.InputBridgeDiagnostics;
import com.gtnhrts.rts.automation.input.InputOwnerSource;
import com.gtnhrts.rts.automation.input.LiveInputOwnership;
import com.gtnhrts.rts.automation.input.PhysicalInputPolicy;
import cpw.mods.fml.common.FMLCommonHandler;
import cpw.mods.fml.common.eventhandler.EventPriority;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.InputEvent;
import cpw.mods.fml.common.gameevent.TickEvent;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiDownloadTerrain;
import net.minecraft.client.gui.GuiWinGame;
import net.minecraft.client.multiplayer.GuiConnecting;
import net.minecraftforge.client.event.GuiOpenEvent;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.world.WorldEvent;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.lwjgl.input.Keyboard;
import org.lwjgl.input.Mouse;

/**
 * Forge 1.7.10 client event host for the P044 input stack (W1b).
 *
 * <p>Read-only observer: it never cancels or consumes an event, never closes or opens a window and
 * never sends GUI clicks. It binds the P044 sinks to the real Forge/LWJGL state and forwards
 * world-layer physical input to {@link ForgeInputAdapter} / {@link LiveInputOwnership}.</p>
 *
 * <p>Event coverage and known 1.7.10 limits:</p>
 * <ul>
 *   <li>{@code InputEvent.KeyInputEvent} / {@code MouseInputEvent} fire only while
 *       {@code currentScreen == null} (or {@code allowUserInput}); container screens receive no
 *       Forge input event. World-layer physical movement/mouse input is observed here; input inside
 *       an open container cannot be observed, so Esc inside an automation container is NOT
 *       intercepted in this step. Emergency paths: close the screen then Shift+P, or the in-UI
 *       stop command.</li>
 *   <li>{@code GuiOpenEvent} classifies windows: the injected auto-window probe (W7: e.g.
 *       {@code WindowExecutor::automationOwnsOrOpeningWindow}) marks an automation-owned window;
 *       any other window, and any window opened while another screen is already showing, is
 *       treated as player-owned: AUTO yields to WAITING_PLAYER/GUI_OPEN and all synthetic input is
 *       released in the same tick. Closing a window never resumes automation.</li>
 *   <li>Vanilla transient screens ({@code GuiDownloadTerrain} on every world join / dimension
 *       change, {@code GuiConnecting}, {@code GuiWinGame}) are neither auto nor player windows:
 *       they never change ownership and the route stays WORLD, so joining a fresh world keeps
 *       AUTO; a screen closed later still never resumes automation by itself.</li>
 *   <li>{@code TickEvent.ClientTickEvent} (END, LOW priority so R2's tick counter has already
 *       advanced) refreshes the P044 route view and runs the guard.</li>
 *   <li>{@code WorldEvent.Unload} (client world) and explicit {@link #onWorldExit()} request
 *       WORLD_EXIT and release all synthetic input.</li>
 * </ul>
 *
 * <p>W7 wiring (see also W1b report):</p>
 * <pre>
 * PhysicalInputPolicy policy = ForgeInputConfig.resolve(mc.gameSettings, Set.of(commanderCode, buildCode, pauseCode));
 * ForgeInputHost host = ForgeInputHost.install(policy, control, worldQuery,
 *         autoWindowProbe, ticker::tick);
 * services.register(SyntheticInputPort.class, host.syntheticInput(), owner);
 * services.register(InputOwnerSource.class, host.ownerSource(), owner);
 * // optional: services.register(InputBridgeDiagnostics.class, host.diagnostics(), owner);
 * // world exit / module disable: host.onWorldExit(); host.dispose();
 * // PLAYER/WAITING_PLAYER re-arm (P key / explicit order start): host.live().rearmAfterPlayer(tick);
 * </pre>
 *
 * <p>{@code autoWindowProbe} must be true exactly while the automation owns or is opening its own
 * server window (W1a {@code WindowExecutor.automationOwnsOrOpeningWindow()}); the probe should be
 * evaluated against the current executor, and an exception is treated as "not automation".</p>
 */
public final class ForgeInputHost {
    private static final Logger LOGGER = LogManager.getLogger("gtnhrts.r2.input");

    private final ForgeInputAdapter adapter;
    private final LiveInputOwnership live;
    private final LongSupplier tickClock;
    private long lastClock;
    private boolean registered;
    private boolean disposed;

    private ForgeInputHost(PhysicalInputPolicy policy, PlayerControl control, WorldQuery world,
            BooleanSupplier autoWindowProbe, LongSupplier tickClock) {
        Objects.requireNonNull(policy, "policy");
        Objects.requireNonNull(control, "control");
        Objects.requireNonNull(world, "world");
        Objects.requireNonNull(autoWindowProbe, "autoWindowProbe");
        this.tickClock = Objects.requireNonNull(tickClock, "tickClock");
        this.live = new LiveInputOwnership(policy.bridgeConfig(ForgeInputSinks::mainThreadCheck), world, control,
                ForgeInputSinks.liveKeySink(), ForgeInputSinks.liveMouseSink(), ForgeInputSinks.liveLookSink(),
                this::routeOwner, event -> false);
        this.adapter = new ForgeInputAdapter(policy, live, autoWindowProbe);
    }

    /** Builds a host without registering it on the Forge buses. */
    public static ForgeInputHost create(PhysicalInputPolicy policy, PlayerControl control, WorldQuery world,
            BooleanSupplier autoWindowProbe, LongSupplier tickClock) {
        return new ForgeInputHost(policy, control, world, autoWindowProbe, tickClock);
    }

    /**
     * Builds a host and registers it on both the FML bus (input/tick events) and the Forge event bus
     * (GuiOpenEvent/WorldEvent.Unload). Must be called on the client thread after R2's boot has
     * registered the world/tick bridges; call {@link #dispose()} on module disable or shutdown.
     */
    public static ForgeInputHost install(PhysicalInputPolicy policy, PlayerControl control, WorldQuery world,
            BooleanSupplier autoWindowProbe, LongSupplier tickClock) {
        ForgeInputHost host = create(policy, control, world, autoWindowProbe, tickClock);
        host.register();
        return host;
    }

    /** Registers the event handlers; idempotent. */
    public ForgeInputHost register() {
        if (disposed) {
            throw new IllegalStateException("input host is disposed");
        }
        if (registered) {
            return this;
        }
        FMLCommonHandler.instance().bus().register(this);
        MinecraftForge.EVENT_BUS.register(this);
        registered = true;
        return this;
    }

    /**
     * Unregisters the event handlers, requests WORLD_EXIT (release + WAITING_PLAYER/WORLD_EXIT; never
     * resumes), marks the route unavailable and releases all synthetic input. Idempotent.
     */
    public void dispose() {
        if (disposed) {
            return;
        }
        disposed = true;
        if (registered) {
            try {
                FMLCommonHandler.instance().bus().unregister(this);
            } catch (RuntimeException ignored) {
                // Continue: input must still be released.
            }
            try {
                MinecraftForge.EVENT_BUS.unregister(this);
            } catch (RuntimeException ignored) {
                // Continue: input must still be released.
            }
            registered = false;
        }
        try {
            adapter.onWorldExit(now());
        } catch (RuntimeException failure) {
            warn("dispose", failure);
        }
        live.dispose();
    }

    /**
     * Explicit world-exit hook for W7 (in addition to the WorldEvent.Unload subscription). Safe to
     * call more than once: P019 treats a repeated WORLD_EXIT as a no-op and release is idempotent.
     */
    public void onWorldExit() {
        if (disposed) {
            return;
        }
        try {
            adapter.onWorldExit(now());
        } catch (RuntimeException failure) {
            warn("worldExit", failure);
        }
    }

    // ---- Forge event handlers (observe only; never cancel, never consume) ----

    @SubscribeEvent(priority = EventPriority.LOW)
    public void onClientTick(TickEvent.ClientTickEvent event) {
        if (disposed || event == null || event.phase != TickEvent.Phase.END) {
            return;
        }
        try {
            adapter.onTick(now());
        } catch (RuntimeException failure) {
            warn("tick", failure);
        }
    }

    @SubscribeEvent
    public void onKeyInput(InputEvent.KeyInputEvent event) {
        if (disposed || event == null) {
            return;
        }
        try {
            Minecraft minecraft = Minecraft.getMinecraft();
            if (!worldLayer(minecraft)) {
                return;
            }
            adapter.onPhysicalKey(now(), Keyboard.getEventKey(), Keyboard.getEventKeyState(),
                    Keyboard.isRepeatEvent());
        } catch (RuntimeException failure) {
            warn("keyInput", failure);
        }
    }

    @SubscribeEvent
    public void onMouseInput(InputEvent.MouseInputEvent event) {
        if (disposed || event == null) {
            return;
        }
        try {
            Minecraft minecraft = Minecraft.getMinecraft();
            if (!worldLayer(minecraft)) {
                return;
            }
            int button = Mouse.getEventButton();
            if (button >= 0) {
                adapter.onPhysicalMouseButton(now(), button, Mouse.getEventButtonState());
            } else {
                adapter.onPhysicalMouseMove(now(), Mouse.getEventDX(), Mouse.getEventDY());
            }
        } catch (RuntimeException failure) {
            warn("mouseInput", failure);
        }
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public void onGuiOpen(GuiOpenEvent event) {
        // LOWEST runs after every other GuiOpenEvent listener, so the final event.gui/cancel state
        // is observed; a cancelled open means no screen will appear and nothing may yield.
        if (disposed || event == null || event.isCanceled()) {
            return;
        }
        try {
            Minecraft minecraft = Minecraft.getMinecraft();
            if (minecraft == null || minecraft.theWorld == null || minecraft.thePlayer == null) {
                // Menus/loading screens without a world never take ownership from automation.
                return;
            }
            if (event.gui == null) {
                adapter.onWindowClosed(now());
                return;
            }
            if (event.gui == minecraft.currentScreen) {
                // Re-displaying the same screen changes nothing.
                return;
            }
            if (transientScreen(event.gui)) {
                adapter.onTransientWindowOpened(now());
                return;
            }
            adapter.onWindowOpened(now());
        } catch (RuntimeException failure) {
            warn("guiOpen", failure);
        }
    }

    @SubscribeEvent(priority = EventPriority.LOW)
    public void onWorldUnload(WorldEvent.Unload event) {
        if (disposed || event == null || event.world == null || !event.world.isRemote) {
            return;
        }
        onWorldExit();
    }

    // ---- W7-facing ports ----

    /** The installable P044 component; register its ports as services. */
    public LiveInputOwnership live() {
        return live;
    }

    public ForgeInputAdapter adapter() {
        return adapter;
    }

    public SyntheticInputPort syntheticInput() {
        return live.syntheticInput();
    }

    public InputOwnerSource ownerSource() {
        return live.ownerSource();
    }

    public InputBridgeDiagnostics diagnostics() {
        return live.diagnostics();
    }

    public boolean isRegistered() {
        return registered;
    }

    public boolean isDisposed() {
        return disposed;
    }

    private InputOwner routeOwner() {
        Minecraft minecraft = Minecraft.getMinecraft();
        if (minecraft == null || minecraft.theWorld == null || minecraft.thePlayer == null) {
            return null;
        }
        return adapter.routeOwner(true);
    }

    private static boolean worldLayer(Minecraft minecraft) {
        return minecraft != null && minecraft.currentScreen == null && minecraft.thePlayer != null
                && minecraft.theWorld != null && minecraft.inGameHasFocus;
    }

    /** Vanilla loading/credits screens that are not windows the player opened. */
    static boolean transientScreen(Object gui) {
        return gui instanceof GuiDownloadTerrain || gui instanceof GuiConnecting || gui instanceof GuiWinGame;
    }

    private long now() {
        try {
            long value = tickClock.getAsLong();
            if (value >= lastClock) {
                lastClock = value;
            }
            return lastClock;
        } catch (RuntimeException unavailable) {
            return lastClock;
        }
    }

    private static void warn(String phase, RuntimeException failure) {
        try {
            LOGGER.warn("R2 input {} boundary failure {}", phase,
                    failure == null ? "unknown" : failure.getClass().getName());
        } catch (RuntimeException ignored) {
            // Logging must never break the input boundary.
        }
    }
}
