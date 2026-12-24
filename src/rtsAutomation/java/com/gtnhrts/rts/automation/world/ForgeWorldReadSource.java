package com.gtnhrts.rts.automation.world;

import com.gtnhrts.rts.api.world.BlockFace;
import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.api.world.ViewScope;
import com.gtnhrts.rts.api.world.WorldPos;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import net.minecraft.block.Block;
import net.minecraft.client.Minecraft;
import net.minecraft.entity.Entity;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.inventory.Container;
import net.minecraft.inventory.IInventory;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.AxisAlignedBB;
import net.minecraft.util.MathHelper;
import net.minecraft.world.World;

/**
 * Forge 1.7.10 client adapter reading the current world on demand. It never caches World or
 * EntityPlayer, never forces chunk loading and never writes world/entity/player state. All MC
 * object access is confined to this class (and WorldBlockClassifier).
 */
public final class ForgeWorldReadSource implements WorldReadSource {

    public ForgeWorldReadSource() {
    }

    private static World currentWorld() {
        Minecraft minecraft = Minecraft.getMinecraft();
        return minecraft == null ? null : minecraft.theWorld;
    }

    private static int dimensionOf(World world) {
        return world != null && world.provider != null ? world.provider.dimensionId : 0;
    }

    private static String blockId(World world, int x, int y, int z) {
        try {
            Block block = world.getBlock(x, y, z);
            if (block != null) {
                Object name = Block.blockRegistry.getNameForObject(block);
                if (name != null && !name.toString().isEmpty()) {
                    return name.toString();
                }
                return "legacy:" + Block.getIdFromBlock(block);
            }
        } catch (Throwable ignored) {
            // Fall through to the unknown marker below.
        }
        return "unknown:block";
    }

    @Override
    public Optional<String> worldIdentity() {
        World world = currentWorld();
        if (world == null) {
            return Optional.empty();
        }
        String name;
        try {
            name = world.getWorldInfo() == null ? "" : world.getWorldInfo().getWorldName();
        } catch (Throwable failure) {
            name = "";
        }
        return Optional.of(name + "|" + dimensionOf(world) + "|" + System.identityHashCode(world));
    }

    @Override
    public int dimension() {
        return dimensionOf(currentWorld());
    }

    @Override
    public boolean chunkLoaded(int chunkX, int chunkZ) {
        World world = currentWorld();
        if (world == null || world.getChunkProvider() == null) {
            return false;
        }
        try {
            return world.getChunkProvider().chunkExists(chunkX, chunkZ);
        } catch (Throwable failure) {
            return false;
        }
    }

    @Override
    public Optional<RawPlayer> readPlayer() {
        Minecraft minecraft = Minecraft.getMinecraft();
        if (minecraft == null || minecraft.theWorld == null || minecraft.thePlayer == null) {
            return Optional.empty();
        }
        EntityPlayer player = minecraft.thePlayer;
        World world = minecraft.theWorld;
        int dimension = dimensionOf(world);
        int feetX = MathHelper.floor_double(player.posX);
        int feetY = MathHelper.floor_double(player.boundingBox != null
                ? player.boundingBox.minY : player.posY);
        int feetZ = MathHelper.floor_double(player.posZ);
        int eyeY = MathHelper.floor_double(player.posY + player.getEyeHeight());
        WorldPos feet = new WorldPos(dimension, new BlockPos(feetX, feetY, feetZ));
        WorldPos eye = new WorldPos(dimension, new BlockPos(feetX, eyeY, feetZ));
        BlockFace facing = horizontalFacing(player.rotationYaw);
        boolean onGround = player.onGround;
        boolean canFly;
        try {
            canFly = player.capabilities != null && player.capabilities.allowFlying;
        } catch (Throwable failure) {
            canFly = false;
        }
        long openWindowId = 0L;
        try {
            Container open = player.openContainer;
            if (open != null && open != player.inventoryContainer && open.windowId > 0) {
                openWindowId = open.windowId;
            }
        } catch (Throwable ignored) {
            openWindowId = 0L;
        }
        return Optional.of(new RawPlayer(eye, feet, facing, onGround, canFly, openWindowId));
    }

    private static BlockFace horizontalFacing(float yaw) {
        int quadrant = MathHelper.floor_double((double) (yaw * 4.0F / 360.0F) + 0.5D) & 3;
        switch (quadrant) {
            case 1:
                return BlockFace.WEST;
            case 2:
                return BlockFace.NORTH;
            case 3:
                return BlockFace.EAST;
            default:
                return BlockFace.SOUTH;
        }
    }

    @Override
    public RawBlock readBlock(int x, int y, int z) {
        World world = currentWorld();
        if (world == null) {
            throw new IllegalStateException("no current client world");
        }
        return WorldBlockClassifier.classify(world, x, y, z);
    }

    @Override
    public List<RawTile> readTiles(ViewScope scope) {
        World world = currentWorld();
        if (world == null || scope == null) {
            return List.of();
        }
        List<RawTile> result = new ArrayList<>();
        List<?> snapshot;
        try {
            snapshot = new ArrayList<>(world.loadedTileEntityList);
        } catch (Throwable failure) {
            return List.of();
        }
        for (Object value : snapshot) {
            if (!(value instanceof TileEntity)) {
                continue;
            }
            TileEntity tile = (TileEntity) value;
            try {
                int x = tile.xCoord;
                int y = tile.yCoord;
                int z = tile.zCoord;
                if (!insideScope(scope, x, y, z) || !chunkLoaded(x >> 4, z >> 4)) {
                    continue;
                }
                String typeId = tile.getClass().getName();
                boolean inventoryLike = tile instanceof IInventory;
                result.add(new RawTile(new BlockPos(x, y, z), blockId(world, x, y, z), typeId,
                        inventoryLike));
            } catch (Throwable ignored) {
                // A broken tile entity only removes that observation; other tiles remain visible.
            }
        }
        return result;
    }

    @Override
    public List<RawEntity> readEntities(ViewScope scope) {
        World world = currentWorld();
        if (world == null || scope == null) {
            return List.of();
        }
        int dimension = dimensionOf(world);
        List<RawEntity> result = new ArrayList<>();
        List<?> snapshot;
        try {
            snapshot = new ArrayList<>(world.loadedEntityList);
        } catch (Throwable failure) {
            return List.of();
        }
        for (Object value : snapshot) {
            if (!(value instanceof Entity)) {
                continue;
            }
            Entity entity = (Entity) value;
            try {
                AxisAlignedBB bounds = entity.boundingBox;
                if (bounds == null) {
                    continue;
                }
                int x = MathHelper.floor_double(entity.posX);
                int y = MathHelper.floor_double(entity.boundingBox.minY);
                int z = MathHelper.floor_double(entity.posZ);
                if (!insideScope(scope, x, y, z) || !chunkLoaded(x >> 4, z >> 4)) {
                    continue;
                }
                Box box = new Box(bounds.minX, bounds.minY, bounds.minZ,
                        bounds.maxX, bounds.maxY, bounds.maxZ);
                boolean player = entity instanceof EntityPlayer;
                String typeId = player ? "minecraft:player" : entity.getClass().getName();
                result.add(new RawEntity(new WorldPos(dimension, new BlockPos(x, y, z)), box,
                        typeId, player));
            } catch (Throwable ignored) {
                // One malformed/unreadable entity is skipped; it never aborts the whole query.
            }
        }
        return result;
    }

    @Override
    public List<Box> collisionBoxes(int x, int y, int z) {
        World world = currentWorld();
        return world == null ? List.of() : WorldBlockClassifier.collisionBoxes(world, x, y, z);
    }

    @Override
    public List<Box> selectionBoxes(int x, int y, int z) {
        World world = currentWorld();
        return world == null ? List.of() : WorldBlockClassifier.selectionBoxes(world, x, y, z);
    }

    private static boolean insideScope(ViewScope scope, int x, int y, int z) {
        BlockPos center = scope.center().pos();
        int radius = scope.radius();
        int minY = Math.max(0, center.y() - radius);
        int maxY = Math.min(255, center.y() + radius);
        return x >= center.x() - radius && x <= center.x() + radius
                && z >= center.z() - radius && z <= center.z() + radius
                && y >= minY && y <= maxY;
    }
}
