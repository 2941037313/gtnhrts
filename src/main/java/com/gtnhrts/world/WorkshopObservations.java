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

    // 物品键只区分液体种类。同种液体的不同装量不能合并成一笔单元库存。
    private BlockPos3 cellBox;
    private ItemStack cell;
    private long cellSince;
    private int cellCount = -1;

    public void watchCells(BlockPos3 pos, ItemStack sample, long since) {
        cellBox = pos;
        cell = sample == null ? null : sample.copy();
        cellSince = since;
        cellCount = -1;
    }

    void observeCells(BlockPos3 pos, Iterable<ItemStack> stacks, long observed, boolean complete) {
        if (cell == null || !pos.equals(cellBox) || observed < cellSince || observed - cellSince > 5000) return;
        cellCount = countCells(cell, stacks, complete);
    }

    static int countCells(ItemStack cell, Iterable<ItemStack> stacks, boolean complete) {
        long amount = 0;
        for (var stack : stacks) {
            if (stack != null && stack.stackSize > 0 && com.gtnhrts.interaction.click.ClickPrediction.sameKind(cell, stack))
                amount += stack.stackSize;
        }
        return complete || amount > 0 ? (int) Math.min(Integer.MAX_VALUE, amount) : -1;
    }

    public int cellCount(BlockPos3 pos, long since) {
        return pos != null && pos.equals(cellBox) && since == cellSince && inSession() ? cellCount : -1;
    }
    /** Physical dimensions survive a stale stock reading, but never a replacement or chunk unload. */
    public record PortSize(int slots, int slotLimit, int tankMb, int largestStack) {
        public static final PortSize UNKNOWN = new PortSize(0, 0, 0, 0);
    }
    private record Layout(TileEntity tile, int meta, PortSize size) {}
    public record Bay(BlockPos3 pos, boolean fluid, PortSize size, Contents stock) {}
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
    private final Map<BlockPos3, Layout> layouts = new HashMap<>();
    private record Response(long at, String state) {}
    private final Map<BlockPos3, Response> responses = new HashMap<>();
    private final Set<BlockPos3> active = new LinkedHashSet<>(), nearby = new LinkedHashSet<>();
    private final Map<BlockPos3, Pending> pending = new LinkedHashMap<>();
    private final AtomicReference<LocalWorkshop.Query> request = new AtomicReference<>();
    private final AtomicReference<Reply> response = new AtomicReference<>();
    private LocalWorkshop.Query outstanding;
    private World world;
    private EntityPlayerSP player;
    private int dimension, accessRevision;
    private BlockPos3 origin;
    private int nextStockSweep;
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
        nextStockSweep = 0;
        machines.clear();
        hudClocks.clear();
        contents.clear();
        layouts.clear();
        responses.clear();
        watchCells(null, null, 0);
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
        layouts.keySet().removeIf(unloaded);
        responses.keySet().removeIf(unloaded);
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
            responses.values().removeIf(entry -> StorageObservation.stale(entry.at, now, 15000));
            registry.importHoloInventoryCache(dim);
        }
        var server = mc.getIntegratedServer();
        if (server == null || !mc.isIntegratedServerRunning()) {
            if (outstanding != null) discardPending();
            // 联机时优先刷新订单点名的抽屉、木桶等，只读已经同步的内容，不开窗。
            if (tick % 4 == 0 && player.openContainer == player.inventoryContainer) {
                // 登录后旧记录立即可用。后台只占用空闲的遥测时间，不开窗口，也不挤掉生产请求。
                if (nearby.isEmpty() && tick >= nextStockSweep) {
                    var registered = registry.getStations();
                    nextStockSweep = tick + (registered.isEmpty() ? 20 : 1200);
                    for (var station : registered) {
                        if (station.type == StationType.STORAGE && !WorldStation.isZeroWalkVirtualStorage(station.pos))
                            nearby.add(station.pos);
                    }
                }
                if (active.isEmpty() && remote.empty() && !nearby.isEmpty()) {
                    var queue = nearby.iterator();
                    var pos = queue.next();
                    queue.remove();
                    if (registry.needsStorageInspection(pos)) {
                        if (candidate(pos) != null) watchStorage(pos);
                        else checkStorage(pos);
                    }
                }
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

    void timeout(BlockPos3 pos, long now) {
        remote.timeout(pos, now);
        responses.put(pos, new Response(now, "timeout"));
    }

    public String response(BlockPos3 pos) {
        return response(pos, 0);
    }

    public String response(BlockPos3 pos, long since) {
        var reply = responses.get(pos);
        return reply == null || reply.at < since || !inSession()
                || System.currentTimeMillis() - reply.at > 15000 ? null : reply.state;
    }

    public void beforePickup(WorldStation station, boolean fluid, long now) {
        if (world == null || station == null || station.metaTileId <= 0) return;
        var controller = station.getTelemetryPos();
        var reading = machines.get(controller);
        if (reading == null || now - reading.reading.observedMs() > 500)
            prioritize(controller, true, now);
        for (var pos : fluid ? station.outputHatches : station.outputBuses) {
            var held = contents.get(pos);
            if (ports.containsKey(pos) && (held == null || now - held.contents.observedMs() > 500))
                prioritize(pos, false, now);
        }
    }

    private void prioritize(BlockPos3 pos, boolean machine, long now) {
        if (multiplayer) remote.beforePickup(pos, machine, now);
        else active.add(pos);
    }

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
            long revision = windowRevision;
            responses.put(pos, new Response(now, "requested"));
            return new Inquiry(pos, data -> {
                if (inSession()) responses.put(pos, new Response(now, "superseded"));
                if (!inSession() || !multiplayer || !machine
                        && (player.openContainer != player.inventoryContainer || revision != windowRevision)) return;
                var check = candidate(pos);
                if (check == null || check.tile != prior.tile || check.before != prior.before
                        || !check.target.equals(prior.target)) return;
                var registry = StationRegistry.get();
                switch (kind) {
                    case MULTI, SINGLE -> readMachine(pos, prior.tile, registry.getStationAt(pos), data, now);
                    case BUS -> store(pos, prior.tile, "WAILA", now, items(GtObservation.inventory(data)),
                            GtObservation.emptyBus(data));
                    case HATCH, TANK -> {
                        var tanks = GtObservation.storedFluids(data);
                        int empty = tanks.isEmpty() ? GtObservation.emptyTankCapacity(data) : 0;
                        if (kind == Kind.HATCH && empty > 0) learn(pos, prior.tile, 0, 0, empty);
                        store(pos, prior.tile, "WAILA", now, tanks, empty > 0, empty > 0 ? empty : null);
                        if (kind == Kind.TANK && (tanks.size() == 1 || empty > 0))
                            registry.acceptWailaStorage(pos, prior.tile, List.of(), tanks, now, true);
                    }
                    case CHEST -> {
                        if (UnifiedStorageBridge.isGtDigitalChest(prior.tile)) {
                            var stock = GtObservation.digitalChest(data);
                            if (stock != null) {
                                observeCells(pos, stock, now, true);
                                registry.acceptDigitalChest(pos, prior.tile, stock, now, StorageObservation.Source.WAILA);
                                store(pos, prior.tile, "WAILA", now, items(stock), true);
                            }
                            break;
                        }
                        var stacks = GtObservation.inventory(data);
                        boolean full = prior.tile instanceof net.minecraft.inventory.IInventory inv
                                && GtObservation.completeInventory(data, stacks.size(), inv.getSizeInventory());
                        observeCells(pos, stacks, now, full || GtObservation.emptyBus(data));
                        store(pos, prior.tile, "WAILA", now, items(stacks), full);
                        registry.acceptWailaStorage(pos, prior.tile, stacks, List.of(), now, full);
                    }
                }
                var held = contents.get(pos);
                var controller = machines.get(pos);
                String state = "no-usable-fields";
                if (machine && controller != null && controller.reading.observedMs() == now) state = "machine";
                else if (held != null && held.contents.observedMs == now)
                    state = held.contents.entries.isEmpty() ? "empty" : "contents";
                else if (kind == Kind.CHEST && registry.storageEvidence(pos).observedMs() == now) state = "items";
                responses.put(pos, new Response(now, state));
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
            else if (LocalWorkshop.standaloneChest(tile) || multiplayer && UnifiedStorageBridge.isGtDigitalChest(tile))
                kind = Kind.CHEST;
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
                if (t.kind() == Kind.CHEST) observeCells(pos, result.items(), observed, true);
                StationRegistry.get().acceptLocalStorage(prior.tile, result, observed);
                if (t.kind() == Kind.TANK && result.tanks().size() == 1) {
                    var tank = result.tanks().get(0);
                    boolean empty = tank.fluid == null || tank.fluid.amount == 0;
                    store(pos, prior.tile, "LOCAL", observed, GtObservation.tanks(result.tanks()), true,
                            empty && tank.capacity > 0 ? tank.capacity : null);
                }
            }
            case BUS -> {
                learn(pos, prior.tile, result.slots(), 0, 0);
                store(pos, prior.tile, "LOCAL", observed, items(result.items()), true);
            }
            case HATCH -> {
                learnTanks(pos, prior.tile, result.tanks());
                store(pos, prior.tile, "LOCAL", observed, GtObservation.tanks(result.tanks()), true);
            }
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
        if (old == null || old.until < until - 1000 || old.kind != kind
                || !pos.equals(old.controller) && !permitted(p, old)) {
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

    public void requestStorage(BlockPos3 pos) {
        if (world == null || pos == null || WorldStation.isZeroWalkVirtualStorage(pos)) return;
        watchStorage(pos);
        prioritize(pos, false, System.currentTimeMillis());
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
                    learnTanks(pos, tile(pos), tanks);
                    var visible = GtObservation.tanks(tanks);
                    if (visible.isEmpty()) contents.remove(pos);
                    else store(pos, tile(pos), "WINDOW", now, visible, false);
                }
            } else if (!slots.isEmpty()) {
                learn(pos, tile(pos), slots.size(), slots.stream().mapToInt(Slot::getSlotStackLimit).min().orElse(0), 0);
                var visible = items(slots.stream().map(Slot::getStack).toList());
                if (visible.isEmpty()) contents.remove(pos);
                else store(pos, tile(pos), "WINDOW", now, visible, false);
            }
        } catch (RuntimeException | LinkageError error) {
            if (!warned) GtnhRtsMod.LOG.debug("Unavailable GT port reading", error);
            warned = true;
        }
    }

    void remoteMachine(BlockPos3 pos, Container open,
                       com.gtnhrts.building.projection.BlueprintMachineConfig.InitialSync sync) {
        if (sync == null || !inSession() || open != player.openContainer) return;
        var station = StationRegistry.get().getStationAt(pos);
        var te = tile(pos);
        if (!matches(station, te)) return;
        Boolean active = sync.received(open, "machineActive") instanceof Boolean b ? b : null;
        Boolean enabled = sync.received(open, "powerSwitch") instanceof Boolean b ? b : null;
        Integer progress = sync.received(open, "progressTime") instanceof Number n ? n.intValue() : null;
        Integer total = sync.received(open, "maxProgressTime") instanceof Number n ? n.intValue() : null;
        Boolean incomplete = sync.received(open, "machine") instanceof Boolean b ? !b : null;
        if (active == null && progress == null && incomplete == null) return;
        long now = System.currentTimeMillis();
        var prior = machines.get(pos);
        if (prior != null && prior.tile == te && prior.reading.recent(now) && prior.reading.work().progress() != null
                && progress == null) return;
        var work = new MachineReading.Work(active, enabled, progress, total, null, null, null);
        var structure = new MachineReading.Structure(incomplete, null, null, null);
        remember(pos, te, station.metaTileId, new MachineReading(MachineReading.Source.MTEGUI, now, work,
                new MachineReading.Power(null, null, null), structure, List.of(), List.of(), List.of()));
    }

    /** Only the verified remote GT window may supply this snapshot. No player or configuration slots. */
    void remoteWindow(BlockPos3 pos, Container open, List<net.minecraftforge.fluids.FluidTankInfo> tanks,
                      com.gtnhrts.building.projection.BlueprintMachineConfig.InitialSync sync) {
        if (!inSession() || open != player.openContainer) return;
        var port = ports.get(pos);
        var te = tile(pos);
        if (te == null) return;
        long now = System.currentTimeMillis();
        if (sync != null && UnifiedStorageBridge.isGtDigitalChest(te)
                && StationRegistry.get().allowsLocalStorage(world, pos, null)) {
            var stock = GtObservation.digitalChest(open, sync.received(open, "storedCount"));
            if (stock != null) {
                observeCells(pos, stock, now, true);
            StationRegistry.get().acceptDigitalChest(pos, te, stock, now, StorageObservation.Source.MTEGUI);
                store(pos, te, "MTEGUI", now, items(stock), true);
            }
            return;
        }
        if (UnifiedStorageBridge.isGtDigitalTank(te) && StationRegistry.get().allowsLocalStorage(world, pos, null)) {
            if (tanks.size() != 1) return;
            var tank = tanks.get(0);
            boolean empty = (tank.fluid == null || tank.fluid.amount == 0) && tank.capacity > 0
                    && com.gtnhrts.interaction.window.ChestWindowSync.received(open);
            var liquids = GtObservation.tanks(tanks);
            if (empty || liquids.size() == 1) {
                StationRegistry.get().acceptRemoteTank(pos, te, liquids, now);
                store(pos, te, "MTEGUI", now, liquids, true, tank.capacity);
            }
            return;
        }
        if (!permitted(pos, port)) return;
        if (port.kind == Kind.HATCH) {
            if (tanks.isEmpty()) return;
            learnTanks(pos, te, tanks);
            var fluids = GtObservation.tanks(tanks);
            Integer capacity = fluids.isEmpty() && tanks.size() == 1 && tanks.get(0).capacity > 0
                    ? Integer.valueOf(tanks.get(0).capacity) : null;
            store(pos, te, "MTEGUI", now, fluids, capacity != null || !fluids.isEmpty(), capacity);
        } else {
            var adapter = com.gtnhrts.interaction.click.ContainerSlotAdapter.inspect(open, null, te);
            var slots = new LinkedHashSet<Slot>(adapter.machineInputSlots);
            slots.addAll(adapter.machineOutputSlots);
            slots.remove(adapter.circuitSlot);
            slots.removeIf(s -> com.gtnhrts.interaction.click.ContainerSlotAdapter.isPlayerInventorySlot(s)
                    || s instanceof com.cleanroommc.modularui.widgets.slot.ModularSlot ms && (ms.isPhantom() || !ms.func_111238_b()));
            if (slots.isEmpty()) return;
            learn(pos, te, slots.size(), slots.stream().mapToInt(Slot::getSlotStackLimit).min().orElse(0), 0);
            var visible = items(slots.stream().map(Slot::getStack).toList());
            store(pos, te, "MTEGUI", now, visible, com.gtnhrts.interaction.window.ChestWindowSync.received(open));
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
        if (permitted(pos, port)) {
            learnTanks(pos, tile(pos), tanks);
            rememberTanks(pos, tile(pos), GtObservation.tanks(tanks));
        }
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
        learnStock(pos, tile, entries);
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

    /** Short-lived signal for the nominated output, independent of the stock used in planning. */
    public Contents storageReply(BlockPos3 pos, long since) {
        var held = contents.get(pos);
        if (held == null || held.contents.observedMs < since || !inSession() || held.tile != tile(pos)
                || !("WAILA".equals(held.contents.source) || "MTEGUI".equals(held.contents.source)) || ports.containsKey(pos)
                || !StationRegistry.get().allowsLocalStorage(world, pos, null)) return null;
        var evidence = StationRegistry.get().storageEvidence(pos);
        return evidence.observedMs() > held.contents.observedMs || evidence.confidence() == StationRegistry.Confidence.CONFLICT
                ? null : held.contents;
    }

    private void learnTanks(BlockPos3 pos, TileEntity tile, List<?> tanks) {
        if (tanks.size() == 1 && tanks.get(0) instanceof net.minecraftforge.fluids.FluidTankInfo tank)
            learn(pos, tile, 0, 0, tank.capacity);
    }

    private PortSize learn(BlockPos3 pos, TileEntity tile, int slots, int limit, int tankMb) {
        if (!(tile instanceof IGregTechTileEntity gt)) return PortSize.UNKNOWN;
        int meta = gt.getMetaTileID();
        var prior = layouts.get(pos);
        PortSize base;
        if (prior != null && prior.tile == tile && prior.meta == meta) {
            if (slots <= 0 && limit <= 0 && tankMb <= 0) return prior.size;
            base = prior.size;
        } else {
            if (prior != null) contents.remove(pos);
            var layout = GtMachineInspector.inspectSlotLayout(tile);
            int count = layout == null ? 0 : Math.max(layout.inputCount, layout.outputCount);
            int tank = 0;
            try {
                if (gt.getMetaTileEntity() instanceof gregtech.api.metatileentity.implementations.MTEHatchOutput hatch
                        && count <= 0) tank = hatch.getCapacity();
            } catch (RuntimeException | LinkageError ignored) { /* Optional client-side capacity. */ }
            base = new PortSize(count, 0, tank, 0);
        }
        var size = new PortSize(slots > 0 ? slots : base.slots, limit > 0 ? limit : base.slotLimit,
                tankMb > 0 ? tankMb : base.tankMb, base.largestStack);
        layouts.put(pos, new Layout(tile, meta, size));
        return size;
    }

    /** An observed amount proves a lower bound even when the reply omits empty slots. */
    private void learnStock(BlockPos3 pos, TileEntity tile, List<MachineReading.Content> entries) {
        var port = ports.get(pos);
        if (port == null || entries.isEmpty() || !(tile instanceof IGregTechTileEntity gt)) return;
        var size = learn(pos, tile, 0, 0, 0);
        if (port.kind == Kind.BUS) {
            int largest = size.largestStack;
            for (var item : entries) largest = Math.max(largest, item.amount());
            if (largest > size.largestStack || entries.size() > size.slots)
                layouts.put(pos, new Layout(tile, gt.getMetaTileID(), new PortSize(
                        Math.max(size.slots, entries.size()), size.slotLimit, 0, largest)));
        } else if (entries.size() == 1) {
            var tank = entries.get(0);
            if (tank.capacity() != null) learn(pos, tile, 0, 0, tank.capacity());
        }
    }

    /** Reuse the machine type and previous window size at planning time, never previous stock. */
    public List<Bay> outletSizes(WorldStation station) {
        if (world == null || station.type != StationType.GT_MULTIBLOCK || !inSession()) return List.of();
        var result = new ArrayList<Bay>();
        for (var group : List.of(station.outputBuses, station.outputHatches)) for (var pos : group) {
            if (StorageAccessConfig.get().portAccess(station, pos) != StorageAccessConfig.Access.ALLOWED) continue;
            var tile = tile(pos);
            if (tile != null) result.add(new Bay(pos, group == station.outputHatches, learn(pos, tile, 0, 0, 0), null));
        }
        return result;
    }

    /** All members of a shared order can see the same bus. Count each physical position once. */
    public List<Bay> bays(List<BlockPos3> buses, List<BlockPos3> hatches, long since) {
        if (ports.isEmpty() || !inSession()) return List.of();
        var result = new ArrayList<Bay>();
        var seen = new LinkedHashSet<BlockPos3>();
        for (var group : List.of(buses, hatches)) for (var p : group) {
            if (!seen.add(p) || !permitted(p, ports.get(p))) continue;
            var tile = tile(p);
            if (tile == null) continue;
            var size = learn(p, tile, 0, 0, 0);
            var current = contents(p);
            if (current != null && current.observedMs < since) current = null;
            result.add(new Bay(p, group == hatches, size, current));
        }
        return result;
    }

    public static List<MachineReading.Content> stock(List<Bay> bays) {
        var result = new ArrayList<MachineReading.Content>();
        for (var bay : bays) if (bay.stock != null) result.addAll(bay.stock.entries);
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
