package com.gtnhrts.features.mining.math;

import java.util.Arrays;
import java.util.List;

import com.gtnhrts.features.mining.math.GtnhOreSimMath.VeinDef;

/**
 * GT5-Unofficial 5.09.51.482 (GTNH 2.8.4), OreMixes 和 GTWorldgenerator.generateVein。
 * 旧版先在全局 79 个矿种中抽取，再检查维度。抽到其他维度时消耗一次抽取，不消耗放矿次数。
 * 2.9 新增矿种使全局权重变化，因此保留旧表中主世界、下界和末地的累计权重范围。
 * 材料、显示名、高度与矿种是否属于该维度仍按客户端的对应矿种读取。
 */
public final class LegacyVeinPool {
    private static final int TOTAL_WEIGHT = 3568;
    private static final int MAX_DRAWS = 64;
    // 旧版按扣除权重后 <= 0 选中。零落在第一项 naquadah 上，这三个维度都不生成它。
    private record Band(String name, int first, int last) {}
    private static final List<Band> BANDS = List.of(
            new Band("lignite", 31, 190),
            new Band("coal", 191, 270),
            new Band("magnetite", 271, 430),
            new Band("gold", 431, 590),
            new Band("iron", 591, 710),
            new Band("cassiterite", 711, 760),
            new Band("tetrahedrite", 761, 830),
            new Band("netherquartz", 831, 910),
            new Band("sulfur", 911, 1010),
            new Band("copper", 1011, 1090),
            new Band("salts", 1171, 1220),
            new Band("redstone", 1221, 1280),
            new Band("soapstone", 1281, 1320),
            new Band("nickel", 1321, 1360),
            new Band("molybdenum", 1436, 1440),
            new Band("manganese", 1511, 1530),
            new Band("quartz", 1531, 1550),
            new Band("diamond", 1551, 1590),
            new Band("apatite", 1651, 1710),
            new Band("lapis", 1751, 1790),
            new Band("beryllium", 1791, 1820),
            new Band("oilsand", 1841, 1880),
            new Band("coppertin", 1939, 2018),
            new Band("mineralsand", 2035, 2114),
            new Band("garnettin", 2115, 2194),
            new Band("kaolinitezeolite", 2195, 2254),
            new Band("mica", 2255, 2274),
            new Band("dolomite", 2275, 2314),
            new Band("saltpeterelectrotine", 2345, 2384));

    private final VeinDef[] weights = new VeinDef[TOTAL_WEIGHT];

    public LegacyVeinPool(List<VeinDef> veins) {
        for (var band : BANDS) {
            String name = "ore.mix." + band.name;
            for (VeinDef vein : veins) {
                if (vein.internalName.equals(name)) {
                    Arrays.fill(weights, band.first, band.last + 1, vein);
                    break;
                }
            }
        }
    }

    public static boolean supports(int dimension) {
        return dimension == 0 || dimension == -1 || dimension == 1;
    }

    /** 每个区块独立重放，不能在并发核验之间共享随机状态。 */
    public final class Draws {
        private final PureXstr rng;
        private int remaining = MAX_DRAWS;

        public Draws(long oreveinSeed) {
            rng = new PureXstr(oreveinSeed);
            rng.nextInt(100); // 首抽是生成概率。调用方已经完成概率校验。
            if (oreveinSeed == 0L) remaining = 0; // 旧 XSTR 的零状态只会抽中不可用的第 0 项。
        }

        public VeinDef next() {
            while (remaining > 0) {
                remaining--;
                VeinDef vein = weights[rng.nextInt(TOTAL_WEIGHT)];
                if (vein != null) return vein;
            }
            return null;
        }
    }
}
