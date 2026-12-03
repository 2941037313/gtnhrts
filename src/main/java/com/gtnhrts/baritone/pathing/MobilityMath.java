package com.gtnhrts.baritone.pathing;

import com.gtnhrts.baritone.api.BlockPos3;

/**
 * Pure-Java (Minecraft-import-free) mobility classification &amp; high-speed steering math shared by
 * {@code GtnhMobilityInspector}, {@code PathExecutor}, and headless JUnit 5 tests.
 */
public final class MobilityMath {
    public static final double BASE_WAYPOINT_ARRIVAL_RADIUS = 0.24;

    public static final class ChestFlightState {
        public final boolean canFly;
        public final boolean creativeLike;
        public final boolean isCopter;
        public final boolean hoverMode;

        public ChestFlightState(boolean canFly, boolean creativeLike, boolean isCopter, boolean hoverMode) {
            this.canFly = canFly;
            this.creativeLike = creativeLike;
            this.isCopter = isCopter;
            this.hoverMode = hoverMode;
        }
    }

    private MobilityMath() {}

    /**
     * Classifies chestplate / wearable flight items across GTNH 2.9.0 mods (Adventure Backpack CopterPack,
     * GraviSuite AdvJetpack / AdvNanoChestPlate / GraviChestPlate, IC2 QuantumSuit / NanoSuit / Jetpacks).
     */
    public static ChestFlightState classifyFlightDescriptor(String combinedLower,
                                                            boolean hasNbt,
                                                            boolean nbtIsFlyActive,
                                                            boolean nbtHoverActive,
                                                            boolean nbtIc2Jetpack,
                                                            boolean nbtIc2Hover,
                                                            int copterStatus,
                                                            int copterFuel,
                                                            double electricCharge,
                                                            boolean inWater,
                                                            boolean creativeMode) {
        if (combinedLower == null || combinedLower.isEmpty()) {
            return new ChestFlightState(false, false, false, false);
        }
        // Adventure Backpack CopterPack & Coal/Steam Jetpack
        if (combinedLower.contains("copter") || combinedLower.contains("helicopter")) {
            boolean active = !inWater && copterStatus != 0 && (copterFuel > 0 || creativeMode);
            return new ChestFlightState(active, false, true, copterStatus == 2);
        }
        if (combinedLower.contains("coaljetpack")) {
            boolean active = !inWater && copterStatus != 0 && (copterFuel > 0 || creativeMode);
            return new ChestFlightState(active, false, false, false);
        }
        // EMT Wings (Feather/Thaumium/Nano/Quantum Wings) are leap/glide ONLY, NOT vertical hover flight!
        if (combinedLower.contains("emt.item.armor.wings")
                || combinedLower.contains("featherwing")
                || combinedLower.contains("thaumiumreinforcedwing")
                || combinedLower.contains("nanowing")
                || combinedLower.contains("quantumwing")) {
            return new ChestFlightState(false, false, false, false);
        }
        // GraviSuite GraviChestPlate (grants creative flight when isFlyActive && charged)
        if (combinedLower.contains("gravichest") || combinedLower.contains("gravi_chest")) {
            boolean charged = creativeMode || !hasNbt || electricCharge >= 500.0D;
            boolean active = charged && nbtIsFlyActive;
            return new ChestFlightState(active, true, false, nbtHoverActive);
        }
        // GraviSuite Advanced Jetpack / Advanced NanoChestPlate (extends ItemAdvancedJetPack, thrust-based flight)
        if (combinedLower.contains("advnano") || combinedLower.contains("nanochest")
                || combinedLower.contains("advjetpack") || combinedLower.contains("advancedjetpack")
                || combinedLower.contains("advancednanochestplate")) {
            boolean charged = creativeMode || electricCharge >= 500.0D;
            boolean active = charged && nbtIsFlyActive;
            return new ChestFlightState(active, false, false, nbtHoverActive);
        }
        // GalaxySpace Spacesuit JetPlate / JetPack (thrust flight when fueled/powered)
        if (combinedLower.contains("spacesuitjetplate") || combinedLower.contains("galaxyspace") && combinedLower.contains("jetpack")) {
            boolean charged = creativeMode || !hasNbt || electricCharge >= 100.0D;
            return new ChestFlightState(charged, false, false, false);
        }
        // IC2 QuantumSuit Chestplate (built-in jetpack controlled by NBT "jetpack" && EU charge)
        if (combinedLower.contains("quantum") && (combinedLower.contains("chest") || combinedLower.contains("body"))) {
            boolean charged = creativeMode || electricCharge >= 500.0D;
            boolean active = charged && nbtIc2Jetpack;
            return new ChestFlightState(active, false, false, nbtIc2Hover);
        }
        // Base IC2 NanoSuit Chestplate does NOT have flight (only GraviSuite AdvNanoChestPlate above does!)
        if (combinedLower.contains("itemarmornano") && !combinedLower.contains("adv")) {
            return new ChestFlightState(false, false, false, false);
        }
        // IC2 / Generic Jetpacks (Electric Jetpack, Fuel Jetpack, SimplyJetpacks)
        if (combinedLower.contains("jetpack")) {
            boolean isElectric = combinedLower.contains("electric") || combinedLower.contains("ic2");
            boolean charged = creativeMode || !isElectric || !hasNbt || electricCharge >= 200.0D;
            return new ChestFlightState(charged, false, false, nbtIc2Hover || nbtHoverActive);
        }
        // Creative-like flight items (Thaumostatic Harness, Angel Ring, Wings)
        if (combinedLower.contains("hoverharness")
                || combinedLower.contains("thaumostatic")
                || combinedLower.contains("angelring")
                || combinedLower.contains("wings")) {
            return new ChestFlightState(true, true, false, false);
        }
        return new ChestFlightState(false, false, false, false);
    }

    /**
     * Scales waypoint arrival radius to horizontal velocity so high-speed armor
     * (Quantum Leggings at 0.65–0.90 blocks/tick) never overshoots and oscillates across intermediate nodes,
     * while preserving tight alignment on the final destination node.
     */
    public static double computeArrivalRadius(double horizSpeed, boolean hasSpeedLeggings, boolean isFinalNode) {
        double speedScaled = Math.max(BASE_WAYPOINT_ARRIVAL_RADIUS, horizSpeed * 0.95 + 0.14);
        if (hasSpeedLeggings && !isFinalNode) {
            speedScaled = Math.max(speedScaled, 0.42);
        }
        double cap = isFinalNode ? 0.36 : 0.68;
        return Math.min(cap, speedScaled);
    }

    /**
     * Gates sprinting on corners and short segments when wearing Quantum Leggings
     * so Baritone sprints down straight corridors without slamming into tight turns, machines, or doors.
     */
    public static boolean shouldSprintSegment(PathResult path, int index, boolean hasSpeedLeggings) {
        if (path == null || index < 0 || index >= path.length() - 1) return false;
        BlockPos3 src = path.positions.get(index);
        BlockPos3 dst = path.positions.get(index + 1);
        if (dst.y != src.y) return false;
        if (!hasSpeedLeggings) {
            return true;
        }
        if (index + 3 >= path.length()) {
            return false;
        }
        int dirX = Integer.compare(dst.x, src.x);
        int dirZ = Integer.compare(dst.z, src.z);
        for (int k = index + 1; k <= index + 2; k++) {
            BlockPos3 a = path.positions.get(k);
            BlockPos3 b = path.positions.get(k + 1);
            if (b.y != a.y) return false;
            if (Integer.compare(b.x, a.x) != dirX || Integer.compare(b.z, a.z) != dirZ) {
                return false;
            }
        }
        return true;
    }
}
