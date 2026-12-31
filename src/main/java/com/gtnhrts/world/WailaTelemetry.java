package com.gtnhrts.world;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.gtnhrts.building.topdown.platform.nbt.NbtCompat;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.world.MachineReading.Content;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.TickEvent;
import gregtech.api.interfaces.tileentity.IGregTechTileEntity;
import net.minecraft.block.Block;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.EntityPlayerSP;
import net.minecraft.entity.Entity;
import net.minecraft.inventory.IInventory;
import net.minecraft.nbt.NBTBase;
import net.minecraft.nbt.NBTTagByteArray;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagIntArray;
import net.minecraft.nbt.NBTTagList;
import net.minecraft.nbt.NBTTagString;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.World;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.EmptyChunk;
import net.minecraftforge.fluids.IFluidHandler;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 通过 GTNH 内置 WAILA 通道采集当前维度所有已加载方块实体与实体的服务端读数。
 *
 * <p>方块走 {@code TERequest}，实体走 {@code EntRequest}；回包由客户端 WAILA 写入
 * {@code DataAccessorCommon.remoteNbt}，并由 mixin 在写入时入队，不依赖 WAILA 的 HUD 焦点。</p>
 *
 * <p>生产仅订阅正在使用的目标，与显式开启的诊断共用一个限速器，空闲时不扫描。</p>
 */
public final class WailaTelemetry {
    private static final WailaTelemetry INSTANCE = new WailaTelemetry();
    private static final long RESPONSE_TIMEOUT_MS = 3000L;
    private static final long TARGET_RESCAN_MS = 2000L;
    private static final int MAX_RATE = 10;
    private static final Pattern INDEXED_ITEM_KEY = Pattern.compile(
            "^(inputItems|outputItems|outputRecipeItems|outputItemStack)(\\d+)$");

    private final Bridge bridge = new Bridge();
    private final Map<Target, TargetInfo> targets = new LinkedHashMap<>();
    private final Map<Target, Sample> samples = new LinkedHashMap<>();
    private final Map<Target, Long> lastRequestedMs = new HashMap<>();
    private final Map<EntityTarget, EntityInfo> entityTargets = new LinkedHashMap<>();
    private final Map<EntityTarget, EntitySample> entitySamples = new LinkedHashMap<>();
    private final Map<EntityTarget, Long> lastRequestedEntityMs = new HashMap<>();
    private final ConcurrentLinkedQueue<NBTTagCompound> capturedResponses = new ConcurrentLinkedQueue<>();
    private volatile boolean captureHooksSeen;

    private volatile boolean enabled;
    private volatile WorkshopObservations.Inquiry inquiry;
    private EntityPlayerSP sessionPlayer;
    private int accessRevision;
    private int workSent, workAccepted, workTimeouts;
    private int ratePerSecond = 4;
    private long intervalMs = 250L;
    private long nextSendMs;
    private long lastTargetScanMs;
    private Target outstanding;
    private EntityTarget outstandingEntity;
    private long outstandingSinceMs;
    private int consecutiveTimeouts;
    private int requestsSent;
    private int responsesAccepted;
    private int responsesIgnored;
    private int timeouts;
    private int sendErrors;
    private String lastError = "";
    private long lastResponseMs;

    private World sessionWorld;
    private int sessionDimension = Integer.MIN_VALUE;
    private Object lastSeenNbt;

    private WailaTelemetry() {}

    public static WailaTelemetry get() {
        return INSTANCE;
    }

    /** 启动或调整采集频率；WAILA 不在客户端时返回 false。 */
    public synchronized boolean start(int requestedRate) {
        ratePerSecond = Math.max(1, Math.min(MAX_RATE, requestedRate <= 0 ? 4 : requestedRate));
        intervalMs = Math.max(50L, 1000L / ratePerSecond);
        ensureBridge();
        if (!bridge.available) {
            enabled = false;
            lastError = bridge.error;
            return false;
        }
        if (!enabled) {
            enabled = true;
            requestsSent = 0;
            responsesAccepted = 0;
            responsesIgnored = 0;
            timeouts = 0;
            sendErrors = 0;
            consecutiveTimeouts = 0;
            lastError = "";
            nextSendMs = 0L;
            lastTargetScanMs = 0L;
            capturedResponses.clear();
            lastSeenNbt = bridge.readRemoteNbt();
        } else {
            nextSendMs = Math.min(nextSendMs, System.currentTimeMillis() + intervalMs);
        }
        return true;
    }

    public synchronized void stop() {
        enabled = false;
        clear();
    }

    public synchronized void clear() {
        resetSession();
    }

    public synchronized boolean isEnabled() {
        return enabled;
    }

    /**
     * 返回当前方块实体读数。{@code category} 可为 all、machine、storage 或 crop；{@code query} 对
     * 方块名、tile 类名、物品 ID 和流体名做包含匹配。
     */
    public synchronized JsonObject snapshotJson(boolean includeNbt, String category, String query, int limit, int offset) {
        var mc = Minecraft.getMinecraft();
        if (sessionWorld != null && !sameSession(mc)) resetSession();
        String cat = category == null ? "all" : category.trim().toLowerCase(Locale.ROOT);
        if (!"machine".equals(cat) && !"storage".equals(cat) && !"crop".equals(cat) && !"entity".equals(cat)) cat = "all";
        String q = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        int pageSize = Math.max(1, Math.min(1000, limit));
        int from = Math.max(0, offset);

        List<Map.Entry<Target, Sample>> matched = new ArrayList<>();
        if (!"entity".equals(cat)) {
            for (Map.Entry<Target, Sample> entry : samples.entrySet()) {
                Target target = entry.getKey();
                TargetInfo info = targets.get(target);
                if (info == null) continue;
                Sample sample = entry.getValue();
                if (!matchesCategory(info, sample, cat) || !matchesQuery(info, sample, q)) continue;
                matched.add(entry);
            }
            matched.sort(Comparator.comparingInt((Map.Entry<Target, Sample> e) -> e.getKey().x())
                    .thenComparingInt(e -> e.getKey().z())
                    .thenComparingInt(e -> e.getKey().y()));
        }

        List<Map.Entry<EntityTarget, EntitySample>> matchedEntities = new ArrayList<>();
        if ("all".equals(cat) || "entity".equals(cat)) {
            for (Map.Entry<EntityTarget, EntitySample> entry : entitySamples.entrySet()) {
                EntitySample sample = entry.getValue();
                EntityInfo info = entityTargets.get(entry.getKey());
                if (info == null) continue;
                if (!matchesEntityQuery(sample, info, q)) continue;
                matchedEntities.add(entry);
            }
            matchedEntities.sort(Comparator.comparingInt(e -> e.getKey().entityId));
        }

        JsonObject root = statusJson();
        root.addProperty("totalMatched", matched.size() + matchedEntities.size());
        root.addProperty("totalTiles", matched.size());
        root.addProperty("totalEntities", matchedEntities.size());
        root.addProperty("offset", Math.min(from, Math.max(matched.size(), matchedEntities.size())));
        root.addProperty("limit", pageSize);
        JsonArray rows = new JsonArray();
        int to = Math.min(matched.size(), from + pageSize);
        for (int i = from; i < to; i++) {
            Map.Entry<Target, Sample> entry = matched.get(i);
            TargetInfo info = targets.get(entry.getKey());
            if (info != null) rows.add(sampleJson(entry.getKey(), info, entry.getValue(), includeNbt));
        }
        root.add("tiles", rows);
        JsonArray entityRows = new JsonArray();
        int entityTo = Math.min(matchedEntities.size(), from + pageSize);
        for (int i = Math.min(from, matchedEntities.size()); i < entityTo; i++) {
            Map.Entry<EntityTarget, EntitySample> entry = matchedEntities.get(i);
            EntityInfo info = entityTargets.get(entry.getKey());
            if (info != null) entityRows.add(entitySampleJson(entry.getKey(), info, entry.getValue(), includeNbt));
        }
        root.add("entities", entityRows);
        return root;
    }

    public synchronized JsonObject statusJson() {
        ensureBridge();
        long now = System.currentTimeMillis();
        JsonObject out = new JsonObject();
        out.addProperty("ok", true);
        out.addProperty("available", bridge.available);
        out.addProperty("enabled", enabled);
        out.addProperty("ratePerSecond", ratePerSecond);
        out.addProperty("minIntervalMs", intervalMs);
        out.addProperty("targets", targets.size());
        out.addProperty("samples", samples.size());
        out.addProperty("entityTargets", entityTargets.size());
        out.addProperty("entitySamples", entitySamples.size());
        out.addProperty("outstanding", inquiry != null || outstanding != null || outstandingEntity != null);
        if (outstanding != null) {
            JsonObject t = new JsonObject();
            t.addProperty("x", outstanding.x);
            t.addProperty("y", outstanding.y);
            t.addProperty("z", outstanding.z);
            t.addProperty("dimension", outstanding.dimension);
            t.addProperty("ageMs", Math.max(0L, now - outstandingSinceMs));
            out.add("outstandingTarget", t);
        }
        if (outstandingEntity != null) {
            JsonObject t = new JsonObject();
            t.addProperty("entityId", outstandingEntity.entityId);
            t.addProperty("dimension", outstandingEntity.dimension);
            t.addProperty("ageMs", Math.max(0L, now - outstandingSinceMs));
            out.add("outstandingEntityTarget", t);
        }
        out.addProperty("jobWaiting", inquiry != null);
        out.addProperty("jobRequests", workSent);
        out.addProperty("jobResponses", workAccepted);
        out.addProperty("jobTimeouts", workTimeouts);
        out.addProperty("requestsSent", requestsSent);
        out.addProperty("responsesAccepted", responsesAccepted);
        out.addProperty("responsesIgnored", responsesIgnored);
        out.addProperty("timeouts", timeouts);
        out.addProperty("sendErrors", sendErrors);
        out.addProperty("consecutiveTimeouts", consecutiveTimeouts);
        out.addProperty("lastError", lastError == null ? "" : lastError);
        out.addProperty("lastResponseAgeMs", lastResponseMs <= 0L ? -1L : Math.max(0L, now - lastResponseMs));
        out.addProperty("lastTargetScanAgeMs", lastTargetScanMs <= 0L ? -1L : Math.max(0L, now - lastTargetScanMs));
        return out;
    }

    /**
     * WAILA 客户端收到 TENBTData 时的旁听入口。可能运行在 Netty 线程，只入队和复制，
     * 状态更新统一在客户端 tick 消费。
     */
    public void onResponse(NBTTagCompound tag) {
        captureHooksSeen = true;
        if (tag != null && (enabled || inquiry != null)) capturedResponses.offer((NBTTagCompound) tag.copy());
    }

    @SubscribeEvent
    public void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;
        synchronized (this) {
            try {
                tick();
            } catch (RuntimeException | LinkageError ex) {
                lastError = "read: " + ex.getClass().getSimpleName();
                inquiry = null;
                outstanding = null;
                outstandingEntity = null;
                nextSendMs = System.currentTimeMillis() + 5000;
            }
        }
    }

    private boolean sameSession(Minecraft mc) {
        return mc != null && sessionWorld != null && mc.theWorld == sessionWorld && sessionPlayer == mc.thePlayer
                && sessionWorld.provider != null && sessionWorld.provider.dimensionId == sessionDimension
                && accessRevision == StorageAccessConfig.get().getRevision();
    }

    private void tick() {
        var workshop = WorkshopObservations.get();
        if (!enabled && inquiry == null && !workshop.hasRequests()) {
            if (sessionWorld != null && !sameSession(Minecraft.getMinecraft())) resetSession();
            return;
        }
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.theWorld == null || mc.thePlayer == null) {
            resetSession();
            return;
        }
        ensureBridge();
        if (!bridge.available) {
            enabled = false;
            lastError = bridge.error;
            return;
        }
        long now = System.currentTimeMillis();
        int dim = mc.theWorld.provider != null ? mc.theWorld.provider.dimensionId : 0;
        if (!sameSession(mc)) {
            resetSession();
            sessionWorld = mc.theWorld;
            sessionPlayer = mc.thePlayer;
            accessRevision = StorageAccessConfig.get().getRevision();
            sessionDimension = dim;
            lastSeenNbt = bridge.readRemoteNbt();
        }
        if (enabled && (lastTargetScanMs == 0L || now - lastTargetScanMs >= TARGET_RESCAN_MS)) {
            refreshTargets(mc);
            lastTargetScanMs = now;
        }
        drainCapturedResponses(now);
        if (!captureHooksSeen) pollResponse(now);
        if (outstanding != null || outstandingEntity != null || inquiry != null) {
            if (now - outstandingSinceMs < (inquiry == null ? RESPONSE_TIMEOUT_MS : 1500L)) return;
            boolean job = inquiry != null;
            if (job) {
                workTimeouts++;
                workshop.timeout(inquiry.pos(), now);
            } else timeouts++;
            outstanding = null;
            outstandingEntity = null;
            inquiry = null;
            consecutiveTimeouts++;
            long backoff = Math.max(250, intervalMs) * (1L << Math.min(consecutiveTimeouts, 6));
            // One silent port should not hold up another controller. Keep the shared limit for outages.
            if (!job || consecutiveTimeouts > 1)
                nextSendMs = Math.max(nextSendMs, now + Math.min(30000L, backoff));
        }
        if (now < nextSendMs) return;
        // 不打开容器，也不启动诊断用的全区扫描。即使诊断已开启也只发一个在途请求。
        var work = workshop.nextInquiry(now);
        if (work != null) {
            var pos = work.pos();
            lastSeenNbt = bridge.readRemoteNbt();
            inquiry = work;
            outstandingSinceMs = now;
            try {
                bridge.send(dim, pos.x, pos.y, pos.z);
                workSent++;
                nextSendMs = now + (enabled ? Math.max(250, intervalMs) : 250);
            } catch (Exception | LinkageError failure) {
                inquiry = null;
                sendErrors++;
                lastError = "job: " + failure.getClass().getSimpleName();
                nextSendMs = now + 5000L;
            }
            return;
        }
        if (!enabled || (targets.isEmpty() && entityTargets.isEmpty())) return;
        Target nextTile = pickNextTarget(mc.thePlayer);
        EntityTarget nextEntity = pickNextEntity();
        if (nextTile == null && nextEntity == null) return;
        long tileLast = nextTile == null ? Long.MAX_VALUE : lastRequestedMs.getOrDefault(nextTile, 0L);
        long entityLast = nextEntity == null ? Long.MAX_VALUE : lastRequestedEntityMs.getOrDefault(nextEntity, 0L);
        boolean requestEntity = nextEntity != null && (nextTile == null || entityLast < tileLast);
        try {
            if (requestEntity) {
                bridge.sendEntity(sessionDimension, nextEntity.entityId);
                outstandingEntity = nextEntity;
                lastRequestedEntityMs.put(nextEntity, now);
            } else {
                bridge.send(sessionDimension, nextTile.x, nextTile.y, nextTile.z);
                outstanding = nextTile;
                lastRequestedMs.put(nextTile, now);
            }
            outstandingSinceMs = now;
            requestsSent++;
            nextSendMs = now + intervalMs;
        } catch (Throwable failure) {
            sendErrors++;
            lastError = failure.getClass().getSimpleName() + ": " + failure.getMessage();
            nextSendMs = now + 5000L;
            if (failure instanceof ClassNotFoundException || failure instanceof NoClassDefFoundError) enabled = false;
        }
    }

    private void resetSession() {
        sessionWorld = null;
        sessionPlayer = null;
        inquiry = null;
        lastResponseMs = 0;
        workSent = workAccepted = workTimeouts = 0;
        sessionDimension = Integer.MIN_VALUE;
        targets.clear();
        samples.clear();
        lastRequestedMs.clear();
        entityTargets.clear();
        entitySamples.clear();
        lastRequestedEntityMs.clear();
        outstanding = null;
        outstandingEntity = null;
        lastTargetScanMs = 0L;
        nextSendMs = 0L;
        consecutiveTimeouts = 0;
        lastSeenNbt = null;
        capturedResponses.clear();
    }

    private void ensureBridge() {
        if (!bridge.tried) bridge.init();
    }

    private void refreshTargets(Minecraft mc) {
        World world = mc.theWorld;
        EntityPlayerSP player = mc.thePlayer;
        if (world == null || player == null || world.provider == null) return;
        int pcx = ((int) Math.floor(player.posX)) >> 4;
        int pcz = ((int) Math.floor(player.posZ)) >> 4;
        int radius = Math.max(2, Math.min(32, mc.gameSettings.renderDistanceChunks + 1));
        var allowed = ObservationAccess.allowed(mc, true);
        Map<Target, TargetInfo> next = new LinkedHashMap<>();
        for (int cx = pcx - radius; cx <= pcx + radius; cx++) {
            for (int cz = pcz - radius; cz <= pcz + radius; cz++) {
                Chunk chunk = world.getChunkFromChunkCoords(cx, cz);
                if (chunk == null || !chunk.isChunkLoaded || chunk instanceof EmptyChunk) continue;
                List<TileEntity> tiles;
                try {
                    tiles = new ArrayList<>(chunk.chunkTileEntityMap.values());
                } catch (RuntimeException concurrent) {
                    continue;
                }
                for (TileEntity te : tiles) {
                    if (te == null || te.isInvalid() || te.getWorldObj() != world) continue;
                    if ((te.xCoord >> 4) != cx || (te.zCoord >> 4) != cz) continue;
                    if (!isRelevantTile(te, allowed)) continue;
                    Target target = new Target(sessionDimension, te.xCoord, te.yCoord, te.zCoord);
                    next.put(target, describeTarget(world, te, target));
                }
            }
        }
        // 客户端世界里还有少量已加载但不在渲染半径内的方块实体，单独补一遍。
        try {
            for (Object object : new ArrayList<Object>(world.loadedTileEntityList)) {
                if (!(object instanceof TileEntity te) || te.isInvalid() || te.getWorldObj() != world) continue;
                if (StationRegistry.loadedStorageChunk(world, te.xCoord, te.yCoord, te.zCoord) == null) continue;
                if (!isRelevantTile(te, allowed)) continue;
                Target target = new Target(sessionDimension, te.xCoord, te.yCoord, te.zCoord);
                next.putIfAbsent(target, describeTarget(world, te, target));
            }
        } catch (RuntimeException ignored) {
            // 列表正在被客户端 tick 修改时，以区块快照为准。
        }
        for (Target target : next.keySet()) {
            TargetInfo previous = targets.get(target);
            if (previous != null && !previous.equals(next.get(target))) {
                samples.remove(target);
                lastRequestedMs.remove(target);
            }
        }
        targets.clear();
        targets.putAll(next);
        samples.keySet().removeIf(target -> !next.containsKey(target));
        lastRequestedMs.keySet().removeIf(target -> !next.containsKey(target));
        if (outstanding != null && !next.containsKey(outstanding)) outstanding = null;
        refreshEntityTargets(mc);
    }

    private void refreshEntityTargets(Minecraft mc) {
        Map<EntityTarget, EntityInfo> next = new LinkedHashMap<>();
        try {
            for (Object object : new ArrayList<Object>(mc.theWorld.loadedEntityList)) {
                if (!(object instanceof Entity entity) || entity.isDead) continue;
                EntityTarget target = new EntityTarget(sessionDimension, entity.getEntityId());
                next.putIfAbsent(target, new EntityInfo(entity.getClass().getName(),
                        String.valueOf(entity.getCommandSenderName())));
            }
        } catch (RuntimeException ignored) {
            // 实体列表正在变化时，保留上一轮候选。
        }
        for (EntityTarget target : next.keySet()) {
            EntityInfo previous = entityTargets.get(target);
            if (previous != null && !previous.equals(next.get(target))) {
                entitySamples.remove(target);
                lastRequestedEntityMs.remove(target);
            }
        }
        entityTargets.clear();
        entityTargets.putAll(next);
        entitySamples.keySet().removeIf(target -> !next.containsKey(target));
        lastRequestedEntityMs.keySet().removeIf(target -> !next.containsKey(target));
        if (outstandingEntity != null && !next.containsKey(outstandingEntity)) outstandingEntity = null;
    }

    private static boolean isRelevantTile(TileEntity te, java.util.Set<BlockPos3> allowed) {
        if (te == null) return false;
        var pos = new BlockPos3(te.xCoord, te.yCoord, te.zCoord);
        if ((te instanceof IGregTechTileEntity || te instanceof IInventory || te instanceof IFluidHandler)
                && !allowed.contains(pos)) return false;
        if (te instanceof IGregTechTileEntity gt) {
            try {
                // WAILA provider、覆盖板、线缆和机器控制器都在各自 TE 上；只跳过尚未初始化的 GT 实体。
                return gt.getMetaTileEntity() != null;
            } catch (RuntimeException | LinkageError failure) {
                return true;
            }
        }
        // 不按接口和类名过滤：作物架、神秘罐、坩埚、告示牌、头颅等只要持有 TE，
        // WAILA 服务端处理器就能返回 writeToNBT 或 provider NBT。
        return true;
    }

    private static TargetInfo describeTarget(World world, TileEntity te, Target target) {
        Block block = world.getBlock(target.x, target.y, target.z);
        String blockId = block == null ? "" : String.valueOf(Block.blockRegistry.getNameForObject(block));
        String blockName = block == null ? "" : String.valueOf(block.getLocalizedName());
        int meta = world.getBlockMetadata(target.x, target.y, target.z);
        String tileClass = te.getClass().getName();
        String simple = te.getClass().getSimpleName().toLowerCase(Locale.ROOT);
        boolean gt = te instanceof IGregTechTileEntity;
        boolean inventory = te instanceof IInventory;
        boolean fluid = te instanceof IFluidHandler;
        boolean hatchLike = false;
        if (gt) {
            try {
                Object mte = ((IGregTechTileEntity) te).getMetaTileEntity();
                String mteName = mte == null ? "" : mte.getClass().getSimpleName().toLowerCase(Locale.ROOT);
                hatchLike = mteName.contains("hatch") || mteName.contains("bus") || mteName.contains("chest")
                        || mteName.contains("tank") || mteName.contains("drawer") || mteName.contains("barrel");
            } catch (RuntimeException | LinkageError failure) {
                hatchLike = false;
            }
        }
        String lowerClass = tileClass.toLowerCase(Locale.ROOT);
        boolean cropLike = lowerClass.contains("crop");
        boolean nameMachine = simple.contains("machine") || simple.contains("generator") || simple.contains("reactor")
                || simple.contains("engine") || simple.contains("controller");
        boolean nameStorage = simple.contains("chest") || simple.contains("tank") || simple.contains("barrel")
                || simple.contains("drawer") || simple.contains("storage");
        boolean machineLike = gt ? !hatchLike : nameMachine;
        boolean storageLike = gt ? hatchLike
                : (nameStorage || (!nameMachine && !cropLike && (inventory || fluid)));
        return new TargetInfo(blockId, blockName, meta, tileClass, machineLike, storageLike, inventory, fluid, gt, cropLike);
    }

    private Target pickNextTarget(EntityPlayerSP player) {
        Target best = null;
        long bestLast = Long.MAX_VALUE;
        double bestDistance = Double.MAX_VALUE;
        for (Target candidate : targets.keySet()) {
            if (candidate.equals(outstanding)) continue;
            long last = lastRequestedMs.getOrDefault(candidate, 0L);
            double distance = player == null ? 0.0
                    : player.getDistanceSq(candidate.x + 0.5, candidate.y + 0.5, candidate.z + 0.5);
            if (best == null || last < bestLast || (last == bestLast && distance < bestDistance)) {
                best = candidate;
                bestLast = last;
                bestDistance = distance;
            }
        }
        return best;
    }

    private EntityTarget pickNextEntity() {
        EntityTarget best = null;
        long bestLast = Long.MAX_VALUE;
        for (EntityTarget candidate : entityTargets.keySet()) {
            if (candidate.equals(outstandingEntity)) continue;
            long last = lastRequestedEntityMs.getOrDefault(candidate, 0L);
            if (best == null || last < bestLast
                    || (last == bestLast && candidate.entityId < best.entityId)) {
                best = candidate;
                bestLast = last;
            }
        }
        return best;
    }

    private void drainCapturedResponses(long now) {
        NBTTagCompound tag;
        int drained = 0;
        while (drained++ < 64 && (tag = capturedResponses.poll()) != null) {
            acceptResponseTag(tag, now);
        }
    }

    private void pollResponse(long now) {
        Object current = bridge.readRemoteNbt();
        if (current == lastSeenNbt) return;
        lastSeenNbt = current;
        if (current instanceof NBTTagCompound tag) acceptResponseTag(tag, now);
    }

    private void acceptResponseTag(NBTTagCompound tag, long now) {
        if (inquiry != null && matches(tag, inquiry.pos())) {
            var request = inquiry;
            inquiry = null;
            consecutiveTimeouts = 0;
            lastResponseMs = now;
            workAccepted++;
            if (!StorageObservation.stale(outstandingSinceMs, now, 1500)) request.receive().accept(tag);
            return;
        }
        if (!enabled) return;
        if (tag.hasKey("WailaEntityID", 3)) {
            EntityTarget entityTarget = new EntityTarget(sessionDimension, tag.getInteger("WailaEntityID"));
            if (!entityTargets.containsKey(entityTarget)) {
                responsesIgnored++;
                return;
            }
            EntityInfo info = entityTargets.get(entityTarget);
            NBTTagCompound raw = (NBTTagCompound) tag.copy();
            EntitySample sample = new EntitySample(sessionDimension, entityTarget.entityId, now,
                    info == null ? "" : info.entityClass, info == null ? "" : info.displayName, raw,
                    parseItems(raw), parseFluids(raw));
            entitySamples.put(entityTarget, sample);
            lastResponseMs = now;
            responsesAccepted++;
            if (entityTarget.equals(outstandingEntity)) {
                outstandingEntity = null;
                consecutiveTimeouts = 0;
            }
            return;
        }
        Target target = targetOf(tag);
        if (target == null || !targets.containsKey(target)) {
            responsesIgnored++;
            return;
        }
        Sample sample = parseSample(target, tag, now);
        samples.put(target, sample);
        lastResponseMs = now;
        responsesAccepted++;
        if (target.equals(outstanding)) {
            outstanding = null;
            consecutiveTimeouts = 0;
        }
    }

    static boolean matches(NBTTagCompound tag, BlockPos3 p) {
        return !tag.hasKey("WailaEntityID") && tag.hasKey("WailaX", 3) && tag.hasKey("WailaY", 3)
                && tag.hasKey("WailaZ", 3) && tag.getInteger("WailaX") == p.x
                && tag.getInteger("WailaY") == p.y && tag.getInteger("WailaZ") == p.z;
    }

    private Target targetOf(NBTTagCompound tag) {
        if (!tag.hasKey("WailaX", 3) || !tag.hasKey("WailaY", 3) || !tag.hasKey("WailaZ", 3)) return null;
        int x = tag.getInteger("WailaX");
        int y = tag.getInteger("WailaY");
        int z = tag.getInteger("WailaZ");
        Target key = new Target(sessionDimension, x, y, z);
        return targets.containsKey(key) ? key : null;
    }

    private Sample parseSample(Target target, NBTTagCompound tag, long now) {
        TargetInfo info = targets.get(target);
        MachineReading machine = null;
        if (info != null && info.gtTile) {
            try {
                machine = GtObservation.read(tag, true, MachineReading.Source.WAILA, now);
                if (machine == null) machine = GtObservation.read(tag, false, MachineReading.Source.WAILA, now);
            } catch (RuntimeException | LinkageError failure) {
                lastError = "machine parse: " + failure.getClass().getSimpleName() + ": " + failure.getMessage();
            }
        }
        List<ItemSlot> items = parseItems(tag);
        List<FluidContent> fluids = parseFluids(tag);
        CropReading crop = parseCrop(tag, info);
        Sample previous = samples.get(target);
        Double speed = null;
        Long estimatedRemainingTicks = null;
        Long estimatedRemainingMs = null;
        Integer progressDelta = null;
        Long sampleIntervalMs = null;
        if (machine != null && previous != null && previous.machine != null) {
            var pair = new MachineReading.Sample(machine, previous.machine, false);
            if (pair.progressing(now) && machine.expected().equals(previous.machine.expected())
                    && now - previous.observedAtMs >= 50) {
                progressDelta = machine.work().progress() - previous.machine.work().progress();
                sampleIntervalMs = now - previous.observedAtMs;
                speed = progressDelta * 1000.0 / sampleIntervalMs;
                long ticks = pair.remainingTicks(now);
                if (ticks >= 0) {
                    estimatedRemainingTicks = ticks;
                    estimatedRemainingMs = ticks * 50;
                }
            }
        }
        String wailaId = tag.hasKey("WailaID", 8) ? tag.getString("WailaID") : "";
        String tileClass = info == null ? "" : info.tileClass;
        return new Sample(sessionDimension, target, now, wailaId, tileClass,
                (NBTTagCompound) tag.copy(), machine, speed, estimatedRemainingTicks, estimatedRemainingMs,
                progressDelta, sampleIntervalMs, items, fluids, crop);
    }

    private static CropReading parseCrop(NBTTagCompound tag, TargetInfo info) {
        boolean cropTag = info != null && info.cropLike;
        if (!cropTag && !tag.hasKey("wp", 99) && !tag.hasKey("wf", 9)) return null;
        String cropId = "";
        Integer growth = null;
        Integer gain = null;
        Integer resistance = null;
        Boolean analyzed = null;
        if (tag.hasKey("crop", 10)) {
            NBTTagCompound crop = tag.getCompoundTag("crop");
            if (crop.hasKey("crop", 8)) cropId = crop.getString("crop");
            if (crop.hasKey("gr", 99)) growth = intValue(crop, "gr", 0);
            if (crop.hasKey("ga", 99)) gain = intValue(crop, "ga", 0);
            if (crop.hasKey("re", 99)) resistance = intValue(crop, "re", 0);
            if (crop.hasKey("scan", 99)) analyzed = boolValue(crop, "scan", false);
        }
        Integer progress = tag.hasKey("progress", 99) ? intValue(tag, "progress", 0) : null;
        Float growthPercent = tag.hasKey("wp", 99) ? floatValue(tag, "wp", 0f) : null;
        Boolean sick = tag.hasKey("sick", 99) ? boolValue(tag, "sick", false) : null;
        Boolean crossCrop = tag.hasKey("crossCrop", 99) ? boolValue(tag, "crossCrop", false) : null;
        Integer water = tag.hasKey("water", 99) ? intValue(tag, "water", 0) : null;
        Integer fertilizer = tag.hasKey("fert", 99) ? intValue(tag, "fert", 0) : null;
        Integer weedEx = tag.hasKey("weedex", 99) ? intValue(tag, "weedex", 0) : null;
        List<CropRequirement> failed = new ArrayList<>();
        NBTTagList wf = tag.getTagList("wf", 10);
        for (int i = 0; i < wf.tagCount(); i++) {
            NBTBase element = NbtCompat.listElement(wf, i);
            if (!(element instanceof NBTTagCompound requirement)) continue;
            String key = requirement.hasKey("k", 8) ? requirement.getString("k") : "";
            List<String> values = new ArrayList<>();
            NBTTagList list = requirement.getTagList("v", 8);
            for (int j = 0; j < list.tagCount(); j++) {
                NBTBase value = NbtCompat.listElement(list, j);
                if (value instanceof NBTTagString string) values.add(string.func_150285_a_());
            }
            failed.add(new CropRequirement(key, List.copyOf(values)));
        }
        return new CropReading(cropId, growth, gain, resistance, analyzed, progress, growthPercent, sick,
                crossCrop, water, fertilizer, weedEx, List.copyOf(failed));
    }

    private static boolean boolValue(NBTTagCompound tag, String key, boolean fallback) {
        if (tag == null || !tag.hasKey(key, 99)) return fallback;
        NBTBase value = tag.getTag(key);
        return value instanceof NBTBase.NBTPrimitive && ((NBTBase.NBTPrimitive) value).func_150290_f() != 0;
    }

    private static float floatValue(NBTTagCompound tag, String key, float fallback) {
        if (tag == null || !tag.hasKey(key, 99)) return fallback;
        NBTBase value = tag.getTag(key);
        return value instanceof NBTBase.NBTPrimitive ? ((NBTBase.NBTPrimitive) value).func_150288_h() : fallback;
    }

    private static List<ItemSlot> parseItems(NBTTagCompound tag) {
        List<ItemSlot> out = new ArrayList<>();
        if (tag.hasKey("Items", 9)) {
            parseItemList(tag, "Items", "inventory", out);
        } else if (tag.hasKey("Inventory", 9)) {
            parseItemList(tag, "Inventory", "inventory", out);
        } else if (tag.hasKey("list", 9)) {
            parseItemList(tag, "list", "inventory", out);
        }
        for (String key : new ArrayList<>(tag.func_150296_c())) {
            Matcher matcher = INDEXED_ITEM_KEY.matcher(key);
            if (!matcher.matches()) continue;
            if (!tag.hasKey(key, 10)) continue;
            int index = parseIndex(matcher.group(2));
            String role = switch (matcher.group(1)) {
                case "inputItems" -> "input";
                case "outputItemStack", "outputRecipeItems" -> "recipe_output";
                default -> "output";
            };
            int forcedValue = "outputItemStack".equals(matcher.group(1))
                    ? intValue(tag, "outputItemCount" + index, -1) : -1;
            Integer forced = forcedValue >= 0 ? forcedValue : null;
            ItemSlot slot = itemSlot(tag.getCompoundTag(key), role, index, forced);
            if (slot != null) out.add(slot);
        }
        return List.copyOf(out);
    }

    private static void parseItemList(NBTTagCompound tag, String key, String role, List<ItemSlot> out) {
        NBTTagList list = tag.getTagList(key, 10);
        for (int i = 0; i < list.tagCount(); i++) {
            NBTBase element = NbtCompat.listElement(list, i);
            if (!(element instanceof NBTTagCompound compound)) continue;
            ItemSlot slot = itemSlot(compound, role, i, null);
            if (slot != null) out.add(slot);
        }
    }

    private static ItemSlot itemSlot(NBTTagCompound item, String role, int fallbackSlot, Integer forcedCount) {
        if (item == null) return null;
        String id = item.getString("id");
        if (item.hasKey("id", 99)) {
            var type = net.minecraft.item.Item.getItemById(item.getInteger("id"));
            if (type == null) return null;
            id = com.gtnhrts.production.recipe.ItemKeyAdapter.getCachedRegistryId(type);
        }
        if (id == null || id.isEmpty()) return null;
        int count = forcedCount != null ? forcedCount : intValue(item, "Count",
                intValue(item, "count", intValue(item, "Amount", 0)));
        if (count <= 0) return null;
        int damage = intValue(item, "Damage", intValue(item, "damage", 0));
        int slot = intValue(item, "IntSlot", intValue(item, "Slot", intValue(item, "slot", fallbackSlot)));
        String nbt = item.hasKey("tag", 10) ? item.getCompoundTag("tag").toString() : null;
        return new ItemSlot(slot, role, id, count, damage, nbt);
    }

    private static List<FluidContent> parseFluids(NBTTagCompound tag) {
        List<FluidContent> out = new ArrayList<>();
        for (String key : new ArrayList<>(tag.func_150296_c())) {
            NBTBase value = tag.getTag(key);
            if (value instanceof NBTTagCompound compound) {
                FluidContent fluid = fluidValue(compound, key);
                if (fluid != null) out.add(fluid);
            } else if (value instanceof NBTTagList list && (key.toLowerCase(Locale.ROOT).contains("tank")
                    || key.equals("fluidInfo"))) {
                for (int i = 0; i < list.tagCount(); i++) {
                    NBTBase element = NbtCompat.listElement(list, i);
                    if (element instanceof NBTTagCompound compound) {
                        FluidContent fluid = fluidValue(compound, key + "[" + i + "]");
                        if (fluid != null) out.add(fluid);
                    }
                }
            }
        }
        return List.copyOf(out);
    }

    private static FluidContent fluidValue(NBTTagCompound tag, String role) {
        if (tag.hasKey("fluid", 10)) tag = tag.getCompoundTag("fluid");
        else if (tag.hasKey("Fluid", 10)) tag = tag.getCompoundTag("Fluid");
        String fluid = tag.hasKey("FluidName", 8) ? tag.getString("FluidName")
                : tag.hasKey("Fluid", 8) ? tag.getString("Fluid") : "";
        int amount = intValue(tag, "Amount", intValue(tag, "amount", 0));
        if (fluid.isEmpty() || amount <= 0) return null;
        return new FluidContent(role, fluid, amount, tag.toString());
    }

    private static int parseIndex(String text) {
        try {
            return Integer.parseInt(text);
        } catch (NumberFormatException ignored) {
            return 0;
        }
    }

    private static int intValue(NBTTagCompound tag, String key, int fallback) {
        if (tag == null || !tag.hasKey(key, 99)) return fallback;
        NBTBase value = tag.getTag(key);
        return value instanceof NBTBase.NBTPrimitive ? ((NBTBase.NBTPrimitive) value).func_150287_d() : fallback;
    }

    private static boolean matchesCategory(TargetInfo info, Sample sample, String category) {
        if ("machine".equals(category)) return info.machineLike || sample.machine != null;
        if ("storage".equals(category)) return info.storageLike || hasInventoryRole(sample);
        if ("crop".equals(category)) return info.cropLike || sample.crop != null;
        return true;
    }

    private static boolean hasInventoryRole(Sample sample) {
        for (ItemSlot item : sample.items) if ("inventory".equals(item.role)) return true;
        return false;
    }

    private static boolean matchesQuery(TargetInfo info, Sample sample, String query) {
        if (query.isEmpty()) return true;
        if (contains(info.blockId, query) || contains(info.blockName, query) || contains(info.tileClass, query)
                || contains(sample.wailaId, query)) return true;
        if (sample.crop != null && contains(sample.crop.cropId, query)) return true;
        for (ItemSlot item : sample.items) if (contains(item.id, query)) return true;
        for (FluidContent fluid : sample.fluids) if (contains(fluid.fluid, query)) return true;
        return false;
    }

    private static boolean contains(String value, String query) {
        return value != null && value.toLowerCase(Locale.ROOT).contains(query);
    }

    private static boolean matchesEntityQuery(EntitySample sample, EntityInfo info, String query) {
        if (query.isEmpty()) return true;
        if (contains(info.entityClass, query) || contains(info.displayName, query)) return true;
        for (ItemSlot item : sample.items) if (contains(item.id, query)) return true;
        for (FluidContent fluid : sample.fluids) if (contains(fluid.fluid, query)) return true;
        return false;
    }

    private static JsonObject entitySampleJson(EntityTarget target, EntityInfo info, EntitySample sample,
                                               boolean includeNbt) {
        JsonObject out = new JsonObject();
        out.addProperty("dimension", sample.dimension);
        out.addProperty("entityId", target.entityId);
        out.addProperty("entityClass", info.entityClass);
        out.addProperty("displayName", info.displayName);
        out.addProperty("observedAtMs", sample.observedAtMs);
        long age = System.currentTimeMillis() - sample.observedAtMs;
        out.addProperty("ageMs", Math.max(0L, age));
        out.addProperty("stale", age < 0 || age > MachineReading.VALID_MS);
        JsonArray items = new JsonArray();
        long totalItems = 0;
        for (ItemSlot item : sample.items) {
            JsonObject row = new JsonObject();
            row.addProperty("slot", item.slot);
            row.addProperty("role", item.role);
            row.addProperty("id", item.id);
            row.addProperty("count", item.count);
            row.addProperty("damage", item.damage);
            if (includeNbt && item.nbt != null) row.addProperty("nbt", item.nbt);
            items.add(row);
            if ("inventory".equals(item.role)) totalItems += item.count;
        }
        out.add("items", items);
        boolean known = inventoryKnown(sample.raw, sample.items);
        out.addProperty("inventoryKnown", known);
        if (known) out.addProperty("inventoryTotalCount", totalItems);
        JsonArray fluids = new JsonArray();
        for (FluidContent fluid : sample.fluids) {
            JsonObject row = new JsonObject();
            row.addProperty("role", fluid.role);
            row.addProperty("fluid", fluid.fluid);
            row.addProperty("amount", fluid.amount);
            if (includeNbt) row.addProperty("nbt", fluid.nbt);
            fluids.add(row);
        }
        out.add("fluids", fluids);
        if (includeNbt) out.add("fields", fieldsJson(sample.raw));
        if (includeNbt) out.add("nbt", nbtToJson(sample.raw));
        return out;
    }

    private static JsonObject sampleJson(Target target, TargetInfo info, Sample sample, boolean includeNbt) {
        JsonObject out = new JsonObject();
        out.addProperty("dimension", sample.dimension);
        out.addProperty("x", target.x);
        out.addProperty("y", target.y);
        out.addProperty("z", target.z);
        out.addProperty("observedAtMs", sample.observedAtMs);
        long age = System.currentTimeMillis() - sample.observedAtMs;
        out.addProperty("ageMs", Math.max(0L, age));
        out.addProperty("stale", age < 0 || age > MachineReading.VALID_MS);
        JsonObject block = new JsonObject();
        block.addProperty("id", info.blockId);
        block.addProperty("meta", info.blockMeta);
        block.addProperty("name", info.blockName);
        out.add("block", block);
        out.addProperty("tileClass", sample.tileClass);
        out.addProperty("wailaId", sample.wailaId);
        out.addProperty("machineCandidate", info.machineLike || sample.machine != null);
        out.addProperty("storageCandidate", info.storageLike || hasInventoryRole(sample));
        out.addProperty("cropCandidate", info.cropLike || sample.crop != null);
        out.addProperty("hasInventory", info.inventoryCapable);
        out.addProperty("hasFluidHandler", info.fluidCapable);
        if (sample.machine != null) out.add("machine", machineJson(sample));
        if (sample.crop != null) out.add("crop", cropJson(sample.crop));
        JsonArray items = new JsonArray();
        long totalItems = 0;
        int slotsUsed = 0;
        for (ItemSlot item : sample.items) {
            JsonObject row = new JsonObject();
            row.addProperty("slot", item.slot);
            row.addProperty("role", item.role);
            row.addProperty("id", item.id);
            row.addProperty("count", item.count);
            row.addProperty("damage", item.damage);
            if (includeNbt && item.nbt != null) row.addProperty("nbt", item.nbt);
            items.add(row);
            if ("inventory".equals(item.role)) {
                totalItems += item.count;
                slotsUsed++;
            }
        }
        out.add("items", items);
        boolean known = inventoryKnown(sample.raw, sample.items);
        out.addProperty("inventoryKnown", known);
        if (known) out.addProperty("inventoryTotalCount", totalItems);
        if (known) out.addProperty("inventorySlotsUsed", slotsUsed);
        JsonArray fluids = new JsonArray();
        for (FluidContent fluid : sample.fluids) {
            JsonObject row = new JsonObject();
            row.addProperty("role", fluid.role);
            row.addProperty("fluid", fluid.fluid);
            row.addProperty("amount", fluid.amount);
            if (includeNbt) row.addProperty("nbt", fluid.nbt);
            fluids.add(row);
        }
        out.add("fluids", fluids);
        // 对任意 WAILA provider 的顶层标量字段做通用展开，避免每接入一个模组就漏掉它的专有字段。
        if (includeNbt) out.add("fields", fieldsJson(sample.raw));
        if (includeNbt) out.add("nbt", nbtToJson(sample.raw));
        return out;
    }

    private static boolean inventoryKnown(NBTTagCompound raw, List<ItemSlot> items) {
        for (String key : List.of("Items", "Inventory", "list")) {
            if (raw.getTag(key) instanceof NBTTagList list)
                return list.tagCount() > 0 && list.tagCount() == items.stream().filter(item -> "inventory".equals(item.role)).count();
        }
        return false;
    }

    private static JsonObject fieldsJson(NBTTagCompound raw) {
        JsonObject out = new JsonObject();
        if (raw == null) return out;
        List<String> keys = new ArrayList<>(raw.func_150296_c());
        Collections.sort(keys);
        for (String key : keys) {
            if (key == null || key.startsWith("Waila")) continue;
            flattenField(key, raw.getTag(key), 0, out);
        }
        return out;
    }

    private static void flattenField(String path, NBTBase value, int depth, JsonObject out) {
        if (value == null || out.entrySet().size() >= 256) return;
        int id = value.getId();
        if (id >= 1 && id <= 8) {
            if (id == 8) {
                String text = ((NBTTagString) value).func_150285_a_();
                if (text.length() <= 512) out.addProperty(path, text);
            } else {
                out.add(path, nbtToJson(value));
            }
            return;
        }
        if (id == 10 && depth < 2) {
            NBTTagCompound compound = (NBTTagCompound) value;
            List<String> keys = new ArrayList<>(compound.func_150296_c());
            Collections.sort(keys);
            for (String key : keys) flattenField(path + "." + key, compound.getTag(key), depth + 1, out);
        }
    }

    private static JsonObject cropJson(CropReading crop) {
        JsonObject out = new JsonObject();
        if (crop.cropId != null && !crop.cropId.isEmpty()) out.addProperty("cropId", crop.cropId);
        put(out, "growth", crop.growth);
        put(out, "gain", crop.gain);
        put(out, "resistance", crop.resistance);
        put(out, "analyzed", crop.analyzed);
        put(out, "progress", crop.progress);
        put(out, "growthPercent", crop.growthPercent);
        put(out, "sick", crop.sick);
        put(out, "crossCrop", crop.crossCrop);
        put(out, "water", crop.water);
        put(out, "fertilizer", crop.fertilizer);
        put(out, "weedEx", crop.weedEx);
        JsonArray failed = new JsonArray();
        for (CropRequirement requirement : crop.failedRequirements) {
            JsonObject row = new JsonObject();
            row.addProperty("key", requirement.key);
            JsonArray values = new JsonArray();
            for (String value : requirement.values) values.add(new JsonPrimitive(value));
            row.add("values", values);
            failed.add(row);
        }
        out.add("failedRequirements", failed);
        return out;
    }

    private static JsonObject machineJson(Sample sample) {
        MachineReading reading = sample.machine;
        JsonObject out = new JsonObject();
        out.addProperty("source", reading.source().name());
        out.addProperty("observedAtMs", reading.observedMs());
        MachineReading.Work work = reading.work();
        JsonObject workJson = new JsonObject();
        put(workJson, "active", work.active());
        put(workJson, "allowedToWork", work.allowed());
        put(workJson, "progress", work.progress());
        put(workJson, "maxProgress", work.total());
        if (work.progress() != null && work.total() != null && work.total() > 0) {
            workJson.addProperty("progressPercent", work.progress() * 100.0 / work.total());
        }
        put(workJson, "stuttering", work.stuttering());
        put(workJson, "ventBlocked", work.ventBlocked());
        put(workJson, "outputBlocked", work.outputBlocked());
        out.add("work", workJson);
        JsonObject speed = new JsonObject();
        put(speed, "progressPerSecond", sample.progressPerSecond);
        if (sample.progressPerSecond != null) speed.addProperty("recipeSpeedRatio", sample.progressPerSecond / 20.0);
        put(speed, "estimatedRemainingTicks", sample.estimatedRemainingTicks);
        put(speed, "estimatedRemainingMs", sample.estimatedRemainingMs);
        put(speed, "progressDelta", sample.progressDelta);
        put(speed, "sampleIntervalMs", sample.sampleIntervalMs);
        out.add("speed", speed);
        MachineReading.Power power = reading.power();
        JsonObject powerJson = new JsonObject();
        put(powerJson, "storedEu", power.stored());
        put(powerJson, "capacityEu", power.capacity());
        put(powerJson, "usageEuPerTick", power.usage());
        out.add("power", powerJson);
        MachineReading.Structure structure = reading.structure();
        JsonObject structureJson = new JsonObject();
        put(structureJson, "incomplete", structure.incomplete());
        put(structureJson, "maintenanceProblems", structure.maintenance());
        put(structureJson, "maxParallelRecipes", structure.maxParallel());
        put(structureJson, "efficiency", structure.efficiency());
        out.add("structure", structureJson);
        out.add("inputs", contentsJson(reading.inputs()));
        out.add("outputs", contentsJson(reading.outputs()));
        out.add("expected", contentsJson(reading.expected()));
        return out;
    }

    private static JsonArray contentsJson(List<Content> contents) {
        JsonArray arr = new JsonArray();
        for (Content content : contents) {
            JsonObject row = new JsonObject();
            ItemKey key = content.key();
            row.addProperty("registryId", key.registryId);
            row.addProperty("meta", key.meta);
            row.addProperty("displayName", key.displayName);
            row.addProperty("amount", content.amount());
            row.addProperty("fluid", key.isFluid());
            if (content.capacity() != null) row.addProperty("capacity", content.capacity());
            arr.add(row);
        }
        return arr;
    }

    private static void put(JsonObject object, String key, Number value) {
        if (value != null) object.addProperty(key, value);
    }

    private static void put(JsonObject object, String key, Boolean value) {
        if (value != null) object.addProperty(key, value);
    }

    private static void put(JsonObject object, String key, String value) {
        if (value != null) object.addProperty(key, value);
    }

    private static JsonElement nbtToJson(NBTBase base) {
        if (base == null) return JsonNull.INSTANCE;
        switch (base.getId()) {
            case 1: return new JsonPrimitive(((NBTBase.NBTPrimitive) base).func_150290_f());
            case 2: return new JsonPrimitive(((NBTBase.NBTPrimitive) base).func_150289_e());
            case 3: return new JsonPrimitive(((NBTBase.NBTPrimitive) base).func_150287_d());
            case 4: return new JsonPrimitive(((NBTBase.NBTPrimitive) base).func_150291_c());
            case 5: return new JsonPrimitive(((NBTBase.NBTPrimitive) base).func_150288_h());
            case 6: return new JsonPrimitive(((NBTBase.NBTPrimitive) base).func_150286_g());
            case 7: {
                byte[] values = ((NBTTagByteArray) base).func_150292_c();
                JsonArray array = new JsonArray();
                for (byte value : values) array.add(new JsonPrimitive(value));
                return array;
            }
            case 8: return new JsonPrimitive(((NBTTagString) base).func_150285_a_());
            case 9: {
                NBTTagList list = (NBTTagList) base;
                JsonArray array = new JsonArray();
                for (int i = 0; i < list.tagCount(); i++) array.add(nbtToJson(NbtCompat.listElement(list, i)));
                return array;
            }
            case 10: {
                NBTTagCompound compound = (NBTTagCompound) base;
                JsonObject object = new JsonObject();
                List<String> keys = new ArrayList<>(compound.func_150296_c());
                Collections.sort(keys);
                for (String key : keys) object.add(key, nbtToJson(compound.getTag(key)));
                return object;
            }
            case 11: {
                int[] values = ((NBTTagIntArray) base).func_150302_c();
                JsonArray array = new JsonArray();
                for (int value : values) array.add(new JsonPrimitive(value));
                return array;
            }
            default:
                return new JsonPrimitive(String.valueOf(base));
        }
    }

    private record EntityTarget(int dimension, int entityId) {}

    private record EntityInfo(String entityClass, String displayName) {}

    private record EntitySample(int dimension, int entityId, long observedAtMs, String entityClass,
                                String displayName, NBTTagCompound raw, List<ItemSlot> items,
                                List<FluidContent> fluids) {}

    private record Target(int dimension, int x, int y, int z) {}

    private record TargetInfo(String blockId, String blockName, int blockMeta, String tileClass,
                              boolean machineLike, boolean storageLike,
                              boolean inventoryCapable, boolean fluidCapable,
                              boolean gtTile, boolean cropLike) {}

    private record ItemSlot(int slot, String role, String id, int count, int damage, String nbt) {}

    private record FluidContent(String role, String fluid, int amount, String nbt) {}

    private record CropRequirement(String key, List<String> values) {}

    private record CropReading(String cropId, Integer growth, Integer gain, Integer resistance, Boolean analyzed,
                               Integer progress, Float growthPercent, Boolean sick, Boolean crossCrop,
                               Integer water, Integer fertilizer, Integer weedEx,
                               List<CropRequirement> failedRequirements) {}

    private record Sample(int dimension, Target target, long observedAtMs, String wailaId, String tileClass,
                          NBTTagCompound raw, MachineReading machine, Double progressPerSecond,
                          Long estimatedRemainingTicks, Long estimatedRemainingMs, Integer progressDelta,
                          Long sampleIntervalMs, List<ItemSlot> items, List<FluidContent> fluids,
                          CropReading crop) {}

    private static final class Bridge {
        private boolean tried;
        private boolean available;
        private String error = "";
        private Object accessor;
        private Field remoteNbt;
        private Constructor<?> requestCtor;
        private Field dimField;
        private Field xField;
        private Field yField;
        private Field zField;
        private Field keysField;
        private Constructor<?> entityRequestCtor;
        private Field entityDimField;
        private Field entityIdField;
        private Field entityKeysField;
        private Object handler;
        private Method sendMethod;

        private void init() {
            tried = true;
            try {
                Class<?> accessorClass = Class.forName("mcp.mobius.waila.api.impl.DataAccessorCommon");
                accessor = accessorClass.getField("instance").get(null);
                remoteNbt = accessorClass.getField("remoteNbt");
                Class<?> requestClass = Class.forName("mcp.mobius.waila.network.Message0x01TERequest");
                requestCtor = requestClass.getConstructor();
                dimField = requestClass.getField("dim");
                xField = requestClass.getField("posX");
                yField = requestClass.getField("posY");
                zField = requestClass.getField("posZ");
                keysField = requestClass.getField("keys");
                Class<?> entityRequestClass = Class.forName("mcp.mobius.waila.network.Message0x03EntRequest");
                entityRequestCtor = entityRequestClass.getConstructor();
                entityDimField = entityRequestClass.getField("dim");
                entityIdField = entityRequestClass.getField("id");
                entityKeysField = entityRequestClass.getField("keys");
                Class<?> handlerClass = Class.forName("mcp.mobius.waila.network.WailaPacketHandler");
                handler = handlerClass.getField("INSTANCE").get(null);
                sendMethod = handlerClass.getMethod("sendToServer", Class.forName("mcp.mobius.waila.network.IWailaMessage"));
                available = accessor != null && handler != null && sendMethod != null;
                if (!available) error = "WAILA bridge incomplete";
            } catch (Throwable failure) {
                available = false;
                error = failure.getClass().getSimpleName() + ": " + failure.getMessage();
            }
        }

        private Object readRemoteNbt() {
            if (!available || remoteNbt == null || accessor == null) return null;
            try {
                return remoteNbt.get(accessor);
            } catch (Throwable failure) {
                error = failure.getClass().getSimpleName() + ": " + failure.getMessage();
                return null;
            }
        }

        private void send(int dim, int x, int y, int z) throws Exception {
            Object request = requestCtor.newInstance();
            dimField.setInt(request, dim);
            xField.setInt(request, x);
            yField.setInt(request, y);
            zField.setInt(request, z);
            HashSet<String> keys = new HashSet<>();
            keys.add("*");
            keysField.set(request, keys);
            sendMethod.invoke(handler, request);
        }

        private void sendEntity(int dim, int entityId) throws Exception {
            Object request = entityRequestCtor.newInstance();
            entityDimField.setInt(request, dim);
            entityIdField.setInt(request, entityId);
            HashSet<String> keys = new HashSet<>();
            keys.add("*");
            entityKeysField.set(request, keys);
            sendMethod.invoke(handler, request);
        }
    }
}
