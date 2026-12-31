package com.gtnhrts.building.topdown.platform.server;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.compat.GtStorageTank;
import com.gtnhrts.world.BlockPos3;
import gregtech.api.metatileentity.BaseMetaTileEntity;
import gregtech.api.metatileentity.implementations.MTEBasicMachine;
import gregtech.api.metatileentity.implementations.MTEBasicTank;
import gregtech.api.metatileentity.implementations.MTEHatchInput;
import gregtech.api.metatileentity.implementations.MTEHatchInputBus;
import gregtech.api.metatileentity.implementations.MTEHatchOutput;
import gregtech.api.metatileentity.implementations.MTEHatchOutputBus;
import gregtech.api.metatileentity.implementations.MTEMultiBlockBase;
import net.minecraft.block.BlockChest;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.inventory.IInventory;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.server.MinecraftServer;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.tileentity.TileEntityChest;
import net.minecraft.world.ChunkCoordIntPair;
import net.minecraft.world.ChunkPosition;
import net.minecraft.world.WorldServer;
import net.minecraft.world.chunk.Chunk;
import net.minecraftforge.common.util.ForgeDirection;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.fluids.FluidTankInfo;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** 仅集成服 END tick。请求只含身份和坐标，结果只含副本，绝不打开容器、请求区块或调用机器的 Waila 钩子。 */
public final class LocalWorkshop {
    public enum Kind { CHEST, TANK, SINGLE, MULTI, BUS, HATCH }
    public record Target(BlockPos3 pos, Kind kind, int meta, BlockPos3 partner) {}
    public record Query(Object server, UUID player, int dimension, int entityId, long issuedMs, List<Target> targets) {
        public Query { targets = List.copyOf(targets); }
    }
    public record Result(Target target, NBTTagCompound machine, List<ItemStack> items, int slots,
                         List<FluidTankInfo> tanks) {
        public Result {
            items = List.copyOf(items);
            tanks = List.copyOf(tanks);
        }
    }

    private LocalWorkshop() {}

    public static List<Result> read(Query query) {
        MinecraftServer server = MinecraftServer.getServer();
        if (server == null || server != query.server || server.isDedicatedServer()
                || query.player == null || query.targets.size() > 4) return List.of();
        EntityPlayerMP player = ServerCompat.getPlayerList(server).getPlayerByUUID(query.player);
        if (player == null || player.isDead || player.dimension != query.dimension || player.getEntityId() != query.entityId
                || player.playerNetServerHandler == null || !LocalWindowSync.isLocal(player.playerNetServerHandler.func_147362_b())
                || !(player.worldObj instanceof WorldServer world)) return List.of();
        List<Result> results = new ArrayList<>();
        for (var target : query.targets) {
            try {
                Result result = readTarget(world, player, target);
                if (result != null) results.add(result);
            } catch (RuntimeException | LinkageError ex) {
                GtnhRtsMod.LOG.debug("Cannot observe {} in local world", target.pos, ex);
            }
        }
        return List.copyOf(results);
    }

    private static Chunk loaded(WorldServer world, BlockPos3 pos) {
        // getChunkFromChunkCoords 可能触发生成，直接查询已加载表。
        long key = ChunkCoordIntPair.chunkXZ2Int(pos.x >> 4, pos.z >> 4);
        Object value = world.theChunkProviderServer.loadedChunkHashMap.getValueByKey(key);
        return value instanceof Chunk chunk && chunk.isChunkLoaded ? chunk : null;
    }

    private static TileEntity tile(WorldServer world, BlockPos3 pos) {
        Chunk chunk = loaded(world, pos);
        if (chunk == null || pos.y < 0 || pos.y >= 256) return null;
        return chunk.chunkTileEntityMap.get(new ChunkPosition(pos.x & 15, pos.y, pos.z & 15));
    }

    static Result readTarget(WorldServer world, EntityPlayerMP player, Target target) {
        var pos = target.pos;
        var tile = tile(world, pos);
        if (tile == null || tile.isInvalid() || tile.getWorldObj() != world) return null;
        if (target.kind == Kind.CHEST) return chest(world, target, tile);
        if (!(tile instanceof BaseMetaTileEntity gt) || gt.getMetaTileID() != target.meta
                || gt.getMetaTileEntity() == null) return null;
        // 工作区已按队伍领地筛选。沿用机器自身的访问规则，不根据放置者筛选或登记主人。
        var machine = gt.getMetaTileEntity();
        if (!machine.isAccessAllowed(player)) return null;
        if (target.kind == Kind.BUS && (machine instanceof MTEHatchInputBus || machine instanceof MTEHatchOutputBus)) {
            int slots = gt.getSizeInventory();
            if (machine instanceof MTEHatchInputBus input && input.getCircuitSlot() >= 0)
                slots = Math.min(slots, input.getCircuitSlot());
            return inventory(target, gt, slots);
        }
        if (target.kind == Kind.HATCH && (machine instanceof MTEHatchInput || machine instanceof MTEHatchOutput)) {
            var tanks = new ArrayList<FluidTankInfo>();
            var view = gt.getTankInfo(ForgeDirection.UNKNOWN);
            if (view == null || view.length == 0 || view.length > 64) return null;
            for (var t : view) {
                if (t == null) return null;
                tanks.add(new FluidTankInfo(t.fluid == null ? null : t.fluid.copy(), t.capacity));
            }
            return new Result(target, null, List.of(), -1, tanks);
        }
        if (target.kind == Kind.TANK && machine instanceof MTEBasicTank tank && GtStorageTank.supports(tank.getClass())) {
            var fluid = tank.getDrainableStack();
            if (fluid == null) fluid = tank.getFillableStack();
            if (fluid == null) fluid = tank.getFluid();
            if (fluid != null && (fluid.getFluid() == null || fluid.amount < 0)) return null;
            return new Result(target, null, List.of(), -1,
                    List.of(new FluidTankInfo(fluid == null ? null : fluid.copy(), tank.getCapacity())));
        }
        var tag = new NBTTagCompound();
        if (target.kind == Kind.SINGLE && machine instanceof MTEBasicMachine single) {
            tag.setBoolean("isActiveSingleBlock", gt.isActive());
            tag.setBoolean("isAllowedToWorkSingleBlock", gt.isAllowedToWork());
            tag.setInteger("progressSingleBlock", single.mProgresstime);
            tag.setInteger("maxProgressSingleBlock", single.mMaxProgresstime);
            tag.setBoolean("stutteringSingleBlock", single.mStuttering);
            tag.setBoolean("outputBlockedSingleBlock", single.mOutputBlocked > 0);
            tag.setLong("Eu", gt.getStoredEU());
            tag.setLong("MaxEu", gt.getEUCapacity());
            if (gt.isActive()) tag.setInteger("eut", single.mEUt);
            for (int i = 0; i < Math.min(64, single.mInputSlotCount); i++)
                item(tag, "inputItems" + i, gt.getStackInSlot(single.getInputSlot() + i));
            for (int i = 0; i < Math.min(64, single.mOutputItems.length); i++) {
                item(tag, "outputItems" + i, gt.getStackInSlot(single.getOutputSlot() + i));
                item(tag, "outputRecipeItems" + i, single.mOutputItems[i]);
            }
            fluid(tag, "inputFluid", single.getFillableStack());
            fluid(tag, "outputFluid", single.getDrainableStack());
            fluid(tag, "outputRecipeFluid", single.mOutputFluid);
        } else if (target.kind == Kind.MULTI && machine instanceof MTEMultiBlockBase multi) {
            tag.setBoolean("isActive", gt.isActive());
            tag.setBoolean("isAllowedToWork", gt.isAllowedToWork());
            tag.setInteger("progress", multi.mProgresstime);
            tag.setInteger("maxProgress", multi.mMaxProgresstime);
            tag.setBoolean("incompleteStructure", !multi.mMachine);
            tag.setBoolean("hasProblems", multi.getIdealStatus() > multi.getRepairStatus());
            tag.setInteger("maxParallelRecipes", multi.getMaxParallelRecipes());
            tag.setFloat("efficiency", multi.mEfficiency / 100f);
            if (multi.mOutputItems != null) {
                int count = Math.min(64, multi.mOutputItems.length);
                tag.setInteger("outputItemLength", count);
                for (int i = 0; i < count; i++) item(tag, "outputItemStack" + i, multi.mOutputItems[i]);
            }
            if (multi.mOutputFluids != null) {
                int count = Math.min(64, multi.mOutputFluids.length);
                tag.setInteger("outputFluidLength", count);
                for (int i = 0; i < count; i++) {
                    FluidStack fluid = multi.mOutputFluids[i];
                    if (fluid == null || fluid.getFluid() == null) continue;
                    tag.setString("outputFluidName" + i, fluid.getFluid().getName());
                    tag.setInteger("outputFluidCount" + i, fluid.amount);
                }
            }
        } else return null;
        return new Result(target, tag, List.of(), -1, List.of());
    }

    /** Standalone inventories with a known slot layout. Never treat an arbitrary IInventory as a chest. */
    public static boolean standaloneChest(TileEntity tile) {
        return tile instanceof IInventory && (tile.getClass() == net.minecraft.tileentity.TileEntityHopper.class
                || tile.getClass().getName().contains(".ironchest.")
                || tile.getClass().getName().equals("ganymedes01.etfuturum.tileentities.TileEntityBarrel"));
    }

    private static Result chest(WorldServer world, Target target, TileEntity tile) {
        BlockPos3 pos = target.pos;
        if (target.partner == null && standaloneChest(tile)) {
            var inventory = (IInventory) tile;
            return inventory(target, inventory, inventory.getSizeInventory());
        }
        if (tile.getClass() != TileEntityChest.class) return null;
        var block = world.getBlock(pos.x, pos.y, pos.z);
        if (block == null || block.getClass() != BlockChest.class) return null;
        BlockPos3 other = null;
        for (var side : ForgeDirection.VALID_DIRECTIONS) {
            if (side.offsetY != 0) continue;
            var adjacent = pos.offset(side.offsetX, 0, side.offsetZ);
            if (loaded(world, adjacent) == null) return null;
            if (world.getBlock(adjacent.x, adjacent.y, adjacent.z) != block) continue;
            var neighbor = tile(world, adjacent);
            if (other != null || neighbor == null || neighbor.getClass() != TileEntityChest.class
                    || neighbor.isInvalid()) return null;
            other = adjacent;
        }
        if (!java.util.Objects.equals(other, target.partner)) return null;
        // 已登记、允许读取且区块已加载的原版箱子。只读取现有库存，无需把玩家移动到开箱距离内。
        IInventory inventory = ((BlockChest) block).func_149951_m(world, pos.x, pos.y, pos.z);
        int size = other == null ? 27 : 54;
        if (inventory == null || inventory.getSizeInventory() != size) return null;
        return inventory(target, inventory, size);
    }

    private static Result inventory(Target target, IInventory inventory, int size) {
        if (size < 1 || size > 256) return null;
        List<ItemStack> items = new ArrayList<>();
        for (int i = 0; i < size; i++) {
            var stack = inventory.getStackInSlot(i);
            if (stack == null) continue;
            if (stack.getItem() == null || stack.stackSize <= 0) return null;
            items.add(stack.copy());
        }
        return new Result(target, null, items, size, List.of());
    }

    private static void item(NBTTagCompound tag, String name, ItemStack stack) {
        if (stack == null || stack.getItem() == null || stack.stackSize <= 0) return;
        var data = stack.copy().writeToNBT(new NBTTagCompound());
        data.setInteger("Count", stack.stackSize);
        tag.setTag(name, data);
    }

    private static void fluid(NBTTagCompound tag, String name, FluidStack stack) {
        if (stack != null && stack.amount > 0) tag.setTag(name, stack.copy().writeToNBT(new NBTTagCompound()));
    }
}
