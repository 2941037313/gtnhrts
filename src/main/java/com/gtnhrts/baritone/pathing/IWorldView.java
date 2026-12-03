package com.gtnhrts.baritone.pathing;

/**
 * Pure thread-safe world view abstraction used by the A* pathfinder.
 * Decoupled from Minecraft runtime so pathing can be rigorously verified in headless JUnit tests.
 */
public interface IWorldView {
    boolean isLoaded(int x, int z);

    /** True if the player can stand on top of this block (solid floor, slab, stair, etc.). */
    boolean canWalkOn(int x, int y, int z);

    /** True if the player body can occupy this block without breaking it (air, torch, grass, open door, water, ladder). */
    boolean canWalkThrough(int x, int y, int z);

    /** True if this block is water (safe to swim / break falls). */
    boolean isWater(int x, int y, int z);

    /** True if this block is climbable (ladder or vine). */
    boolean isClimbable(int x, int y, int z);

    /** True if this block is a door or fence gate that can be walked through / opened. */
    boolean isDoorOrGate(int x, int y, int z);

    /** True if touching or standing in/on this block causes damage or entrapment (lava, fire, cactus, web). */
    boolean isDangerous(int x, int y, int z);

    /** True if this block is a falling block (sand, gravel) that could drop onto the player. */
    boolean isFallingBlock(int x, int y, int z);

    /**
     * Ticks required to break this block with the best available tool, or {@link ActionCosts#COST_INF}
     * if unbreakable, forbidden, or adjacent to liquid.
     */
    double getBreakCostTicks(int x, int y, int z);

    /** Whether placing a throwaway scaffold block at (x, y, z) is allowed. */
    boolean canPlaceAt(int x, int y, int z);

    /** Whether breaking blocks during pathing is enabled in this context. */
    boolean allowBreak();

    /** Whether placing blocks during pathing is enabled in this context. */
    boolean allowPlace();

    /** Whether sprinting is allowed. */
    boolean allowSprint();

    /** Maximum safe fall height without water. */
    int maxFallHeight();

    /** Penalty ticks for placing a scaffold block. */
    double placeBlockPenalty();

    // --- GTNH Mobility Extensions (Item 7: Elevators, Jetpacks/Helicopter/Flight, Quantum Suit) ---

    /** True if the block at (x, y, z) is an OpenBlocks Elevator. */
    default boolean isElevatorBlock(int x, int y, int z) {
        return false;
    }

    /** Returns the Y coordinate of the matching-color OpenBlocks Elevator above/below (x, elevY, z), or -1. */
    default int findMatchingElevatorY(int x, int elevY, int z, boolean up) {
        return -1;
    }

    /** True if player wears a powered Jetpack / Helicopter Pack / GraviChestPlate or has Creative flight. */
    default boolean canFlyOrJetpack() {
        return false;
    }

    /** True if player has >= 1.0 step-assist (Quantum Boots / Boots of the Traveller). */
    default boolean hasStepAssist() {
        return false;
    }

    /** Speed multiplier from Quantum Leggings / speed buffs (1.0 = normal). */
    default double movementSpeedMultiplier() {
        return 1.0D;
    }

    /** True if the block at (x, y, z) is tilled farmland that must never be jumped/dropped onto (anti-trample). */
    default boolean isFarmland(int x, int y, int z) {
        return false;
    }
}
