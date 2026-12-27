package com.gtnhrts.dev;

import com.gtnhrts.features.mining.MiningConfig;
import com.gtnhrts.features.mining.MiningSeed;
import com.gtnhrts.features.mining.seedcracker.WorldFeatureScanner;
import net.minecraft.client.Minecraft;

import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;
import java.util.function.BiConsumer;

/** 在新建的开发存档读取真实区块。用独立扫描器和虚拟服务器名称测试重载，不切换玩家的实际配置。 */
final class OreSurveyStorageCheck {
    private static final String WORLD = "mp:survey.invalid:25565";
    private static final String OTHER = "mp:other.invalid:25565";

    private OreSurveyStorageCheck() {}

    static void verify(Minecraft mc, BiConsumer<Boolean, String> check) {
        if (!mc.isSingleplayer() || mc.getIntegratedServer() == null || mc.thePlayer.dimension != 0) {
            throw new IllegalStateException("Expected the integrated test overworld");
        }
        String name = mc.getIntegratedServer().getFolderName();
        if (!name.equals("gtnhrts-e2e-world") && !name.startsWith("gtnhrts-ui-")) {
            throw new IllegalStateException("Expected an isolated development save");
        }
        try {
            Path dir = Files.createTempDirectory(mc.mcDataDir.toPath(), "gtnhrts-survey-");
            try {
                verifySurvey(mc, dir, check);
                verifyManualSeed(dir.resolve("oresim_seeds.properties"), check);
            } finally {
                try (var files = Files.newDirectoryStream(dir)) {
                    for (Path file : files) Files.deleteIfExists(file);
                }
                Files.deleteIfExists(dir);
            }
        } catch (IOException | ReflectiveOperationException error) {
            check.accept(false, "Survey archive verification failed " + error);
        }
    }

    private static WorldFeatureScanner open(Path dir, String key, int dim) {
        var scanner = new WorldFeatureScanner();
        scanner.openObservations(dir, key, dim);
        return scanner;
    }

    private static void verifySurvey(Minecraft mc, Path dir, BiConsumer<Boolean, String> check) {
        var source = open(dir, WORLD, 0);
        int cx = ((int) Math.floor(mc.thePlayer.posX)) >> 4;
        int cz = ((int) Math.floor(mc.thePlayer.posZ)) >> 4;
        int scanned = source.scanLoadedChunksNow(mc.theWorld, cx, cz, 2);
        source.saveObservations(false);
        source.saveObservations(true);
        var after = open(dir, WORLD, 0);
        check.accept(scanned > 0 && scanned == after.getScannedChunkCount()
                        && after.getStructures().equals(source.getStructures())
                        && sameVeins(source, after)
                        && after.getBiomes().equals(source.getBiomes()),
                "Disk reload preserved " + scanned + " chunks, " + source.getStructures().size()
                        + " structures, " + source.getGtnhVeins().size() + " veins and "
                        + source.getBiomes().size() + " biome samples");
        var centers = source.exploredBiomes();
        boolean matches = !centers.isEmpty() && centers.size() == after.exploredBiomes().size();
        int columns = 0;
        for (var center : centers) {
            var restored = after.exploredAt(center.blockX >> 4, center.blockZ >> 4);
            matches &= restored != null && restored.biomeId == center.biomeId;
            for (int x = center.blockX - 8; x < center.blockX + 8; x++) {
                for (int z = center.blockZ - 8; z < center.blockZ + 8; z++) {
                    int y = source.surfaceAt(x, z);
                    if (y >= 0) columns++;
                    matches &= y == after.surfaceAt(x, z);
                }
            }
        }
        check.accept(matches && columns > 0, "Radar biome IDs and " + columns + " terrain heights survived reload");
        var otherWorld = open(dir, OTHER, 0);
        var otherDimension = open(dir, WORLD, -1);
        check.accept(empty(otherWorld) && empty(otherDimension), "Other worlds and dimensions have no copied survey data");
    }

    private static boolean sameVeins(WorldFeatureScanner source, WorldFeatureScanner after) {
        var veins = source.getGtnhVeins();
        if (veins.size() != after.getGtnhVeins().size()) return false;
        for (var v : veins) {
            var copy = after.getVein(v.dimId, v.oreseedX, v.oreseedZ);
            if (copy == null || !v.veinInternalName.equals(copy.veinInternalName)
                    || copy.observedMinY != v.observedMinY || copy.observedMaxY != v.observedMaxY
                    || copy.matchedOreBlocks != v.matchedOreBlocks) return false;
        }
        return true;
    }

    private static boolean empty(WorldFeatureScanner scanner) {
        return scanner.getScannedChunkCount() == 0 && scanner.exploredBiomes().isEmpty()
                && scanner.getStructures().isEmpty() && scanner.getBiomes().isEmpty()
                && scanner.getGtnhVeins().isEmpty();
    }

    private static void verifyManualSeed(Path file, BiConsumer<Boolean, String> check)
            throws ReflectiveOperationException, IOException {
        // 复用生产代码的序列化方法，避免改写正在运行的 MiningConfig 单例。
        var save = method(MiningSeed.class, "storeWorldSeed", Properties.class, String.class, long.class);
        var record = method(MiningSeed.class, "storeRecovered", Properties.class, String.class, long.class, boolean.class);
        var write = method(MiningConfig.class, "writeSeeds", Path.class, Properties.class);
        var read = method(MiningSeed.class, "read", Properties.class, String.class);
        var key = method(MiningSeed.class, "dimensionKey", String.class, int.class);
        var seeds = new Properties();
        var manual = MiningSeed.parse("17");
        save.invoke(null, seeds, WORLD, manual.value());
        write.invoke(null, file, seeds);
        var stored = new Properties();
        try (var in = Files.newInputStream(file)) {
            stored.load(in);
        }
        boolean unchanged = !(boolean) record.invoke(null, stored, WORLD, 18L, true)
                && !(boolean) record.invoke(null, stored, WORLD, 17L, false);
        check.accept(unchanged && manual.equals(read.invoke(null, stored, WORLD))
                        && read.invoke(null, stored, OTHER) == null
                        && read.invoke(null, stored, key.invoke(null, WORLD, -1)) == null,
                "Manual full seed survived disk reload and rejected automatic replacement in its own world");
    }

    private static Method method(Class<?> type, String name, Class<?>... arguments) throws NoSuchMethodException {
        var method = type.getDeclaredMethod(name, arguments);
        method.setAccessible(true);
        return method;
    }
}
