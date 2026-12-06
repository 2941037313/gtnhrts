package com.gtnhrts.oresim.miner;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.baritone.api.BlockPos3;
import com.gtnhrts.baritone.api.Rotation;
import com.gtnhrts.baritone.control.InputOverrideHandler;
import com.gtnhrts.baritone.control.InputOverrideHandler.AimHit;
import com.gtnhrts.baritone.control.InputOverrideHandler.Input;
import com.gtnhrts.execution.HeadlessContainerHelper;
import net.minecraft.block.Block;
import net.minecraft.block.BlockFalling;
import net.minecraft.block.material.Material;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.EntityPlayerSP;
import net.minecraft.init.Blocks;
import net.minecraft.item.ItemBlock;
import net.minecraft.item.ItemStack;
import net.minecraft.util.MovingObjectPosition;
import net.minecraft.util.Vec3;
import net.minecraft.world.World;

/**
 * 面向 GTNH 挖矿与打洞作业的瞬时堵岩浆与防岩浆灼烧安全守卫（第 8 项功能）。
 *
 * <p>实时扫描玩家紧邻空间与刚挖开的巷道断面是否出现暴露的岩浆源或流动岩浆。
 * 一旦检测到岩浆，在当 tick 立即将快捷栏切换至圆石 / 石头 / 地狱岩 / 泥土等廉价填料方块，
 * 右键点击岩浆相邻的实心支撑面将其一帧封堵，同时控制角色向后撤步远离灼烧危险区。</p>
 */
public final class LavaSafetyPlugger {
    private static final int[][] DIRS6 = {
            {1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}, {0, 0, 1}, {0, 0, -1}
    };
    private static int plugCooldownTicks;

    private LavaSafetyPlugger() {}

    /** 若 {@code pos} 的正交六邻格中存在岩浆源或流动岩浆，则返回 true。 */
    public static boolean hasAdjacentLava(World world, BlockPos3 pos) {
        if (world == null || pos == null) return false;
        for (int[] d : DIRS6) {
            int x = pos.x + d[0], y = pos.y + d[1], z = pos.z + d[2];
            if (y < 0 || y > 255 || !world.blockExists(x, y, z)) continue;
            Block b = world.getBlock(x, y, z);
            if (b != null && b.getMaterial() == Material.lava) return true;
        }
        return false;
    }

    /**
     * 扫描玩家周围 3 格安全包络范围内的暴露岩浆；一旦发现，立即切换至填料方块
     * 并右键点击相邻支撑面，在 1 tick 内封堵岩浆方块！
     *
     * @return 若本 tick 由防岩浆安全守卫接管控制权则返回 {@code true}（调用方应暂停挖矿/行走）。
     */
    public static boolean tryInstantPlugNearbyLava(Minecraft mc, InputOverrideHandler input) {
        if (mc == null || mc.thePlayer == null || mc.theWorld == null) return false;
        if (plugCooldownTicks > 0) plugCooldownTicks--;

        EntityPlayerSP player = mc.thePlayer;
        World world = mc.theWorld;
        BlockPos3 feet = InputOverrideHandler.getPlayerFeet(player);

        BlockPos3 lavaPos = findMostUrgentExposedLava(world, feet);
        if (lavaPos == null) return false;

        int fillerSlot = findFillerHotbarSlot(player);
        if (fillerSlot < 0) {
            fillerSlot = pullFillerToHotbar(mc, player);
        }

        boolean urgentRetreat = lavaPos.distSq(feet) <= 2.25D || player.isBurning() || player.handleLavaMovement();
        Rotation retreatRot = computeHorizontalLookTowardLava(player, lavaPos);

        if (fillerSlot >= 0 && plugCooldownTicks == 0) {
            AimHit placeAim = findPlugPlacementAim(mc, world, lavaPos);
            if (placeAim != null) {
                player.inventory.currentItem = fillerSlot;
                if (mc.playerController != null) {
                    mc.playerController.updateController();
                }
                if (input != null) {
                    input.clearAllKeys();
                    input.setLookTarget(urgentRetreat ? retreatRot : placeAim.rotation, false);
                    if (urgentRetreat) {
                        player.rotationYaw = retreatRot.yaw;
                        player.rotationPitch = retreatRot.pitch;
                        input.setInput(Input.MOVE_BACK, true);
                        input.setInput(Input.JUMP, true);
                    }
                    input.tick(mc, true);
                    input.rightClickBlockNow(mc, placeAim);
                    if (urgentRetreat) {
                        player.rotationYaw = retreatRot.yaw;
                        player.rotationPitch = retreatRot.pitch;
                    }
                }
                plugCooldownTicks = 2;
                GtnhRtsMod.LOG.info("[LavaGuard] Instant-plugged exposed lava @{} with hotbar slot {}", lavaPos, fillerSlot);
                return true;
            }
        }

        if (urgentRetreat && input != null) {
            // 先将水平视角对准 lavaPos，确保触发 MOVE_BACK 后退按键时角色严格朝【背离岩浆】的方向撤步！
            input.clearAllKeys();
            input.setLookTarget(retreatRot, false);
            player.rotationYaw = retreatRot.yaw;
            player.rotationPitch = retreatRot.pitch;
            input.setInput(Input.MOVE_BACK, true);
            input.setInput(Input.JUMP, true);
            input.tick(mc, true);
            return true;
        }
        return false;
    }

    private static Rotation computeHorizontalLookTowardLava(EntityPlayerSP player, BlockPos3 lavaPos) {
        Vec3 eye = InputOverrideHandler.getEyePosition(player);
        double tx = lavaPos.x + 0.5D;
        double tz = lavaPos.z + 0.5D;
        double dx = tx - eye.xCoord;
        double dz = tz - eye.zCoord;
        if (dx * dx + dz * dz < 1e-6D) {
            return new Rotation(player.rotationYaw, 0.0F);
        }
        return Rotation.lookAt(eye.xCoord, eye.yCoord, eye.zCoord, tx, eye.yCoord, tz);
    }

    /** 查找最近的暴露岩浆方块（优先处理岩浆源方块及直接接触空气的危险岩浆）。 */
    public static BlockPos3 findMostUrgentExposedLava(World world, BlockPos3 feet) {
        if (world == null || feet == null) return null;
        BlockPos3 best = null;
        double bestScore = Double.MAX_VALUE;
        for (int dx = -3; dx <= 3; dx++) {
            for (int dy = -1; dy <= 3; dy++) {
                for (int dz = -3; dz <= 3; dz++) {
                    int x = feet.x + dx;
                    int y = feet.y + dy;
                    int z = feet.z + dz;
                    if (y < 1 || y > 254 || !world.blockExists(x, y, z)) continue;
                    Block b = world.getBlock(x, y, z);
                    if (b == null || b.getMaterial() != Material.lava) continue;
                    if (!touchesAir(world, x, y, z)) continue;
                    // 优先封堵岩浆源方块（meta == 0）以及距离更近的岩浆格
                    boolean isSource = (b == Blocks.lava && world.getBlockMetadata(x, y, z) == 0);
                    double distSq = dx * dx + dy * dy + dz * dz;
                    double score = distSq + (isSource ? 0.0 : 4.0);
                    if (score < bestScore) {
                        bestScore = score;
                        best = new BlockPos3(x, y, z);
                    }
                }
            }
        }
        return best;
    }

    private static boolean touchesAir(World world, int x, int y, int z) {
        for (int[] d : DIRS6) {
            Block nb = world.getBlock(x + d[0], y + d[1], z + d[2]);
            if (nb == null || nb == Blocks.air || nb.getMaterial() == Material.air) return true;
        }
        return false;
    }

    /** 查找 {@code lavaPos} 紧邻的实心支撑方块，要求其朝向 {@code lavaPos} 内部的那一面处于玩家可触及范围内。 */
    private static AimHit findPlugPlacementAim(Minecraft mc, World world, BlockPos3 lavaPos) {
        if (mc == null || mc.thePlayer == null || world == null || lavaPos == null) return null;
        double reach = mc.playerController != null ? mc.playerController.getBlockReachDistance() : 4.5D;
        Vec3 eye = InputOverrideHandler.getEyePosition(mc.thePlayer);

        // 优先级顺序：优先点击岩浆正下方的底板顶面（side 1 = UP），其次四面水平侧壁，最后才是顶板底面（side 0 = DOWN）
        // 每项格式：{dx, dy, dz, 支撑块上朝向岩浆格所需的点击面编号}
        int[][] candidates = {
                {0, -1, 0, 1},
                {1, 0, 0, 4},
                {-1, 0, 0, 5},
                {0, 0, 1, 2},
                {0, 0, -1, 3},
                {0, 1, 0, 0}
        };
        double[][] faceSamples = {
                {0.0D, 0.0D},
                {0.0D, 0.38D},
                {0.0D, -0.35D},
                {0.32D, 0.25D},
                {-0.32D, 0.25D}
        };
        for (int[] c : candidates) {
            int sx = lavaPos.x + c[0];
            int sy = lavaPos.y + c[1];
            int sz = lavaPos.z + c[2];
            int reqSide = c[3];
            if (sy < 0 || sy > 255) continue;
            Block sb = world.getBlock(sx, sy, sz);
            if (sb == null || sb == Blocks.air || !sb.getMaterial().isSolid()) continue;

            for (double[] uv : faceSamples) {
                double fx = sx + 0.5D - c[0] * 0.49D;
                double fy = sy + 0.5D - c[1] * 0.49D;
                double fz = sz + 0.5D - c[2] * 0.49D;
                if (c[1] != 0) {
                    fx += uv[0];
                    fz += uv[1];
                } else if (c[0] != 0) {
                    fz += uv[0];
                    fy += uv[1];
                } else {
                    fx += uv[0];
                    fy += uv[1];
                }
                double dx = fx - eye.xCoord;
                double dy = fy - eye.yCoord;
                double dz = fz - eye.zCoord;
                if (dx * dx + dy * dy + dz * dz > reach * reach) continue;

                Rotation rot = Rotation.lookAt(eye.xCoord, eye.yCoord, eye.zCoord, fx, fy, fz);
                MovingObjectPosition hit = InputOverrideHandler.rayTraceFromPlayer(mc, rot, reach);
                if (hit != null && hit.typeOfHit == MovingObjectPosition.MovingObjectType.BLOCK
                        && hit.blockX == sx && hit.blockY == sy && hit.blockZ == sz
                        && hit.sideHit == reqSide) {
                    return new AimHit(rot, hit);
                }
                // 仅当射线未被任何前置实心方块遮挡（hit == null）时，才允许使用纯液体穿透 / 擦边回退命中点；
                // 严禁隔着前面的实心石墙伪造穿墙点击！
                if (hit == null) {
                    MovingObjectPosition directHit = new MovingObjectPosition(
                            sx, sy, sz, reqSide, Vec3.createVectorHelper(fx, fy, fz));
                    return new AimHit(rot, directHit);
                }
            }
        }
        return null;
    }

    /** 在快捷栏（0..8）中查找装有圆石、石头、地狱岩、泥土或其他安全实心填料方块的槽位。 */
    public static int findFillerHotbarSlot(EntityPlayerSP player) {
        if (player == null || player.inventory == null) return -1;
        int fallback = -1;
        for (int i = 0; i < 9; i++) {
            ItemStack st = player.inventory.mainInventory[i];
            int rank = fillerRank(st);
            if (rank == 2) return i;
            if (rank == 1 && fallback < 0) fallback = i;
        }
        return fallback;
    }

    private static int pullFillerToHotbar(Minecraft mc, EntityPlayerSP player) {
        if (mc == null || player == null || player.inventory == null || mc.playerController == null) return -1;
        int preferredIdx = -1;
        int fallbackIdx = -1;
        for (int i = 9; i < 36; i++) {
            int rank = fillerRank(player.inventory.mainInventory[i]);
            if (rank == 2) {
                preferredIdx = i;
                break;
            }
            if (rank == 1 && fallbackIdx < 0) {
                fallbackIdx = i;
            }
        }
        int chosenIdx = preferredIdx >= 0 ? preferredIdx : fallbackIdx;
        if (chosenIdx < 0) return -1;
        if (HeadlessContainerHelper.swapMainInventoryToHotbar(mc, chosenIdx, 8)
                || fillerRank(player.inventory.mainInventory[8]) > 0) {
            return 8;
        }
        return -1;
    }

    /** 首选廉价填料（圆石/地狱岩/泥土/石头）返回 2，任意其他安全不透明非 TE 完整方块返回 1，其余返回 0。 */
    public static int fillerRank(ItemStack stack) {
        if (stack == null || stack.stackSize <= 0 || !(stack.getItem() instanceof ItemBlock)) return 0;
        Block b = ((ItemBlock) stack.getItem()).field_150939_a;
        if (b == null || b instanceof BlockFalling || b.hasTileEntity(stack.getItemDamage())) return 0;
        if (b == Blocks.cobblestone || b == Blocks.netherrack || b == Blocks.dirt || b == Blocks.stone) {
            return 2;
        }
        if (b.isOpaqueCube() && b.renderAsNormalBlock() && b.getMaterial().blocksMovement()) {
            return 1;
        }
        return 0;
    }
}
