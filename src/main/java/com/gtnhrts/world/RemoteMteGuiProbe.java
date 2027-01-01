package com.gtnhrts.world;

import com.cleanroommc.modularui.screen.ModularContainer;
import com.cleanroommc.modularui.value.sync.ModularSyncManager;
import com.cleanroommc.modularui.widgets.slot.ModularSlot;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.gtnhrts.interaction.click.ContainerSlotAdapter;
import com.gtnhrts.compat.UnifiedStorageBridge;
import com.gtnhrts.interaction.window.ChestWindowSync;
import com.gtnhrts.interaction.window.HeadlessContainerHelper;
import com.gtnewhorizon.gtnhlib.util.CoordinatePacker;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.TickEvent;
import gregtech.api.enums.GTValues;
import gregtech.api.interfaces.metatileentity.IMetaTileEntity;
import gregtech.api.interfaces.tileentity.IGregTechTileEntity;
import gregtech.api.metatileentity.BaseMetaTileEntity;
import gregtech.api.metatileentity.MetaTileEntity;
import gregtech.api.net.PacketObserveMachine;
import gregtech.api.net.PacketOpenRemoteMteGui;
import com.gtnhrts.building.projection.BlueprintMachineConfig.InitialSync;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.EntityPlayerSP;
import net.minecraft.inventory.Container;
import net.minecraft.inventory.Slot;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.World;

import java.lang.reflect.Method;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 通过 GT 的观察会话 + 远程 MUI2 GUI 请求读取 GT 输入/输出总线和仓口槽位。
 *
 * <p>只读：读取完成后立即关闭 GUI 并结束观察会话，不向容器发送任何物品操作。
 * 该路径会真实打开一次服务端 MUI2 容器，因此一次只处理一个目标并做超时清理。</p>
 */
public final class RemoteMteGuiProbe {
    private static final RemoteMteGuiProbe INSTANCE = new RemoteMteGuiProbe();
    private static final int OPEN_TIMEOUT_TICKS = 60;
    private static final int SYNC_TIMEOUT_TICKS = 60;
    private static final int MIN_SETTLE_TICKS = 5;
    private static final int INTER_TARGET_TICKS = 4;

    private final Deque<Target> queue = new ArrayDeque<>();
    private final Map<BlockPos3, Result> results = new LinkedHashMap<>();
    private final Map<BlockPos3, Long> retryAt = new LinkedHashMap<>();
    private boolean scanning;
    private Target current;
    private int stage;
    private int stageTicks;
    private int cooldown;
    private int sessionDimension = Integer.MIN_VALUE;
    private boolean sessionOpen;
    private boolean syntheticWindow;
    private Container owned;
    private World sessionWorld;
    private EntityPlayerSP sessionPlayer;
    private int revision;
    private int completed;
    private int failed;
    private String lastError = "";
    private Read foreground;
    // A read-only inspection may keep the panel until the caller finishes reading it.
    private Container handed;
    private TileEntity handedTile;
    private InitialSync handedSync;
    private int idleTicks;

    /** 一次前台请求。普通遥测读完关闭，盘点时可接手只读面板。 */
    public static final class Read {
        private final BlockPos3 pos;
        private InitialSync sync;
        private final boolean inspectPanel;
        private Container opened;
        private String outcome = "unavailable";
        private TileEntity requested;
        private boolean attempted;
        private boolean inventoryOnly;
        private java.util.function.BiConsumer<InitialSync, Container> receiver;

        public Read(BlockPos3 pos, String... fields) {
            this(pos, false, fields.length == 0 ? null : InitialSync.remote(pos, fields));
        }

        private Read(BlockPos3 pos, boolean inspectPanel, InitialSync sync) {
            this.pos = pos;
            this.inspectPanel = inspectPanel;
            this.sync = sync;
        }

        public static Read forInspection(BlockPos3 pos, InitialSync controls) {
            return new Read(pos, true, controls == null ? null : controls.remoteCopy());
        }

        /** 一次只读刷新。复用已授权的远程窗口，不发物品点击，也不为核对背包启动寻路。 */
        public static Read forInventory(Minecraft mc) {
            if (!HeadlessContainerHelper.canReadDuringStep(mc, null) || mc.theWorld == null) return null;
            synchronized (INSTANCE) {
                if (INSTANCE.scanning) return null;
                for (var target : collectTargets(mc, "", true, 128)) {
                    if (INSTANCE.retryAt.getOrDefault(target.pos, 0L) > System.currentTimeMillis()) continue;
                    var read = new Read(target.pos);
                    read.inventoryOnly = true;
                    return read;
                }
            }
            return null;
        }

        public Container opened() { return opened; }
        public String outcome() { return outcome; }
        private boolean unavailable(String reason) {
            outcome = reason;
            return false;
        }
        public boolean inventorySynced() { return inventoryOnly && "inventory".equals(outcome); }
        public InitialSync controls() { return sync; }

        public boolean pending(Minecraft mc, java.util.function.BiConsumer<InitialSync, Container> receive) {
            return INSTANCE.advance(mc, this, receive);
        }

        public void cancel() {
            synchronized (INSTANCE) {
                if (INSTANCE.foreground == this) INSTANCE.stop();
            }
        }
    }

    private synchronized boolean advance(Minecraft mc, Read read,
                                          java.util.function.BiConsumer<InitialSync, Container> receive) {
        try {
            if (!read.attempted) {
                read.attempted = true;
                releaseClosedWindow(mc);
                if (scanning || !HeadlessContainerHelper.canReadDuringStep(mc, null))
                    return read.unavailable("window busy");
                if (mc.theWorld == null || mc.theWorld.provider == null) return read.unavailable("no world");
                var p = read.pos;
                if (StationRegistry.loadedStorageChunk(mc.theWorld, p.x, p.y, p.z) == null)
                    return read.unavailable("chunk not loaded");
                read.requested = mc.theWorld.getTileEntity(p.x, p.y, p.z);
                var target = targetOf(read.requested, "", true);
                if (target == null || !target.pos.equals(p)) return read.unavailable("no GT MUI2 panel");
                if (!permitted(mc, target)) return read.unavailable("outside work area");
                if (read.sync == null && UnifiedStorageBridge.isGtDigitalChest(read.requested))
                    read.sync = InitialSync.remote(p, "storedCount");
                if (!inSession(mc)) {
                    results.clear();
                    retryAt.clear();
                }
                long now = System.currentTimeMillis();
                retryAt.values().removeIf(at -> at <= now);
                if (retryAt.containsKey(p)) return read.unavailable("window cooldown");
                begin(mc, List.of(target));
                foreground = read;
                read.outcome = "requested";
                read.receiver = receive;
            }
            if (foreground != read) return false;
            idleTicks = 0;
            tick();
            return foreground == read;
        } catch (RuntimeException | LinkageError error) {
            lastError = "production read: " + error.getClass().getSimpleName();
            read.cancel();
            com.gtnhrts.FailureLog.event("MTEGUI @" + read.pos + " " + lastError);
            return false;
        }
    }

    private RemoteMteGuiProbe() {}

    /** 仅认本次成功交接、尚未关闭的同一窗口，不能凭准星或同型机器猜测。 */
    public static TileEntity actionTile(Container open) {
        if (open == null || INSTANCE.handed != open) return null;
        var mc = Minecraft.getMinecraft();
        if (!INSTANCE.inSession(mc) || mc.thePlayer.openContainer != open) return null;
        var tile = INSTANCE.handedTile;
        return tile != null && !tile.isInvalid()
                && mc.theWorld.getTileEntity(tile.xCoord, tile.yCoord, tile.zCoord) == tile ? tile : null;
    }

    private void releaseClosedWindow(Minecraft mc) {
        if (handed != null && (!inSession(mc) || mc.thePlayer.openContainer != handed)) stop();
    }

    static List<ItemStack> digitalStock(Container open) {
        if (actionTile(open) == null || INSTANCE.handedSync == null) return null;
        return GtObservation.digitalChest(open, INSTANCE.handedSync.received(open, "storedCount"));
    }

    public static RemoteMteGuiProbe get() {
        return INSTANCE;
    }

    public synchronized JsonObject startScan(String query, boolean includeMachines, int limit) {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.thePlayer == null || mc.theWorld == null || mc.theWorld.provider == null) {
            return error("player is not in a world");
        }
        if (scanning) return statusJson();
        if (!HeadlessContainerHelper.canProbe(mc, null)) return error("player or job is using a window");
        List<Target> targets = collectTargets(mc, query, includeMachines, limit);
        results.clear();
        begin(mc, targets);
        if (queue.isEmpty()) lastError = "no loaded MUI2 GT hatch/bus targets found";
        JsonObject out = statusJson();
        out.addProperty("queued", targets.size());
        return out;
    }

    private void begin(Minecraft mc, List<Target> targets) {
        queue.clear();
        queue.addAll(targets);
        completed = 0;
        failed = 0;
        lastError = "";
        current = null;
        stage = 0;
        stageTicks = 0;
        cooldown = 0;
        sessionWorld = mc.theWorld;
        sessionPlayer = mc.thePlayer;
        revision = StorageAccessConfig.get().getRevision();
        sessionDimension = mc.theWorld.provider.dimensionId;
        sessionOpen = false;
        syntheticWindow = false;
        scanning = !queue.isEmpty();
    }

    public synchronized JsonObject resultsJson() {
        JsonObject out = statusJson();
        JsonArray rows = new JsonArray();
        for (Map.Entry<BlockPos3, Result> entry : results.entrySet()) {
            BlockPos3 pos = entry.getKey();
            Result result = entry.getValue();
            JsonObject row = new JsonObject();
            row.addProperty("x", pos.x);
            row.addProperty("y", pos.y);
            row.addProperty("z", pos.z);
            row.addProperty("dimension", result.dimension);
            row.addProperty("tileClass", result.tileClass);
            row.addProperty("observedAtMs", result.observedAtMs);
            row.addProperty("complete", result.complete);
            row.addProperty("scannedSlots", result.scannedSlots);
            if (result.error != null && !result.error.isEmpty()) row.addProperty("error", result.error);
            JsonArray items = new JsonArray();
            for (ProbeSlot slot : result.slots) {
                JsonObject item = new JsonObject();
                item.addProperty("slotNumber", slot.slotNumber);
                item.addProperty("inventoryIndex", slot.inventoryIndex);
                item.addProperty("id", slot.id);
                item.addProperty("count", slot.count);
                item.addProperty("damage", slot.damage);
                if (slot.nbt != null) item.addProperty("nbt", slot.nbt);
                items.add(item);
            }
            row.add("items", items);
            var fluids = new JsonArray();
            for (var tank : result.tanks) {
                var fluid = new JsonObject();
                fluid.addProperty("fluid", tank.key().getFluidName());
                fluid.addProperty("amount", tank.amount());
                if (tank.capacity() != null) fluid.addProperty("capacity", tank.capacity());
                fluids.add(fluid);
            }
            row.add("fluids", fluids);
            rows.add(row);
        }
        out.add("results", rows);
        return out;
    }

    public synchronized JsonObject statusJson() {
        JsonObject out = new JsonObject();
        out.addProperty("ok", true);
        if (!inSession(Minecraft.getMinecraft())) results.clear();
        out.addProperty("scanning", scanning);
        out.addProperty("queued", queue.size());
        out.addProperty("completed", completed);
        out.addProperty("failed", failed);
        out.addProperty("results", results.size());
        out.addProperty("sessionOpen", sessionOpen);
        out.addProperty("lastError", lastError == null ? "" : lastError);
        if (current != null) {
            JsonObject cur = new JsonObject();
            cur.addProperty("x", current.pos.x);
            cur.addProperty("y", current.pos.y);
            cur.addProperty("z", current.pos.z);
            cur.addProperty("tileClass", current.tileClass);
            out.add("current", cur);
        }
        return out;
    }

    public synchronized void stop() {
        Minecraft mc = Minecraft.getMinecraft();
        handed = null;
        handedTile = null;
        handedSync = null;
        closeProbeContainer(mc);
        endSynthetic();
        if (sessionOpen && sameWorld(mc)) {
            try {
                sendObserve(sessionDimension, current, false);
            } catch (Throwable failure) {
                lastError = "session cleanup: " + failure;
            }
        }
        sessionOpen = false;
        scanning = false;
        if (foreground != null) foreground.receiver = null;
        foreground = null;
        current = null;
        stage = 0;
        stageTicks = 0;
        cooldown = 0;
        queue.clear();
    }

    @SubscribeEvent
    public void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;
        synchronized (this) {
            try {
                if (handed != null) {
                    releaseClosedWindow(Minecraft.getMinecraft());
                    return;
                }
                if (foreground != null) {
                    if (!inSession(Minecraft.getMinecraft()) || ++idleTicks > 2) stop();
                    return;
                }
                tick();
            } catch (RuntimeException | LinkageError ex) {
                lastError = "probe: " + ex.getClass().getSimpleName();
                stop();
            }
        }
    }

    private boolean sameWorld(Minecraft mc) {
        return sessionWorld != null && mc != null && mc.theWorld == sessionWorld && mc.thePlayer == sessionPlayer
                && sessionWorld.provider != null && sessionWorld.provider.dimensionId == sessionDimension;
    }

    private boolean inSession(Minecraft mc) {
        return sameWorld(mc) && revision == StorageAccessConfig.get().getRevision();
    }

    private void tick() {
        if (sessionWorld == null) return;
        Minecraft mc = Minecraft.getMinecraft();
        if (!inSession(mc)) {
            stop();
            results.clear();
            retryAt.clear();
            sessionWorld = null;
            sessionPlayer = null;
            return;
        }
        if (!scanning) return;
        if (!(foreground == null ? HeadlessContainerHelper.canProbe(mc, owned)
                : HeadlessContainerHelper.canReadDuringStep(mc, owned))) {
            lastError = "yielded to player or automation";
            stop();
            return;
        }
        if (cooldown > 0) {
            cooldown--;
            return;
        }
        if (stage == 0) {
            if (queue.isEmpty()) {
                stop();
                return;
            }
            current = queue.poll();
            if (!permitted(mc, current)) {
                failCurrent("target no longer available");
                return;
            }
            stage = 1;
            stageTicks = 0;
            if (!sessionOpen) {
                try {
                    sendObserve(sessionDimension, current, true);
                    sessionOpen = true;
                } catch (Throwable failure) {
                    failCurrent("observe send: " + failure);
                }
            }
            return;
        }
        if (stage == 1) {
            stageTicks++;
            if (stageTicks == 2) {
                HeadlessContainerHelper.beginSyntheticAuto(foreground != null, window -> {
                    if (current == null || owned != null || !inSession(mc) || !matchesGui(window, current)) return false;
                    owned = window;
                    if (foreground != null && foreground.sync != null) {
                        var attempt = foreground.sync.attempt;
                        attempt.beginUse();
                        attempt.endUse();
                        attempt.observe(window.getClass().getName(), window, false);
                    }
                    return true;
                });
                syntheticWindow = true;
                try {
                    GTValues.NW.sendToServer(new PacketOpenRemoteMteGui(CoordinatePacker.pack(
                            current.pos.x, current.pos.y, current.pos.z), false));
                } catch (Throwable failure) {
                    failCurrent("open send: " + failure);
                    return;
                }
            }
            Container open = mc.thePlayer.openContainer;
            if (stageTicks >= 2 && open != null && open == owned) {
                stage = 2;
                stageTicks = 0;
                endSynthetic();
                return;
            }
            if (stageTicks > OPEN_TIMEOUT_TICKS) failCurrent("open timeout");
            return;
        }
        if (stage == 2) {
            stageTicks++;
            Container open = mc.thePlayer.openContainer;
            if (open != owned || !(open instanceof ModularContainer mui) || !matchesGui(open, current)) {
                failCurrent("GUI changed or closed before reading");
                return;
            }
            ModularSyncManager sync = mui.getSyncManager();
            boolean ready = sync != null && isSyncOpen(sync) && stageTicks >= MIN_SETTLE_TICKS;
            if (ready) {
                if (!permitted(mc, current) || foreground != null && foreground.requested !=
                        mc.theWorld.getTileEntity(current.pos.x, current.pos.y, current.pos.z)) {
                    failCurrent("target no longer available");
                    return;
                }
                if (foreground != null && foreground.inventoryOnly) {
                    boolean full = ChestWindowSync.received(open)
                            && includesMainInventory(open);
                    if (!full && stageTicks < 15) return;
                    foreground.outcome = full ? "inventory" : "incomplete";
                    com.gtnhrts.FailureLog.event("MTEGUI 核对背包 @" + current.pos + " " + foreground.outcome);
                    stop();
                    return;
                }
                var tanks = WorkshopObservations.windowTanks(open);
                var scanned = countNonPlayerSlots(open);
                if (foreground != null && foreground.sync != null && stageTicks < 10 && !foreground.sync.ready()) return;
                if (scanned == 0 && tanks.isEmpty() && (foreground == null || foreground.sync == null)) {
                    failCurrent("no accessible slots or tanks");
                    return;
                }
                WorkshopObservations.get().remoteWindow(current.pos, open, tanks, foreground == null ? null : foreground.sync);
                if (foreground != null) {
                    WorkshopObservations.get().remoteMachine(current.pos, open, foreground.sync);
                    foreground.outcome = "opened";
                    if (foreground.inspectPanel) {
                    if (open.windowId <= 0 || HeadlessContainerHelper.isPlayerOwnedWindow(mc)
                                || UnifiedStorageBridge.isGtDigitalTank(foreground.requested) && tanks.size() != 1
                                || !inspectionReady(open, foreground.sync, scanned, tanks.size())) {
                    if (stageTicks < 12) return;
                            failCurrent("remote controls unavailable");
                            return;
                        }
                    com.gtnhrts.FailureLog.event("MTEGUI @" + current.pos
                            + " 交接只读面板=" + open.windowId
                                + " 槽数=" + scanned + " 液仓=" + tanks.size());
                        handedTile = foreground.requested;
                        handedSync = foreground.sync;
                        handed = foreground.opened = open;
                        owned = null;
                        foreground = null;
                        completed++;
                        return;
                    }
                    if (foreground.receiver != null) foreground.receiver.accept(foreground.sync, open);
                    com.gtnhrts.FailureLog.event("MTEGUI @" + current.pos + " 已读取 槽数=" + scanned + " 液仓=" + tanks.size());
                    completed++;
                    stop();
                    return;
                }
                List<ProbeSlot> slots = readSlots(open);
                results.put(current.pos, new Result(sessionDimension, current.pos, current.tileClass,
                        System.currentTimeMillis(), scanned > 0 || !tanks.isEmpty(), slots, GtObservation.tanks(tanks), scanned, null));
                completed++;
                closeProbeContainer(mc);
                endSynthetic();
                current = null;
                stage = 0;
                stageTicks = 0;
                cooldown = INTER_TARGET_TICKS;
                return;
            }
            if (stageTicks > SYNC_TIMEOUT_TICKS) failCurrent("slot sync timeout");
        }
    }

    private static boolean inspectionReady(Container open, InitialSync sync, int slots, int tanks) {
        if (sync != null && (!sync.attempt.accepted(open)
                || !sync.ready() && !sync.recognizes(open, "storedCount"))) return false;
        if (slots == 0 && tanks == 0) return sync != null && sync.powerSynced(open);
        for (Object value : open.inventorySlots) {
            if (value instanceof Slot slot && ContainerSlotAdapter.isPlayerInventorySlot(slot)) return true;
        }
        return false;
    }

    private void failCurrent(String message) {
        if (foreground != null) {
            foreground.outcome = message;
            lastError = message;
            if (message.endsWith("timeout"))
                retryAt.put(foreground.pos, System.currentTimeMillis() + 10000L);
            com.gtnhrts.FailureLog.event("MTEGUI @" + foreground.pos + " " + message);
            stop();
            return;
        }
        if (current != null) {
            results.put(current.pos, new Result(sessionDimension, current.pos, current.tileClass,
                    System.currentTimeMillis(), false, List.of(), List.of(), 0, message));
            failed++;
        }
        lastError = message;
        closeProbeContainer(Minecraft.getMinecraft());
        endSynthetic();
        current = null;
        stage = stageTicks = 0;
        cooldown = INTER_TARGET_TICKS;
        if (queue.isEmpty()) stop();
    }

    private void endSynthetic() {
        if (syntheticWindow) {
            syntheticWindow = false;
            HeadlessContainerHelper.endSyntheticAuto();
        }
    }

    private void closeProbeContainer(Minecraft mc) {
        var window = owned;
        owned = null;
        if (window == null || !sameWorld(mc) || window != mc.thePlayer.openContainer
                || HeadlessContainerHelper.isPlayerOwnedWindow(mc)) return;
        if (mc.thePlayer.inventory.getItemStack() == null) HeadlessContainerHelper.closeServerContainerSafely(mc);
        else HeadlessContainerHelper.requestPlayerHandoff(mc);
    }

    private static boolean permitted(Minecraft mc, Target target) {
        var p = target.pos;
        if (StationRegistry.loadedStorageChunk(mc.theWorld, p.x, p.y, p.z) == null) return false;
        var tile = mc.theWorld.getTileEntity(p.x, p.y, p.z);
        if (!target.equals(targetOf(tile, "", true))) return false;
        if (UnifiedStorageBridge.isGtDigitalTank(tile) || UnifiedStorageBridge.isGtDigitalChest(tile))
            return StationRegistry.get().allowsLocalStorage(mc.theWorld, p, null);
        return ObservationAccess.allowed(mc, false).contains(p);
    }

    private static boolean isRemoteGuiData(Object data) {
        return data != null && data.getClass().getName().contains("ProxiedMteGuiData");
    }

    private static boolean matchesGui(Container open, Target target) {
        if (!(open instanceof ModularContainer mui)) return false;
        Object data = mui.getGuiData();
        if (!isRemoteGuiData(data)) return false;
        try {
            Class<?> type = data.getClass();
            Method gx = type.getMethod("getX");
            Method gy = type.getMethod("getY");
            Method gz = type.getMethod("getZ");
            return ((Integer) type.getMethod("getMetaId").invoke(data)) == target.metaId
                    && ((Integer) gx.invoke(data)) == target.pos.x
                    && ((Integer) gy.invoke(data)) == target.pos.y
                    && ((Integer) gz.invoke(data)) == target.pos.z;
        } catch (ReflectiveOperationException | RuntimeException failure) {
            return false;
        }
    }

    private static boolean isSyncOpen(ModularSyncManager sync) {
        try {
            return sync.isOpen();
        } catch (RuntimeException | LinkageError failure) {
            return false;
        }
    }

    private static List<ProbeSlot> readSlots(Container container) {
        List<ProbeSlot> out = new ArrayList<>();
        for (Object value : container.inventorySlots) {
            if (!(value instanceof Slot slot)) continue;
            if (ContainerSlotAdapter.isPlayerInventorySlot(slot)) continue;
            if (slot instanceof ModularSlot ms && (ms.isPhantom() || !ms.func_111238_b())) continue;
            ItemStack stack = slot.getStack();
            if (stack == null || stack.getItem() == null || stack.stackSize <= 0) continue;
            String id = String.valueOf(net.minecraft.item.Item.itemRegistry.getNameForObject(stack.getItem()));
            String nbt = stack.hasTagCompound() && stack.getTagCompound() != null
                    ? stack.getTagCompound().toString() : null;
            out.add(new ProbeSlot(slot.slotNumber, slot.getSlotIndex(), id, stack.stackSize,
                    stack.getItemDamage(), nbt));
        }
        return List.copyOf(out);
    }

    private static int countNonPlayerSlots(Container container) {
        int count = 0;
        for (Object value : container.inventorySlots) {
            if (!(value instanceof Slot slot) || ContainerSlotAdapter.isPlayerInventorySlot(slot)) continue;
            if (slot instanceof ModularSlot ms && (ms.isPhantom() || !ms.func_111238_b())) continue;
            count++;
        }
        return count;
    }

    public static boolean includesMainInventory(Container open) {
        long positions = 0;
        for (Object value : open.inventorySlots) {
            if (!(value instanceof Slot slot) || !ContainerSlotAdapter.isPlayerInventorySlot(slot)) continue;
            int index = slot.getSlotIndex();
            if (index >= 0 && index < 36) positions |= 1L << index;
        }
        return positions == (1L << 36) - 1;
    }

    private static List<Target> collectTargets(Minecraft mc, String query, boolean includeMachines, int limit) {
        World world = mc.theWorld;
        EntityPlayerSP player = mc.thePlayer;
        String q = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        Map<BlockPos3, Target> found = new LinkedHashMap<>();
        for (var p : ObservationAccess.allowed(mc, false)) {
            if (StationRegistry.loadedStorageChunk(world, p.x, p.y, p.z) == null) continue;
            Target target = targetOf(world.getTileEntity(p.x, p.y, p.z), q, includeMachines);
            if (target != null) found.putIfAbsent(target.pos, target);
        }
        List<Target> out = new ArrayList<>(found.values());
        out.sort((a, b) -> Double.compare(player.getDistanceSq(a.pos.x + 0.5, a.pos.y + 0.5, a.pos.z + 0.5),
                player.getDistanceSq(b.pos.x + 0.5, b.pos.y + 0.5, b.pos.z + 0.5)));
        int max = Math.max(1, Math.min(512, limit <= 0 ? 128 : limit));
        return out.size() <= max ? out : new ArrayList<>(out.subList(0, max));
    }

    private static Target targetOf(TileEntity te, String query, boolean includeMachines) {
        if (!(te instanceof BaseMetaTileEntity) || !(te instanceof IGregTechTileEntity gt)) return null;
        if (te.isInvalid() || te.getWorldObj() == null) return null;
        IMetaTileEntity mte = gt.getMetaTileEntity();
        if (!(mte instanceof MetaTileEntity meta) || !meta.hasMui2Gui()) return null;
        String cls = mte.getClass().getName().toLowerCase(Locale.ROOT);
        boolean hatchOrBus = cls.contains("hatch") || cls.contains("bus");
        if (!includeMachines && !hatchOrBus) return null;
        if (!query.isEmpty() && !cls.contains(query)
                && !te.getClass().getName().toLowerCase(Locale.ROOT).contains(query)) return null;
        return new Target(new BlockPos3(te.xCoord, te.yCoord, te.zCoord), cls, gt.getMetaTileID());
    }

    private static void sendObserve(int dim, Target target, boolean observing) {
        long coord = target == null ? 0L : CoordinatePacker.pack(target.pos.x, target.pos.y, target.pos.z);
        double x = target == null ? 0.0 : target.pos.x + 0.5;
        double y = target == null ? 0.0 : target.pos.y + 0.5;
        double z = target == null ? 0.0 : target.pos.z + 0.5;
        GTValues.NW.sendToServer(new PacketObserveMachine(dim, coord, coord, observing, x, y, z, 0f));
    }

    private static JsonObject error(String message) {
        JsonObject out = new JsonObject();
        out.addProperty("ok", false);
        out.addProperty("error", message == null ? "error" : message);
        return out;
    }


    private record Target(BlockPos3 pos, String tileClass, int metaId) {}

    private record ProbeSlot(int slotNumber, int inventoryIndex, String id, int count, int damage, String nbt) {}

    private record Result(int dimension, BlockPos3 pos, String tileClass, long observedAtMs, boolean complete,
                          List<ProbeSlot> slots, List<MachineReading.Content> tanks, int scannedSlots, String error) {}
}
