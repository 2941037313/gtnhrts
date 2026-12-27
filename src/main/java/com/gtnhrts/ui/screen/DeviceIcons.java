package com.gtnhrts.ui.screen;

import com.gtnhrts.compat.FunctionalDrawer;
import com.gtnhrts.compat.StorageDrawerBridge;
import com.gtnhrts.compat.UnifiedStorageBridge;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.ui.screen.DeviceCatalog.Category;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StationType;
import com.gtnhrts.world.WorldStation;
import gregtech.api.interfaces.tileentity.IGregTechTileEntity;
import net.minecraft.block.Block;
import net.minecraft.client.Minecraft;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.World;
import net.minecraftforge.common.util.ForgeDirection;

import java.util.Locale;

/** Use the same model for the overview, workspace grid, details and production lines. */
final class DeviceIcons {
    private static final String GT_MACHINES = "gregtech:gt.blockmachines";

    static Category category(WorldStation station, World world, BlockPos3 partner, BlockPos3 network) {
        if (station.type != StationType.STORAGE) return Category.machine(station);
        BlockPos3 pos = station.pos;
        if (network != null || WorldStation.AE2_WIRELESS_POS.equals(pos)
                || station.extraMachineIds.contains("ae2:crafting_terminal")) return Category.ME;
        if (partner != null) return Category.CHEST;
        TileEntity tile = world == null || !world.blockExists(pos.x, pos.y, pos.z)
                ? null : world.getTileEntity(pos.x, pos.y, pos.z);
        if (UnifiedStorageBridge.isAe2TerminalOrChest(tile)) return Category.ME;
        if (FunctionalDrawer.isFluidDrawer(tile)) return Category.TANK;
        if (StorageDrawerBridge.isStorageDrawer(tile)) return Category.DRAWER;
        if (UnifiedStorageBridge.isStandaloneFluidTank(tile) || UnifiedStorageBridge.isGtDigitalTank(tile)
                || station.extraMachineIds.contains("gtnhrts:water_source")) return Category.TANK;
        if (UnifiedStorageBridge.isGtDigitalChest(tile)) return Category.CHEST;
        if (UnifiedStorageBridge.isJabbaBarrel(tile)) return Category.BARREL;
        String type = (tile == null ? station.displayName : tile.getClass().getSimpleName()).toLowerCase(Locale.ROOT);
        if (type.contains("fluiddrawer") || type.contains("fluid drawer") || type.contains("流体抽屉")) return Category.TANK;
        if (type.contains("drawer") || type.contains("抽屉")) return Category.DRAWER;
        if (type.contains("barrel") || type.contains("木桶")) return Category.BARREL;
        if (type.contains("tank") || type.contains("储罐") || type.contains("量子缸") || type.contains("超级缸"))
            return Category.TANK;
        if (type.contains("ae2") || type.startsWith("me ")) return Category.ME;
        if (type.contains("chest") || type.contains("crate") || type.contains("箱")) return Category.CHEST;
        return Category.STORAGE;
    }

    /** 排序依据是方块型号。玩家给箱子起的名字、木桶中物品和罐内余量都不改变排列。 */
    static String model(WorldStation station, World world) {
        if (station.type != StationType.STORAGE) return station.machineId;
        var pos = station.pos;
        if (world != null && !WorldStation.isZeroWalkVirtualStorage(pos) && world.blockExists(pos.x, pos.y, pos.z)) {
            int model = gtModel(world.getTileEntity(pos.x, pos.y, pos.z));
            if (model > 0) return GT_MACHINES + "/" + model;
            var block = world.getBlock(pos.x, pos.y, pos.z);
            if (block != null && block != net.minecraft.init.Blocks.air) {
                String id = Block.blockRegistry.getNameForObject(block);
                if (id != null) return id;
            }
        }
        String label = station.displayName;
        int contents = label.indexOf(" [");
        return contents < 0 ? label : label.substring(0, contents);
    }

    static ItemStack icon(WorldStation station) {
        if (station == null || station.naturalWater) return null;
        Minecraft mc = Minecraft.getMinecraft();
        var pos = station.pos;
        if (WorldStation.AE2_WIRELESS_POS.equals(pos))
            return mc == null || mc.thePlayer == null ? null : UnifiedStorageBridge.findLinkedWirelessTerminalStack(mc.thePlayer);
        if (WorldStation.isVirtualBackpackPos(pos)) return null;
        var world = mc == null ? null : mc.theWorld;
        boolean crafting = station.extraMachineIds.contains("ae2:crafting_terminal");
        if (world == null || !world.blockExists(pos.x, pos.y, pos.z)) {
            if (crafting) return terminalIcon(null, null, true);
            return ItemKeyAdapter.toStack(gtKey(-1, station.metaTileId));
        }
        var block = world.getBlock(pos.x, pos.y, pos.z);
        var tile = world.getTileEntity(pos.x, pos.y, pos.z);
        if (crafting || station.type == StationType.STORAGE) {
            var side = UnifiedStorageBridge.findTerminalPartDirection(tile);
            // The cable bus has no standalone icon. Draw the actual terminal on the selected face.
            if (side != null || crafting) return terminalIcon(tile, side, crafting);
        }
        int model = gtModel(tile);
        // Some client chunk providers report an unloaded position as air. Use the same scanned
        // model as the unavailable-chunk branch, without changing the station's actual status.
        if (model > 0 || GT_MACHINES.equals(Block.blockRegistry.getNameForObject(block))
                || block == net.minecraft.init.Blocks.air && station.metaTileId > 0) {
            // GT block metadata describes the casing. A digital tank is a STORAGE with no recipe-machine ID.
            return ItemKeyAdapter.toStack(gtKey(model, station.metaTileId));
        }
        var item = Item.getItemFromBlock(block);
        return item == null ? null : new ItemStack(item, 1, world.getBlockMetadata(pos.x, pos.y, pos.z));
    }

    static ItemStack terminalIcon(TileEntity tile, ForgeDirection side, boolean crafting) {
        try {
            return AeTerminalIcon.stack(tile, side, crafting);
        } catch (RuntimeException | LinkageError ignored) {
            return null; // The ME network glyph is also used if an optional part cannot be resolved.
        }
    }

    /** Keep optional AE2 types out of the generic device renderer's class loading path. */
    static final class AeTerminalIcon {
        static ItemStack stack(TileEntity tile, ForgeDirection side, boolean crafting) {
            if (side != null && tile instanceof appeng.api.parts.IPartHost host) {
                var part = host.getPart(side);
                if (part != null) {
                    var stack = part.getItemStack(appeng.api.parts.PartItemStack.Pick);
                    if (stack != null && stack.getItem() != null) return stack.copy();
                }
            }
            var parts = appeng.api.AEApi.instance().definitions().parts();
            return (crafting ? parts.craftingTerminal() : parts.terminal()).maybeStack(1).orNull();
        }
    }

    private static int gtModel(TileEntity tile) {
        try {
            if (tile instanceof IGregTechTileEntity gt && !tile.isInvalid()) return gt.getMetaTileID();
        } catch (LinkageError | RuntimeException ignored) {}
        return -1;
    }

    static ItemKey gtKey(int liveId, int scannedId) {
        int id = liveId > 0 ? liveId : scannedId;
        return id > 0 ? ItemKey.of(GT_MACHINES, id) : null;
    }

    private DeviceIcons() {}
}
