package com.gtnhrts.navigation.world;

import com.gtnhrts.RtsConfig;
import com.gtnhrts.building.projection.ProjectionManager;
import com.gtnhrts.navigation.api.Goal;
import com.gtnhrts.navigation.control.InputOverrideHandler;
import com.gtnhrts.navigation.pathing.ActionCosts;
import com.gtnhrts.navigation.pathing.IWorldView;
import com.gtnhrts.navigation.pathing.MobilityMath;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.GtMachineInspector;
import com.gtnhrts.world.HazardPolicy;
import com.gtnhrts.production.execution.HotItemSafetyHelper;
import net.minecraft.block.Block;
import net.minecraft.block.BlockDoor;
import com.gtnhrts.features.mining.automation.MiningArea;
import net.minecraft.block.BlockFalling;
import net.minecraft.block.BlockFence;
import net.minecraft.block.BlockFenceGate;
import net.minecraft.block.BlockLiquid;
import net.minecraft.block.BlockSlab;
import net.minecraft.block.BlockStairs;
import net.minecraft.block.BlockWall;
import net.minecraft.block.material.Material;
import net.minecraft.client.entity.EntityPlayerSP;
import net.minecraft.init.Blocks;
import net.minecraft.util.AxisAlignedBB;
import net.minecraft.world.ChunkCoordIntPair;
import net.minecraft.world.World;
import net.minecraft.world.chunk.Chunk;

import java.util.HashMap;
import java.util.Map;

/**
 * 供后台 A* 寻路计算使用的 1.7.10 已加载区块线程安全快照。
 * 直接调用 Chunk.getBlock / getBlockMetadata，原生兼容 EndlessIDs 扩展方块 ID。
 */
public final class MinecraftWorldView implements IWorldView {
    private final World world;
    private final EntityPlayerSP player;
    private final Map<Long, Chunk> chunkSnapshot;
    private final boolean allowBreak;
    private MiningArea miningBounds;
    private final boolean allowPlace;
    private final boolean allowSprint;
    private final boolean allowFlight;
    private final double flightSpeedMultiplier;
    private final double bodyHeight;
    private final boolean holdsAltitude;
    private final int maxFallHeight;
    private final double placePenalty;
    private final GtnhMobilityInspector.MobilityProfile mobility;
    private final HazardPolicy protection;
    private final java.util.Set<Long> hazardousBlocks;
    private final java.util.Set<Long> flightObstacles;

    private MinecraftWorldView(World world, EntityPlayerSP player, Map<Long, Chunk> snapshot,
                               boolean allowBreak, boolean allowPlace, boolean allowSprint,
                               int maxFallHeight, double placePenalty, boolean allowFlight,
                               GtnhMobilityInspector.MobilityProfile mobility,
                               java.util.Set<Long> hazardousBlocks, java.util.Set<Long> flightObstacles, HazardPolicy protection) {
        this.world = world;
        this.player = player;
        this.chunkSnapshot = snapshot;
        this.allowBreak = allowBreak;
        this.allowPlace = allowPlace;
        this.allowSprint = allowSprint;
        this.maxFallHeight = maxFallHeight;
        this.allowFlight = allowFlight;
        this.bodyHeight = player.boundingBox.maxY - player.boundingBox.minY;
        this.holdsAltitude = player.capabilities.allowFlying || mobility.isHoverMode || mobility.isCopterPack;
        // 推力背包通常沿用原版空中移动系数，不能按创造飞行的速度估算平路。
        this.flightSpeedMultiplier = player.capabilities.allowFlying
                ? Math.max(.5, player.capabilities.getFlySpeed() / .05F)
                : Math.max(.5, player.jumpMovementFactor / .05F);
        this.placePenalty = placePenalty;
        this.mobility = mobility;
        this.protection = protection;
        this.hazardousBlocks = hazardousBlocks;
        this.flightObstacles = flightObstacles;
    }

    /**
     * 在将 A* 任务派发到后台工作线程之前，必须在 Minecraft 客户端主线程上调用此方法完成快照采集。
     */
    public static MinecraftWorldView capture(World world, EntityPlayerSP player, int chunkRadius,
                                             boolean allowBreak, boolean allowPlace) {
        return capture(world, player, chunkRadius, allowBreak, allowPlace, true);
    }

    public static MinecraftWorldView capture(World world, EntityPlayerSP player, int chunkRadius,
                                             boolean allowBreak, boolean allowPlace, boolean allowFlight) {
        Map<Long, Chunk> snapshot = new HashMap<>();
        int pcx = ((int) Math.floor(player.posX)) >> 4;
        int pcz = ((int) Math.floor(player.posZ)) >> 4;
        for (int dx = -chunkRadius; dx <= chunkRadius; dx++) {
            for (int dz = -chunkRadius; dz <= chunkRadius; dz++) {
                int cx = pcx + dx;
                int cz = pcz + dz;
                if (world.getChunkProvider().chunkExists(cx, cz)) {
                    Chunk c = world.getChunkFromChunkCoords(cx, cz);
                    if (c != null && c.isChunkLoaded) {
                        snapshot.put(ChunkCoordIntPair.chunkXZ2Int(cx, cz), c);
                    }
                }
            }
        }
        boolean canSprint = RtsConfig.allowSprint && player.getFoodStats().getFoodLevel() > 6;
        GtnhMobilityInspector.MobilityProfile mob = GtnhMobilityInspector.inspect(player);
        var pipes = new java.util.HashSet<Long>();
        var protection = HotItemSafetyHelper.navigationProtection(player);
        var hazards = GtMachineInspector.collectHazardousTilePositions(world, snapshot.values(), pipes, protection);
        return new MinecraftWorldView(world, player, snapshot, allowBreak, allowPlace,
                canSprint, allowFlight ? mob.maxSafeFallHeight : Math.min(3, mob.maxSafeFallHeight),
                20.0, allowFlight, mob, hazards, pipes, protection);
    }

    private static boolean door(Block block) {
        return block instanceof BlockDoor || block instanceof BlockFenceGate;
    }

    /** Extra Utilities 的天域、超凡、深色天域玻璃仅对未潜行的玩家无碰撞。3～5 是反向型。 */
    public static boolean etherealGlass(Block block) {
        return block != null && block != Blocks.air && (block.getClass().getName().equals(
                "com.rwtema.extrautils.block.BlockEtherealStone")
                || "tile.extrautils:etherealglass".equalsIgnoreCase(block.getUnlocalizedName()));
    }

    public static boolean uprightPassage(World world, int x, int y, int z) {
        return etherealGlass(world.getBlock(x,y,z)) && world.getBlockMetadata(x,y,z) < 3;
    }

    @Override public boolean requiresUpright(int x, int y, int z) {
        return etherealGlass(getBlock(x,y,z)) && getMeta(x,y,z) < 3;
    }

    private static boolean solidCube(Block block) {
        // 管线、半砖等非完整碰撞箱交给交互时的真实射线判断。
        return block != null && block.getMaterial().blocksMovement() && block.renderAsNormalBlock();
    }

    @Override
    public boolean isDoorway(int x, int y, int z) {
        return door(getBlock(x,y,z)) || door(getBlock(x,y+1,z));
    }

    @Override
    public boolean blocksSight(int x, int y, int z) {
        return solidCube(getBlock(x,y,z));
    }

    /** 不为每次到站判定重建区块快照。只在客户端线程使用。 */
    public static Goal.StopView liveStops(World world) {
        return new Goal.StopView() {
            public boolean isDoorway(int x, int y, int z) {
                return door(world.getBlock(x,y,z)) || door(world.getBlock(x,y+1,z));
            }

            public boolean blocksSight(int x, int y, int z) {
                return solidCube(world.getBlock(x,y,z));
            }

            public boolean isSafeGround(int x, int y, int z) {
                if (!InputOverrideHandler.isStandableTile(world,x,y,z) || world.getBlock(x,y-1,z) == Blocks.farmland
                        || world.getTileEntity(x,y-1,z) instanceof gregtech.api.metatileentity.BaseMetaPipeEntity)
                    return false;
                Block feet = world.getBlock(x,y,z);
                return feet != Blocks.ladder && feet != Blocks.vine && !feet.getMaterial().isLiquid()
                        && !world.getBlock(x,y+1,z).getMaterial().isLiquid();
            }
        };
    }

    private Chunk getChunk(int blockX, int blockZ) {
        return chunkSnapshot.get(ChunkCoordIntPair.chunkXZ2Int(blockX >> 4, blockZ >> 4));
    }

    public Block getBlock(int x, int y, int z) {
        if (y < 0 || y >= 256) return Blocks.air;
        Chunk c = getChunk(x, z);
        if (c == null) return Blocks.air;
        return c.getBlock(x & 15, y, z & 15);
    }

    public int getMeta(int x, int y, int z) {
        if (y < 0 || y >= 256) return 0;
        Chunk c = getChunk(x, z);
        if (c == null) return 0;
        return c.getBlockMetadata(x & 15, y, z & 15);
    }

    @Override
    public boolean isLoaded(int x, int z) {
        return getChunk(x, z) != null;
    }

    @Override
    public int surfaceHeight(int x, int z) {
        Chunk chunk = getChunk(x, z);
        return chunk == null ? 0 : chunk.getHeightValue(x & 15, z & 15);
    }

    @Override
    public boolean isSoulSand(int x, int y, int z) { return getBlock(x, y, z) == Blocks.soul_sand; }

    @Override
    public boolean isStillWater(int x, int y, int z) {
        return isWater(x, y, z) && getMeta(x, y, z) == 0;
    }

    @Override
    public boolean canPlaceAgainst(int x, int y, int z) {
        Block block = getBlock(x, y, z);
        return block != null && block.getMaterial().isSolid() && !block.getMaterial().isReplaceable();
    }

    @Override
    public boolean isStair(int x, int y, int z) {
        return getBlock(x,y,z) instanceof BlockStairs && (getMeta(x,y,z) & 4) == 0;
    }

    @Override
    public boolean isBottomSlab(int x, int y, int z) {
        Block block = getBlock(x, y, z);
        return block instanceof BlockSlab && !block.renderAsNormalBlock() && (getMeta(x, y, z) & 8) == 0;
    }

    @Override
    public boolean isPlainFloor(int x, int y, int z) {
        if (!isLoaded(x,z) || getBlock(x,y,z) != Blocks.air || getBlock(x,y+1,z) != Blocks.air) return false;
        Block floor = getBlock(x,y-1,z);
        return floor != null && floor.isNormalCube() && floor.slipperiness <= .61f && canWalkOn(x,y-1,z)
                && !isDangerous(x,y,z) && !isDangerous(x,y+1,z);
    }

    @Override
    public boolean canWalkOn(int x, int y, int z) {
        Block block = getBlock(x, y, z);
        if (block == Blocks.air || block == null) return false;
        if (etherealGlass(block) && getMeta(x,y,z) < 3) return false;
        if (isDangerous(x, y, z)) return false;
        Material mat = block.getMaterial();
        if (mat == Material.air || mat == Material.water || mat == Material.lava || mat == Material.fire) {
            return false;
        }
        if (block instanceof BlockFence || block instanceof BlockWall || block instanceof BlockFenceGate) {
            return false; // 1.5 格高的碰撞箱会导致无法跨步上台（栅栏/圆石墙等）
        }
        if (block instanceof BlockSlab || block instanceof BlockStairs) {
            return true;
        }
        if (block == Blocks.ladder || block == Blocks.vine) {
            return true;
        }
        // 排除顶部高度超过 1.05 格的特殊高大 TileEntity/祭坛方块（如神秘 4 注魔矩阵/基座、高大 GT 机器）
        try {
            if (block.getBlockBoundsMaxY() > 1.05D) {
                return false;
            }
        } catch (Throwable ignored) {}
        return mat.blocksMovement();
    }

    @Override
    public boolean canWalkThrough(int x, int y, int z) {
        Block block = getBlock(x, y, z);
        if (block == Blocks.air || block == null) return true;
        if (isDangerous(x, y, z)) return false;
        if (block == Blocks.ladder || block == Blocks.vine) return true;
        if (block instanceof BlockLiquid || block.getMaterial() == Material.water) {
            return block.getMaterial() == Material.water;
        }
        if (block instanceof BlockDoor) {
            // 可手开的木门始终视为可通行；铁质门（原版铁门、IC2 强化门）
            // 仅在当前已打开或脚下配有相邻压力板可自动触发时才视为可通行！
            if (block == Blocks.iron_door || block.getMaterial() == Material.iron) {
                return isIronDoorPassable(x, y, z);
            }
            return true;
        }
        if (block instanceof BlockFenceGate) {
            return true;
        }
        if (etherealGlass(block)) return getMeta(x,y,z) < 3;
        Material mat = block.getMaterial();
        if (!mat.blocksMovement()) {
            return true;
        }
        if (mat == Material.carpet || block == Blocks.snow_layer) {
            return getMeta(x, y, z) <= 2;
        }
        // 任何实心材质的 TileEntity（神秘 4 注魔祭坛/基座、GT 线缆/管道、AE2 线缆、箱子、机器）
        // 往往通过多碰撞箱方法 addCollisionBoxesToList() 提供碰撞，而 getCollisionBoundingBoxFromPool() 会返回 null！
        try {
            if (block.hasTileEntity(getMeta(x, y, z))) {
                return false;
            }
        } catch (Throwable ignored) {
            return false;
        }
        try {
            AxisAlignedBB bb = block.getCollisionBoundingBoxFromPool(world, x, y, z);
            return bb == null;
        } catch (Throwable ignored) {
            return false;
        }
    }

    @Override
    public boolean isWater(int x, int y, int z) {
        Block b = getBlock(x, y, z);
        return b != null && b.getMaterial() == Material.water;
    }

    @Override
    public boolean isClimbable(int x, int y, int z) {
        Block b = getBlock(x, y, z);
        return b == Blocks.ladder || b == Blocks.vine;
    }

    @Override
    public boolean canTraverseFrom(int fromX, int fromY, int fromZ, int x, int y, int z) {
        // [FIX-066]：若玩家当前恰卡在闭合铁门/防爆门方块格内（0.1875 薄门板夹心死区），向薄门板另一侧迈出时
        // 必须校验玩家实际所在这一侧是否存在可退踩的压力板或可触及的按钮/拉杆，绝不隔着闭合防爆门虚构穿门路径！
        if ((fromX != x || fromZ != z) && player != null
                && net.minecraft.util.MathHelper.floor_double(player.posX) == fromX
                && net.minecraft.util.MathHelper.floor_double(player.posZ) == fromZ) {
            Block fromBlock = getBlock(fromX, fromY, fromZ);
            if (fromBlock instanceof BlockDoor && (fromBlock == Blocks.iron_door || fromBlock.getMaterial() == Material.iron)) {
                int fromMeta = getMeta(fromX, fromY, fromZ);
                int baseY = ((fromMeta & 8) != 0) ? (fromY - 1) : fromY;
                int lowerMeta = getMeta(fromX, baseY, fromZ);
                if ((lowerMeta & 4) == 0
                        && MobilityMath.RedstoneDoorPolicy.doesStepCrossClosedDoorSlab(
                                fromX, fromZ, lowerMeta, player.posX, player.posZ, x, z)) {
                    int[] side = MobilityMath.RedstoneDoorPolicy.resolvePlayerSideOfClosedDoor(
                            fromX, fromZ, lowerMeta, player.posX, player.posZ);
                    if (!isIronDoorPassableFrom(fromX + side[0], baseY, fromZ + side[1], fromX, baseY, fromZ)) {
                        return false;
                    }
                }
            }
        }
        Block block = getBlock(x, y, z);
        if (block instanceof BlockDoor && (block == Blocks.iron_door || block.getMaterial() == Material.iron)) {
            return isIronDoorPassableFrom(fromX, fromY, fromZ, x, y, z);
        }
        return canWalkThrough(x, y, z) || isDoorOrGate(x, y, z);
    }

    @Override
    public boolean isDoorOrGate(int x, int y, int z) {
        Block b = getBlock(x, y, z);
        if (b instanceof BlockFenceGate) return true;
        if (b instanceof BlockDoor) {
            if (b == Blocks.iron_door || b.getMaterial() == Material.iron) {
                return isIronDoorPassable(x, y, z);
            }
            return true;
        }
        return false;
    }

    @Override
    public boolean isDoorOrGateFrom(int fromX, int fromY, int fromZ, int x, int y, int z) {
        Block b = getBlock(x, y, z);
        if (b instanceof BlockFenceGate) return true;
        if (b instanceof BlockDoor) {
            if (b == Blocks.iron_door || b.getMaterial() == Material.iron) {
                return isIronDoorPassableFrom(fromX, fromY, fromZ, x, y, z);
            }
            return true;
        }
        return false;
    }

    /** 识别指定方块是否属于可驱动铁门/防爆合金门的红石触发机关（压力板、按钮或拉杆，FIX-066）。 */
    public static MobilityMath.RedstoneDoorPolicy.TriggerKind classifyRedstoneDoorTrigger(Block nb) {
        if (nb == null || nb == Blocks.air) {
            return MobilityMath.RedstoneDoorPolicy.TriggerKind.NONE;
        }
        if (nb instanceof net.minecraft.block.BlockBasePressurePlate) {
            return MobilityMath.RedstoneDoorPolicy.TriggerKind.PRESSURE_PLATE;
        }
        if (nb instanceof net.minecraft.block.BlockButton) {
            return MobilityMath.RedstoneDoorPolicy.TriggerKind.BUTTON;
        }
        if (nb instanceof net.minecraft.block.BlockLever) {
            return MobilityMath.RedstoneDoorPolicy.TriggerKind.LEVER;
        }
        String cls = nb.getClass().getSimpleName().toLowerCase(java.util.Locale.ROOT);
        if (cls.contains("pressureplate")) {
            return MobilityMath.RedstoneDoorPolicy.TriggerKind.PRESSURE_PLATE;
        }
        if (cls.contains("button")) {
            return MobilityMath.RedstoneDoorPolicy.TriggerKind.BUTTON;
        }
        if (cls.contains("lever")) {
            return MobilityMath.RedstoneDoorPolicy.TriggerKind.LEVER;
        }
        return MobilityMath.RedstoneDoorPolicy.TriggerKind.NONE;
    }

    /** 判断铁门或 IC2 防爆合金门当前是否已打开，或紧邻 3x3x3 范围内配有任何可供电开启它的红石机关。 */
    private boolean isIronDoorPassable(int x, int y, int z) {
        int meta = getMeta(x, y, z);
        int baseY = ((meta & 8) != 0) ? (y - 1) : y;
        int lowerMeta = getMeta(x, baseY, z);
        if ((lowerMeta & 4) != 0) {
            return true; // 当前已处于打开状态
        }
        // [FIX-066]：扫描门周围 3x3x3 邻域内的相邻压力板、门框按钮与拉杆（兼容超净间 IC2 防爆合金门各种红石门禁布置！）
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                for (int dy = 0; dy <= 2; dy++) {
                    int tx = x + dx, ty = baseY + dy, tz = z + dz;
                    if (tx == x && tz == z && (ty == baseY || ty == baseY + 1)) continue;
                    MobilityMath.RedstoneDoorPolicy.TriggerKind kind =
                            classifyRedstoneDoorTrigger(getBlock(tx, ty, tz));
                    if (kind == MobilityMath.RedstoneDoorPolicy.TriggerKind.NONE) continue;
                    if (MobilityMath.RedstoneDoorPolicy.canTriggerPowerDoor(
                            x, baseY, z, tx, ty, tz, kind, getMeta(tx, ty, tz))) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /** 按进入方向判断从 {@code (fromX, fromY, fromZ)} 这一侧接近铁门/防爆门 {@code (x, y, z)} 时是否存在同侧可用红石开门机关。 */
    private boolean isIronDoorPassableFrom(int fromX, int fromY, int fromZ, int x, int y, int z) {
        int meta = getMeta(x, y, z);
        int baseY = ((meta & 8) != 0) ? (y - 1) : y;
        int lowerMeta = getMeta(x, baseY, z);
        if ((lowerMeta & 4) != 0) {
            return true;
        }
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                for (int dy = 0; dy <= 2; dy++) {
                    int tx = x + dx, ty = baseY + dy, tz = z + dz;
                    if (tx == x && tz == z && (ty == baseY || ty == baseY + 1)) continue;
                    MobilityMath.RedstoneDoorPolicy.TriggerKind kind =
                            classifyRedstoneDoorTrigger(getBlock(tx, ty, tz));
                    if (kind == MobilityMath.RedstoneDoorPolicy.TriggerKind.NONE) continue;
                    if (MobilityMath.RedstoneDoorPolicy.isTriggerAccessibleFromApproachSide(
                            x, baseY, z, fromX, fromY, fromZ, tx, ty, tz, kind, getMeta(tx, ty, tz))) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    @Override
    public boolean isFlightHazard(int x, int y, int z) {
        if (flightObstacles.isEmpty() && hazardousBlocks.isEmpty()) return false;
        long key = GtMachineInspector.packBlockPos(x,y,z);
        return flightObstacles.contains(key) || hazardousBlocks.contains(key);
    }

    @Override public boolean isFlightConduit(int x, int y, int z) {
        return !flightObstacles.isEmpty() && flightObstacles.contains(GtMachineInspector.packBlockPos(x,y,z));
    }

    @Override public double bodyHeight() { return bodyHeight; }
    @Override public boolean holdsAltitude() { return holdsAltitude; }

    @Override
    public boolean isDangerous(int x, int y, int z) {
        if (!hazardousBlocks.isEmpty()
                && hazardousBlocks.contains(GtMachineInspector.packBlockPos(x, y, z))) {
            return true;
        }
        Block b = getBlock(x, y, z);
        if (b == null) return false;
        Material mat = b.getMaterial();
        return protection.dangerousHeat(mat == Material.lava || mat == Material.fire || b == Blocks.fire)
                || mat == Material.portal
                || b == Blocks.portal
                || b == Blocks.end_portal
                || b == Blocks.cactus
                || b == Blocks.web;
    }

    @Override
    public boolean isFallingBlock(int x, int y, int z) {
        return getBlock(x, y, z) instanceof BlockFalling;
    }

    @Override
    public boolean isFarmland(int x, int y, int z) {
        return getBlock(x, y, z) == Blocks.farmland;
    }

    public void setMiningBounds(MiningArea bounds) {
        miningBounds = bounds;
    }

    @Override
    public boolean permitsPathBreak(int x, int y, int z) {
        return miningBounds == null || miningBounds.contains(x, y, z);
    }

    @Override
    public double getBreakCostTicks(int x, int y, int z) {
        if (!allowBreak || !permitsPathBreak(x, y, z)) return ActionCosts.COST_INF;
        Block b = getBlock(x, y, z);
        if (b == Blocks.air || b == null) return 0.0;
        if (b == Blocks.bedrock || b == Blocks.chest || b == Blocks.trapped_chest || b == Blocks.ender_chest) {
            return ActionCosts.COST_INF;
        }
        // 绝不挖掘紧邻液体或岩浆的方块
        if (touchesLiquid(x, y, z)) {
            return ActionCosts.COST_INF;
        }
        int meta = getMeta(x, y, z);
        // 导航期间避免破坏 TileEntity 机器/线缆/箱子，但允许挖掘 GTNH/BartWorks 的矿石 TileEntity！
        if (b.hasTileEntity(meta) && !isBreakableOreBlock(b)) {
            return ActionCosts.COST_INF;
        }
        double ticks = ToolSet1710.estimateBreakTicks(player, world, b, meta, x, y, z);
        return ticks >= ActionCosts.COST_INF ? ActionCosts.COST_INF : ticks + 2.0;
    }

    public static boolean isBreakableOreBlock(Block b) {
        if (b == null) return false;
        String cls = b.getClass().getName();
        if (cls.contains("BlockOres") || cls.contains("BWOre") || cls.contains("BlockOre")) {
            return true;
        }
        String unloc = b.getUnlocalizedName();
        if (unloc == null) return false;
        String lower = unloc.toLowerCase(java.util.Locale.ROOT);
        return lower.contains("blockores") || lower.startsWith("tile.ore") || lower.contains(".ore.");
    }

    private boolean touchesLiquid(int x, int y, int z) {
        return isAnyLiquid(x + 1, y, z)
                || isAnyLiquid(x - 1, y, z)
                || isAnyLiquid(x, y + 1, z)
                || isAnyLiquid(x, y, z + 1)
                || isAnyLiquid(x, y, z - 1);
    }

    private boolean isAnyLiquid(int x, int y, int z) {
        Block b = getBlock(x, y, z);
        if (b == null) return false;
        Material m = b.getMaterial();
        return m == Material.water || m == Material.lava;
    }

    @Override
    public boolean canPlaceAt(int x, int y, int z) {
        if (!allowPlace) return false;
        Block b = getBlock(x, y, z);
        if (!(b == Blocks.air || b.getMaterial().isReplaceable())) return false;
        // Bug #12：绝不在当前生效的虚影投影（GhostProjection）坐标内放置临时垫脚方块！
        try {
            if (ProjectionManager.get().getProjection(
                    new BlockPos3(x, y, z)) != null) {
                return false;
            }
        } catch (Throwable ignored) {}
        return true;
    }

    @Override
    public boolean allowBreak() {
        return allowBreak;
    }

    @Override
    public boolean allowPlace() {
        return allowPlace;
    }

    @Override
    public boolean allowSprint() {
        return allowSprint;
    }

    @Override
    public int maxFallHeight() {
        return maxFallHeight;
    }

    @Override
    public double placeBlockPenalty() {
        return placePenalty;
    }

    @Override
    public boolean isElevatorBlock(int x, int y, int z) {
        return GtnhMobilityInspector.isElevatorBlock(getBlock(x, y, z));
    }

    @Override
    public int findMatchingElevatorY(int x, int elevY, int z, boolean up) {
        return MobilityMath.findMatchingElevatorY(
                elevY, up, new MobilityMath.ElevatorColumnView() {
                    @Override
                    public boolean isElevator(int y) {
                        return isElevatorBlock(x, y, z);
                    }

                    @Override
                    public int getMeta(int y) {
                        return MinecraftWorldView.this.getMeta(x, y, z);
                    }

                    @Override
                    public boolean isPassableHeadspace(int y) {
                        return canWalkThrough(x, y, z);
                    }

                    @Override
                    public boolean isSolidObstruction(int y) {
                        Block b = getBlock(x, y, z);
                        return b != null && b != Blocks.air && b.getMaterial() != null && b.getMaterial().blocksMovement();
                    }
                });
    }

    @Override
    public boolean canFlyOrJetpack() {
        return allowFlight && mobility != null && mobility.canFlyOrJetpack;
    }

    @Override
    public boolean hasStepAssist() {
        return mobility != null && mobility.hasStepAssist;
    }

    @Override
    public double flightSpeedMultiplier() { return flightSpeedMultiplier; }

    @Override
    public double movementSpeedMultiplier() {
        return mobility != null ? mobility.speedMultiplier : 1.0D;
    }
}
