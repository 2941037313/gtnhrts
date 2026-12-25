package com.gtnhrts.rts.archcore.wire.router;

import com.gtnhrts.rts.api.blueprint.Face;
import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.api.wire.LoadState;
import com.gtnhrts.rts.api.wire.WireResult;
import com.gtnhrts.rts.api.wire.WireRoute;
import com.gtnhrts.rts.api.wire.WiringSpec;
import com.gtnhrts.rts.archcore.wire.model.WireConnections;
import com.gtnhrts.rts.archcore.wire.model.WireFamilyRule;
import com.gtnhrts.rts.archcore.wire.model.WireFamilyRules;
import com.gtnhrts.rts.archcore.wire.model.WireGraph;
import com.gtnhrts.rts.archcore.wire.model.WireGraphBuilder;
import com.gtnhrts.rts.archcore.wire.model.WireGraphNode;
import com.gtnhrts.rts.archcore.wire.model.WireRequiredPiece;
import com.gtnhrts.rts.archcore.wire.model.WireTypeCatalog;
import com.gtnhrts.rts.archcore.wire.model.WireTypeSpec;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Converts a validated path/tree graph into the frozen WireRoute; all loads stay UNVERIFIED. */
public final class WireRouteAssembler {
    private WireRouteAssembler() {
    }

    public static WireResult assemble(WiringSpec spec, List<GridPos> path, WireTypeCatalog catalog,
            WireRouterView view) {
        WireTypeSpec type = catalog.find(spec.family(), spec.cableId()).orElse(null);
        if (type == null) {
            return new WireFailure(WireFailure.CODE_UNSUPPORTED, null, "unsupported-model").result();
        }
        WireGraphBuilder.Result built = WireGraphBuilder.build(spec, path, catalog,
                view == null ? null : view.observedFor(spec, catalog));
        if (!built.valid()) {
            if (built.issues().isEmpty()) {
                return new WireFailure(WireFailure.CODE_NO_ROUTE, null, "no-route").result();
            }
            return WireFailure.fromIssue(built.issues().get(0)).result();
        }
        WireGraph graph = built.graph().orElseThrow();
        if (view != null && !view.isFull()) {
            for (WireGraphNode node : graph.nodes()) {
                if (node.reused() && view.connectionsAt(node.pos()) > Integer.bitCount(node.mask())) {
                    return new WireFailure(WireFailure.CODE_NO_ROUTE, node.pos(), "limited-reuse").result();
                }
            }
        }
        Map<GridPos, WireRequiredPiece> pieces = new LinkedHashMap<>();
        for (WireRequiredPiece piece : graph.requiredPieces()) {
            pieces.put(piece.pos(), piece);
        }
        LinkedHashMap<GridPos, Integer> connections = new LinkedHashMap<>();
        LinkedHashMap<GridPos, String> requiredBlocks = new LinkedHashMap<>();
        LinkedHashMap<GridPos, LoadState> loads = new LinkedHashMap<>();
        List<WireGraphNode> nodes = new ArrayList<>(graph.nodes());
        nodes.sort(Comparator.comparingInt((WireGraphNode n) -> n.pos().x()).thenComparingInt(n -> n.pos().y())
                .thenComparingInt(n -> n.pos().z()));
        for (WireGraphNode node : nodes) {
            connections.put(node.pos(), WireConnections.count(node.mask()));
            WireRequiredPiece piece = pieces.get(node.pos());
            requiredBlocks.put(node.pos(), piece != null ? piece.blockId() : inferredBlock(node, type));
            loads.put(node.pos(), LoadState.UNVERIFIED);
        }
        Map<ItemKey, Integer> cost = new LinkedHashMap<>();
        List<ItemKey> keys = new ArrayList<>(graph.requiredPieces().stream().map(WireRequiredPiece::itemKey)
                .distinct().toList());
        keys.sort(Comparator.comparing(ItemKey::canonical));
        for (ItemKey key : keys) {
            int count = 0;
            for (WireRequiredPiece piece : graph.requiredPieces()) {
                if (piece.itemKey().equals(key)) {
                    count++;
                }
            }
            cost.put(key, count);
        }
        return new WireResult(Optional.of(new WireRoute(List.copyOf(path), connections, requiredBlocks, loads, cost)),
                null, null, null);
    }

    private static String inferredBlock(WireGraphNode node, WireTypeSpec type) {
        WireFamilyRule rule = WireFamilyRules.rule(type.family());
        if (node.endpoint() && type.endpointPiece().isPresent()) {
            return type.endpointPiece().get().blockId();
        }
        if (node.junction() && type.junctionPiece().isPresent()) {
            return type.junctionPiece().get().blockId();
        }
        if (rule.cornerRequiresMirror() && WireConnections.isCorner(node.mask()) && type.cornerPiece().isPresent()) {
            return type.cornerPiece().get().blockId();
        }
        return type.blockId();
    }
}
