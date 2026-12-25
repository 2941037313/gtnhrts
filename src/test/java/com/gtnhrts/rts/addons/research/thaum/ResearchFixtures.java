package com.gtnhrts.rts.addons.research.thaum;

import com.gtnhrts.rts.api.interact.WindowIdentity;
import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.api.world.WorldPos;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

final class ResearchFixtures {
    static final String IGNIS = "ignis", AQUA = "aqua", LUX = "lux";
    static final ResearchBudget STANDARD = ResearchBudget.standard();

    private ResearchFixtures() { }

    static AspectCompatibility compatible(String first, String second) { return new AspectCompatibility(first, second); }

    static AspectRecipe recipe(String result, String first, String second) { return new AspectRecipe(result, first, second); }

    static ResearchRules rules(boolean complete, Collection<String> known, Collection<AspectCompatibility> compat,
            Collection<AspectRecipe> recipes) {
        return new ResearchRules(ResearchRules.SUPPORTED_PROFILE, complete, new LinkedHashSet<>(known),
                new LinkedHashSet<>(compat), new ArrayList<>(recipes));
    }

    static ResearchRules rules(String profile, boolean complete, Collection<String> known,
            Collection<AspectCompatibility> compat, Collection<AspectRecipe> recipes) {
        return new ResearchRules(profile, complete, new LinkedHashSet<>(known), new LinkedHashSet<>(compat), new ArrayList<>(recipes));
    }

    static ResearchRules ignisChain(boolean complete) {
        return rules(complete, List.of(IGNIS), List.of(compatible(IGNIS, IGNIS)), List.of());
    }

    static ResearchRules bridgeRules(boolean complete) {
        return rules(complete, List.of(IGNIS, AQUA, LUX),
                List.of(compatible(IGNIS, LUX), compatible(LUX, AQUA)), List.of(recipe(LUX, IGNIS, AQUA)));
    }

    static ResearchPos pos(int index) { return new ResearchPos(index, 0); }

    static ResearchPaper chain(String id, int length, Map<Integer, String> aspectsAt, Set<Integer> required,
            Map<String, Integer> pool, String rulesProfile) {
        List<ResearchPos> cells = new ArrayList<>();
        List<ResearchLink> links = new ArrayList<>();
        for (int i = 0; i < length; i++) {
            cells.add(pos(i));
            if (i + 1 < length) links.add(new ResearchLink(pos(i), pos(i + 1)));
        }
        List<ResearchNode> nodes = new ArrayList<>();
        TreeMap<Integer, String> ordered = new TreeMap<>(aspectsAt);
        for (Map.Entry<Integer, String> entry : ordered.entrySet()) {
            int index = entry.getKey();
            if (index < 0 || index >= length) throw new IllegalArgumentException("fixture index");
            ResearchNodeType type = required.contains(index) ? ResearchNodeType.REQUIRED : ResearchNodeType.PLACED;
            nodes.add(new ResearchNode(pos(index), type, entry.getValue(), false));
        }
        Set<ResearchPos> targets = new LinkedHashSet<>();
        for (Integer index : required) targets.add(pos(index));
        return new ResearchPaper(id, 1L, rulesProfile, cells, links, nodes, new LinkedHashMap<>(pool), new ResearchTarget(targets));
    }

    static ResearchPaper directGap(Map<String, Integer> pool) {
        return chain("paper-direct", 3, Map.of(0, IGNIS, 2, IGNIS), Set.of(0, 2), pool, ResearchRules.SUPPORTED_PROFILE);
    }

    static ResearchPaper synthesisGap(Map<String, Integer> pool) {
        return chain("paper-synth", 3, Map.of(0, IGNIS, 2, AQUA), Set.of(0, 2), pool, ResearchRules.SUPPORTED_PROFILE);
    }

    static ResearchPaper twoStepGap(Map<String, Integer> pool) {
        return chain("paper-two", 4, Map.of(0, IGNIS, 3, IGNIS), Set.of(0, 3), pool, ResearchRules.SUPPORTED_PROFILE);
    }

    static WindowIdentity window(int windowId) {
        return new WindowIdentity(new WorldPos(0, new BlockPos(1, 64, 2)), "rts:research_table", windowId, 9L, 0, "fixture-layout");
    }

    static ResearchObservation observation(ResearchPaper paper, ResearchRules rules) {
        return ResearchObservation.ready("win-1", window(7), 100L, paper, rules);
    }
}
