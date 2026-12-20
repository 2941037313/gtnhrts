package com.gtnhrts.features.mining;

import java.util.Properties;

/** 低 48 位可推算矿脉和结构候选，油田和远处群系则需要完整种子。 */
public record MiningSeed(long value, boolean oreOnly) {
    private static final long MASK_48 = (1L << 48) - 1L;
    private static final String CONFIRMED_PREFIX = "confirmed.";

    static final String TWILIGHT_PROVIDER = "twilightforest.world.WorldProviderTwilightForest";

    /** 暮色维度 ID 可配置。普通资源世界和星球仍须使用各自的记录。 */
    static boolean sharesOverworldSeed(int dimension, String provider) {
        return dimension == -1 || (dimension != 0 && TWILIGHT_PROVIDER.equals(provider));
    }

    /** 联机时只借用同一服务器的矿脉低位，不能据此开放油田预测或写入维度存档。 */
    static MiningSeed sharedOres(String world, int dimension, String provider, MiningSeed overworld) {
        if (overworld == null || world == null || !world.startsWith("mp:") || world.length() <= 3
                || "mp:unknown".equals(world) || !sharesOverworldSeed(dimension, provider)) return null;
        return new MiningSeed(overworld.value & MASK_48, true);
    }

    /** 普通数字始终按完整种子处理，包括负数和 0。只有显式的 S48 输入才限制用途。 */
    public static MiningSeed parse(String text) {
        String input = text.trim();
        boolean partial = input.regionMatches(true, 0, "S48=", 0, 4)
                || input.regionMatches(true, 0, "S48:", 0, 4);
        if (partial) input = input.substring(4).trim();
        if (input.isEmpty()) throw new NumberFormatException("Missing seed");

        long value;
        if (input.startsWith("0x") || input.startsWith("0X")) {
            value = Long.parseUnsignedLong(input.substring(2), 16);
        } else if (partial || input.matches("[+-]?[0-9]+")) {
            // 超出整数范围时交给界面提示，不能将误输入的长数字悄悄转换为文本哈希。
            value = Long.parseLong(input);
        } else {
            value = input.hashCode();
        }
        if (partial && (value & ~MASK_48) != 0) throw new NumberFormatException("S48 out of range");
        return new MiningSeed(value, partial);
    }

    /** 保留旧版主世界键。维度编号只在同一存档或服务器内唯一。 */
    static String dimensionKey(String world, int dimension) {
        return dimension == 0 || world.isEmpty() ? world : "dim:" + dimension + ":" + world;
    }

    static void remove(Properties saved, String key) {
        saved.remove(key);
        saved.remove(CONFIRMED_PREFIX + key);
    }

    static MiningSeed read(Properties saved, String key) {
        if (key == null) return null;
        String raw = saved.getProperty(key);
        if (raw == null) return null;
        try {
            if (raw.startsWith("S48=")) return parse(raw);
            long value = Long.parseLong(raw.trim());
            // 旧版会把未核验的 S48 存到普通种子字段，无法从数值区分合法的小种子。
            // 保留原记录供矿脉使用。用户重新应用完整值后，即使是小种子也能恢复油田预测。
            boolean ambiguous = key.startsWith("mp:") && (value & ~MASK_48) == 0
                    && !Long.toString(value).equals(saved.getProperty(CONFIRMED_PREFIX + key));
            return new MiningSeed(value, ambiguous);
        } catch (NumberFormatException invalid) {
            return null;
        }
    }

    static void storeWorldSeed(Properties saved, String key, long seed) {
        String value = Long.toString(seed);
        saved.setProperty(key, value);
        if (key.startsWith("mp:") && (seed & ~MASK_48) == 0) {
            saved.setProperty(CONFIRMED_PREFIX + key, value);
        } else {
            saved.remove(CONFIRMED_PREFIX + key);
        }
    }
}
