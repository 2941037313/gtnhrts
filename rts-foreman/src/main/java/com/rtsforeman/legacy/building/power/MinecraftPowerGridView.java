package com.rtsforeman.legacy.building.power;

import gregtech.api.interfaces.metatileentity.IMetaTileEntity;
import gregtech.api.interfaces.tileentity.IGregTechTileEntity;
import gregtech.api.metatileentity.BaseMetaPipeEntity;
import gregtech.api.metatileentity.implementations.MTECable;
import gregtech.api.metatileentity.implementations.MTEFluidPipe;
import net.minecraft.block.Block;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.World;
import net.minecraftforge.common.util.ForgeDirection;

/**
 * S4 P1：{@link PowerGridView} 的 Minecraft 1.7.10 / GT5U 只读实现。
 *
 * <p>分类：{@code chunkExists && isChunkLoaded} 为前置；GT 管道方块（{@code BaseMetaPipeEntity}）中
 * {@code MTECable} → OTHER_CABLE（现有线缆）、{@code MTEFluidPipe} → OTHER_PIPE（既有流体管，
 * 供蒸汽规划的邻接禁区使用），其它管道（物品管等）→ OBSTACLE；其余 {@code IGregTechTileEntity}
 * （机器/仓/控制器）→ DEVICE；空气 → AIR；其它方块 → OBSTACLE。不加载区块、不修改世界。</p>
 */
public final class MinecraftPowerGridView implements PowerGridView {
    private final World world;

    public MinecraftPowerGridView(World world) {
        this.world = world;
    }

    @Override
    public Cell cellAt(int x, int y, int z) {
        if (world == null || y < 0 || y > 255) return Cell.UNLOADED;
        try {
            if (!world.blockExists(x, y, z)) return Cell.UNLOADED;
            TileEntity te = world.getTileEntity(x, y, z);
            if (te != null) {
                if (te instanceof BaseMetaPipeEntity) {
                    IMetaTileEntity mte = ((BaseMetaPipeEntity) te).getMetaTileEntity();
                    if (mte instanceof MTECable) return Cell.OTHER_CABLE;
                    if (mte instanceof MTEFluidPipe) return Cell.OTHER_PIPE;
                    return Cell.OBSTACLE;
                }
                if (te instanceof IGregTechTileEntity) return Cell.DEVICE;
                // 非 GT 的 tile entity（箱子/其它 mod 方块等）不可布线。
                return Cell.OBSTACLE;
            }
            Block b = world.getBlock(x, y, z);
            if (b == null) return Cell.UNLOADED;
            if (world.isAirBlock(x, y, z) || b.isAir(world, x, y, z)) return Cell.AIR;
            return Cell.OBSTACLE;
        } catch (Throwable ignored) {
            return Cell.UNLOADED;
        }
    }

    @Override
    public int frontFacing(int x, int y, int z) {
        if (world == null || y < 0 || y > 255) return -1;
        try {
            if (!world.blockExists(x, y, z)) return -1;
            TileEntity te = world.getTileEntity(x, y, z);
            if (te instanceof IGregTechTileEntity) {
                ForgeDirection front = ((IGregTechTileEntity) te).getFrontFacing();
                if (front != null) {
                    int ord = front.ordinal();
                    if (ord >= 0 && ord < PowerDirs.COUNT) return ord;
                }
            }
        } catch (Throwable ignored) {}
        return -1;
    }
}
