package com.gtnhrts.world;

import com.gtnhrts.GtnhRtsMod;
import net.minecraft.client.Minecraft;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.MovingObjectPosition;

import java.lang.reflect.Field;

/** 仅旁听已经到达的 Waila 方块数据。getNBTData() 会回退到客户端占位 NBT，不能用于确认现场。 */
final class WailaObservation {
    private final Object accessor;
    private final Field remote, world, player, target, tile, timer;
    private Object seen;
    private record Focus(BlockPos3 pos, TileEntity tile, long requested) {}
    private Focus lastFocus, previousFocus;
    private boolean warned;

    static WailaObservation connect() {
        try {
            var type = Class.forName("mcp.mobius.waila.api.impl.DataAccessorCommon");
            return new WailaObservation(type.getField("instance").get(null));
        } catch (ReflectiveOperationException | LinkageError | RuntimeException ex) {
            GtnhRtsMod.LOG.debug("Waila data unavailable", ex);
            return null;
        }
    }

    WailaObservation(Object accessor) throws ReflectiveOperationException {
        this.accessor = accessor;
        var type = accessor.getClass();
        remote = type.getField("remoteNbt");
        world = type.getField("world");
        player = type.getField("player");
        tile = type.getField("tileEntity");
        target = type.getField("mop");
        timer = type.getField("timeLastUpdate");
        seen = remote.get(accessor);
    }

    record Packet(BlockPos3 pos, TileEntity tile, NBTTagCompound data) {}

    Packet poll(Minecraft mc, long now, boolean reset) {
        try {
            Object packet = remote.get(accessor);
            boolean fresh = packet != seen;
            seen = packet;
            if (reset || mc == null || mc.theWorld == null || mc.thePlayer == null
                    || world.get(accessor) != mc.theWorld || player.get(accessor) != mc.thePlayer) {
                lastFocus = previousFocus = null;
                return null;
            }
            // 转头时原方块的回包可能刚到。用原目标自己的时间和方块实例，不能借新目标的时间续期。
            if (target.get(accessor) instanceof MovingObjectPosition hit
                    && hit.typeOfHit == MovingObjectPosition.MovingObjectType.BLOCK
                    && tile.get(accessor) instanceof TileEntity current && !current.isInvalid()) {
                long requested = timer.getLong(accessor);
                if (lastFocus == null || lastFocus.tile != current || lastFocus.requested != requested) {
                    if (lastFocus != null && lastFocus.tile != current) previousFocus = lastFocus;
                    lastFocus = new Focus(new BlockPos3(hit.blockX, hit.blockY, hit.blockZ), current, requested);
                }
            }
            if (previousFocus != null && now - previousFocus.requested > MachineReading.VALID_MS) previousFocus = null;
            if (lastFocus != null && now - lastFocus.requested > MachineReading.VALID_MS) lastFocus = null;
            if (!fresh || !(packet instanceof NBTTagCompound tag)) return null;
            Focus focus = lastFocus != null && matches(tag, lastFocus.pos) ? lastFocus : previousFocus;
            if (focus == null || !matches(tag, focus.pos) || now < focus.requested
                    || now - focus.requested > MachineReading.VALID_MS) return null;
            var pos = focus.pos;
            var te = focus.tile;
            if (te.isInvalid() || te.xCoord != pos.x || te.yCoord != pos.y || te.zCoord != pos.z
                    || te.getWorldObj() != mc.theWorld || !mc.theWorld.blockExists(pos.x, pos.y, pos.z)
                    || mc.theWorld.getTileEntity(pos.x, pos.y, pos.z) != te) return null;
            return new Packet(pos, te, tag);
        } catch (IllegalAccessException | RuntimeException | LinkageError ex) {
            if (!warned) {
                warned = true;
                GtnhRtsMod.LOG.debug("Waila data unavailable", ex);
            }
            return null;
        }
    }

    static boolean matches(NBTTagCompound tag, BlockPos3 pos) {
        return tag.hasKey("WailaX", 3) && tag.hasKey("WailaY", 3) && tag.hasKey("WailaZ", 3)
                && pos.x == tag.getInteger("WailaX") && pos.y == tag.getInteger("WailaY")
                && pos.z == tag.getInteger("WailaZ") && !tag.hasKey("WailaEntityID");
    }
}
