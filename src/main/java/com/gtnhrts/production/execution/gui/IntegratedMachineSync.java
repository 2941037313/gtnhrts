package com.gtnhrts.production.execution.gui;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.building.topdown.platform.server.LocalWindowSync;
import com.gtnhrts.production.execution.HeadlessContainerHelper;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.TickEvent;
import cpw.mods.fml.common.network.FMLNetworkEvent;
import net.minecraft.client.Minecraft;
import net.minecraft.client.network.NetHandlerPlayClient;
import net.minecraft.inventory.Container;
import net.minecraft.network.play.server.S2FPacketSetSlot;
import net.minecraft.network.play.server.S30PacketWindowItems;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/** One read-only refresh of the local player's current machine. Only the client tick may act on it. */
public final class IntegratedMachineSync {
    public enum Status { WAITING, APPLIED, INVALID }
    private static final AtomicReference<Request> active = new AtomicReference<>();

    // Capture identity on the client. The server tick never reads a client inventory, player or world.
    private record Target(Object world, Object player, NetHandlerPlayClient link, Container window, LocalWindowSync sync) {
        boolean current(Minecraft mc) {
            return mc != null && mc.isIntegratedServerRunning() && mc.theWorld == world && mc.thePlayer == player
                    && mc.getNetHandler() == link && LocalWindowSync.isLocal(link.getNetworkManager())
                    && sync.matches(mc.getIntegratedServer(), mc.thePlayer, window)
                    && !HeadlessContainerHelper.isPlayerOwnedWindow(mc) && !ClickReceipts.live().unsettled();
        }
    }

    /** null denotes multiplayer. A failed local request cannot authorize a fallback based on stale slots. */
    public static Request request(Minecraft mc, Container window) {
        if (mc == null || !mc.isIntegratedServerRunning()) return null;
        var player = mc.thePlayer;
        if (mc.getIntegratedServer() == null || mc.theWorld == null || player == null || player.getUniqueID() == null
                || mc.getNetHandler() == null || window == null || window.windowId <= 0 || window == player.inventoryContainer)
            return new Request(null);
        var target = new Target(mc.theWorld, player, mc.getNetHandler(), window,
                new LocalWindowSync(mc.getIntegratedServer(), player, window));
        var request = new Request(target);
        if (target.current(mc)) active.set(request);
        return request;
    }

    public static final class Request {
        private final Target target;
        private final long started = System.nanoTime();
        private volatile S30PacketWindowItems contents;
        private volatile S2FPacketSetSlot cursor;
        private volatile boolean windowApplied, cursorApplied;
        private int polls;

        private Request(Target target) { this.target = target; }
        private boolean expired() { return System.nanoTime() - started > TimeUnit.SECONDS.toNanos(6); }

        public void cancel() { active.compareAndSet(this, null); }

        /** Consume a complete pair exactly once, in the same client window and session. */
        public Status poll(Minecraft mc) {
            if (active.get() != this) return Status.INVALID;
            if (expired() || ++polls > ClickReceipts.TIMEOUT || !target.current(mc)) {
                cancel();
                return Status.INVALID;
            }
            if (!cursorApplied) return Status.WAITING;
            return active.compareAndSet(this, null) ? Status.APPLIED : Status.INVALID;
        }

        private boolean expect(S30PacketWindowItems contents, S2FPacketSetSlot cursor) {
            this.contents = contents;
            this.cursor = cursor;
            return active.get() == this && !expired();
        }
    }

    @SubscribeEvent
    public void onServerTick(TickEvent.ServerTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;
        Request request = active.get();
        if (request == null) return;
        if (request.expired()) {
            request.cancel();
            return;
        }
        if (request.contents != null) return;
        try {
            if (request.target.sync.send(request::expect)) return;
        } catch (RuntimeException | LinkageError unavailable) {
            GtnhRtsMod.LOG.warn("Cannot refresh local machine window {}", request.target.sync.windowId(), unavailable);
        }
        request.cancel();
    }

    @SubscribeEvent
    public void onDisconnect(FMLNetworkEvent.ClientDisconnectionFromServerEvent event) {
        Request request = active.get();
        if (request != null && request.target.link.getNetworkManager() == event.manager) request.cancel();
    }

    /** Called after vanilla has applied each packet. No inventory reads or writes in these hooks. */
    public static void windowApplied(Object link, Object owner, int number, S30PacketWindowItems packet) {
        Request request = active.get();
        if (request == null || packet == null || packet != request.contents) return;
        Target target = request.target;
        if (link != target.link || owner != target.window || number != target.sync.windowId()) request.cancel();
        else request.windowApplied = true;
    }

    public static void cursorApplied(Object link, Object owner, S2FPacketSetSlot packet) {
        Request request = active.get();
        if (request == null || packet == null || packet != request.cursor) return;
        if (!request.windowApplied || link != request.target.link || owner != request.target.window) request.cancel();
        else request.cursorApplied = true;
    }
}
