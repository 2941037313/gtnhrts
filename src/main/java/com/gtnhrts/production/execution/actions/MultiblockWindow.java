package com.gtnhrts.production.execution.actions;

import com.cleanroommc.modularui.factory.PosGuiData;
import com.cleanroommc.modularui.screen.ModularContainer;
import com.gtnhrts.interaction.window.HeadlessContainerHelper;
import com.gtnhrts.production.execution.actions.MultiblockTransfers.Port;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.GtMachineInspector;
import com.gtnhrts.world.WorldStation;
import gregtech.api.interfaces.tileentity.IGregTechTileEntity;
import gregtech.api.modularui2.CoverGuiData;
import net.minecraft.client.Minecraft;
import net.minecraft.inventory.Container;
import net.minecraft.inventory.Slot;
import net.minecraft.tileentity.TileEntity;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 开窗时固定物理方块和连接。队列内的每次点击和回执都重新核实，不沿用上次准星。 */
record MultiblockWindow(Object link, Container container, int number, TileEntity tile,
                        BlockPos3 pos, Port port, List<WorldStation> members, Map<BlockPos3, Part> parts) {
    private record Part(TileEntity tile, Object machine, Object facing) {
        static Part read(TileEntity tile) {
            if (!(tile instanceof IGregTechTileEntity gt) || tile.isInvalid() || gt.getMetaTileEntity() == null) return null;
            return new Part(tile, gt.getMetaTileEntity(), gt.getFrontFacing());
        }

        boolean unchanged(TileEntity current) {
            return current == tile && !tile.isInvalid() && current instanceof IGregTechTileEntity gt
                    && gt.getMetaTileEntity() == machine && gt.getFrontFacing() == facing;
        }
    }

    static MultiblockWindow capture(Minecraft mc, BlockPos3 pos, Port port, List<WorldStation> members) {
        Container open = HeadlessContainerHelper.getOpenServerContainer(mc);
        if (open == null || mc.getNetHandler() == null) return null;
        var tile = mc.theWorld.getTileEntity(pos.x, pos.y, pos.z);
        var part = Part.read(tile);
        if (part == null) return null;
        Map<BlockPos3, Part> parts = new LinkedHashMap<>();
        parts.put(pos, part);
        // 快照中有这个坐标还不够。开窗时按现有扫描规则重新核对控制器的真实端口。
        for (var member : members) {
            var p = member.pos;
            if (port == null ? !p.equals(pos) : !MultiblockTransfers.attached(member, pos, port)) continue;
            var owner = mc.theWorld.getTileEntity(p.x, p.y, p.z);
            var current = Part.read(owner);
            if (current == null) return null;
            // 结构损坏时扫描器可能不再返回候选工作站，仍须能在原控制器读取 GT 的故障。
            if (port == null && owner instanceof IGregTechTileEntity gt
                    && gt.getMetaTileID() == member.metaTileId
                    && current.machine() instanceof gregtech.api.metatileentity.implementations.MTEMultiBlockBase) {
                parts.put(p, current);
                continue;
            }
            var fresh = GtMachineInspector.inspectTileEntity(mc.theWorld, owner, p);
            if (fresh == null || fresh.metaTileId != member.metaTileId || !member.machineId.equals(fresh.machineId)
                    || (port != null && !MultiblockTransfers.attached(fresh, pos, port))) return null;
            parts.put(p, current);
        }
        var result = new MultiblockWindow(mc.getNetHandler(), open, open.windowId, tile, pos, port, members, parts);
        return result.valid(mc) ? result : null;
    }

    boolean valid(Minecraft mc) {
        if (!MultiblockTransfers.sameWindow(link, mc.getNetHandler(), container,
                HeadlessContainerHelper.getOpenServerContainer(mc), number, container.windowId,
                HeadlessContainerHelper.isPlayerOwnedWindow(mc)) || !matchesTile()) return false;
        if (!sameParts(mc)) return false;
        if (port == null) return members.stream().anyMatch(member -> member.pos.equals(pos));
        return MultiblockTransfers.verifiedOwners(members, pos, port, member -> switch (port) {
            case INPUT_BUS, OUTPUT_BUS -> GtMachineInspector.liveItemBus(mc.theWorld, member, pos, port == Port.INPUT_BUS);
            case INPUT_HATCH, OUTPUT_HATCH -> GtMachineInspector.liveFluidHatch(mc.theWorld, member, pos, port == Port.INPUT_HATCH);
        });
    }

    boolean sameParts(Minecraft mc) {
        if (link != mc.getNetHandler()) return false;
        for (var entry : parts.entrySet()) {
            var p = entry.getKey();
            if (!entry.getValue().unchanged(mc.theWorld.getTileEntity(p.x, p.y, p.z))) return false;
        }
        return true;
    }

    /** Only remember the identity of a controller after a verified remote maintenance reading.
     * The resulting observation cannot pass valid() for a local transfer window. */
    static MultiblockWindow maintenance(Minecraft mc, WorldStation station, Container remote) {
        var p = station.pos;
        var tile = mc.theWorld.getTileEntity(p.x, p.y, p.z);
        var part = Part.read(tile);
        if (part == null || !(tile instanceof IGregTechTileEntity gt) || gt.getMetaTileID() != station.metaTileId
                || mc.getNetHandler() == null || remote != mc.thePlayer.openContainer) return null;
        return new MultiblockWindow(mc.getNetHandler(), remote, remote.windowId, tile, p, null,
                List.of(station), Map.of(p, part));
    }

    private boolean matchesTile() {
        if (tile != null && com.gtnhrts.world.RemoteMteGuiProbe.actionTile(container) == tile) return true;
        if (container instanceof ModularContainer mui) {
            return mui.getGuiData() instanceof PosGuiData data && !(data instanceof CoverGuiData)
                    && tile == data.getTileEntity();
        }
        // 旧版库存窗口需能从真实机器槽反查到目标实体。
        for (Object entry : container.inventorySlots) {
            if (entry instanceof Slot slot && slot.inventory == tile) return true;
        }
        return false;
    }

    boolean ownerActive(Minecraft mc) {
        if (port == null) return false;
        for (WorldStation member : members) {
            if (!MultiblockTransfers.attached(member, pos, port)) continue;
            BlockPos3 p = member.pos;
            boolean lamp = Boolean.TRUE.equals(GtMachineInspector.observedActivity(
                    mc.theWorld.getTileEntity(p.x, p.y, p.z), member.metaTileId));
            com.gtnhrts.world.WorkshopObservations.get().watch(member);
            if (com.gtnhrts.production.execution.ActiveMachineRun.processing(member, lamp)) return true;
        }
        return false;
    }

    boolean ownedInput() {
        return port == Port.INPUT_HATCH && MultiblockTransfers.idleInputOwners(members, pos,
                com.gtnhrts.world.StorageAccessConfig.get().boundControllers(pos), member -> true);
    }

    boolean idleInput(Minecraft mc) {
        return port == Port.INPUT_HATCH && MultiblockTransfers.idleInputOwners(members, pos,
                com.gtnhrts.world.StorageAccessConfig.get().boundControllers(pos),
                member -> Boolean.FALSE.equals(GtMachineInspector.observedActivity(
                        mc.theWorld.getTileEntity(member.pos.x, member.pos.y, member.pos.z), member.metaTileId)));
    }
}
