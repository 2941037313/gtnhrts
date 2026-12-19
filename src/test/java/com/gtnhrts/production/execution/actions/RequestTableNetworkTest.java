package com.gtnhrts.production.execution.actions;

import com.gtnhrts.production.execution.actions.RequestTableNetwork.Kind;
import com.gtnhrts.production.execution.actions.RequestTableNetwork.Node;
import com.gtnhrts.world.BlockPos3;
import net.minecraftforge.common.util.ForgeDirection;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;

import static net.minecraftforge.common.util.ForgeDirection.*;
import static org.junit.jupiter.api.Assertions.*;

class RequestTableNetworkTest {
    private final BlockPos3 source = new BlockPos3(0, 64, 0);
    private final BlockPos3 provider = source.offset(1, 0, 0);
    private final BlockPos3 near = source.offset(2, 0, 0);
    private final BlockPos3 far = source.offset(3, 0, 0);
    private final BlockPos3 second = provider.up();
    private final Map<BlockPos3, Node> graph = new HashMap<>();

    private static Node node(Kind kind, ForgeDirection... sides) {
        int mask = 0;
        for (ForgeDirection side : sides) mask |= side.flag;
        return new Node(kind, mask);
    }

    RequestTableNetworkTest() {
        graph.put(source, node(Kind.DRAWER));
        graph.put(provider, node(Kind.PROVIDER, WEST, EAST, UP));
        graph.put(second, node(Kind.DRAWER));
        graph.put(near, node(Kind.TABLE, WEST, EAST));
        graph.put(far, node(Kind.TABLE, WEST));
        graph.put(source.up(), node(Kind.TABLE, NORTH)); // 距离玩家最近，但不在供货管网
    }

    private BlockPos3 select(BlockPos3 required, Set<BlockPos3> blocked) {
        return RequestTableNetwork.nearest(source, required, 0.5, 65.5, 0.5, graph::get, p -> !blocked.contains(p));
    }

    @Test
    void selectsOnlyConnectedTablesAndRespectsOutstandingOrder() {
        assertEquals(near, select(null, Set.of()));
        assertEquals(far, select(null, Set.of(near)));
        assertEquals(far, select(far, Set.of()));
        assertNull(select(far, Set.of(far)));
        assertNull(select(source.up(), Set.of()));
    }

    @Test
    void everyPossibleDrawerMustAllowTheItem() {
        assertNull(select(null, Set.of(source)));
        assertNull(select(null, Set.of(second)));
        graph.put(second, node(Kind.POWER));
        assertEquals(near, select(null, Set.of(second)));
    }

    @Test
    void incompleteRemoteOrOneWayNetworksDoNotSubmit() {
        assertNull(RequestTableNetwork.pipeKind("logisticspipes.pipes.PipeItemsInvSysConnector"));
        graph.remove(far);
        assertNull(select(null, Set.of()));
        graph.put(far, node(Kind.PIPE, EAST));
        assertNull(select(null, Set.of()));
        graph.put(provider, node(Kind.PIPE, WEST, EAST));
        assertNull(select(null, Set.of()));
    }
}
