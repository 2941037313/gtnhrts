package com.gtnhrts.rts.addons.research.thaum;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Immutable observation of the currently visible research paper. It contains only visible
 * nodes, links, target and the available aspect balance reported for this paper. No hidden
 * inventory or server-side research data is represented.
 */
public record ResearchPaper(String id, long revision, String rulesProfile, List<ResearchPos> cells,
        List<ResearchLink> links, List<ResearchNode> nodes, Map<String, Integer> aspects,
        ResearchTarget target) {
    public ResearchPaper {
        id = ResearchIds.paperId(id, "id");
        if (revision < 0L) throw new IllegalArgumentException("revision must be >= 0");
        rulesProfile = ResearchIds.text(rulesProfile, "rulesProfile", 96);
        Objects.requireNonNull(cells, "cells");
        Objects.requireNonNull(links, "links");
        Objects.requireNonNull(nodes, "nodes");
        Objects.requireNonNull(aspects, "aspects");
        Objects.requireNonNull(target, "target");
        TreeSet<ResearchPos> sortedCells = new TreeSet<>();
        for (ResearchPos cell : cells) sortedCells.add(Objects.requireNonNull(cell, "cell"));
        if (sortedCells.isEmpty()) throw new IllegalArgumentException("a paper needs at least one visible cell");
        TreeSet<ResearchLink> sortedLinks = new TreeSet<>();
        for (ResearchLink link : links) {
            Objects.requireNonNull(link, "link");
            if (!sortedCells.contains(link.a()) || !sortedCells.contains(link.b()))
                throw new IllegalArgumentException("link endpoint is not a visible cell");
            sortedLinks.add(link);
        }
        TreeMap<ResearchPos, ResearchNode> byPosition = new TreeMap<>();
        for (ResearchNode node : nodes) {
            Objects.requireNonNull(node, "node");
            if (!sortedCells.contains(node.pos())) throw new IllegalArgumentException("node is not on a visible cell");
            if (byPosition.put(node.pos(), node) != null) throw new IllegalArgumentException("duplicate node position");
        }
        Set<ResearchPos> required = new TreeSet<>();
        for (ResearchNode node : byPosition.values()) if (node.type() == ResearchNodeType.REQUIRED) required.add(node.pos());
        if (!required.equals(target.requiredPositions()))
            throw new IllegalArgumentException("REQUIRED nodes and target positions must be identical");
        TreeMap<String, Integer> sortedPool = new TreeMap<>();
        for (Map.Entry<String, Integer> entry : aspects.entrySet()) {
            ResearchIds.aspect(entry.getKey(), "aspect key");
            Integer count = Objects.requireNonNull(entry.getValue(), "aspect count");
            if (count <= 0) throw new IllegalArgumentException("aspect pool entries must be positive; omit zero balances");
            sortedPool.put(entry.getKey(), count);
        }
        cells = Collections.unmodifiableList(new ArrayList<>(sortedCells));
        links = Collections.unmodifiableList(new ArrayList<>(sortedLinks));
        nodes = Collections.unmodifiableList(new ArrayList<>(byPosition.values()));
        aspects = Collections.unmodifiableMap(new LinkedHashMap<>(sortedPool));
        target = new ResearchTarget(required);
    }

    public Map<ResearchPos, String> occupiedAspects() {
        Map<ResearchPos, String> board = new LinkedHashMap<>();
        for (ResearchNode node : nodes) if (node.occupied()) board.put(node.pos(), node.aspectId());
        return Collections.unmodifiableMap(board);
    }
}
