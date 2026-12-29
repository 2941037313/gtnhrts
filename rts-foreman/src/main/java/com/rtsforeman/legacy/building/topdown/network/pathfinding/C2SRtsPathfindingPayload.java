package com.rtsforeman.legacy.building.topdown.network.pathfinding;
import io.netty.buffer.ByteBuf;import com.rtsforeman.legacy.building.topdown.platform.math.BlockPos;import cpw.mods.fml.common.network.simpleimpl.IMessage;
public final class C2SRtsPathfindingPayload implements IMessage{
 private BlockPos target;public C2SRtsPathfindingPayload(){}public C2SRtsPathfindingPayload(BlockPos t){target=t;}public BlockPos target(){return target;}
 public void fromBytes(ByteBuf b){target=BlockPos.fromLong(b.readLong());}public void toBytes(ByteBuf b){if(target==null)throw new IllegalArgumentException("path target");b.writeLong(target.toLong());}public boolean isValid(){return target!=null;}
}
