package com.gtnhrts.rts.addons.research.thaum;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Pure transition semantics shared by verification, the driver's predicted read-back and
 * headless fakes. Applying a move only computes the next immutable observation value; it
 * never invokes a game API, grants an aspect or modifies a player.
 */
public final class ResearchModel {
    private ResearchModel() { }

    public static ResearchObservation apply(ResearchObservation before, ResearchMove move) {
        Objects.requireNonNull(before, "before");
        Objects.requireNonNull(move, "move");
        if (before.state() != ResearchInterfaceState.READY || before.paper() == null || before.rules() == null)
            throw new IllegalArgumentException("only a READY observation can be modelled");
        ResearchPaper paper = before.paper();
        ResearchRules rules = before.rules();
        if (!ResearchRules.SUPPORTED_PROFILE.equals(rules.profile()) || !paper.rulesProfile().equals(rules.profile()))
            throw new IllegalArgumentException("unsupported rules profile");
        if (!knownPaperAspects(paper, rules) || !knownMoveAspects(move, rules))
            throw new IllegalArgumentException("unknown aspect in observed state or move");
        Map<String, Integer> pool = new LinkedHashMap<>(paper.aspects());
        List<ResearchNode> nodes = new ArrayList<>(paper.nodes());
        if (move.kind() == ResearchMove.Kind.COMBINE) {
            if (!rules.recipes().contains(new AspectRecipe(move.aspect(), move.firstIngredient(), move.secondIngredient())))
                throw new IllegalArgumentException("combine recipe is not in the observed rules");
            consume(pool, move.firstIngredient(), 1);
            consume(pool, move.secondIngredient(), 1);
            pool.merge(move.aspect(), 1, ResearchModel::checkedSum);
        } else {
            if (!paper.cells().contains(move.target())) throw new IllegalArgumentException("target is not a visible cell");
            for (ResearchNode node : paper.nodes()) if (node.pos().equals(move.target()))
                throw new IllegalArgumentException("target cell is occupied or blocked");
            if (!rules.known(move.aspect())) throw new IllegalArgumentException("placed aspect is not a known aspect");
            consume(pool, move.aspect(), 1);
            nodes.add(new ResearchNode(move.target(), ResearchNodeType.PLACED, move.aspect(), false));
        }
        if (paper.revision() == Long.MAX_VALUE) throw new IllegalStateException("paper revision exhausted");
        if (before.tick() == Long.MAX_VALUE) throw new IllegalStateException("observation tick exhausted");
        ResearchPaper next = new ResearchPaper(paper.id(), paper.revision() + 1L, paper.rulesProfile(),
                paper.cells(), paper.links(), nodes, pool, paper.target());
        return new ResearchObservation(before.windowId(), before.windowIdentity(), before.tick() + 1L,
                ResearchInterfaceState.READY, next, rules);
    }

    private static int checkedSum(int left, int right) {
        long sum = (long) left + (long) right;
        if (sum > Integer.MAX_VALUE) throw new IllegalArgumentException("aspect balance overflow");
        return (int) sum;
    }

    private static void consume(Map<String, Integer> pool, String aspect, int amount) {
        int held = pool.getOrDefault(aspect, 0);
        if (held < amount) throw new IllegalArgumentException("insufficient aspect " + aspect);
        int left = held - amount;
        if (left == 0) pool.remove(aspect); else pool.put(aspect, left);
    }

    private static boolean knownPaperAspects(ResearchPaper paper, ResearchRules rules) {
        for (String key : paper.aspects().keySet()) if (!rules.known(key)) return false;
        for (ResearchNode node : paper.nodes()) if (node.occupied() && !rules.known(node.aspectId())) return false;
        return true;
    }

    private static boolean knownMoveAspects(ResearchMove move, ResearchRules rules) {
        if (!rules.known(move.aspect())) return false;
        if (move.kind() == ResearchMove.Kind.COMBINE)
            return rules.known(move.firstIngredient()) && rules.known(move.secondIngredient());
        return true;
    }
}
