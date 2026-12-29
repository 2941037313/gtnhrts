package com.rtsforeman.legacy.building.topdown.network.pathfinding;
import com.rtsforeman.legacy.building.topdown.network.RtsPayloadRegistrar;import cpw.mods.fml.relauncher.Side;
public final class RtsPathfindingPackets{private RtsPathfindingPackets(){}public static void register(){RtsPayloadRegistrar.registerMessage(163,RtsPathfindingNetworkHandlers.Handler.class,C2SRtsPathfindingPayload.class,Side.SERVER);}}
