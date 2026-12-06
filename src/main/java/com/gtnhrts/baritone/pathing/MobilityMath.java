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

    public interface ElevatorColumnView {
        boolean isElevator(int y);
        int getMeta(int y);
        boolean isPassableHeadspace(int y);
        boolean isSolidObstruction(int y);
    }

    public static final int MAX_ELEVATOR_RANGE = 20;
    public static final int MAX_ELEVATOR_SOLID_BLOCKS = 4;

    private MobilityMath() {}

    /**
     * Pure-Java OpenBlocks Elevator target scan from {@code elevY} vertically ({@code up ? +1 : -1}) up to 20 blocks:
     * enforces {@code <= 4} intervening solid blocks and passable player headspace at {@code ty + 1} and {@code ty + 2}.
     */
    public static int findMatchingElevatorY(int elevY, boolean up, ElevatorColumnView column) {
        if (column == null || elevY < 0 || elevY > 255 || !column.isElevator(elevY)) {
            return -1;
        }
        int baseMeta = column.getMeta(elevY);
        int dir = up ? 1 : -1;
        int solidBetween = 0;
        for (int dist = 1; dist <= MAX_ELEVATOR_RANGE; dist++) {
            int ty = elevY + dir * dist;
            if (ty < 1 || ty > 253) {
                break;
            }
            if (column.isElevator(ty)) {
                if (dist >= 2
                        && column.getMeta(ty) == baseMeta
                        && column.isPassableHeadspace(ty + 1)
                        && column.isPassableHeadspace(ty + 2)) {
                    return ty;
                }
                solidBetween++;
                if (solidBetween > MAX_ELEVATOR_SOLID_BLOCKS) {
                    break;
                }
                continue;
            }
            if (column.isSolidObstruction(ty)) {
                solidBetween++;
                if (solidBetween > MAX_ELEVATOR_SOLID_BLOCKS) {
                    break;
                }
            }
        }
        return -1;
    }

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
        return classifyFlightDescriptorInternal(combinedLower, hasNbt, nbtIsFlyActive, nbtHoverActive,
                nbtIc2Jetpack, nbtIc2Hover, copterStatus, copterFuel, electricCharge, inWater, creativeMode, null);
    }

    /**
     * Overload accepting live {@code allowFlying} capability state so creative-style chest items
     * ({@code hoverharness}, {@code thaumostatic}, {@code angelring}, {@code wings}) never claim flight or fall
     * immunity when disabled or out of Vis/Mana/GP.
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
                                                            boolean creativeMode,
                                                            boolean allowFlying) {
        return classifyFlightDescriptorInternal(combinedLower, hasNbt, nbtIsFlyActive, nbtHoverActive,
                nbtIc2Jetpack, nbtIc2Hover, copterStatus, copterFuel, electricCharge, inWater, creativeMode,
                Boolean.valueOf(allowFlying));
    }

    private static ChestFlightState classifyFlightDescriptorInternal(String combinedLower,
                                                                     boolean hasNbt,
                                                                     boolean nbtIsFlyActive,
                                                                     boolean nbtHoverActive,
                                                                     boolean nbtIc2Jetpack,
                                                                     boolean nbtIc2Hover,
                                                                     int copterStatus,
                                                                     int copterFuel,
                                                                     double electricCharge,
                                                                     boolean inWater,
                                                                     boolean creativeMode,
                                                                     Boolean allowFlyingState) {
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
        // GraviSuite GraviChestPlate (grants creative flight ONLY when isFlyActive && EU >= 500; never trust !hasNbt!)
        if (combinedLower.contains("gravichest") || combinedLower.contains("gravi_chest")) {
            boolean charged = creativeMode || electricCharge >= 500.0D;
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
        // GalaxySpace Spacesuit JetPlate / JetPack (requires real charge >= 100; never trust !hasNbt!)
        if (combinedLower.contains("spacesuitjetplate") || combinedLower.contains("spacesuit_jetplate")
                || (combinedLower.contains("galaxyspace") && combinedLower.contains("jetpack"))) {
            boolean charged = creativeMode || electricCharge >= 100.0D;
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
        // IC2 / SimplyJetpacks / Generic Jetpacks: never claim flight or fall immunity on uncharged 0-EU (!hasNbt) items!
        if (combinedLower.contains("jetpack")) {
            boolean isFluidJetpack = !combinedLower.contains("electric")
                    && (combinedLower.contains("biogas")
                            || combinedLower.contains("fuel")
                            || combinedLower.endsWith("itemarmorjetpack")
                            || combinedLower.contains(":itemarmorjetpack "));
            boolean charged = creativeMode || (isFluidJetpack ? copterFuel > 0 : electricCharge >= 200.0D);
            return new ChestFlightState(charged, false, false, nbtIc2Hover || nbtHoverActive);
        }
        // Creative-like flight items (Thaumostatic Harness, Angel Ring, Wings): gated by live allowFlying when provided!
        if (combinedLower.contains("hoverharness")
                || combinedLower.contains("thaumostatic")
                || combinedLower.contains("angelring")
                || combinedLower.contains("wings")) {
            boolean active = (allowFlyingState == null) ? true : (creativeMode || allowFlyingState.booleanValue());
            return new ChestFlightState(active, active, false, false);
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
     * Gates sprinting on sharp (&gt;= 90&deg;) corners and final braking segments when wearing high-speed gear,
     * while allowing continuous sprinting along straight cardinal runs, diagonal runs, and gentle 45&deg; octile transitions.
     */
    public static boolean shouldSprintSegment(PathResult path, int index, boolean hasSpeedLeggings) {
        if (path == null || index < 0 || index >= path.length() - 1) return false;
        BlockPos3 src = path.positions.get(index);
        BlockPos3 dst = path.positions.get(index + 1);
        if (dst.y != src.y) return false;
        int dirX = Integer.compare(dst.x, src.x);
        int dirZ = Integer.compare(dst.z, src.z);
        if (dirX == 0 && dirZ == 0) return false;
        if (!hasSpeedLeggings) {
            return true;
        }
        if (index + 3 >= path.length()) {
            return false;
        }
        int prevDx = dirX;
        int prevDz = dirZ;
        for (int k = index + 1; k <= index + 2; k++) {
            BlockPos3 a = path.positions.get(k);
            BlockPos3 b = path.positions.get(k + 1);
            if (b.y != a.y) return false;
            int stepDx = Integer.compare(b.x, a.x);
            int stepDz = Integer.compare(b.z, a.z);
            if (stepDx == 0 && stepDz == 0) return false;
            // Allow 0-degree collinear and 45-degree octile transitions (dot > 0); gate sharp >= 90-degree turns (dot <= 0)
            if (prevDx * stepDx + prevDz * stepDz <= 0 || dirX * stepDx + dirZ * stepDz <= 0) {
                return false;
            }
            prevDx = stepDx;
            prevDz = stepDz;
        }
        return true;
    }

    /**
     * Returns true if {@code vertexIndex} is an interior path vertex where elevation changes or horizontal heading
     * turns by &gt;= 90&deg; ({@code dirA · dirB <= 0}), requiring tight centering so the 0.30m player shoulder clears pillars.
     */
    public static boolean isSharpTurnAtVertex(PathResult path, int vertexIndex) {
        if (path == null || vertexIndex <= 0 || vertexIndex >= path.length() - 1) {
            return false;
        }
        BlockPos3 prev = path.positions.get(vertexIndex - 1);
        BlockPos3 cur = path.positions.get(vertexIndex);
        BlockPos3 next = path.positions.get(vertexIndex + 1);
        if (cur.y != prev.y || next.y != cur.y) {
            return true;
        }
        int dx1 = Integer.compare(cur.x, prev.x);
        int dz1 = Integer.compare(cur.z, prev.z);
        int dx2 = Integer.compare(next.x, cur.x);
        int dz2 = Integer.compare(next.z, cur.z);
        return (dx1 * dx2 + dz1 * dz2) <= 0;
    }

    /**
     * Computes waypoint arrival radius for step {@code index -> index + 1}, clamping sharp &gt;= 90&deg; turn vertices
     * to {@link #BASE_WAYPOINT_ARRIVAL_RADIUS} ({@code <= 0.24m}) so high-speed paths never clip corner pillars.
     */
    public static double computeSegmentArrivalRadius(PathResult path, int index, double horizSpeed, boolean hasSpeedLeggings) {
        boolean isFinalNode = (path == null) || (index + 1 >= path.length() - 1);
        double rad = computeArrivalRadius(horizSpeed, hasSpeedLeggings, isFinalNode);
        if (!isFinalNode && isSharpTurnAtVertex(path, index + 1)) {
            return Math.min(rad, BASE_WAYPOINT_ARRIVAL_RADIUS);
        }
        return rad;
    }

    /**
     * Returns the furthest path index ({@code <= index + 3}) eligible for look-ahead advancement from {@code index}
     * without crossing vertical steps or skipping across a &gt;= 90&deg; sharp corner vertex.
     */
    public static int maxSafeLookAheadIndex(PathResult path, int index) {
        if (path == null || index < 0 || index >= path.length() - 1) {
            return Math.max(0, index);
        }
        int maxIdx = index;
        int limit = Math.min(path.length() - 1, index + 3);
        for (int v = index + 1; v <= limit; v++) {
            if (path.positions.get(v).y != path.positions.get(v - 1).y) {
                break;
            }
            maxIdx = v;
            if (v < path.length() - 1 && isSharpTurnAtVertex(path, v)) {
                break;
            }
        }
        return maxIdx;
    }

    /**
     * Computes the horizontal radius within which {@code candidateIndex} may be claimed during look-ahead,
     * preserving tight {@code <= 0.24m} alignment on sharp corners and {@code <= 0.36m} on the final node.
     */
    public static double computeLookAheadRadiusForNode(PathResult path,
                                                       int currentIndex,
                                                       int candidateIndex,
                                                       double horizSpeed,
                                                       boolean hasSpeedLeggings) {
        if (path == null || candidateIndex >= path.length() - 1) {
            return computeArrivalRadius(horizSpeed, hasSpeedLeggings, true);
        }
        if (isSharpTurnAtVertex(path, candidateIndex)) {
            return BASE_WAYPOINT_ARRIVAL_RADIUS;
        }
        if (candidateIndex <= currentIndex + 1) {
            return computeSegmentArrivalRadius(path, currentIndex, horizSpeed, hasSpeedLeggings);
        }
        return Math.max(0.40D, computeArrivalRadius(horizSpeed, hasSpeedLeggings, false) + 0.12D);
    }

    /**
     * Converts raw {@code boundingBox.minY} into the logical walkable air block Y above the supporting surface,
     * snapping grounded half-slabs / soul-sand / chests ({@code frac >= 0.48}) up via {@code floor(feetY + 0.52)}
     * so A* never places {@code start} inside a solid bottom slab!
     */
    public static int computeFeetBlockY(double feetY, boolean onGround) {
        double frac = feetY - Math.floor(feetY);
        if (onGround && frac >= 0.48D) {
            return (int) Math.floor(feetY + 0.52D);
        }
        return (int) Math.floor(feetY + 0.05D);
    }

    /**
     * Vertical step-completion check accepting both full blocks and grounded bottom half-slabs ({@code feetY = dstY - 0.50}).
     */
    public static boolean isYMatchedForStep(double feetY, int feetBlockY, int dstY) {
        return feetBlockY == dstY || Math.abs(feetY - dstY) <= 0.56D;
    }

    /**
     * Pure jump decision for {@code PathExecutor}: jumps on genuine ascents ({@code dstY > srcY}) and deep dips,
     * while NEVER bunny-hopping on bottom slabs ({@code feetY = dstY - 0.50, dstY == srcY}) or flat 2-block walls!
     */
    public static boolean shouldJumpForStep(int srcY,
                                            int dstY,
                                            double feetY,
                                            boolean onGround,
                                            boolean inWater,
                                            boolean onLadder,
                                            boolean hasStepAssist,
                                            boolean nearFarmland,
                                            boolean isCollidedHorizontally,
                                            double horizDistSq) {
        boolean needAscend = ((dstY > srcY && dstY > feetY + 0.1D) || (dstY - feetY > 0.58D)) && !nearFarmland;
        if (needAscend) {
            if (onLadder || inWater) {
                return true;
            }
            return !hasStepAssist && onGround && (horizDistSq < 1.35D * 1.35D || isCollidedHorizontally);
        }
        return inWater && feetY < dstY + 0.2D;
    }

    /**
     * Pure early-cancel guard for {@code WalkAndOpenAction.WALKING}: prevents canceling Baritone on the outer
     * {@code 4.49m} razor edge while sprinting (where 1 tick of momentum drifts out of {@code 4.50m} reach).
     */
    public static boolean canEarlyCancelWalkForOpen(double hitDistSq, double maxReach, double horizSpeed) {
        double safeMarginReach = Math.max(3.0D, maxReach - 0.35D);
        if (hitDistSq <= safeMarginReach * safeMarginReach) {
            return true;
        }
        double lowSpeedReach = Math.max(3.0D, maxReach - 0.08D);
        return horizSpeed <= 0.10D && hitDistSq <= lowSpeedReach * lowSpeedReach;
    }

    /**
     * Pure-Java vantage tile scorer for {@code InputOverrideHandler.findLineOfSightStandCandidates},
     * strongly rewarding shared-LOS "sweet-spot" tiles that can reach BOTH {@code target} and {@code nextTargetHint}
     * without taking another step!
     */
    public static double scoreVantageCandidate(BlockPos3 cand,
                                               BlockPos3 target,
                                               BlockPos3 playerFeet,
                                               int exits,
                                               int termFaceDx,
                                               int termFaceDz,
                                               boolean hasTermFace,
                                               BlockPos3 nextTargetHint,
                                               boolean hasSharedLosToNext) {
        int dx = cand.x - target.x;
        int dy = cand.y - target.y;
        int dz = cand.z - target.z;
        boolean standingOnTarget = (cand.x == target.x && cand.z == target.z && cand.y == target.y + 1);
        double elevPenalty = (standingOnTarget ? 120.0D : 0.0D)
                + ((cand.y > target.y && playerFeet != null && cand.y != playerFeet.y) ? 10.0D : 0.0D)
                + (playerFeet != null ? Math.abs(cand.y - playerFeet.y) * 5.0D : 0.0D)
                + (exits == 0 ? 40.0D : (exits == 1 ? 3.0D : 0.0D));
        double faceBonus = 0.0D;
        if (hasTermFace) {
            int fx = target.x + termFaceDx;
            int fz = target.z + termFaceDz;
            if (cand.x == fx && cand.z == fz && cand.y == target.y) {
                faceBonus = -12.0D;
            } else if (dx * termFaceDx + dz * termFaceDz > 0) {
                faceBonus = -4.0D;
            }
        }
        double nextBonus = 0.0D;
        if (nextTargetHint != null && !nextTargetHint.equals(target)) {
            if (hasSharedLosToNext) {
                nextBonus -= 28.0D;
            }
            double distNext = Math.sqrt(Math.min(cand.distSq(nextTargetHint), 256.0D));
            nextBonus += distNext * 0.65D;
        }
        double playerDistTerm = playerFeet != null ? cand.distSq(playerFeet) * 0.12D : 0.0D;
        return (dx * dx + dy * dy + dz * dz) * 1.5D + playerDistTerm + elevPenalty + faceBonus + nextBonus;
    }

    /**
     * Selects top-tier LOS vantage positions within {@code bestScore + 18.0} (up to {@code maxGoals})
     * for {@code Goals.composite(losGoals)} on Attempt #1 so A* locks onto shared-LOS sweet spots when available
     * and avoids perched machine tops when clean ground-level vantages exist.
     */
    public static java.util.List<BlockPos3> selectPrimaryCompositeVantages(java.util.List<BlockPos3> sortedCandidates,
                                                                           java.util.List<Double> sortedScores,
                                                                           int maxGoals) {
        if (sortedCandidates == null || sortedCandidates.isEmpty()) {
            return java.util.Collections.emptyList();
        }
        int cap = Math.max(1, Math.min(maxGoals, sortedCandidates.size()));
        double bestScore = (sortedScores != null && !sortedScores.isEmpty()) ? sortedScores.get(0) : 0.0D;
        double cutoff = bestScore + 18.0D;
        java.util.List<BlockPos3> out = new java.util.ArrayList<>(cap);
        for (int i = 0; i < sortedCandidates.size() && out.size() < cap; i++) {
            double sc = (sortedScores != null && i < sortedScores.size()) ? sortedScores.get(i) : bestScore;
            if (i == 0 || sc <= cutoff) {
                out.add(sortedCandidates.get(i));
            }
        }
        return out;
    }

    /**
     * Unwraps {@code targetWrappedYaw} ({@code [-180, 180]}) onto the nearest continuous branch around
     * {@code referenceContinuousYaw} so {@code prevRotationYaw + (rotationYaw - prevRotationYaw) * partialTicks}
     * in Minecraft 1.7.10 {@code EntityRenderer} NEVER spins 360&deg; when crossing North ({@code &plusmn;180&deg;}).
     */
    public static float unwrapYawRelativeTo(float referenceContinuousYaw, float targetWrappedYaw) {
        float delta = (targetWrappedYaw - referenceContinuousYaw) % 360.0F;
        if (delta <= -180.0F) {
            delta += 360.0F;
        } else if (delta > 180.0F) {
            delta -= 360.0F;
        }
        return referenceContinuousYaw + delta;
    }

    /**
     * Damped continuous angular step for smooth first-person camera rotation while walking (decoupled from
     * exact physics {@code overrideMoveYaw}). Eliminates 20Hz snaps and micro-jitter within {@code deadbandDeg}.
     */
    public static float smoothWalkAngleStep(float currentContinuousAngle,
                                            float targetWrappedAngle,
                                            float blendFactor,
                                            float maxStepDeg,
                                            float deadbandDeg) {
        float unwrappedTarget = unwrapYawRelativeTo(currentContinuousAngle, targetWrappedAngle);
        float diff = unwrappedTarget - currentContinuousAngle;
        if (Math.abs(diff) <= deadbandDeg) {
            return currentContinuousAngle;
        }
        float step = diff * blendFactor;
        if (step > maxStepDeg) step = maxStepDeg;
        else if (step < -maxStepDeg) step = -maxStepDeg;
        return currentContinuousAngle + step;
    }

    /**
     * Computes a stabilized multi-node look-ahead visual {@code [yaw, pitch]} along {@code path} so the player's
     * camera looks smoothly down the corridor/diagonal instead of whipping &plusmn;35&deg; across 0.25m underfoot nodes.
     */
    public static float[] computeSmoothVisualLookAhead(PathResult path,
                                                       int index,
                                                       double playerX,
                                                       double feetY,
                                                       double playerZ) {
        if (path == null || path.positions == null || path.positions.isEmpty()) {
            return new float[] { 0.0F, 0.0F };
        }
        int lastIdx = path.positions.size() - 1;
        int maxIdx = Math.min(lastIdx, index + 4);
        double sumX = 0.0D;
        double sumY = 0.0D;
        double sumZ = 0.0D;
        double totalWeight = 0.0D;
        for (int i = Math.min(lastIdx, index + 1); i <= maxIdx; i++) {
            BlockPos3 p = path.positions.get(i);
            double px = p.x + 0.5D;
            double pz = p.z + 0.5D;
            double d = Math.hypot(px - playerX, pz - playerZ);
            // Weight nodes 1.2..4.0m ahead highest so underfoot (<0.4m) nodes cannot whip the camera
            double w = (i == lastIdx) ? Math.max(0.6D, d) : Math.max(0.15D, Math.min(2.5D, d));
            sumX += px * w;
            sumY += p.y * w;
            sumZ += pz * w;
            totalWeight += w;
        }
        double lookX = sumX / Math.max(1e-4D, totalWeight);
        double lookY = sumY / Math.max(1e-4D, totalWeight);
        double lookZ = sumZ / Math.max(1e-4D, totalWeight);
        double dx = lookX - playerX;
        double dz = lookZ - playerZ;
        double dy = lookY - feetY;
        double horiz = Math.hypot(dx, dz);
        float yaw = (horiz > 0.05D) ? (float) Math.toDegrees(Math.atan2(-dx, dz)) : 0.0F;
        float rawPitch = (horiz > 0.2D) ? (float) (-Math.toDegrees(Math.atan2(dy, horiz))) : 0.0F;
        float gentlePitch = Math.max(-14.0F, Math.min(14.0F, rawPitch * 0.30F));
        return new float[] { yaw, gentlePitch };
    }
}
