package com.gtnhrts.rts.automation.world;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import net.minecraft.block.Block;
import net.minecraft.block.BlockDoor;
import net.minecraft.block.BlockFence;
import net.minecraft.block.BlockFenceGate;
import net.minecraft.block.BlockSlab;
import net.minecraft.block.BlockStairs;
import net.minecraft.init.Blocks;
import net.minecraft.util.AxisAlignedBB;
import net.minecraft.world.World;

/**
 * MC-only read-only classifier for raw block facts and real collision/selection boxes. All
 * capability flags are conservative hints; sight and exact walkability must be rechecked through
 * WorldCollisionQuery/TargetShapeSource by consumers.
 */
public final class WorldBlockClassifier {

    private static final double EPSILON = 1.0E-7D;

    private WorldBlockClassifier() {
    }

    public static RawBlock classify(World world, int x, int y, int z) {
        Block block = world.getBlock(x, y, z);
        int meta = world.getBlockMetadata(x, y, z);
        String blockId = blockId(block);
        String stateKey = BlockStateKeys.stateKey(meta);
        boolean air;
        boolean liquid;
        boolean opaque = false;
        boolean replaceable = false;
        float hardness = -1.0F;
        try {
            air = block == Blocks.air || block.isAir(world, x, y, z);
        } catch (Throwable failure) {
            air = block == Blocks.air;
        }
        try {
            liquid = !air && block.getMaterial() != null && block.getMaterial().isLiquid();
        } catch (Throwable failure) {
            liquid = false;
        }
        try {
            opaque = !air && block.isOpaqueCube();
        } catch (Throwable ignored) {
            opaque = false;
        }
        try {
            replaceable = air || block.isReplaceable(world, x, y, z);
        } catch (Throwable ignored) {
            replaceable = air;
        }
        try {
            hardness = block.getBlockHardness(world, x, y, z);
        } catch (Throwable ignored) {
            hardness = -1.0F;
        }
        List<Box> collisions = collisionBoxes(world, x, y, z, block);
        boolean passable = collisions.isEmpty();
        boolean standable = false;
        boolean fullCube = false;
        for (Box box : collisions) {
            double top = box.maxY() - y;
            if (top > 0.0D && top <= 1.0D + EPSILON) {
                standable = true;
            }
            if (box.minX() <= x + EPSILON && box.maxX() >= x + 1.0D - EPSILON
                    && box.minY() <= y + EPSILON && box.maxY() >= y + 1.0D - EPSILON
                    && box.minZ() <= z + EPSILON && box.maxZ() >= z + 1.0D - EPSILON) {
                fullCube = true;
            }
        }
        boolean blocksSight = opaque;
        if (!blocksSight && fullCube) {
            try {
                blocksSight = block.getLightOpacity() > 0;
            } catch (Throwable ignored) {
                blocksSight = true;
            }
        }
        boolean canBreak = !air && !liquid && hardness >= 0.0F;
        boolean canPlace = replaceable;
        Set<String> tags = new LinkedHashSet<>();
        if (air) {
            tags.add(BlockStateKeys.TAG_AIR);
        }
        if (liquid) {
            tags.add(BlockStateKeys.TAG_LIQUID);
        }
        if (canPlace) {
            tags.add(BlockStateKeys.TAG_REPLACEABLE);
        }
        if (block instanceof BlockDoor) {
            tags.add(BlockStateKeys.TAG_DOOR);
        }
        if (block instanceof BlockSlab) {
            tags.add(BlockStateKeys.TAG_SLAB);
        }
        if (block instanceof BlockStairs) {
            tags.add(BlockStateKeys.TAG_STAIRS);
        }
        if (block instanceof BlockFence || block instanceof BlockFenceGate) {
            tags.add(BlockStateKeys.TAG_FENCE);
        }
        return new RawBlock(blockId, stateKey, passable, standable, blocksSight, canBreak,
                canPlace, air, tags);
    }

    public static List<Box> collisionBoxes(World world, int x, int y, int z) {
        return collisionBoxes(world, x, y, z, world.getBlock(x, y, z));
    }

    public static List<Box> selectionBoxes(World world, int x, int y, int z) {
        Block block = world.getBlock(x, y, z);
        if (block == null) {
            return List.of();
        }
        try {
            AxisAlignedBB selected = block.getSelectedBoundingBoxFromPool(world, x, y, z);
            if (selected == null) {
                return List.of();
            }
            Box box = convert(selected);
            return box == null ? List.of() : List.of(box);
        } catch (Throwable failure) {
            return List.of();
        }
    }

    private static List<Box> collisionBoxes(World world, int x, int y, int z, Block block) {
        if (block == null) {
            return List.of();
        }
        List<Box> result = new ArrayList<>();
        try {
            List<?> raw = new ArrayList<>();
            AxisAlignedBB mask = AxisAlignedBB.getBoundingBox(x - 0.0001D, y - 0.0001D, z - 0.0001D,
                    x + 1.0001D, y + 1.0001D, z + 1.0001D);
            @SuppressWarnings("unchecked")
            List<AxisAlignedBB> boxes = (List<AxisAlignedBB>) raw;
            block.addCollisionBoxesToList(world, x, y, z, mask, boxes, null);
            for (AxisAlignedBB value : boxes) {
                Box converted = convert(value);
                if (converted != null) {
                    result.add(converted);
                }
            }
        } catch (Throwable failure) {
            result.clear();
        }
        if (result.isEmpty()) {
            try {
                AxisAlignedBB single = block.getCollisionBoundingBoxFromPool(world, x, y, z);
                Box converted = convert(single);
                if (converted != null) {
                    result.add(converted);
                }
            } catch (Throwable ignored) {
                // Unknown/unsupported shape is treated as no confirmed collision by this hint; queries expose empty boxes.
            }
        }
        return List.copyOf(result);
    }

    private static Box convert(AxisAlignedBB value) {
        if (value == null) {
            return null;
        }
        try {
            return new Box(value.minX, value.minY, value.minZ, value.maxX, value.maxY, value.maxZ);
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    private static String blockId(Block block) {
        if (block == null) {
            return "minecraft:air";
        }
        try {
            Object name = Block.blockRegistry.getNameForObject(block);
            if (name != null) {
                String text = name.toString();
                if (!text.isEmpty()) {
                    return text;
                }
            }
        } catch (Throwable ignored) {
            // Fall through to legacy numeric id.
        }
        return "legacy:" + Block.getIdFromBlock(block);
    }
}
