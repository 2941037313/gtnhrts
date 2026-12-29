package com.gtnhrts.rts.automation.interact.window;

import com.gtnhrts.rts.api.interact.*;
import com.gtnhrts.rts.api.world.Confidence;
import com.gtnhrts.rts.api.world.Observation;
import com.gtnhrts.rts.autocore.window.ClickReceiptObserver;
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
 * Supported targets are the vanilla external containers plus the vanilla crafting table (3x3).
 *
 * <p>Click receipts are evidence-based, never predicted: {@link #sendClick(ClickOp)} arms a
 * {@link ClickReceiptObserver} and dispatches the click through {@link WindowReceiptHook}; the
 * mixin-observed C0E/S32/S30/S2F packets are compared with a main-thread readback in
 * {@link #clickOutcome(ClickOp)}. A click only becomes ACCEPTED/PARTIAL/REJECTED on matching server
 * evidence; otherwise {@code clickOutcome} stays empty and the executor times it out. The bridge
 * never re-sends a click and never promotes client prediction to a confirmation.
 */
public final class McWindowGameBridge implements WindowGameBridge {
    private final Minecraft minecraft;
    private final VanillaWindowReader windowReader = new VanillaWindowReader();
    private final ClickReceiptObserver receipts;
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
    public McWindowGameBridge(Minecraft minecraft) { this(minecraft, ClickReceiptObserver.DEFAULT_TIMEOUT_TICKS); }
    /** Injectable receipt timeout so tests and wiring can align it with the executor click timeout. */
    public McWindowGameBridge(Minecraft minecraft, long receiptTimeoutTicks) {
        this.minecraft = minecraft;
        this.receipts = new ClickReceiptObserver(receiptTimeoutTicks);
    }

    /** The click receipt observer fed by {@link WindowReceiptHook}; install it for live receipts. */
    public ClickReceiptObserver receiptObserver() {
        return receipts;
    }

    /** Installs this bridge's observer in {@link WindowReceiptHook}; call on world/window bootstrap. */
    public ClickReceiptObserver installReceiptHook() {
        return WindowReceiptHook.install(receipts);
    }

    /** Removes this bridge's observer from {@link WindowReceiptHook}; call on world exit/disable. */
    public boolean uninstallReceiptHook() {
        return WindowReceiptHook.uninstall(receipts);
    }

    private static String norm(String token) { return token == null ? "" : token; }
    private static VanillaKind vanillaKind(String containerType) {
        if (containerType == null) return null;
        for (VanillaKind kind : VanillaKind.values()) if (kind != VanillaKind.PLAYER && kind.containerType().equals(containerType)) return kind;
        return null;
    }
    private static long worldTick(World world) { return world == null ? 0L : Math.max(0L, world.getTotalWorldTime()); }
    private Object connection() { return minecraft == null ? null : minecraft.getNetHandler(); }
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
            boolean matched;
            if (kind == VanillaKind.DOUBLE_CHEST) matched = result.status() == VanillaContainerLookup.Status.DOUBLE;
            else if (kind == VanillaKind.CRAFTING_TABLE) matched = result.status() == VanillaContainerLookup.Status.BLOCK_ONLY;
            else matched = result.status() == VanillaContainerLookup.Status.FOUND;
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
        // Only verified vanilla container/workbench blocks reach here. Null held stack prevents item/block-use fallback.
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
        WindowSlot slot = null;
        for (WindowSlot candidate : before.slots) if (candidate.index() == op.slot()) { slot = candidate; break; }
        if (slot == null || slot.count() != op.expectedCount()
                || !norm(slot.itemToken()).equals(norm(op.expectedItemToken()))) {
            // The live slot no longer matches the op's precondition; fail closed without sending C0E.
            throw new IllegalStateException("RTS-INT-007");
        }
        Object connection = connection();
        if (connection == null) throw new IllegalStateException("RTS-INT-006");
        ClickReceiptObserver.Readback baseline = new ClickReceiptObserver.Readback(before.windowId, before.slots, before.cursor);
        if (!receipts.arm(connection, op, baseline, worldTick(minecraft.theWorld))) {
            throw new IllegalStateException("RTS-INT-007");
        }
        final int mode;
        switch (op.kind()) {
            case PICKUP, PLACE -> mode = 0;
            case QUICK_MOVE -> mode = 1;
            case SWAP_HOTBAR -> mode = 2;
            case PICKUP_ALL -> mode = 6;
            default -> { receipts.invalidate(); throw new IllegalArgumentException("RTS-INT-016"); }
        }
        boolean dispatched = false;
        try {
            WindowReceiptHook.beginDispatch(receipts);
            minecraft.playerController.windowClick(before.windowId, op.slot(), op.button(), mode, minecraft.thePlayer);
            dispatched = true;
        } catch (RuntimeException failure) {
            throw new IllegalStateException("RTS-INT-001", failure);
        } finally {
            WindowReceiptHook.endDispatch();
            if (!dispatched) receipts.invalidate();
        }
    }
    @Override public Optional<ClickOutcome> clickOutcome(ClickOp op) {
        if (op == null) return Optional.empty();
        Object connection = connection();
        if (connection == null) { receipts.invalidate(); return Optional.empty(); }
        VanillaKind kind = vanillaKind(op.expectedWindow().containerType());
        ClickReceiptObserver.Readback readback = null;
        if (kind != null) {
            Live live = readLive(kind);
            if (live != null && live.windowId == op.expectedWindow().windowId()) {
                readback = new ClickReceiptObserver.Readback(live.windowId, live.slots, live.cursor);
            }
        }
        ClickReceiptObserver.Verdict verdict = receipts.evaluate(connection, op, readback, worldTick(minecraft.theWorld));
        if (verdict == null) return Optional.empty();
        return Optional.of(new ClickOutcome(verdict.status(), verdict.acceptedCount()));
    }
    @Override public void closeOwnedWindow(WindowIdentity identity) {
        if (!windowOwnedBy(identity) || minecraft == null || minecraft.thePlayer == null) throw new IllegalStateException("RTS-INT-011");
        if (minecraft.thePlayer.inventory.getItemStack() != null) throw new IllegalStateException("RTS-INT-010");
        try { minecraft.thePlayer.closeScreen(); }
        catch (RuntimeException failure) { throw new IllegalStateException("RTS-INT-001", failure); }
        ownsCurrent = false; activationSent = false; activeWindowId = 0;
        receipts.invalidate();
    }
}
