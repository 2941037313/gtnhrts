package com.gtnhrts.world;

import com.gtnhrts.world.BlastFurnaceScan.Part;
import com.gtnhrts.world.BlastFurnaceScan.Type;
import com.gtnewhorizon.structurelib.alignment.enumerable.ExtendedFacing;
import gregtech.api.GregTechAPI;
import gregtech.api.interfaces.IHeatingCoil;
import gregtech.api.interfaces.IOutputBus;
import gregtech.api.interfaces.IOutputHatch;
import gregtech.api.interfaces.tileentity.IGregTechTileEntity;
import gregtech.api.metatileentity.implementations.MTEHatchEnergy;
import gregtech.api.metatileentity.implementations.MTEHatchInput;
import gregtech.api.metatileentity.implementations.MTEHatchInputBus;
import gregtech.api.metatileentity.implementations.MTEHatchMaintenance;
import gregtech.api.metatileentity.implementations.MTEHatchMuffler;
import gregtech.common.tileentities.machines.IDualInputHatch;
import gtPlusPlus.xmod.gregtech.api.metatileentity.implementations.MTEHatchSteamBusInput;
import gtPlusPlus.xmod.gregtech.api.metatileentity.implementations.MTEHatchSteamBusOutput;
import net.minecraft.world.World;
import net.minecraftforge.common.util.ForgeDirection;

/** GT5U 工业高炉的 StructureLib 坐标和方块读取。只读已加载的客户端世界。 */
final class GtBlastFurnace {
    private GtBlastFurnace() {}

    static BlastFurnaceScan.Layout layout(BlockPos3 p, ForgeDirection front, ExtendedFacing facing) {
        if (facing == null || facing.getDirection() != front) return null;
        return (side, up, depth) -> {
            int[] offset = new int[3];
            facing.getWorldOffset(new int[]{side, -up, depth}, offset);
            return p.offset(offset[0], offset[1], offset[2]);
        };
    }

    static boolean validPort(BlockPos3 p, ForgeDirection front, ExtendedFacing facing,
                             BlockPos3 pos, MultiblockBinding.Kind kind) {
        if (facing == null || facing.getDirection() != front) return false;
        int[] local = new int[3];
        facing.getOffsetABC(new int[]{pos.x - p.x, pos.y - p.y, pos.z - p.z}, local);
        return BlastFurnaceScan.portPosition(local[0], -local[1], local[2], kind);
    }

    static Part coil(IHeatingCoil block, int meta) {
        try {
            var level = block.getCoilHeat(meta);
            if (level != null && level.getTier() >= 0) {
                String name;
                try {
                    name = level.getName();
                } catch (LinkageError | RuntimeException ignored) {
                    name = level.name();
                }
                return Part.coil(name, level.getTier(), (int) level.getHeat());
            }
        } catch (LinkageError | RuntimeException ignored) {}
        return Part.coil("", -1, 0);
    }

    static Part read(World world, BlockPos3 p) {
        if (!world.blockExists(p.x, p.y, p.z)) return new Part(Type.UNLOADED);
        var block = world.getBlock(p.x, p.y, p.z);
        int meta = world.getBlockMetadata(p.x, p.y, p.z);
        if (block instanceof IHeatingCoil coil) return coil(coil, meta);
        if (block == GregTechAPI.sBlockCasings1 && meta == 11) return new Part(Type.CASING);
        if (world.isAirBlock(p.x, p.y, p.z)) return new Part(Type.AIR);
        var tile = world.getTileEntity(p.x, p.y, p.z);
        if (!(tile instanceof IGregTechTileEntity gt))
            return new Part(block == GregTechAPI.sBlockMachines ? Type.UNSYNCED : Type.INVALID);
        var m = gt.getMetaTileEntity();
        if (tile.isInvalid() || m == null) return new Part(Type.UNSYNCED);
        if (m instanceof MTEHatchEnergy hatch) return Part.energy(hatch.maxEUInput(), hatch.maxWorkingAmperesIn());
        if (m instanceof MTEHatchMaintenance) return new Part(Type.MAINTENANCE);
        if (m instanceof MTEHatchMuffler) return new Part(Type.MUFFLER);
        if (m instanceof MTEHatchSteamBusInput || m instanceof MTEHatchSteamBusOutput) return new Part(Type.INVALID);
        // GT 允许 ME 仓和双输入仓参与成型，客户端不能按普通仓操作其虚拟槽。
        if (m instanceof IDualInputHatch) return new Part(Type.REMOTE_BASE);
        var port = GtMachineInspector.portAt(world, p);
        if (port != null) return Part.port(port);
        if (m instanceof IOutputHatch) return new Part(Type.REMOTE_OUTPUT);
        if (m instanceof MTEHatchInput || m instanceof MTEHatchInputBus || m instanceof IOutputBus)
            return new Part(Type.REMOTE_BASE);
        return new Part(Type.INVALID);
    }
}
