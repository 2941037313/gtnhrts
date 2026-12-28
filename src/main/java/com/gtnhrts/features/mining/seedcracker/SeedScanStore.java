package com.gtnhrts.features.mining.seedcracker;

import com.google.gson.Gson;
import com.google.gson.JsonIOException;
import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.features.mining.SurveyServer;
import com.gtnhrts.features.mining.seedcracker.SeedObservations.BiomeObs;
import com.gtnhrts.features.mining.seedcracker.SeedObservations.DungeonObs;
import com.gtnhrts.features.mining.seedcracker.SeedObservations.GtnhVeinObs;
import com.gtnhrts.features.mining.seedcracker.SeedObservations.StructureObs;
import com.gtnhrts.features.mining.seedcracker.SeedObservations.StructureType;
import com.gtnhrts.world.BlockPos3;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** 每个存档或服务器的每个维度独立保存。只存观测，不存任务状态或未经核验的种子。 */
final class SeedScanStore {
    private static final Gson JSON = new Gson();
    private final Path path;
    private final int dimension;
    private long savedRevision;
    private CompletableFuture<Long> pending;
    private boolean readOnly;

    static final class Structure {
        StructureObs observation;
        boolean manual, highConfidence, fieldOnly;
        BlockPos3 anchor;
        LootGame game;

        // 重新计算网格、偏移等派生值，不能使用文件中的计算结果。
        StructureObs rebuild() {
            var s = observation;
            if (s.type == null || s.spacing < 1 || s.spacing > 1000000 || s.offsetRange < 1) {
                throw new IllegalArgumentException("Invalid structure grid");
            }
            if (s.hasExactBlockPos) {
                if (s.type != StructureType.AE2_METEORITE || s.blockX >> 4 != s.chunkX || s.blockZ >> 4 != s.chunkZ)
                    throw new IllegalArgumentException("Invalid meteorite position");
                return StructureObs.ae2MeteoriteBlock(s.blockX, s.blockZ, s.spacing);
            }
            return new StructureObs(s.type, s.chunkX, s.chunkZ, s.spacing, s.offsetRange);
        }
    }

    /** 仅供雷达展示的近期区块，和用于核验种子的少量独立样本分开保存。 */
    static final class RadarChunk {
        BiomeObs center;
        String heights;

        RadarChunk(BiomeObs center, byte[] columns) {
            this.center = center;
            if (columns != null) heights = Base64.getEncoder().encodeToString(columns);
        }

        byte[] columns() {
            if (heights == null || heights.length() != 344) return null;
            try {
                byte[] columns = Base64.getDecoder().decode(heights);
                return columns.length == 256 ? columns : null;
            } catch (IllegalArgumentException invalid) {
                return null; // 一处高度损坏不能使整份核验记录失效。
            }
        }
    }

    static final class Data {
        int version;
        int dimension;
        List<Structure> structures;
        List<GtnhVeinObs> veins;
        List<BiomeObs> biomes;
        List<DungeonObs> dungeons;
        List<Long> chunks, rwg, rwg2;
        // v1 旧文件无这两项，仍可恢复其余结构和矿点。
        List<RadarChunk> radar;
        List<BlockPos3> tables;
        // 旧版没有地质样本，继续读取原来的扫描记录。
        List<int[]> grains, rocks, oilSprings, surfacePools;

        void validate(int expectedDimension) {
            if (version != 1 || dimension != expectedDimension || structures == null || veins == null
                    || biomes == null || dungeons == null || chunks == null || rwg == null || rwg2 == null
                    || biomes.size() > WorldFeatureScanner.MAX_BIOME_SAMPLES || biomes.contains(null) || dungeons.contains(null)
                    || chunks.contains(null) || rwg.contains(null) || rwg2.contains(null)) {
                throw new IllegalArgumentException("Invalid scan archive");
            }
            for (var entry : structures) {
                entry.observation = entry.rebuild();
                if (!entry.fieldOnly && !entry.observation.isValidRegionOffset())
                    throw new IllegalArgumentException("Invalid structure coordinates");
            }
            for (var v : veins) {
                if (v.dimId != dimension || v.veinInternalName == null || v.veinInternalName.isBlank()
                        || v.observedMinY < 0 || v.observedMinY > v.observedMaxY || v.observedMaxY > 255
                        || v.matchedOreBlocks <= 0) throw new IllegalArgumentException("Invalid vein sample");
            }
        }
    }

    static Path file(Path directory, String world, int dimension) {
        if (directory == null || world == null || world.length() <= 3 || "mp:unknown".equals(world)
                || "sp:default".equals(world) || !(world.startsWith("mp:") || world.startsWith("sp:"))) return null;
        Path current = scopedFile(directory, world, dimension);
        String old = SurveyServer.legacy(world);
        if (old != null && Files.notExists(current)) {
            Path previous = scopedFile(directory, old, dimension);
            if (Files.exists(previous)) return previous;
        }
        return current;
    }

    private static Path scopedFile(Path directory, String world, int dimension) {
        var id = UUID.nameUUIDFromBytes(world.getBytes(StandardCharsets.UTF_8));
        return directory.resolve(id + "_d" + dimension + ".json");
    }

    SeedScanStore(Path path, int dimension) {
        this.path = path;
        this.dimension = dimension;
    }

    void load(WorldFeatureScanner scanner) {
        try (var reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
            Data data = JSON.fromJson(reader, Data.class);
            if (data != null && data.version > 1) {
                readOnly = true;
                GtnhRtsMod.LOG.warn("Keeping newer seed observations at {} (version {})", path, data.version);
                return;
            }
            if (data == null) throw new IllegalArgumentException("Empty scan archive");
            data.validate(dimension);
            scanner.restore(data);
        } catch (NoSuchFileException absent) {
            // 第一次进入该世界或维度，没有旧记录。
        } catch (IOException | JsonIOException | SecurityException unavailable) {
            // 暂时无法读取时不能误判为损坏，更不能用本次的少量样本覆盖原文件。
            readOnly = true;
            GtnhRtsMod.LOG.warn("Cannot read seed observations, leaving {} untouched", path, unavailable);
        } catch (RuntimeException invalid) {
            GtnhRtsMod.LOG.warn("Cannot load seed observations {}", path, invalid);
            try {
                Files.move(path, path.resolveSibling(path.getFileName() + ".invalid-" + System.currentTimeMillis()));
            } catch (IOException | SecurityException failed) {
                GtnhRtsMod.LOG.warn("Cannot preserve unreadable observations {}", path, failed);
                readOnly = true;
            }
        }
        savedRevision = scanner.observationRevision();
    }

    // 调用方持有扫描器锁。工作线程仅写快照，不再访问扫描器。退出时先等前一次写入，避免旧数据覆盖清空操作。
    void save(WorldFeatureScanner scanner, boolean flush) {
        if (readOnly) return;
        if (pending != null) {
            if (!flush && !pending.isDone()) return;
            savedRevision = pending.join();
            pending = null;
        }
        long revision = scanner.observationRevision();
        if (savedRevision == revision) return;
        Data data = scanner.snapshot(dimension);
        if (flush) savedRevision = write(data, revision);
        else pending = CompletableFuture.supplyAsync(() -> write(data, revision));
    }

    private long write(Data data, long revision) {
        try {
            if (data.chunks.isEmpty() && data.structures.isEmpty() && data.veins.isEmpty()
                    && data.biomes.isEmpty() && data.dungeons.isEmpty() && data.rwg.isEmpty() && data.rwg2.isEmpty()
                    && data.radar.isEmpty() && data.tables.isEmpty()
                    && data.grains.isEmpty() && data.rocks.isEmpty() && data.oilSprings.isEmpty()) {
                Files.deleteIfExists(path);
                return revision;
            }
            Files.createDirectories(path.getParent());
            var tmp = Files.createTempFile(path.getParent(), "survey-", ".tmp");
            try {
                try (var writer = Files.newBufferedWriter(tmp)) {
                    JSON.toJson(data, writer);
                }
                try {
                    Files.move(tmp, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                } catch (AtomicMoveNotSupportedException unsupported) {
                    Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING);
                }
            } finally {
                Files.deleteIfExists(tmp);
            }
            return revision;
        } catch (IOException | RuntimeException failure) {
            GtnhRtsMod.LOG.warn("Cannot save seed observations {}", path, failure);
            return -1;
        }
    }
}
