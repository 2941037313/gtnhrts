package com.rtsforeman.legacy.features.mining;

import com.rtsforeman.legacy.client.RtsI18n;
import com.rtsforeman.legacy.compat.JourneyMapMarkers;
import com.rtsforeman.legacy.features.mining.ExplorationIndex.*;
import com.rtsforeman.legacy.features.mining.seedcracker.SeedObservations.StructureType;
import com.rtsforeman.legacy.features.mining.seedcracker.LootGame;
import com.rtsforeman.legacy.features.mining.seedcracker.WorldFeatureScanner;
import com.rtsforeman.legacy.navigation.NavigationEngine;
import com.rtsforeman.legacy.production.execution.TaskManager;
import com.rtsforeman.legacy.ui.island.MuoniumIslandBridge;
import net.minecraft.client.Minecraft;
import net.minecraft.world.World;
import net.minecraft.world.biome.BiomeGenBase;
import net.minecraftforge.common.BiomeDictionary;
import static com.rtsforeman.legacy.features.mining.ExplorationIndex.ENCHANT;

import java.util.*;
import java.util.function.BiConsumer;

import static com.rtsforeman.legacy.client.RtsI18n.zhEn;
import static com.rtsforeman.legacy.features.mining.seedcracker.SeedObservations.StructureType.*;

/** 按当前维度探索。每个世界保留两份进度，切页和改搜索词不会重复计算。 */
public final class ExplorationRadar {
    private final MiningManager manager;
    private WorldFeatureScanner scanner;
    private World world;
    private long revision;
    private boolean enabled;
    private String language;
    private RadarBiomes generator;
    private boolean initialized;
    private final Map<Integer, String> aliases = new HashMap<>();
    private Search structures, biomes, active;
    private int awake, scanTicks, roomCursor;
    private boolean pendingSurfaces;
    private static final Set<String> SCATTERED = Set.of("scattered", GTNH_IGLOO.name(),
            DESERT_PYRAMID.name(), JUNGLE_TEMPLE.name(), WITCH_HUT.name());

    private record PinKey(String key, int x, int y, int z) {
        private static boolean pointTarget(Point p) {
            return ENCHANT.equals(p.key()) || ExplorationIndex.SPAWNER.equals(p.key());
        }

        PinKey(Point point) {
            this(SCATTERED.contains(point.key()) ? "scattered" : point.key(),
                    pointTarget(point) ? point.x() : point.x() >> 4,
                    pointTarget(point) ? point.y() : -1,
                    pointTarget(point) ? point.z() : point.z() >> 4);
        }
    }
    private final Map<PinKey, Point> pins = new LinkedHashMap<>();
    private final Collection<Point> visiblePins = Collections.unmodifiableCollection(pins.values());
    private Point destination;
    private Approach goal;

    ExplorationRadar(MiningManager manager) {
        this.manager = manager;
    }

    void reset() {
        stop();
        world = null;
        scanner = null;
        structures = biomes = active = null;
        generator = null;
        initialized = false;
        awake = scanTicks = 0;
        pendingSurfaces = true;
        pins.clear();
        aliases.clear();
    }

    void tick(Minecraft mc) {
        var currentScanner = manager.getSeedCracker().getScanner();
        if (world != mc.theWorld || scanner != currentScanner || revision != manager.getSeedRevision() || enabled != manager.hasSeed()) {
            reset();
            world = mc.theWorld;
            scanner = currentScanner;
            revision = manager.getSeedRevision();
            enabled = manager.hasSeed();
        }
        if (destination != null) updateNavigation(mc);
        if (pendingSurfaces && mc.thePlayer.ticksExisted % 60 == 0)
            pendingSurfaces = JourneyMapMarkers.resolveSurfaces(manager.dimensionId(), this::surfaceY);
        // 走近候选区时也分批复核地下房间，覆盖已探索过的区块和晚到的方块更新。
        if (scanner.scansSurface() && (scanTicks > 0 || destination != null && ENCHANT.equals(destination.key())
                || awake > 0 && active == structures && structures != null && structures.scanningRooms)) {
            for (int i = 0; i < 6; i++) {
                int n = roomCursor;
                roomCursor = (roomCursor + 1) % 441;
                scanner.refreshEnchantRooms(world, ((int) Math.floor(mc.thePlayer.posX) >> 4) + n % 21 - 10,
                        ((int) Math.floor(mc.thePlayer.posZ) >> 4) + n / 21 - 10);
            }
        }
        if (scanTicks > 0) {
            // 手动刷新也复查已扫描区块，分批读取，避免同时检查整片房间。
            for (int i = 0; i < 2; i++) {
                int n = (74 - scanTicks) * 2 + i;
                if (n < 121) scanner.scanLoadedChunksNow(world, ((int) Math.floor(mc.thePlayer.posX) >> 4) + n % 11 - 5,
                        ((int) Math.floor(mc.thePlayer.posZ) >> 4) + n / 11 - 5, 0);
            }
            scanTicks--;
        }
        if (awake <= 0 || active == null) return;
        awake--;
        if (!initialized) {
            initialized = true;
            if (manager.hasWorldSeed() && manager.dimensionId() == 0) {
                try {
                    generator = RadarBiomes.create(world, scanner.getTerrain(), manager.getActiveSeed());
                } catch (RuntimeException | LinkageError unsupported) {
                    generator = null;
                }
            }
        }
        active.advance();
    }

    public record View(List<Point> rows, boolean searching, boolean canPredict) {}

    public View view(boolean biome, int radius, String query, Filter filter) {
        if (!current()) return new View(List.of(), false, false);
        String lang = RtsI18n.activeLanguageCode();
        if (!lang.equals(language)) {
            language = lang;
            structures = biomes = null;
        }
        var player = Minecraft.getMinecraft().thePlayer;
        int x = (int) Math.floor(player.posX), z = (int) Math.floor(player.posZ);
        active = biome ? biomes : structures;
        int range = Math.max(512, Math.min(8192, radius));
        if (active == null || active.radius != range || Math.abs(active.x - x) > 128 || Math.abs(active.z - z) > 128) {
            active = new Search(biome, x, z, range);
            if (biome) biomes = active;
            else structures = active;
        }
        awake = 5;
        return new View(active.results(query, filter, x, z),
                filter.source().predicts() && !active.jobs.isEmpty(), biome ? generator != null : enabled && scanner.hasPredictions());
    }

    public void refresh() {
        structures = biomes = active = null;
        scanTicks = 74;
    }

    private boolean current() {
        Minecraft mc = Minecraft.getMinecraft();
        return world != null && mc.theWorld == world && mc.thePlayer != null && world.provider != null
                && world.provider.dimensionId == manager.dimensionId() && scanner == manager.getSeedCracker().getScanner()
                && revision == manager.getSeedRevision() && enabled == manager.hasSeed();
    }

    private BiomeGenBase predict(int x, int z) {
        if (generator == null) return null;
        try {
            return generator.at(x, z);
        } catch (RuntimeException | LinkageError incompatible) {
            generator = null;
            return null;
        }
    }

    private Point biomePoint(BiomeGenBase biome, int x, int z, Evidence evidence) {
        String tags = aliases.computeIfAbsent(biome.biomeID, id -> RadarBiomes.aliases(biome.biomeName));
        return new Point("#" + biome.biomeID, biome.biomeName, tags, x, z, evidence, null,
                evidence == Evidence.OBSERVED ? scanner.surfaceAt(x, z) : -1);
    }

    private static Point structurePoint(StructureType type, int x, int z, Evidence evidence, LootGame game) {
        if (type == LOOTGAMES_DUNGEON) {
            return new Point(type.name(), "LootGames · " + game.label(),
                    type.label + " 地下地牢 解谜 " + game.aliases(), x, z, evidence, game);
        }
        return new Point(type.name(), type.displayLabel(), type.label, x, z, evidence);
    }

    private static Point enchantPoint(int x, int y, int z, Evidence evidence) {
        String label = y >= 0 ? zhEn("巫师塔 · 地下附魔台", "Wizard tower · Enchanting table")
                : zhEn("巫师塔 · 地牢候选区", "Wizard tower · Possible dungeon area");
        return new Point(ENCHANT, label, "巫师塔 法师塔 附魔台 附魔室 地牢 wizard tower roguelike enchanting table eniko",
                x, z, evidence, null, y);
    }

    private record Job(java.util.function.BooleanSupplier step) {
        Job(Grid grid, BiConsumer<Integer, Integer> add) {
            this(() -> {
                grid.next(add);
                return !grid.done();
            });
        }
    }

    private final class Search {
        final boolean biome;
        final int x, z, radius;
        final Deque<Job> jobs = new ArrayDeque<>();
        final List<Point> predicted = new ArrayList<>();
        final Set<Long> sampled = new HashSet<>();
        private record Region(int biomeId, int x, int z) {}
        // 64 格采样会产生数万个点。每个 512 格区域只保留离起点最近的同种群系。
        final Map<Region, Point> biomeRegions = new HashMap<>();
        boolean dungeonStarted, scanningRooms;
        long lastSurvey = -1;
        int lastX, lastZ, lastCount;
        List<Point> rows = List.of();
        long nextRefresh;
        String lastQuery;
        Filter lastFilter;

        Search(boolean biome, int x, int z, int radius) {
            this.biome = biome;
            this.x = x;
            this.z = z;
            this.radius = radius;
            if (!enabled) return;
            long seed = manager.getActiveSeed();
            if (biome) {
                if (manager.hasWorldSeed() && manager.dimensionId() == 0) jobs.add(new Job(new Grid(seed, null, x, z, radius), this::addBiome));
                return;
            }
            if (!scanner.hasPredictions()) return;
            boolean modern = WorldFeatureScanner.resolveGtnhVillageGrid()[0] == 1;
            if (manager.dimensionId() != 0) {
                // 资源服可能使用旧版村庄。优先采用本维度已确认的村庄类型。
                for (var obs : scanner.getStructures()) {
                    if (obs.type == VILLAGE || obs.type == GTNH_VILLAGE) {
                        modern = obs.type == GTNH_VILLAGE;
                        break;
                    }
                }
            }
            for (StructureType type : StructureType.values()) {
                if (!scanner.predicts(type)) continue;
                if (type == VILLAGE && modern || type == GTNH_VILLAGE && !modern) continue;
                // 雪屋与三种原版散布结构共用一套坐标，只遍历一次。
                if (type == GTNH_IGLOO || type == JUNGLE_TEMPLE || type == WITCH_HUT) continue;
                var model = scanner.configuredStructure(type, 0, 0);
                jobs.add(new Job(new Grid(seed, model, x, z, radius), (bx, bz) -> addStructure(type, bx, bz)));
            }
        }

        boolean inside(int bx, int bz) {
            long dx = (long) bx - x, dz = (long) bz - z;
            return dx * dx + dz * dz <= (long) radius * radius;
        }

        void startDungeonSearch() {
            dungeonStarted = true;
            WizardDungeon dungeon = WizardDungeon.configured(manager.dimensionId());
            if (dungeon == null) return;
            long seed = manager.getActiveSeed();
            int stride = dungeon.spacing() * 16;
            jobs.add(new Job(new Grid(seed, null, x, z, radius + 100, stride), (bx, bz) -> {
                var center = dungeon.center(seed, Math.floorDiv(bx, stride), Math.floorDiv(bz, stride));
                if (generator == null) {
                    if (inside(center.x(), center.z()))
                        predicted.add(enchantPoint(center.x(), -1, center.z(), Evidence.CANDIDATE));
                    return;
                }
                var attempts = new WizardDungeon.Attempts(seed, center);
                jobs.add(new Job(() -> {
                    var area = attempts.next();
                    if (area == null) return false;
                    if (!inside(area.x(), area.z()) || !canHostTower(area.x(), area.z())) return true;
                    predicted.add(enchantPoint(area.x(), -1, area.z(), Evidence.BIOME_MATCH));
                    return false;
                }));
            }));
        }

        boolean canHostTower(int bx, int bz) {
            BiomeGenBase biome = predict(bx, bz);
            if (biome == null) return false;
            boolean hills = false;
            for (var type : BiomeDictionary.getTypesForBiome(biome)) {
                switch (type) {
                    case MOUNTAIN, HILLS -> hills = true;
                    case RIVER, BEACH, MUSHROOM, OCEAN -> { return false; }
                }
            }
            return hills;
        }

        void addBiome(int bx, int bz) {
            if (!inside(bx, bz)) return;
            BiomeGenBase b = predict(bx, bz);
            if (b == null || b.biomeName == null) return;
            Region region = new Region(b.biomeID, bx >> 9, bz >> 9);
            Point old = biomeRegions.get(region);
            long dx = bx - x, dz = bz - z;
            if (old == null || dx * dx + dz * dz < old.distanceSq(x, z)) {
                biomeRegions.put(region, biomePoint(b, bx, bz, Evidence.CANDIDATE));
            }
        }

        void addStructure(StructureType type, int bx, int bz) {
            if (!inside(bx, bz)) return;
            Evidence evidence = Evidence.CANDIDATE;
            if (type == DESERT_PYRAMID || type == GTNH_OCEAN_MONUMENT) {
                var actual = scanner.exploredAt(bx >> 4, bz >> 4);
                BiomeGenBase b = actual == null ? predict(bx, bz) : RadarBiomes.byId(actual.biomeId);
                if (b != null && b.biomeName != null) {
                    if (type == DESERT_PYRAMID) {
                        type = RadarBiomes.scattered(b.biomeName, b.getEnableSnow());
                        if (type == null) return;
                    } else if (!b.biomeName.toLowerCase(Locale.ROOT).contains("ocean") && !b.biomeName.contains("海洋")) return;
                    evidence = Evidence.BIOME_MATCH;
                } else if (type == DESERT_PYRAMID) {
                    predicted.add(new Point("scattered", zhEn("神庙 / 女巫小屋 / 雪屋", "Temple / hut / igloo"),
                            "沙漠神殿 丛林神庙 女巫小屋 雪屋 Desert pyramid jungle temple witch hut igloo", bx, bz, evidence));
                    return;
                }
            }
            predicted.add(structurePoint(type, bx, bz, evidence, LootGame.UNKNOWN));
        }

        // 多个网格轮流执行，避免密集的地下地牢校验挡住村庄和陨石。限制每个 tick 的工作量。
        void advance() {
            if (jobs.isEmpty()) return;
            long deadline = System.nanoTime() + 1_600_000L;
            if (biome && generator == null) jobs.clear();
            for (int n = 0; n < 8192 && !jobs.isEmpty() && System.nanoTime() < deadline; n++) {
                Job job = jobs.removeFirst();
                if (job.step.getAsBoolean()) jobs.addLast(job);
            }
            if (jobs.isEmpty()) nextRefresh = 0;
        }

        List<Point> results(String query, Filter filter, int px, int pz) {
            long now = System.nanoTime();
            long survey = scanner.surveyRevision();
            int count = biome ? biomeRegions.size() : predicted.size();
            if (query.equals(lastQuery) && filter.equals(lastFilter)) {
                if (now < nextRefresh) return rows;
                if (jobs.isEmpty() && nextRefresh != 0 && count == lastCount && lastSurvey == survey
                        && px == lastX && pz == lastZ) return rows;
            }
            // 仅在主动搜巫师塔时显示候选区。普通雷达只列实际找到的附魔台。
            scanningRooms = !biome && (filter.types().contains(ENCHANT)
                    || !query.isBlank() && filter.types().isEmpty()
                    && enchantPoint(0, -1, 0, Evidence.CANDIDATE).matches(query.trim().toLowerCase(Locale.ROOT)));
            boolean towerSearch = scanningRooms && filter.source().predicts();
            if (towerSearch && scanner.scansSurface() && enabled && !dungeonStarted) startDungeonSearch();
            lastX = px;
            lastZ = pz;
            lastSurvey = survey;
            lastCount = count;
            nextRefresh = now + 500_000_000L;
            lastQuery = query;
            lastFilter = filter;
            List<Point> points = new ArrayList<>();
            if (biome) {
                sampled.clear();
                for (var obs : scanner.exploredBiomes()) {
                    BiomeGenBase b = RadarBiomes.byId(obs.biomeId);
                    if (b != null && b.biomeName != null) {
                        sampled.add(column(obs.blockX, obs.blockZ));
                        points.add(biomePoint(b, obs.blockX, obs.blockZ, Evidence.OBSERVED));
                    }
                }
                if (filter.source().predicts()) {
                    for (Point p : biomeRegions.values()) {
                        if (!sampled.contains(column(p.x(), p.z()))) points.add(p);
                    }
                }
            } else {
                for (var dungeon : scanner.getDungeons()) {
                    points.add(new Point(ExplorationIndex.SPAWNER, zhEn("刷怪笼地牢", "Spawner dungeon"),
                            "刷怪笼 地牢 spawner dungeon", dungeon.x, dungeon.z, Evidence.OBSERVED, null, dungeon.y));
                }
                var tables = scanner.enchantingTables();
                pins.entrySet().removeIf(entry -> ENCHANT.equals(entry.getKey().key()) && entry.getValue().knownHeight()
                        && tables.stream().noneMatch(t -> t.x == entry.getKey().x() && t.y == entry.getKey().y() && t.z == entry.getKey().z()));
                for (var table : tables) points.add(enchantPoint(table.x, table.y, table.z, Evidence.OBSERVED));
                Set<Long> knownScattered = new HashSet<>();
                for (var obs : scanner.radarStructures()) {
                    if (SCATTERED.contains(obs.type.name()))
                        knownScattered.add(column(obs.blockX, obs.blockZ));
                    var anchor = scanner.anchor(obs);
                    Point point = structurePoint(obs.type, obs.blockX, obs.blockZ,
                            scanner.manual(obs) ? Evidence.MANUAL : Evidence.OBSERVED, scanner.lootGame(obs));
                    points.add(anchor == null ? point : point.at(anchor.x, anchor.y, anchor.z));
                }
                if (filter.source().predicts()) {
                    for (Point p : predicted) {
                        if (p.searchArea()) {
                            if (!towerSearch) continue;
                            if (!pinned(p) && tables.stream().anyMatch(t -> p.distanceSq(t.x, t.z) <= 256L * 256)) continue;
                        }
                        if (SCATTERED.contains(p.key()) && knownScattered.contains(column(p.x(), p.z()))) continue;
                        points.add(p);
                    }
                }
            }
            if (!pins.isEmpty()) {
                for (Point p : points) if (p.evidence() == Evidence.OBSERVED) pins.replace(new PinKey(p), p);
            }
            rows = ExplorationIndex.nearest(points, biome, query, filter, px, pz, radius);
            return rows;
        }
    }

    private static long column(int x, int z) { return ((long) x << 32) ^ (z & 0xffffffffL); }

    public boolean pinned(Point p) { return pins.containsKey(new PinKey(p)); }
    public Collection<Point> pins() { return !pins.isEmpty() && current() ? visiblePins : List.of(); }
    public Point destination() { return destination != null && current() ? destination : null; }

    public String pin(Point p) {
        if (!current()) return zhEn("维度已切换，请刷新", "Dimension changed. Refresh the list.");
        if (pins.remove(new PinKey(p)) != null) return zhEn("已取消世界标记", "World pin removed");
        if (pins.size() >= 64) return zhEn("请先清理世界标记", "Clear some world pins first");
        pins.put(new PinKey(p), p);
        return zhEn("已在世界中标记 · ", "World pin · ") + p.name();
    }

    public void clearPins() { pins.clear(); }

    private int surfaceY(int x, int z) {
        if (world.getChunkProvider().chunkExists(x >> 4, z >> 4)) {
            var chunk = world.getChunkFromChunkCoords(x >> 4, z >> 4);
            if (chunk != null && chunk.isChunkLoaded && !chunk.isEmpty()) {
                int y = chunk.getHeightValue(x & 15, z & 15);
                if (y > 0) return Math.min(y, 255);
            }
        }
        return scanner.surfaceAt(x, z);
    }

    // 显示高度与目标的实测坐标分开，地表标点不会把候选区变成已确认的附魔台。
    public int markerY(Point p) {
        if (p.knownHeight()) return p.y();
        return world == null ? -1 : surfaceY(p.x(), p.z());
    }

    public String save(Point p) {
        if (!current()) return zhEn("维度已切换，请刷新", "Dimension changed. Refresh the list.");
        int y = markerY(p);
        if (ENCHANT.equals(p.key()) && p.knownHeight()) {
            scanner.refreshEnchantRooms(world, p.x() >> 4, p.z() >> 4);
            if (scanner.enchantingTables().stream().noneMatch(t -> t.x == p.x() && t.y == y && t.z == p.z()))
                return zhEn("附魔台已不在原位，请刷新", "Table no longer detected. Refresh the list.");
        }
        if (y < 0) pendingSurfaces = true;
        boolean measured = p.evidence() == Evidence.OBSERVED && p.knownHeight();
        return JourneyMapMarkers.save(manager.dimensionId(), (measured ? "" : "? ") + p.name(), p.x(), y, p.z(),
                measured ? 0x37CE91 : 0xE7AB38);
    }

    public String navigate(Point p) {
        if (!current()) return zhEn("维度已切换，请刷新", "Dimension changed. Refresh the list.");
        if (goal != null) stop();
        if (TaskManager.get().terminalBusy()) return zhEn("请先结束当前任务或导航", "Finish the current task or route first");
        destination = p;
        goal = new Approach(p.x(), PinKey.pointTarget(p) ? p.y() : -1, p.z());
        NavigationEngine.get().setGoalAndPath(goal, false, false);
        return zhEn("前往 · ", "Navigating to ") + p.name() + " (" + p.x() + ", " + (p.knownHeight() ? p.y() + ", " : "") + p.z() + ")";
    }

    public void stop() {
        if (goal != null && NavigationEngine.get().ownsGoal(goal)) NavigationEngine.get().cancel();
        goal = null;
        destination = null;
    }

    private void updateNavigation(Minecraft mc) {
        var engine = NavigationEngine.get();
        if (engine.ownsGoal(goal)) return;
        Point target = destination;
        stop();
        if (engine.getState() == NavigationEngine.State.ARRIVED
                && target.distanceSq((int) Math.floor(mc.thePlayer.posX), (int) Math.floor(mc.thePlayer.posZ)) <= 50) {
            scanner.scanLoadedChunksNow(world, target.x() >> 4, target.z() >> 4, 0);
            int cx = target.x() >> 4, cz = target.z() >> 4;
            var sample = scanner.exploredAt(cx, cz);
            if (ENCHANT.equals(target.key())) {
                scanTicks = 74;
                boolean located = scanner.enchantingTables().stream().anyMatch(t -> target.searchArea()
                        ? target.distanceSq(t.x, t.z) <= 256L * 256
                        : target.x() == t.x && target.y() == t.y && target.z() == t.z);
                MuoniumIslandBridge.publishNotice(located ? zhEn("已发现地下附魔台", "Enchanting table detected")
                        : zhEn("已到附近，正在复查附魔室", "Scanning for enchanting rooms"), target.name(), "info");
                return;
            }
            boolean found = target.key().startsWith("#")
                    ? sample != null && target.key().equals("#" + sample.biomeId)
                    : ExplorationIndex.SPAWNER.equals(target.key())
                    ? scanner.getDungeons().stream().anyMatch(d -> d.x == target.x() && d.y == target.y() && d.z == target.z())
                    : scanner.radarStructures().stream().anyMatch(obs -> !scanner.manual(obs) && obs.chunkX == cx
                            && obs.chunkZ == cz && (obs.type.name().equals(target.key())
                            || "scattered".equals(target.key()) && SCATTERED.contains(obs.type.name())));
            String message = found ? zhEn("已扫描到目标", "Target detected")
                    : zhEn("已到附近，目标尚未确认", "Arrived, target unconfirmed");
            MuoniumIslandBridge.publishNotice(message, target.name(), "info");
        } else if (engine.getState() == NavigationEngine.State.FAILED) {
            MuoniumIslandBridge.publishNotice(zhEn("无法到达", "Route failed"), target.name(), "warn");
        }
    }
}
