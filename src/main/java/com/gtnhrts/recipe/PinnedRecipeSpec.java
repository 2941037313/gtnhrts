package com.gtnhrts.recipe;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Pure-Java encoding, parsing, and exact recipe-card matching for user-pinned NEI recipes.
 *
 * <p>Format: {@code machineId||recipeId||summaryHint||inputSignature} (backward-compatible with
 * legacy plain {@code machineId} or plain {@code recipeId} pins). Zero Minecraft/LWJGL imports.</p>
 */
public final class PinnedRecipeSpec {
    public static final String SEP = "||";

    /** Headless representation of one input slot extracted from an NEI recipe card. */
    public static final class SlotInput {
        public final List<ItemKey> alternatives;
        public final int count;

        public SlotInput(List<ItemKey> alternatives, int count) {
            this.alternatives = alternatives == null
                    ? Collections.emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(alternatives));
            this.count = Math.max(1, count);
        }

        public static SlotInput single(ItemKey key, int count) {
            if (key == null) return new SlotInput(Collections.emptyList(), count);
            return new SlotInput(Collections.singletonList(key), count);
        }
    }

    private PinnedRecipeSpec() {}

    /**
     * Pure-Java NEI handler-to-canonical-machineId mapper (covering Vanilla, GregTech, Chisel,
     * Tinkers' Construct Smeltery/Casting/PartBuilder/Stencil/ToolStation, Railcraft, and Cauldron).
     */
    /**
     * Pure-Java filter rejecting non-craftable NEI informational/loot/shop/fake-preview handlers
     * so {@code [R]} and {@code [S]} buttons never appear on mob drops, lootbags, vending machines, or fake GT previews.
     */
    public static boolean isUnsupportedNonCraftingHandler(String handlerClassName, String overlayId, String machineId) {
        String cls = handlerClassName != null ? handlerClassName.toLowerCase(java.util.Locale.ROOT) : "";
        String ov = overlayId != null ? overlayId.toLowerCase(java.util.Locale.ROOT) : "";
        String mid = machineId != null ? machineId.toLowerCase(java.util.Locale.ROOT) : "";

        if (cls.contains("blockrenderer6343") && cls.contains("multiblockhandler")) return true;
        if (ov.contains("blockrenderer6343")) return true;
        if (cls.contains(".mobsinfo.") || cls.contains("mobhandler")) return true;
        if (cls.contains("lootbag") || ov.contains("lootbag") || mid.contains("lootbag")) return true;
        if (cls.contains("vendingmachine") || ov.contains("vendingmachine") || mid.contains("vendingmachine")) return true;
        if (cls.contains("neiinfusedseed")) return true;
        if (cls.contains("orevein") || cls.contains("gtneioreplugin")) return true;

        return "gt.recipe.fakecuttingsaw".equals(mid)
                || "gt.recipe.fakeassemblyline".equals(mid)
                || "gt.recipe.scanner".equals(mid)
                || "gt.recipe.replicator".equals(mid)
                || "gt.recipe.massfab".equals(mid)
                || "gt.recipe.uuamplifier".equals(mid)
                || "gt.recipe.disassembler".equals(mid)
                || "gt.recipe.researchstation".equals(mid)
                || "gt.recipe.recycler".equals(mid);
    }

    public static String resolveMachineIdFromNames(String handlerClassName, String overlayId, String fallbackHandlerId) {
        String cls = handlerClassName != null ? handlerClassName.toLowerCase(java.util.Locale.ROOT) : "";
        String ov = overlayId != null ? overlayId.toLowerCase(java.util.Locale.ROOT) : "";

        if (cls.contains("recipehandlerchisel") || cls.contains(".chisel.") || "chisel".equals(ov)) {
            return "chisel:chisel";
        }
        if (cls.contains("castingtable") || ov.contains("tablecasting") || ov.endsWith("casting.table")) {
            return "tconstruct:casting_table";
        }
        if (cls.contains("castingbasin") || ov.contains("basincasting") || ov.endsWith("casting.basin")) {
            return "tconstruct:casting_basin";
        }
        if ((cls.contains("tconstruct") || ov.contains("tconstruct") || ov.contains("smeltery"))
                && (cls.contains("melting") || cls.contains("alloying") || cls.contains("smeltery")
                || ov.contains("smeltery") || ov.contains("alloy"))) {
            return "tconstruct:smeltery";
        }
        if (cls.contains("partbuilder") || ov.contains("partbuilder")) {
            return "tconstruct:part_builder";
        }
        if (cls.contains("stenciltable") || ov.contains("stenciltable")) {
            return "tconstruct:stencil_table";
        }
        if (cls.contains("toolforge") || ov.contains("toolforge")) {
            return "tconstruct:tool_forge";
        }
        if (cls.contains("toolstation") || cls.contains("toolbuild") || ov.contains("toolstation")) {
            return "tconstruct:tool_station";
        }
        if ("crafting".equals(ov) || "crafting2x2".equals(ov)) {
            return "vanilla:crafting_table";
        }
        if ("smelting".equals(ov) || "furnace".equals(ov)) {
            return "vanilla:furnace";
        }
        if (ov.contains("cokeoven") || cls.contains("cokeoven")) {
            return "railcraft:coke_oven";
        }
        if (ov.contains("cauldron") || cls.contains("cauldron")) {
            return "gt.recipe.cauldron";
        }
        return fallbackHandlerId != null ? fallbackHandlerId : "";
    }

    public static String encode(RecipeStep step) {
        if (step == null) return "";
        return encode(step.machineId, step.recipeId, buildSummaryHint(step), computeInputSignature(step));
    }

    public static String encode(String machineId, String recipeId, String summaryHint, String inputSignature) {
        String m = sanitizePart(machineId);
        String r = sanitizePart(recipeId);
        String s = sanitizePart(summaryHint);
        String sig = sanitizePart(inputSignature);
        if (r.isEmpty() && s.isEmpty() && sig.isEmpty()) {
            return m;
        }
        if (sig.isEmpty()) {
            return s.isEmpty() ? (m + SEP + r) : (m + SEP + r + SEP + s);
        }
        return m + SEP + r + SEP + s + SEP + sig;
    }

    private static String sanitizePart(String raw) {
        if (raw == null) return "";
        String t = raw.trim();
        if (t.isEmpty()) return "";
        return t.contains(SEP) ? t.replace(SEP, "|") : t;
    }

    public static String machineIdOf(String pin) {
        if (pin == null || pin.isEmpty()) return "";
        int i0 = pin.indexOf(SEP);
        return (i0 < 0 ? pin : pin.substring(0, i0)).trim();
    }

    public static String recipeIdOf(String pin) {
        if (pin == null || pin.isEmpty()) return "";
        int i0 = pin.indexOf(SEP);
        if (i0 < 0) return "";
        int i1 = pin.indexOf(SEP, i0 + 2);
        return (i1 < 0 ? pin.substring(i0 + 2) : pin.substring(i0 + 2, i1)).trim();
    }

    public static String summaryHintOf(String pin) {
        if (pin == null || pin.isEmpty()) return "";
        int i0 = pin.indexOf(SEP);
        if (i0 < 0) return "";
        int i1 = pin.indexOf(SEP, i0 + 2);
        if (i1 < 0) return "";
        int i2 = pin.indexOf(SEP, i1 + 2);
        return (i2 < 0 ? pin.substring(i1 + 2) : pin.substring(i1 + 2, i2)).trim();
    }

    public static String inputSignatureOf(String pin) {
        if (pin == null || pin.isEmpty()) return "";
        int i0 = pin.indexOf(SEP);
        if (i0 < 0) return "";
        int i1 = pin.indexOf(SEP, i0 + 2);
        if (i1 < 0) return "";
        int i2 = pin.indexOf(SEP, i1 + 2);
        if (i2 < 0) return "";
        int i3 = pin.indexOf(SEP, i2 + 2);
        return (i3 < 0 ? pin.substring(i2 + 2) : pin.substring(i2 + 2, i3)).trim();
    }

    public static String stripFlAlt(String recipeId) {
        if (recipeId == null || recipeId.isEmpty()) return "";
        int idx = recipeId.indexOf(":flalt");
        return idx >= 0 ? recipeId.substring(0, idx) : recipeId;
    }

    /**
     * Computes an order-independent, index-independent canonical signature of a {@link RecipeStep}'s
     * programmed circuit and inputs so a pin remains exact even across wildcard vs concrete lookups.
     */
    public static String computeInputSignature(RecipeStep step) {
        if (step == null) return "";
        List<String> tokens = new ArrayList<>(step.inputs.size());
        for (IngredientSpec in : step.inputs) {
            if (in == null || in.isProgrammedCircuit) continue;
            String tok = (in.nonConsumed ? "NC:" : "") + canonicalSpecToken(in) + "x" + in.count;
            tokens.add(tok);
        }
        Collections.sort(tokens);
        StringBuilder sb = new StringBuilder();
        sb.append('C').append(step.requiredCircuit);
        for (String t : tokens) {
            sb.append(';').append(t);
        }
        return sb.toString();
    }

    private static String canonicalSpecToken(IngredientSpec spec) {
        if (spec == null || spec.alternatives.isEmpty() || spec.alternatives.get(0) == null) {
            return spec != null && spec.label != null ? spec.label : "?";
        }
        ItemKey first = spec.alternatives.get(0);
        if (first.isFluid() || first.isSmelteryFluid()) {
            String fl = ItemKeyAdapter.MatchLogic.extractFluidNameFromKey(first);
            if (fl != null && !fl.isEmpty()) return "fl:" + fl;
        }
        return first.canonicalKey();
    }

    /** True if {@code pin} identifies this specific {@link RecipeStep} (by recipeId or machineId+inputSignature). */
    public static boolean matchesExactRecipe(RecipeStep step, String pin) {
        if (step == null || pin == null || pin.isEmpty()) return false;
        String trimmed = pin.trim();
        if (trimmed.isEmpty()) return false;
        if (!trimmed.contains(SEP)) {
            return trimmed.equals(step.recipeId)
                    || (!step.recipeId.isEmpty() && stripFlAlt(step.recipeId).equals(trimmed));
        }
        String mid = machineIdOf(trimmed);
        if (!mid.isEmpty() && !mid.equals(step.machineId)) {
            return false;
        }
        String rid = recipeIdOf(trimmed);
        if (!rid.isEmpty() && (rid.equals(step.recipeId)
                || stripFlAlt(rid).equals(stripFlAlt(step.recipeId)))) {
            return true;
        }
        String sig = inputSignatureOf(trimmed);
        return !sig.isEmpty() && sig.equals(computeInputSignature(step));
    }

    /** True if {@code pin}'s machine component matches {@code step.machineId}. */
    public static boolean matchesMachine(RecipeStep step, String pin) {
        if (step == null || pin == null || pin.isEmpty()) return false;
        String mid = machineIdOf(pin);
        return !mid.isEmpty() && mid.equals(step.machineId);
    }

    /** True if {@code step} matches {@code pin} either by exact recipe or by machine ID. */
    public static boolean matchesPinned(RecipeStep step, String pin) {
        return matchesExactRecipe(step, pin) || matchesMachine(step, pin);
    }

    /**
     * Priority rank for sorting candidate recipes against {@code pin}:
     * <ul>
     *   <li>{@code 0}: exact primary recipe match</li>
     *   <li>{@code 1}: same NEI card alternate fluid variant ({@code :flalt*})</li>
     *   <li>{@code 2}: same machine ID (fallback when pin only specified machineId)</li>
     *   <li>{@code 3}: unpinned</li>
     * </ul>
     */
    public static int matchRank(RecipeStep step, String pin) {
        if (step == null || pin == null || pin.isEmpty()) return 3;
        if (matchesExactRecipe(step, pin)) {
            String rid = pin.contains(SEP) ? recipeIdOf(pin) : pin.trim();
            if (!rid.isEmpty() && rid.equals(step.recipeId)) {
                return 0;
            }
            String sig = inputSignatureOf(pin);
            if (!sig.isEmpty() && sig.equals(computeInputSignature(step))) {
                return 0;
            }
            return 1;
        }
        if (matchesMachine(step, pin)) {
            return 2;
        }
        return 3;
    }

    /** Builds a short human-readable summary of a recipe step's circuit and distinguishing inputs. */
    public static String buildSummaryHint(RecipeStep step) {
        if (step == null) return "";
        StringBuilder sb = new StringBuilder();
        if (step.requiredCircuit >= 0) {
            sb.append("[C#").append(step.requiredCircuit).append("] ");
        }
        List<IngredientSpec> nonCircuit = new ArrayList<>(step.inputs.size());
        for (IngredientSpec in : step.inputs) {
            if (in != null && !in.isProgrammedCircuit && !in.alternatives.isEmpty()) {
                nonCircuit.add(in);
            }
        }
        if (nonCircuit.isEmpty()) {
            return sb.toString().trim();
        }
        List<IngredientSpec> picked = new ArrayList<>(3);
        if (nonCircuit.size() <= 3) {
            picked.addAll(nonCircuit);
        } else {
            // Keep first 2 solid inputs + final input (which in GT recipes is the soldering/reactant fluid!)
            picked.add(nonCircuit.get(0));
            picked.add(nonCircuit.get(1));
            picked.add(nonCircuit.get(nonCircuit.size() - 1));
        }
        for (int i = 0; i < picked.size(); i++) {
            if (i > 0) sb.append(" + ");
            IngredientSpec sp = picked.get(i);
            ItemKey rep = pickDisplayRepresentative(sp);
            String name = rep != null && rep.displayName != null && !rep.displayName.isEmpty()
                    ? rep.displayName
                    : (sp.label != null ? sp.label : "?");
            sb.append(name);
            if (!sp.nonConsumed && sp.count > 0) {
                boolean isFl = rep != null && (rep.isFluid() || rep.isSmelteryFluid());
                sb.append(isFl ? (" " + sp.count + "mB") : (" ×" + sp.count));
            }
        }
        return sb.toString().trim();
    }

    private static ItemKey pickDisplayRepresentative(IngredientSpec sp) {
        if (sp == null || sp.alternatives.isEmpty()) return null;
        if (sp.alternatives.size() == 1) return sp.alternatives.get(0);
        for (ItemKey alt : sp.alternatives) {
            if (alt != null && alt.registryId != null && alt.registryId.startsWith("gregtech:")) {
                return alt;
            }
        }
        for (ItemKey alt : sp.alternatives) {
            if (alt != null && alt.registryId != null && alt.registryId.startsWith("minecraft:")) {
                return alt;
            }
        }
        return sp.alternatives.get(0);
    }

    /**
     * Matches a clicked NEI recipe card (machineId + optional programmed circuit + slot inputs)
     * to the exact corresponding {@link RecipeStep} among {@code candidates}.
     */
    public static RecipeStep findBestMatchingStep(List<RecipeStep> candidates,
                                                  String expectedMachineId,
                                                  int neiCircuit,
                                                  List<SlotInput> neiInputs) {
        if (candidates == null || candidates.isEmpty()) return null;
        List<RecipeStep> pool = new ArrayList<>(candidates.size());
        if (expectedMachineId != null && !expectedMachineId.isEmpty()) {
            for (RecipeStep s : candidates) {
                if (s != null && expectedMachineId.equals(s.machineId)) {
                    pool.add(s);
                }
            }
        }
        if (pool.isEmpty()) {
            if (expectedMachineId != null && !expectedMachineId.isEmpty()) {
                return null;
            }
            for (RecipeStep s : candidates) {
                if (s != null) pool.add(s);
            }
        }
        if (pool.size() == 1) {
            return pool.get(0);
        }

        List<SlotInput> safeSlots = neiInputs != null ? neiInputs : Collections.emptyList();
        List<SlotInput> aggregatedSlots = aggregateSlots(safeSlots);

        RecipeStep best = null;
        int bestScore = Integer.MIN_VALUE;
        for (RecipeStep step : pool) {
            int score = scoreCandidate(step, neiCircuit, safeSlots, aggregatedSlots);
            if (score > bestScore) {
                bestScore = score;
                best = step;
            }
        }
        return best;
    }

    private static int scoreCandidate(RecipeStep step,
                                      int neiCircuit,
                                      List<SlotInput> rawSlots,
                                      List<SlotInput> aggregatedSlots) {
        int score = 0;
        if (neiCircuit >= 0) {
            score += (step.requiredCircuit == neiCircuit) ? 600 : -6000;
        } else if (step.requiredCircuit >= 0) {
            score -= 400;
        } else {
            score += 80;
        }

        List<IngredientSpec> nonCircuitInputs = new ArrayList<>(step.inputs.size());
        for (IngredientSpec in : step.inputs) {
            if (in != null && !in.isProgrammedCircuit) {
                nonCircuitInputs.add(in);
            }
        }

        int inputScore = Math.max(
                scoreSlotAlignment(nonCircuitInputs, rawSlots),
                scoreSlotAlignment(nonCircuitInputs, aggregatedSlots));

        if (step.isCraftingRecipe() && !step.craftingGrid.isEmpty()) {
            List<IngredientSpec> gridSpecs = new ArrayList<>(9);
            for (IngredientSpec cell : step.craftingGrid) {
                if (cell != null && !cell.isProgrammedCircuit) {
                    gridSpecs.add(cell);
                }
            }
            if (!gridSpecs.isEmpty()) {
                inputScore = Math.max(inputScore, scoreSlotAlignment(gridSpecs, rawSlots));
            }
        }

        score += inputScore;
        if (!step.recipeId.contains(":flalt")) score += 3;
        if (!step.isRecycle) score += 2;
        return score;
    }

    private static List<SlotInput> aggregateSlots(List<SlotInput> rawSlots) {
        if (rawSlots == null || rawSlots.size() <= 1) {
            return rawSlots != null ? rawSlots : Collections.emptyList();
        }
        Map<String, List<ItemKey>> altsByKey = new LinkedHashMap<>();
        Map<String, Integer> countsByKey = new LinkedHashMap<>();
        int anonIdx = 0;
        for (SlotInput slot : rawSlots) {
            if (slot == null || slot.alternatives.isEmpty() || slot.alternatives.get(0) == null) continue;
            ItemKey first = slot.alternatives.get(0);
            String k = (first.isFluid() || first.isSmelteryFluid())
                    ? ("fl:" + ItemKeyAdapter.MatchLogic.extractFluidNameFromKey(first) + "#" + (anonIdx++))
                    : first.canonicalKey();
            altsByKey.putIfAbsent(k, slot.alternatives);
            countsByKey.merge(k, slot.count, Integer::sum);
        }
        List<SlotInput> out = new ArrayList<>(altsByKey.size());
        for (Map.Entry<String, List<ItemKey>> e : altsByKey.entrySet()) {
            out.add(new SlotInput(e.getValue(), countsByKey.getOrDefault(e.getKey(), 1)));
        }
        return out;
    }

    private static int scoreSlotAlignment(List<IngredientSpec> stepSpecs, List<SlotInput> cardSlots) {
        if (stepSpecs.isEmpty() && cardSlots.isEmpty()) return 200;
        if (cardSlots.isEmpty()) return -50 * stepSpecs.size();

        boolean[] usedSpec = new boolean[stepSpecs.size()];
        boolean[] usedSlot = new boolean[cardSlots.size()];
        int total = 0;
        int pairs = Math.min(stepSpecs.size(), cardSlots.size());

        for (int round = 0; round < pairs; round++) {
            int bestPairScore = 0;
            int bestSi = -1;
            int bestCi = -1;
            for (int si = 0; si < stepSpecs.size(); si++) {
                if (usedSpec[si]) continue;
                IngredientSpec sp = stepSpecs.get(si);
                for (int ci = 0; ci < cardSlots.size(); ci++) {
                    if (usedSlot[ci]) continue;
                    int ps = pairMatchScore(sp, cardSlots.get(ci));
                    if (ps > bestPairScore) {
                        bestPairScore = ps;
                        bestSi = si;
                        bestCi = ci;
                    }
                }
            }
            if (bestSi < 0) break;
            usedSpec[bestSi] = true;
            usedSlot[bestCi] = true;
            total += bestPairScore;
        }

        int unmatchedSpecs = 0;
        for (boolean u : usedSpec) {
            if (!u) unmatchedSpecs++;
        }
        int unmatchedSlots = 0;
        for (boolean u : usedSlot) {
            if (!u) unmatchedSlots++;
        }
        total -= unmatchedSpecs * 260;
        total -= unmatchedSlots * 260;
        return total;
    }

    private static int pairMatchScore(IngredientSpec spec, SlotInput slot) {
        if (spec == null || slot == null || slot.alternatives.isEmpty()) return 0;
        int bestAltScore = 0;
        ItemKey specPrimary = spec.alternatives.isEmpty() ? null : spec.alternatives.get(0);
        for (ItemKey cardKey : slot.alternatives) {
            if (cardKey == null) continue;
            if (specPrimary != null && ItemKeyAdapter.MatchLogic.matchesKey(cardKey, specPrimary)) {
                bestAltScore = Math.max(bestAltScore, 160);
                break;
            }
            if (spec.accepts(cardKey)) {
                bestAltScore = Math.max(bestAltScore, 135);
                continue;
            }
            for (ItemKey sAlt : spec.alternatives) {
                if (ItemKeyAdapter.MatchLogic.matchesRecipeOutput(cardKey, sAlt)) {
                    bestAltScore = Math.max(bestAltScore, 120);
                    break;
                }
            }
        }
        if (bestAltScore <= 0) return 0;
        if (!spec.nonConsumed && spec.count > 0 && slot.count > 0) {
            if (spec.count == slot.count) {
                bestAltScore += 25;
            } else {
                bestAltScore -= 10;
            }
        }
        return bestAltScore;
    }
}
