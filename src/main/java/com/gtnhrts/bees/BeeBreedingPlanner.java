package com.gtnhrts.bees;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Pure deterministic Forestry / ExtraBees / MagicBees / Gendustry Bee Breeding &amp; Genetics Planner (Item 10).
 *
 * <p>Solves optimal multi-step mutation paths weighted by mutation probability and chooses optimal
 * Princess + Drone pairs to either trigger a target mutation OR purify a hybrid into a 100% purebred pair.</p>
 */
public final class BeeBreedingPlanner {
    public static final class BeeMutationEdge {
        public final String parentA;
        public final String parentB;
        public final String resultSpecies;
        public final float baseChance;
        public final List<String> conditions;

        public BeeMutationEdge(String parentA, String parentB, String resultSpecies,
                               float baseChance, List<String> conditions) {
            this.parentA = parentA;
            this.parentB = parentB;
            this.resultSpecies = resultSpecies;
            this.baseChance = Math.max(0.01F, baseChance);
            this.conditions = conditions == null ? Collections.emptyList() : Collections.unmodifiableList(new ArrayList<>(conditions));
        }
    }

    public static final class BeeCandidate {
        public final int slotIndex;
        public final boolean princess;
        public final boolean queen;
        public final String primarySpecies;
        public final String secondarySpecies;
        public final boolean analyzed;
        public final int fertility;

        public BeeCandidate(int slotIndex, boolean princess, boolean queen,
                            String primarySpecies, String secondarySpecies,
                            boolean analyzed, int fertility) {
            this.slotIndex = slotIndex;
            this.princess = princess;
            this.queen = queen;
            this.primarySpecies = primarySpecies != null ? primarySpecies : "";
            this.secondarySpecies = secondarySpecies != null ? secondarySpecies : "";
            this.analyzed = analyzed;
            this.fertility = Math.max(1, fertility);
        }

        public boolean isPure(String species) {
            return primarySpecies.equalsIgnoreCase(species) && secondarySpecies.equalsIgnoreCase(species);
        }

        public boolean carries(String species) {
            return primarySpecies.equalsIgnoreCase(species) || secondarySpecies.equalsIgnoreCase(species);
        }
    }

    public static final class PairChoice {
        public final BeeCandidate princess;
        public final BeeCandidate drone;
        public final boolean purifyingTarget;
        public final int score;

        public PairChoice(BeeCandidate princess, BeeCandidate drone, boolean purifyingTarget, int score) {
            this.princess = princess;
            this.drone = drone;
            this.purifyingTarget = purifyingTarget;
            this.score = score;
        }
    }

    private BeeBreedingPlanner() {}

    /**
     * Computes the highest-probability shortest multi-step breeding chain from {@code ownedSpecies}
     * to {@code targetSpecies} across all registered Forestry / ExtraBees / MagicBees / GTNH mutations.
     */
    public static List<BeeMutationEdge> planBreedingPath(Set<String> ownedSpecies,
                                                         String targetSpecies,
                                                         List<BeeMutationEdge> mutations) {
        if (targetSpecies == null || targetSpecies.isEmpty() || mutations == null) return Collections.emptyList();
        Map<String, Double> bestCost = new HashMap<>();
        Map<String, BeeMutationEdge> bestEdge = new HashMap<>();
        Set<String> baseSet = new HashSet<>();
        if (ownedSpecies != null) {
            for (String s : ownedSpecies) {
                if (s != null) {
                    String k = s.toLowerCase();
                    baseSet.add(k);
                    bestCost.put(k, 0.0D);
                }
            }
        }
        String targetKey = targetSpecies.toLowerCase();
        if (baseSet.contains(targetKey)) return Collections.emptyList();

        // Bellman-Ford / dynamic relaxation over hypergraph of 2-parent bee mutations
        for (int iter = 0; iter < 40; iter++) {
            boolean improved = false;
            for (BeeMutationEdge m : mutations) {
                if (m == null || m.parentA == null || m.parentB == null || m.resultSpecies == null) continue;
                String a = m.parentA.toLowerCase();
                String b = m.parentB.toLowerCase();
                String r = m.resultSpecies.toLowerCase();
                Double ca = bestCost.get(a);
                Double cb = bestCost.get(b);
                if (ca == null || cb == null) continue;
                double stepPenalty = 10.0D + (100.0D / Math.max(1.0D, m.baseChance)) + m.conditions.size() * 3.0D;
                double candCost = Math.max(ca, cb) + Math.min(ca, cb) * 0.25D + stepPenalty;
                if (candCost + 1e-6 < bestCost.getOrDefault(r, Double.MAX_VALUE)) {
                    bestCost.put(r, candCost);
                    bestEdge.put(r, m);
                    improved = true;
                }
            }
            if (!improved) break;
        }
        if (!bestCost.containsKey(targetKey)) return Collections.emptyList();

        List<BeeMutationEdge> ordered = new ArrayList<>();
        Set<String> visited = new HashSet<>();
        collectPath(targetKey, baseSet, bestEdge, visited, ordered);
        return ordered;
    }

    private static void collectPath(String sp, Set<String> baseSet,
                                    Map<String, BeeMutationEdge> bestEdge,
                                    Set<String> visited, List<BeeMutationEdge> out) {
        if (baseSet.contains(sp) || !visited.add(sp)) return;
        BeeMutationEdge edge = bestEdge.get(sp);
        if (edge == null) return;
        collectPath(edge.parentA.toLowerCase(), baseSet, bestEdge, visited, out);
        collectPath(edge.parentB.toLowerCase(), baseSet, bestEdge, visited, out);
        out.add(edge);
    }

    /**
     * Picks the mathematically optimal Princess + Drone pair for either purifying an existing target
     * hybrid into a purebred line OR maximizing mutation probability for {@code parentA + parentB -> targetSpecies}.
     */
    public static PairChoice chooseBestPair(List<BeeCandidate> available,
                                            String parentA,
                                            String parentB,
                                            String targetSpecies) {
        if (available == null || available.isEmpty()) return null;
        List<BeeCandidate> princesses = new ArrayList<>();
        List<BeeCandidate> drones = new ArrayList<>();
        for (BeeCandidate b : available) {
            if (b.princess && !b.queen) princesses.add(b);
            else if (!b.princess && !b.queen) drones.add(b);
        }
        if (princesses.isEmpty() || drones.isEmpty()) return null;

        PairChoice best = null;
        for (BeeCandidate p : princesses) {
            for (BeeCandidate d : drones) {
                int score = 0;
                boolean purifying = false;

                // Priority 1: If we ALREADY have targetSpecies genes -> purify into Target/Target purebred!
                int targetAlleles = countAlleles(p, targetSpecies) + countAlleles(d, targetSpecies);
                if (targetSpecies != null && !targetSpecies.isEmpty() && targetAlleles > 0) {
                    purifying = true;
                    score = 1000 + targetAlleles * 250;
                    if (p.isPure(targetSpecies) && d.isPure(targetSpecies)) {
                        score += 500; // Maintain purebred stock!
                    }
                } else if (parentA != null && parentB != null) {
                    // Priority 2: Maximize cross-species mutation chance between parentA and parentB
                    boolean pA_dB = p.carries(parentA) && d.carries(parentB);
                    boolean pB_dA = p.carries(parentB) && d.carries(parentA);
                    if (pA_dB || pB_dA) {
                        score = 400;
                        if ((p.isPure(parentA) && d.isPure(parentB)) || (p.isPure(parentB) && d.isPure(parentA))) {
                            score += 300; // 4/4 homozygous parent alleles = 100% of base mutation roll!
                        } else {
                            int matchCount = (pA_dB ? countAlleles(p, parentA) + countAlleles(d, parentB) : 0)
                                    + (pB_dA ? countAlleles(p, parentB) + countAlleles(d, parentA) : 0);
                            score += matchCount * 45;
                        }
                    } else {
                        continue; // Unrelated bees
                    }
                }
                score += Math.min(4, p.fertility) * 15 + Math.min(4, d.fertility) * 15;
                if (best == null || score > best.score) {
                    best = new PairChoice(p, d, purifying, score);
                }
            }
        }
        return best;
    }

    private static int countAlleles(BeeCandidate b, String species) {
        if (b == null || species == null || species.isEmpty()) return 0;
        int c = 0;
        if (b.primarySpecies.equalsIgnoreCase(species)) c++;
        if (b.secondarySpecies.equalsIgnoreCase(species)) c++;
        return c;
    }

    /** Forestry IMutation.getBaseChance() returns 0..100 (or 0..1 in normalized graphs); normalize safely to 0..100%. */
    public static int normalizeChancePercent(float rawChance) {
        if (Float.isNaN(rawChance) || rawChance <= 0.0f) return 0;
        if (rawChance <= 1.0f) return Math.max(1, Math.min(100, Math.round(rawChance * 100.0f)));
        return Math.max(1, Math.min(100, Math.round(rawChance)));
    }
}
