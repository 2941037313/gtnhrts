package com.gtnhrts.rts.automation.storage.vanilla;

import net.minecraft.block.Block;
import net.minecraft.block.BlockWorkbench;
import net.minecraft.client.Minecraft;
import net.minecraft.init.Blocks;
import net.minecraft.inventory.IInventory;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.tileentity.TileEntityChest;
import net.minecraft.tileentity.TileEntityFurnace;
import net.minecraft.tileentity.TileEntityHopper;
import net.minecraft.world.World;
import java.util.Objects;

/** Read-only loaded-data lookup seam; tests inject fake tables, production only reads client world. */
public interface VanillaContainerLookup {
    enum Status {
        FOUND,
        DOUBLE,
        /**
         * A verified block-only target with no TileEntity and no container storage (the vanilla
         * crafting table). It can be opened as a window target but is never a storage snapshot source.
         */
        BLOCK_ONLY,
        UNKNOWN
    }

    record LookupResult(Status status, IInventory first, IInventory second, VanillaKind kind, String code) {
        public LookupResult {
            Objects.requireNonNull(status, "status");
            if (status == Status.UNKNOWN) {
                if (code == null || code.isBlank()) throw new IllegalArgumentException("unknown code required");
                first = null;
                second = null;
                kind = null;
            } else if (status == Status.FOUND) {
                if (first == null || kind == null) throw new IllegalArgumentException("found inventory/kind");
                second = null;
                code = "";
            } else if (status == Status.BLOCK_ONLY) {
                if (kind == null || first != null || second != null || code == null || !code.isEmpty()) {
                    throw new IllegalArgumentException("block-only kind without inventories");
                }
            } else {
                if (first == null || second == null || kind == null) throw new IllegalArgumentException("double inventory/kind");
                code = "";
            }
        }

        public static LookupResult found(IInventory inventory, VanillaKind kind) {
            return new LookupResult(Status.FOUND, inventory, null, kind, "");
        }

        public static LookupResult doubled(IInventory first, IInventory second, VanillaKind kind) {
            return new LookupResult(Status.DOUBLE, first, second, kind, "");
        }

        public static LookupResult blockOnly(VanillaKind kind) {
            return new LookupResult(Status.BLOCK_ONLY, null, null, kind, "");
        }

        public static LookupResult unknown(String code) {
            return new LookupResult(Status.UNKNOWN, null, null, null, code);
        }
    }

    LookupResult resolve(VanillaStorageIds.BlockKey key, long tick);

    /** No world/block/force-load mutation; any unloaded/missing/mismatched case fails closed. */
    static VanillaContainerLookup client() {
        return new ClientLookup();
    }

    final class ClientLookup implements VanillaContainerLookup {
        @Override
        public LookupResult resolve(VanillaStorageIds.BlockKey key, long tick) {
            if (key == null || tick < 0L) return LookupResult.unknown("RTS-RES-001");
            try {
                Minecraft minecraft = Minecraft.getMinecraft();
                World world = minecraft == null ? null : minecraft.theWorld;
                if (world == null || world.provider == null || world.provider.dimensionId != key.dimension()
                        || !world.blockExists(key.x(), key.y(), key.z())) {
                    return LookupResult.unknown("RTS-RES-001");
                }
                int x = key.x();
                int y = key.y();
                int z = key.z();
                Block block = world.getBlock(x, y, z);
                TileEntity tile = world.getTileEntity(x, y, z);
                if (block == null) return LookupResult.unknown("RTS-RES-001");
                VanillaKind kind = key.kind();
                if (kind == VanillaKind.CRAFTING_TABLE) {
                    // Block-only, fail-closed: only the exact vanilla BlockWorkbench block at metadata 0
                    // with no TileEntity is accepted; modded workbenches/subclasses/other blocks are not.
                    if (block != Blocks.crafting_table || block.getClass() != BlockWorkbench.class
                            || tile != null || world.getBlockMetadata(x, y, z) != 0) {
                        return LookupResult.unknown("RTS-RES-005");
                    }
                    return LookupResult.blockOnly(kind);
                }
                if (tile == null) return LookupResult.unknown("RTS-RES-001");
                if (kind == VanillaKind.CHEST || kind == VanillaKind.TRAPPED_CHEST) {
                    if (!(tile instanceof TileEntityChest chest)) return LookupResult.unknown("RTS-RES-005");
                    boolean trapped = block == Blocks.trapped_chest;
                    if ((kind == VanillaKind.TRAPPED_CHEST) != trapped) return LookupResult.unknown("RTS-RES-005");
                    if (chest.adjacentChestXNeg != null || chest.adjacentChestXPos != null
                            || chest.adjacentChestZNeg != null || chest.adjacentChestZPos != null
                            || chest.getSizeInventory() != kind.storageSlots()) {
                        return LookupResult.unknown("RTS-RES-005");
                    }
                    return LookupResult.found(chest, kind);
                }
                if (kind == VanillaKind.DOUBLE_CHEST) {
                    if (!(tile instanceof TileEntityChest first)) return LookupResult.unknown("RTS-RES-005");
                    boolean trapped = block == Blocks.trapped_chest;
                    if (block != Blocks.chest && block != Blocks.trapped_chest) {
                        return LookupResult.unknown("RTS-RES-005");
                    }
                    int[][] offsets = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
                    for (int[] offset : offsets) {
                        int nx = x + offset[0];
                        int nz = z + offset[1];
                        if (!world.blockExists(nx, y, nz)) continue;
                        Block neighbourBlock = world.getBlock(nx, y, nz);
                        if (neighbourBlock != block) continue;
                        TileEntity neighbour = world.getTileEntity(nx, y, nz);
                        if (!(neighbour instanceof TileEntityChest second)) continue;
                        if (neighbourBlock == Blocks.trapped_chest != trapped) continue;
                        if (second.getSizeInventory() != 27) continue;
                        return LookupResult.doubled(first, second, kind);
                    }
                    return LookupResult.unknown("RTS-RES-001");
                }
                if (kind == VanillaKind.HOPPER) {
                    if (block != Blocks.hopper || !(tile instanceof TileEntityHopper hopper)
                            || hopper.getSizeInventory() != kind.storageSlots()) {
                        return LookupResult.unknown("RTS-RES-005");
                    }
                    return LookupResult.found(hopper, kind);
                }
                if (kind == VanillaKind.FURNACE) {
                    if ((block != Blocks.furnace && block != Blocks.lit_furnace)
                            || !(tile instanceof TileEntityFurnace furnace)
                            || furnace.getSizeInventory() != kind.storageSlots()) {
                        return LookupResult.unknown("RTS-RES-005");
                    }
                    return LookupResult.found(furnace, kind);
                }
                return LookupResult.unknown("RTS-RES-003");
            } catch (RuntimeException unavailable) {
                return LookupResult.unknown("RTS-RES-001");
            }
        }
    }
}
