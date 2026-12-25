package com.gtnhrts.rts.automation.interact.window;

import com.gtnhrts.rts.api.interact.*;
import com.gtnhrts.rts.api.world.Confidence;
import com.gtnhrts.rts.api.world.Observation;
import com.gtnhrts.rts.automation.storage.vanilla.*;
import java.util.*;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.gui.inventory.GuiContainer;
import net.minecraft.inventory.Container;
import net.minecraft.world.World;

/**
 * The only class allowed to touch Minecraft GUI/controller state. Read-only live projections use the
 * P034 vanilla reader; activation and clicks go through public client controller APIs only.
 * Supported targets are the five vanilla external containers. Modded window adapters are not guessed.
 *
 * IMPORTANT evidence boundary: Minecraft exposes immediate client-side inventory prediction, not a
 * trustworthy server transaction acknowledgement through this bridge API. Therefore clickOutcome is
 * deliberately always empty: the executor keeps the click provisional/UNKNOWN, then times it out.
 * This bridge can transmit a click but never reports ACCEPTED/PARTIAL/REJECTED from predicted state.
 */
public final class McWindowGameBridge implements WindowGameBridge {
    private final Minecraft minecraft;
    private final VanillaWindowReader windowReader = new VanillaWindowReader();
    private boolean activationSent;
    private long activatedSeq = -1L;
    private InteractionTarget activatedTarget;
    private GuiScreen screenBeforeActivation;
    private boolean ownsCurrent;
    private int activeWindowId;

    private static final class Live {
        final int windowId; final List<WindowSlot> slots; final CursorView cursor; final long tick;
        Live(int windowId, List<WindowSlot> slots, CursorView cursor, long tick) {
            this.windowId = windowId; this.slots = List.copyOf(slots); this.cursor = cursor; this.tick = tick;
        }
    }

    public McWindowGameBridge() { this(Minecraft.getMinecraft()); }
    /** Injectable Minecraft handle for client wiring; null is fail-closed for every world operation. */
    public McWindowGameBridge(Minecraft minecraft) { this.minecraft = minecraft; }

    private static VanillaKind vanillaKind(String containerType) {
        if (containerType == null) return null;
        for (VanillaKind kind : VanillaKind.values()) if (kind != VanillaKind.PLAYER && kind.containerType().equals(containerType)) return kind;
        return null;
    }
    private static long worldTick(World world) { return world == null ? 0L : Math.max(0L, world.getTotalWorldTime()); }
    private boolean clientReady() {
        return minecraft != null && minecraft.theWorld != null && minecraft.thePlayer != null
                && minecraft.playerController != null && minecraft.theWorld.isRemote && minecraft.currentScreen != null
                && minecraft.currentScreen instanceof GuiContainer;
    }
    private Live readLive(VanillaKind kind) {
        if (!clientReady() || kind == null) return null;
        try {
            Minecraft mc = minecraft;
            if (!(mc.currentScreen instanceof GuiContainer screen)) return null;
            Container container = screen.inventorySlots;
            if (container == null || container.windowId <= 0 || mc.thePlayer.openContainer != container) return null;
            long tick = worldTick(mc.theWorld);
            VanillaWindowReader.WindowRead read = windowReader.readContainer(container, kind, tick);
            if (read.slots().size() != kind.windowSlots()) return null;
            CursorView cursor = windowReader.readCursor(mc.thePlayer.inventory.getItemStack());
            return new Live(container.windowId, read.slots(), cursor, tick);
        } catch (RuntimeException unavailable) {
            return null;
        }
    }
    private static WindowSnapshot noWindow(InteractionTarget target, long tick) {
        WindowIdentity identity = new WindowIdentity(target.pos(), target.expectedType(), 0, 0L, 0, "");
        return new WindowSnapshot(identity, List.of(), new CursorView("", 0), false,
                new Observation(tick, 0L, "mc-window-bridge", Confidence.UNKNOWN));
    }
    @Override public Optional<TargetFacts> inspectTarget(InteractionTarget target) {
        if (target == null || minecraft == null || minecraft.theWorld == null || minecraft.thePlayer == null
                || minecraft.playerController == null || !minecraft.theWorld.isRemote) return Optional.empty();
        VanillaKind kind = vanillaKind(target.expectedType());
        if (kind == null) return Optional.empty();
        try {
            Minecraft mc = minecraft;
            World world = mc.theWorld;
            if (world.provider == null || world.provider.dimensionId != target.pos().dimension()
                    || mc.thePlayer.dimension != target.pos().dimension()) return Optional.empty();
            int x = target.pos().pos().x(), y = target.pos().pos().y(), z = target.pos().pos().z();
            if (!world.blockExists(x, y, z)) return Optional.empty();
            VanillaContainerLookup.LookupResult result = VanillaContainerLookup.client().resolve(
                    new VanillaStorageIds.BlockKey("p041-window", kind, target.pos().dimension(), x, y, z), worldTick(world));
            boolean matched = kind == VanillaKind.DOUBLE_CHEST ? result.status() == VanillaContainerLookup.Status.DOUBLE
                    : result.status() == VanillaContainerLookup.Status.FOUND;
            if (!matched) return Optional.empty();
            double dx = x + 0.5D - mc.thePlayer.posX;
            double dy = y + 0.5D - (mc.thePlayer.posY + mc.thePlayer.getEyeHeight());
            double dz = z + 0.5D - mc.thePlayer.posZ;
            long distanceMm = Math.round(Math.sqrt(dx * dx + dy * dy + dz * dz) * 1000.0D);
            return Optional.of(new TargetFacts(true, kind.containerType(), distanceMm));
        } catch (RuntimeException unavailable) { return Optional.empty(); }
    }
    @Override public String layoutDigestFor(InteractionTarget target) {
        VanillaKind kind = vanillaKind(target == null ? null : target.expectedType());
        if (kind == null) throw new IllegalArgumentException("RTS-INT-016");
        return VanillaSlotLayouts.expectedLayoutDigest(kind);
    }
    @Override public void activate(InteractionTarget target, long openSeq) {
        if (target == null || openSeq < 0L) throw new IllegalArgumentException("RTS-INT-016");
        VanillaKind kind = vanillaKind(target.expectedType());
        if (kind == null || minecraft == null || minecraft.playerController == null || minecraft.thePlayer == null
                || minecraft.theWorld == null || !minecraft.theWorld.isRemote) throw new IllegalStateException("RTS-INT-016");
        int x = target.pos().pos().x(), y = target.pos().pos().y(), z = target.pos().pos().z();
        // Only verified vanilla container blocks reach here. Null held stack prevents item/block-use fallback.
        net.minecraft.util.Vec3 hit = net.minecraft.util.Vec3.createVectorHelper(x + 0.5D, y + 0.5D, z + 0.5D);
        boolean accepted;
        try {
            accepted = minecraft.playerController.onPlayerRightClick(minecraft.thePlayer, minecraft.theWorld, null,
                    x, y, z, target.face().ordinal(), hit);
        } catch (RuntimeException failure) { throw new IllegalStateException("RTS-INT-001", failure); }
        if (!accepted) throw new IllegalStateException("RTS-INT-001");
        screenBeforeActivation = minecraft.currentScreen;
        activationSent = true; activatedSeq = openSeq; activatedTarget = target; ownsCurrent = false; activeWindowId = 0;
    }
    @Override public WindowSnapshot readSnapshot(InteractionTarget target, long openSeq) {
        if (target == null) throw new IllegalArgumentException("RTS-INT-016");
        VanillaKind kind = vanillaKind(target.expectedType());
        long tick = minecraft == null ? 0L : worldTick(minecraft.theWorld);
        if (kind == null || minecraft == null) return noWindow(target, tick);
        if (!clientReady()) { ownsCurrent = false; activeWindowId = 0; return noWindow(target, tick); }
        Live live = readLive(kind);
        if (live == null) { ownsCurrent = false; activeWindowId = 0; return noWindow(target, tick); }
        if (activationSent && activatedSeq == openSeq && !ownsCurrent && minecraft.currentScreen != screenBeforeActivation) {
            ownsCurrent = true; activeWindowId = live.windowId;
        }
        if (ownsCurrent && (live.windowId != activeWindowId || activatedSeq != openSeq)) { ownsCurrent = false; activeWindowId = 0; }
        boolean ours = ownsCurrent && activationSent && activatedSeq == openSeq && live.windowId == activeWindowId &&
                activatedTarget != null && target.pos().equals(activatedTarget.pos()) && target.expectedType().equals(kind.containerType());
        WindowIdentity identity = new WindowIdentity(target.pos(), kind.containerType(), live.windowId,
                ours ? openSeq : 0L, live.slots.size(), VanillaSlotLayouts.expectedLayoutDigest(kind));
        return new WindowSnapshot(identity, live.slots, live.cursor, ours,
                new Observation(tick, 0L, "mc-window-bridge", ours ? Confidence.OBSERVED : Confidence.UNKNOWN));
    }
    @Override public boolean windowOwnedBy(WindowIdentity identity) {
        if (identity == null || identity.windowId() <= 0 || !activationSent || !ownsCurrent || activatedTarget == null) return false;
        VanillaKind kind = vanillaKind(identity.containerType());
        if (kind == null || !activatedTarget.pos().equals(identity.target()) || activatedSeq != identity.openSeq()
                || identity.windowId() != activeWindowId) return false;
        Live live = readLive(kind);
        return live != null && live.windowId == activeWindowId && live.slots.size() == identity.slotCount()
                && VanillaSlotLayouts.expectedLayoutDigest(kind).equals(identity.layoutDigest());
    }
    @Override public void sendClick(ClickOp op) {
        if (op == null || !windowOwnedBy(op.expectedWindow())) throw new IllegalStateException("RTS-INT-011");
        VanillaKind kind = vanillaKind(op.expectedWindow().containerType());
        if (kind == null) throw new IllegalArgumentException("RTS-INT-016");
        if (op.kind() == ClickKind.DROP) throw new UnsupportedOperationException("RTS-INT-016");
        Live before = readLive(kind);
        if (before == null || before.windowId != op.expectedWindow().windowId()) throw new IllegalStateException("RTS-INT-006");
        final int mode;
        switch (op.kind()) {
            case PICKUP, PLACE -> mode = 0;
            case QUICK_MOVE -> mode = 1;
            case SWAP_HOTBAR -> mode = 2;
            case PICKUP_ALL -> mode = 6;
            default -> throw new IllegalArgumentException("RTS-INT-016");
        }
        minecraft.playerController.windowClick(before.windowId, op.slot(), op.button(), mode, minecraft.thePlayer);
    }
    @Override public Optional<ClickOutcome> clickOutcome(ClickOp op) {
        // Deliberately unconfirmed: no public bridge-grade server acknowledgement exists here.
        // Client prediction (immediate or persisted for ticks) is never promoted to ACCEPTED/PARTIAL.
        return Optional.empty();
    }
    @Override public void closeOwnedWindow(WindowIdentity identity) {
        if (!windowOwnedBy(identity) || minecraft == null || minecraft.thePlayer == null) throw new IllegalStateException("RTS-INT-011");
        if (minecraft.thePlayer.inventory.getItemStack() != null) throw new IllegalStateException("RTS-INT-010");
        try { minecraft.thePlayer.closeScreen(); }
        catch (RuntimeException failure) { throw new IllegalStateException("RTS-INT-001", failure); }
        ownsCurrent = false; activationSent = false; activeWindowId = 0;
    }
}
