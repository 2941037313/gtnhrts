package com.gtnhrts.rts.archcore.wire.model;

import com.gtnhrts.rts.api.blueprint.GridPos;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Immutable expected wire graph; no load state, material ledger or route cursor is stored here. */
public record WireGraph(List<WireGraphNode> nodes, List<WireGraphEdge> edges, List<WireNetwork> networks,
        List<WireRequiredPiece> requiredPieces) {

    private static final Comparator<GridPos> POS = Comparator.comparingInt(GridPos::x)
            .thenComparingInt(GridPos::y).thenComparingInt(GridPos::z);

    public WireGraph {
        Objects.requireNonNull(nodes, "nodes");
        Objects.requireNonNull(edges, "edges");
        Objects.requireNonNull(networks, "networks");
        Objects.requireNonNull(requiredPieces, "requiredPieces");
        List<WireGraphNode> nodeList = new ArrayList<>(nodes);
        Set<GridPos> nodePositions = new HashSet<>();
        for (WireGraphNode node : nodeList) {
            Objects.requireNonNull(node, "node");
            if (!nodePositions.add(node.pos())) {
                throw new IllegalArgumentException("duplicate graph node position");
            }
        }
        nodeList.sort(Comparator.comparing(WireGraphNode::pos, POS));
        List<WireGraphEdge> edgeList = new ArrayList<>(edges);
        edgeList.sort(Comparator.comparing(WireGraphEdge::from, POS).thenComparing(WireGraphEdge::to, POS)
                .thenComparing(edge -> edge.networkId()).thenComparingInt(edge -> edge.face().ordinal()));
        List<WireNetwork> networkList = new ArrayList<>(networks);
        Set<String> networkIds = new HashSet<>();
        for (WireNetwork network : networkList) {
            Objects.requireNonNull(network, "network");
            if (!networkIds.add(network.networkId())) {
                throw new IllegalArgumentException("duplicate network id");
            }
        }
        networkList.sort(Comparator.comparing(WireNetwork::networkId));
        List<WireRequiredPiece> pieceList = new ArrayList<>(requiredPieces);
        Set<GridPos> piecePositions = new HashSet<>();
        for (WireRequiredPiece piece : pieceList) {
            Objects.requireNonNull(piece, "requiredPiece");
            if (!piecePositions.add(piece.pos())) {
                throw new IllegalArgumentException("at most one required piece per cell");
            }
        }
        pieceList.sort(Comparator.comparing(WireRequiredPiece::pos, POS));
        nodes = List.copyOf(nodeList);
        edges = List.copyOf(edgeList);
        networks = List.copyOf(networkList);
        requiredPieces = List.copyOf(pieceList);
    }

    /** Immutable map of non-zero connection counts in node coordinate order. */
    public Map<GridPos, Integer> connectionCounts() {
        LinkedHashMap<GridPos, Integer> counts = new LinkedHashMap<>();
        for (WireGraphNode node : nodes) {
            if (node.mask() != 0) {
                counts.put(node.pos(), WireConnections.count(node.mask()));
            }
        }
        return Collections.unmodifiableMap(counts);
    }

    public int connectionCount(GridPos pos) {
        for (WireGraphNode node : nodes) {
            if (node.pos().equals(pos)) {
                return WireConnections.count(node.mask());
            }
        }
        return 0;
    }

    /** Number of non-endpoint/non-junction cells whose mask is a two-face bend. */
    public int bends() {
        int bends = 0;
        for (WireGraphNode node : nodes) {
            if (!node.endpoint() && !node.junction() && WireConnections.isCorner(node.mask())) {
                bends++;
            }
        }
        return bends;
    }

    /** Number of graph cells (path + inherited junctions/reused cells in the expected graph). */
    public int length() {
        return nodes.size();
    }

    public List<WireGraphNode> endpoints() {
        List<WireGraphNode> endpoints = new ArrayList<>();
        for (WireGraphNode node : nodes) {
            if (node.endpoint()) {
                endpoints.add(node);
            }
        }
        return List.copyOf(endpoints);
    }

    /** True when at least two endpoints exist and all share one common network identifier. */
    public boolean isConnected() {
        List<WireGraphNode> endpoints = endpoints();
        if (endpoints.size() < 2) {
            return false;
        }
        Set<String> common = new LinkedHashSet<>(endpoints.get(0).networkIds());
        for (int index = 1; index < endpoints.size(); index++) {
            common.retainAll(endpoints.get(index).networkIds());
        }
        return !common.isEmpty();
    }
}
