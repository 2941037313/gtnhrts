package com.gtnhrts.world;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.building.topdown.platform.server.LocalWorkshop;
import com.gtnhrts.building.topdown.platform.server.LocalWorkshop.Kind;
import com.gtnhrts.building.topdown.platform.server.LocalWorkshop.Target;
import com.gtnhrts.compat.UnifiedStorageBridge;
import com.gtnhrts.navigation.control.InputOverrideHandler;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.TickEvent;
import gregtech.api.interfaces.tileentity.IGregTechTileEntity;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.EntityPlayerSP;
import net.minecraft.inventory.Container;
import net.minecraft.inventory.Slot;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.tileentity.TileEntityChest;
import net.minecraft.world.World;
import net.minecraftforge.event.world.ChunkEvent;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

/** 一份客户端会话内的现场读数。物品/液体仓按坐标分开，不能用控制器预计产量填充。 */
public final class WorkshopObservations {
    private static final WorkshopObservations INSTANCE = new WorkshopObservations();

    public static WorkshopObservations get() { return INSTANCE; }

    private WorkshopObservations() {}

    private record Machine(TileEntity tile, int meta, MachineReading reading, MachineReading previous) {}
    private record Port(BlockPos3 controller, Kind kind, long until) {}
    public record Contents(String source, long observedMs, List<MachineReading.Content> entries, boolean complete,
                           Integer emptyCapacity) {}
    private record Held(TileEntity tile, Contents contents) {}
    private record Pending(Target target, TileEntity tile, TileEntity paired,
                           StorageObservation before, StorageObservation partnerBefore) {}
    private record Reply(LocalWorkshop.Query query, List<LocalWorkshop.Result> results) {}

    record Inquiry(BlockPos3 pos, java.util.function.Consumer<NBTTagCompound> receive) {}
    private final WorkshopQueue remote = new WorkshopQueue();
    private boolean multiplayer;
    private long windowRevision;
    private final Map<BlockPos3, Machine> machines = new HashMap<>();
    private final Map<BlockPos3, Machine> hudClocks = new HashMap<>();
    private final Map<BlockPos3, Port> ports = new HashMap<>();
    private final Map<BlockPos3, Held> contents = new HashMap<>();
    private final Set<BlockPos3> active = new LinkedHashSet<>(), nearby = new LinkedHashSet<>();
    private final Map<BlockPos3, Pending> pending = new LinkedHashMap<>();
    private final AtomicReference<LocalWorkshop.Query> request = new AtomicReference<>();
    private final AtomicReference<Reply> response = new AtomicReference<>();
    private LocalWorkshop.Query outstanding;
    private World world;
    private EntityPlayerSP player;
    private int dimension, accessRevision;
    private BlockPos3 origin;
    private WailaObservation waila;
    private boolean connected, warned;

    void clear() {
        world = null;
        player = null;
        waila = null;
        connected = false;
        origin = null;
        active.clear();
        remote.clear();
        multiplayer = false;
        nearby.clear();
        machines.clear();
        hudClocks.clear();
        contents.clear();
        ports.clear();
        discardPending();
    }

    private void discardPending() {
        request.set(null);
        response.set(null);
        outstanding = null;
        pending.clear();
    }

    @SubscribeEvent
    public void onChunkUnload(ChunkEvent.Unload event) {
        if (!event.world.isRemote || event.world != world) return;
        var chunk = event.getChunk();
        java.util.function.Predicate<BlockPos3> unloaded =
                p -> (p.x >> 4) == chunk.xPosition && (p.z >> 4) == chunk.zPosition;
        machines.keySet().removeIf(unloaded);
        hudClocks.keySet().removeIf(unloaded);
        contents.keySet().removeIf(unloaded);
        ports.entrySet().removeIf(e -> unloaded.test(e.getKey()) || unloaded.test(e.getValue().controller));
        if (pending.values().stream().anyMatch(p -> unloaded.test(p.target.pos())
                || p.target.partner() != null && unloaded.test(p.target.partner()))) discardPending();
        StationRegistry.get().expireReadings(unloaded);
    }

    @SubscribeEvent
    public void onServerTick(TickEvent.ServerTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;
        var query = request.getAndSet(null);
        if (query == null) return;
        try {
            response.set(new Reply(query, LocalWorkshop.read(query)));
        } catch (RuntimeException | LinkageError ex) {
            GtnhRtsMod.LOG.debug("Local workshop observation unavailable", ex);
        }
    }

    @SubscribeEvent
    public void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;
        try {
            tick(Minecraft.getMinecraft(), System.currentTimeMillis());
        } catch (RuntimeException | LinkageError ex) {
            discardPending();
            if (!warned) {
                warned = true;
                GtnhRtsMod.LOG.warn("Skipping unavailable workshop reading", ex);
            }
        }
    }

    private void tick(Minecraft mc, long now) {
        if (mc == null || mc.theWorld == null || mc.thePlayer == null || mc.theWorld.provider == null) {
            if (world != null) clear();
            return;
        }
        int dim = mc.theWorld.provider.dimensionId;
        var registry = StationRegistry.get();
        if (dim != registry.getCurrentDimension()) return;
        int rev = StorageAccessConfig.get().getRevision();
        boolean reset = world != mc.theWorld || player != mc.thePlayer || dimension != dim || rev != accessRevision;
        if (reset) {
            if (world != null) registry.expireReadings(p -> true);
            clear();
            world = mc.theWorld;
            player = mc.thePlayer;
            dimension = dim;
            accessRevision = rev;
            multiplayer = !mc.isIntegratedServerRunning();
        }
        if (!connected) {
            connected = true;
            waila = WailaObservation.connect();
        }
        if (waila != null) {
            var packet = waila.poll(mc, now, reset);
            if (packet != null) {
                var station = registry.getStationAt(packet.pos());
                if (matches(station, packet.tile())) readMachine(packet.pos(), packet.tile(), station,
                        packet.data(), now);
            }
        }
        if (player.openContainer != player.inventoryContainer) windowRevision++;
        int tick = player.ticksExisted;
        if (tick % 10 == 0) {
            machines.values().removeIf(entry -> !entry.reading.recent(now));
            hudClocks.values().removeIf(entry -> !entry.reading.recent(now));
            ports.values().removeIf(port -> port.until < now);
            contents.values().removeIf(entry -> StorageObservation.stale(entry.contents.observedMs, now, 5000));
            registry.importHoloInventoryCache(dim);
        }
        var server = mc.getIntegratedServer();
        if (server == null || !mc.isIntegratedServerRunning()) {
            if (outstanding != null) discardPending();
            // 联机时优先刷新订单点名的抽屉、木桶等，只读已经同步的内容，不开窗。
            if (tick % 4 == 0 && player.openContainer == player.inventoryContainer) {
                var it = active.iterator();
                for (int checked = 0; it.hasNext() && checked < 4; checked++) {
                    var pos = it.next();
                    it.remove();
                    var station = registry.getStationAt(pos);
                    if (station != null && station.type == StationType.STORAGE && !ports.containsKey(pos))
                        registry.refreshWatchedStorage(world, pos, tile(pos));
                }
            }
            return;
        }
        // 开窗时只认该窗口的同步与回执，防止采样过程中玩家刚好取走或投下物品。
        if (player.openContainer != player.inventoryContainer) {
            if (outstanding != null) discardPending();
            return;
        }
        Reply reply = response.getAndSet(null);
        if (outstanding != null && StorageObservation.stale(outstanding.issuedMs(), now, 750)) discardPending();
        if (reply != null && reply.query == outstanding && reply.query.server() == server) {
            for (var result : reply.results) accept(result, reply.query.issuedMs());
            // 回包缺项表示当前不可读，不是空箱或停机。新窗口和新采样不受旧请求影响。
            for (var prior : pending.values()) {
                if (reply.results.stream().anyMatch(result -> prior.target.equals(result.target()))) continue;
                var pos = prior.target.pos();
                registry.localUnavailable(pos, prior.before);
                var held = contents.get(pos);
                if (held != null && "LOCAL".equals(held.contents.source)
                        && held.contents.observedMs <= reply.query.issuedMs()) contents.remove(pos);
                var machine = machines.get(pos);
                if (machine != null && machine.reading.source() == MachineReading.Source.LOCAL
                        && machine.reading.observedMs() <= reply.query.issuedMs()) machines.remove(pos);
            }
            discardPending();
        }
        if (tick % 4 != 0 || outstanding != null) return;
        BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        if (origin == null || origin.distSq(feet) >= 9 || tick % 100 == 0) {
            origin = feet;
            nearby.clear();
            registry.nearbyStorage(feet, nearby);
        }
        // 每轮最多四处，先看生产中的控制器，再轮流检查端口和身边登记的箱子。
        take(active, 3);
        if (mc.objectMouseOver != null && mc.objectMouseOver.typeOfHit == net.minecraft.util.MovingObjectPosition.MovingObjectType.BLOCK) {
            var hit = mc.objectMouseOver;
            offer(new BlockPos3(hit.blockX, hit.blockY, hit.blockZ));
        }
        take(nearby, 4);
        if (!pending.isEmpty()) {
            var targets = pending.values().stream().map(Pending::target).toList();
            outstanding = new LocalWorkshop.Query(server, player.getUniqueID(), dim, player.getEntityId(), now, targets);
            request.set(outstanding);
        }
    }

    private void readMachine(BlockPos3 pos, TileEntity tile, WorldStation station, NBTTagCompound data, long now) {
        boolean multi = station.type == StationType.GT_MULTIBLOCK;
        var reading = GtObservation.read(data, multi, MachineReading.Source.WAILA, now);
        if (reading != null) remember(pos, tile, station.metaTileId, reading);
        var prior = hudClocks.get(pos);
        if (prior != null && prior.reading.observedMs() >= now) return;
        var clock = GtObservation.hudClock(data, multi, reading, now);
        if (clock == null) hudClocks.remove(pos);
        else {
            var previous = prior != null && prior.tile == tile && prior.meta == station.metaTileId
                    ? prior.reading : null;
            hudClocks.put(pos, new Machine(tile, station.metaTileId, clock, previous));
        }
    }

    boolean hasRequests() { return multiplayer && !remote.empty(); }

    Inquiry nextInquiry(long now) {
        if (!hasRequests() || !inSession()) return null;
        for (int i = 0; i < 8; i++) {
            var pos = remote.poll(now);
            if (pos == null) break;
            var prior = candidate(pos);
            if (prior == null || prior.paired != null) continue;
            var kind = prior.target.kind();
            boolean machine = kind == Kind.MULTI || kind == Kind.SINGLE;
            if (!machine && player.openContainer != player.inventoryContainer) continue;
            if ((kind == Kind.CHEST || kind == Kind.TANK) && prior.before != null
                    && !prior.before.acceptsPassive(StorageObservation.Source.WAILA)) continue;
            long revision = windowRevision;
            return new Inquiry(pos, data -> {
                if (!inSession() || !multiplayer || !machine
                        && (player.openContainer != player.inventoryContainer || revision != windowRevision)) return;
                var check = candidate(pos);
                if (check == null || check.tile != prior.tile || check.before != prior.before
                        || !check.target.equals(prior.target)) return;
                var registry = StationRegistry.get();
                switch (kind) {
                    case MULTI, SINGLE -> readMachine(pos, prior.tile, registry.getStationAt(pos), data, now);
                    case BUS -> store(pos, prior.tile, "WAILA", now, items(GtObservation.inventory(data)), false);
                    case HATCH, TANK -> {
                        var tanks = GtObservation.storedFluids(data);
                        store(pos, prior.tile, "WAILA", now, tanks, false);
                        if (kind == Kind.TANK) registry.acceptWailaStorage(pos, prior.tile, List.of(), tanks, now);
                    }
                    case CHEST -> registry.acceptWailaStorage(pos, prior.tile, GtObservation.inventory(data), List.of(), now);
                }
            });
        }
        return null;
    }

    private void take(Set<BlockPos3> source, int limit) {
        var it = source.iterator();
        int checks = 0;
        while (pending.size() < limit && it.hasNext() && checks++ < 16) {
            var pos = it.next();
            it.remove();
            offer(pos);
        }
    }

    private void offer(BlockPos3 pos) {
        if (pending.size() >= 4 || pending.containsKey(pos)) return;
        var candidate = candidate(pos);
        if (candidate != null) pending.put(pos, candidate);
    }

    private Pending candidate(BlockPos3 pos) {
        var tile = tile(pos);
        if (tile == null) return null;
        var registry = StationRegistry.get();
        var station = registry.getStationAt(pos);
        var port = ports.get(pos);
        int meta = tile instanceof IGregTechTileEntity gt ? gt.getMetaTileID() : -1;
        BlockPos3 pair = null;
        TileEntity partner = null;
        Kind kind;
        if (port != null && permitted(pos, port)) kind = port.kind;
        else if (matches(station, tile))
            kind = station.type == StationType.GT_MULTIBLOCK ? Kind.MULTI : Kind.SINGLE;
        else if (station != null && station.type == StationType.STORAGE) {
            if (tile.getClass() == TileEntityChest.class) {
                kind = Kind.CHEST;
                pair = StationRegistry.findPairedDoubleChestPos(world, pos);
                if (pair != null) {
                    if (!StationRegistry.DoubleChestPolicy.isCanonicalHalf(pos, pair)) return null;
                    partner = tile(pair);
                    if (partner == null) return null;
                }
            } else if (UnifiedStorageBridge.isGtDigitalTank(tile)
                    || multiplayer && UnifiedStorageBridge.isStandaloneFluidTank(tile)) kind = Kind.TANK;
            else if (multiplayer && (tile instanceof net.minecraft.tileentity.TileEntityHopper
                    || tile instanceof net.minecraft.inventory.IInventory
                    && tile.getClass().getName().contains(".ironchest."))) kind = Kind.CHEST;
            else return null;
            if (!registry.allowsLocalStorage(world, pos, pair)) return null;
        } else return null;
        return new Pending(new Target(pos, kind, meta, pair), tile, partner, registry.observation(pos),
                pair == null ? null : registry.observation(pair));
    }

    private void accept(LocalWorkshop.Result result, long observed) {
        var t = result.target();
        var pos = t.pos();
        var prior = pending.get(pos);
        if (prior == null || !prior.target.equals(t)) return;
        var check = candidate(pos);
        if (check == null || prior.tile != check.tile || prior.paired != check.paired
                || prior.before != check.before || prior.partnerBefore != check.partnerBefore || !t.equals(check.target)) return;
        switch (t.kind()) {
            case SINGLE, MULTI -> {
                var reading = GtObservation.read(result.machine(), t.kind() == Kind.MULTI, MachineReading.Source.LOCAL, observed);
                if (reading != null) remember(pos, prior.tile, t.meta(), reading);
            }
            case CHEST, TANK -> {
                StationRegistry.get().acceptLocalStorage(prior.tile, result, observed);
                if (t.kind() == Kind.TANK && result.tanks().size() == 1) {
                    var tank = result.tanks().get(0);
                    boolean empty = tank.fluid == null || tank.fluid.amount == 0;
                    store(pos, prior.tile, "LOCAL", observed, GtObservation.tanks(result.tanks()), true,
                            empty && tank.capacity > 0 ? tank.capacity : null);
                }
            }
            case BUS -> store(pos, prior.tile, "LOCAL", observed, items(result.items()), true);
            case HATCH -> store(pos, prior.tile, "LOCAL", observed, GtObservation.tanks(result.tanks()), false);
        }
    }

    private TileEntity tile(BlockPos3 p) {
        if (world == null || StationRegistry.loadedStorageChunk(world, p.x, p.y, p.z) == null) return null;
        var tile = world.getTileEntity(p.x, p.y, p.z);
        return tile == null || tile.isInvalid() ? null : tile;
    }

    private static boolean matches(WorldStation station, TileEntity tile) {
        return station != null && (station.type == StationType.GT_SINGLEBLOCK || station.type == StationType.GT_MULTIBLOCK)
                && station.metaTileId > 0 && station.metaTileId == GtMachineInspector.processMachineId(tile);
    }

    private void remember(BlockPos3 pos, TileEntity tile, int meta, MachineReading reading) {
        var prior = machines.get(pos);
        boolean same = prior != null && prior.tile == tile && prior.meta == meta;
        // 集成服有连续样本时，不能把慢一拍的 HUD 响应夹在两次本地采样之间。
        if (same && prior.reading.source() == MachineReading.Source.LOCAL
                && reading.source() != MachineReading.Source.LOCAL && prior.reading.recent(reading.observedMs())) return;
        MachineReading previous = same && prior.reading.source() == reading.source() ? prior.reading : null;
        if (previous != null && previous.observedMs() >= reading.observedMs()) return;
        machines.put(pos, new Machine(tile, meta, reading, previous));
    }

    /** 活动订单每刻续订控制器，仓室轮询不和机器共用库存或进度字段。 */
    public void watch(WorldStation station) {
        if (world == null || station == null || station.metaTileId <= 0) return;
        var pos = station.getTelemetryPos();
        if (multiplayer) remote.offer(pos, true, System.currentTimeMillis());
        else active.add(pos);
        if (station.type != StationType.GT_MULTIBLOCK) return;
        long until = System.currentTimeMillis() + 2000;
        for (var bays : List.of(station.inputBuses, station.outputBuses))
            for (var p : bays) track(pos, p, Kind.BUS, until);
        for (var bays : List.of(station.inputHatches, station.outputHatches))
            for (var p : bays) track(pos, p, Kind.HATCH, until);
    }

    private void track(BlockPos3 pos, BlockPos3 p, Kind kind, long until) {
        var old = ports.get(p);
        if (old == null || old.until < until - 1000 || !pos.equals(old.controller)) {
            ports.put(p, new Port(pos, kind, until));
            if (multiplayer) remote.offer(p, false, until - 2000);
            else active.add(p);
        }
    }

    /** 只接受订单指定的取料点。登记附近方块时的 checkStorage 不触发主动请求。 */
    public void watchStorage(BlockPos3 pos) {
        checkStorage(pos);
        if (multiplayer && pos != null && !WorldStation.isZeroWalkVirtualStorage(pos))
            remote.offer(pos, false, System.currentTimeMillis());
    }

    public void approach(WorldStation station, BlockPos3 port) {
        watch(station);
        if (multiplayer && port != null && ports.containsKey(port)) remote.focus(port, System.currentTimeMillis());
    }

    public void checkStorage(BlockPos3 pos) {
        if (world != null && pos != null && !WorldStation.isZeroWalkVirtualStorage(pos)) active.add(pos);
    }

    private boolean permitted(BlockPos3 pos, Port port) {
        if (port == null || port.until < System.currentTimeMillis()) return false;
        var controller = StationRegistry.get().getStationAt(port.controller);
        return controller != null && StorageAccessConfig.get().portAccess(controller, pos) == StorageAccessConfig.Access.ALLOWED
                && (port.kind == Kind.BUS ? controller.inputBuses.contains(pos) || controller.outputBuses.contains(pos)
                : controller.inputHatches.contains(pos) || controller.outputHatches.contains(pos));
    }

    private static List<MachineReading.Content> items(List<ItemStack> stacks) {
        var result = new ArrayList<MachineReading.Content>();
        for (var stack : stacks) {
            if (stack == null || stack.getItem() == null || stack.stackSize <= 0) continue;
            var key = ItemKeyAdapter.fromStack(stack);
            if (key != null) result.add(new MachineReading.Content(key, stack.stackSize, null));
        }
        return List.copyOf(result);
    }

    /** 复用已经打开并匹配过的 GT 仓口。窗口里看见的实物不代替点击回执。 */
    public void window(BlockPos3 pos, Container open, List<Slot> slots) {
        var port = ports.get(pos);
        if (port == null || !inSession() || !permitted(pos, port) || open != player.openContainer) return;
        try {
            windowRevision++;
            long now = System.currentTimeMillis();
            if (port.kind == Kind.HATCH) {
                var tanks = windowTanks(open);
                if (!tanks.isEmpty()) {
                    var visible = GtObservation.tanks(tanks);
                    if (visible.isEmpty()) contents.remove(pos);
                    else store(pos, tile(pos), "WINDOW", now, visible, false);
                }
            } else if (!slots.isEmpty()) {
                var visible = items(slots.stream().map(Slot::getStack).toList());
                if (visible.isEmpty()) contents.remove(pos);
                else store(pos, tile(pos), "WINDOW", now, visible, false);
            }
        } catch (RuntimeException | LinkageError error) {
            if (!warned) GtnhRtsMod.LOG.debug("Unavailable GT port reading", error);
            warned = true;
        }
    }

    static List<net.minecraftforge.fluids.FluidTankInfo> windowTanks(Container open) {
        var tanks = new ArrayList<net.minecraftforge.fluids.FluidTankInfo>();
        var seen = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<Object, Boolean>());
        for (var handler : com.gtnhrts.production.execution.gui.FluidGuiHelper.findFluidHandlers(open)) {
            var tank = handler.getFluidTank();
            if (tank != null && seen.add(tank))
                tanks.add(new net.minecraftforge.fluids.FluidTankInfo(handler.getValue(), tank.getCapacity()));
        }
        return tanks;
    }

    boolean portItems(World current, BlockPos3 pos, ItemStack[] stacks) {
        var port = ports.get(pos);
        if (world == null || world != current || port == null || port.kind != Kind.BUS) return false;
        if (permitted(pos, port)) store(pos, tile(pos), "HOLO", System.currentTimeMillis(),
                items(java.util.Arrays.asList(stacks)), false);
        return true;
    }

    boolean portFluids(World current, BlockPos3 pos, List<?> tanks) {
        var port = ports.get(pos);
        if (world == null || world != current || port == null || port.kind != Kind.HATCH) return false;
        if (permitted(pos, port)) rememberTanks(pos, tile(pos), GtObservation.tanks(tanks));
        return true;
    }

    void rememberTanks(BlockPos3 pos, TileEntity tile, List<MachineReading.Content> tanks) {
        store(pos, tile, "HOLO", System.currentTimeMillis(), tanks, false);
    }

    private void store(BlockPos3 pos, TileEntity tile, String source, long now, List<MachineReading.Content> entries,
                       boolean complete) {
        store(pos, tile, source, now, entries, complete, null);
    }

    private void store(BlockPos3 pos, TileEntity tile, String source, long now, List<MachineReading.Content> entries,
                       boolean complete, Integer emptyCapacity) {
        if (world == null || tile == null || entries.isEmpty() && !complete) return;
        var old = contents.get(pos);
        if (old != null && old.tile == tile && old.contents.observedMs > now) return;
        if (old != null && old.tile == tile && "LOCAL".equals(old.contents.source) && !"LOCAL".equals(source) && !"WINDOW".equals(source)
                && !StorageObservation.stale(old.contents.observedMs, now, 5000)) return;
        contents.put(pos, new Held(tile, new Contents(source, now, List.copyOf(entries), complete, emptyCapacity)));
    }

    public Contents contents(BlockPos3 pos) {
        var item = contents.get(pos);
        if (item == null || !inSession() || item.tile != tile(pos)
                || StorageObservation.stale(item.contents.observedMs, System.currentTimeMillis(), 5000)) return null;
        var port = ports.get(pos);
        if (port != null) return permitted(pos, port) ? item.contents : null;
        var access = StorageAccessConfig.get();
        if (access.hasRestrictedOutput(pos) || !access.isStorageReadable(pos, InputOverrideHandler.getPlayerFeet(player)))
            return null;
        var registry = StationRegistry.get();
        var station = registry.getStationAt(pos);
        if (station == null || station.type != StationType.STORAGE) return null;
        var evidence = registry.storageEvidence(pos);
        if (evidence.confidence() == StationRegistry.Confidence.CONFLICT) return null;
        // 新的强读数（包括已放空的窗口）覆盖早先的容量说明。独立罐的被动提示不作库存。
        if (evidence.observedMs() > 0 && !evidence.source().equals(item.contents.source)
                && (!"LOCAL".equals(item.contents.source) || evidence.observedMs() >= item.contents.observedMs)) return null;
        if ("LOCAL".equals(item.contents.source) && (evidence.confidence() != StationRegistry.Confidence.CONFIRMED
                || evidence.observedMs() != item.contents.observedMs)) return null;
        return item.contents;
    }

    /** 物理仓口去重，供展示和收货选路。未观察的仓口不补零。 */
    public List<MachineReading.Content> portStock(WorldStation station, boolean output, long since) {
        if (station == null || station.type != StationType.GT_MULTIBLOCK || contents.isEmpty()) return List.of();
        var unique = new LinkedHashSet<>(output ? station.outputBuses : station.inputBuses);
        unique.addAll(output ? station.outputHatches : station.inputHatches);
        var result = new ArrayList<MachineReading.Content>();
        for (var p : unique) {
            var current = contents(p);
            if (current != null && current.observedMs >= since) result.addAll(current.entries);
        }
        return result;
    }

    private boolean inSession() {
        if (world == null || accessRevision != StorageAccessConfig.get().getRevision()) return false;
        var mc = Minecraft.getMinecraft();
        return mc != null && mc.theWorld == world && mc.thePlayer == player && world.provider.dimensionId == dimension;
    }

    /** 仅遍历已采样的控制器。调用方仍须通过 sample / contents 复核有效期和访问权限。 */
    public Set<BlockPos3> observedControllers() {
        var result = new LinkedHashSet<>(machines.keySet());
        for (var port : ports.values()) result.add(port.controller);
        return result;
    }

    public MachineReading.Sample sample(WorldStation station) {
        return sample(station, machines);
    }

    public boolean newerHudReading(BlockPos3 pos, long since) {
        var regular = machines.get(pos);
        var clock = hudClocks.get(pos);
        return regular != null && regular.reading.observedMs() > since
                || clock != null && clock.reading.observedMs() > since;
    }

    /** Separate from sample(): never used for dispatch, waits or receipts. */
    public MachineReading.Sample hudClock(WorldStation station, MachineReading.Sample regular) {
        if (hudClocks.isEmpty() || regular != null && (regular.conflict()
                || regular.current().source() == MachineReading.Source.LOCAL)) return null;
        var clock = sample(station, hudClocks);
        if (clock == null || clock.conflict() || regular != null
                && regular.current().observedMs() > clock.current().observedMs()) return null;
        return clock;
    }

    private MachineReading.Sample sample(WorldStation station, Map<BlockPos3, Machine> source) {
        if (station == null || world == null) return null;
        var pos = station.getTelemetryPos();
        var entry = source.get(pos);
        if (entry == null || !entry.reading.recent(System.currentTimeMillis()) || !inSession()
                || station.metaTileId != entry.meta || entry.tile != tile(pos)
                || !matches(StationRegistry.get().getStationAt(pos), entry.tile)) return null;
        Boolean signal = GtMachineInspector.observedActivity(entry.tile, entry.meta);
        var active = entry.reading.work().active();
        boolean conflict = signal != null && active != null && !active.equals(signal);
        return new MachineReading.Sample(entry.reading, entry.previous, conflict);
    }
}
