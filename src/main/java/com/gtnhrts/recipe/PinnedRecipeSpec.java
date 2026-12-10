package com.gtnhrts.recipe;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 面向用户钉选 NEI 配方的纯 Java 编码、解析、精确配方卡片匹配与具体输入变体收窄工具（零 Minecraft/LWJGL 依赖）。
 *
 * <p>格式：{@code machineId||recipeId||summaryHint||inputSignature}（向后兼容旧版纯 {@code machineId} 或纯 {@code recipeId} 钉选）。</p>
 */
public final class PinnedRecipeSpec {
    public static final String SEP = "||";

    /** 从 NEI 配方卡片单个输入槽提取出的无头槽位表示（第 0 项为玩家当前聚焦展示的具体物品变体）。 */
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
     * 纯 Java 过滤器：拒绝不可合成的 NEI 展示/掉落/商店/假预览处理器，使 {@code [R]} 与 {@code [S]} 按钮不出现在刷怪掉落或假预览页上。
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

    /** 在已索引的配方中明确选择一条，矿辞槽仍交给规划器按库存选材。 */
    public static String encodeIndexedChoice(RecipeStep step) {
        return encode(step.machineId, step.recipeId, buildSummaryHint(step), "exact-id");
    }

    public static String encode(RecipeStep step) {
        if (step == null) return "";
        return encode(step.machineId, step.recipeId, buildSummaryHint(step), computeInputSignature(step));
    }

    /**
     * 结合玩家在 NEI 配方卡片上实际聚焦展示的槽位物品（如在矿辞轮播中锁定展示 {@code GT 铁粉} 而非首项 {@code EIO 铁粉}）
     * 生成精确钉选规格，确保后续规划与缺料检测严格锁定玩家选中的具体输入变体（FIX-068）。
     */
    public static String encodeWithFocusedInputs(RecipeStep step, List<SlotInput> cardSlots) {
        if (step == null) return "";
        RecipeStep focused = narrowStepToCardSlots(step, cardSlots);
        return encode(step.machineId, step.recipeId, buildSummaryHint(focused), computeInputSignature(focused));
    }

    private static RecipeStep narrowStepToCardSlots(RecipeStep step, List<SlotInput> cardSlots) {
        if (step == null || cardSlots == null || cardSlots.isEmpty() || step.inputs.isEmpty()) {
            return step;
        }
        List<SlotInput> agg = aggregateSlots(cardSlots);
        boolean[] usedCard = new boolean[agg.size()];
        List<IngredientSpec> newInputs = new ArrayList<>(step.inputs.size());
        boolean changed = false;
        for (IngredientSpec sp : step.inputs) {
            if (sp == null || sp.isProgrammedCircuit || sp.alternatives.size() <= 1) {
                newInputs.add(sp);
                continue;
            }
            ItemKey locked = null;
            for (int ci = 0; ci < agg.size(); ci++) {
                if (usedCard[ci]) continue;
                SlotInput cs = agg.get(ci);
                if (cs == null || cs.alternatives.isEmpty()) continue;
                if (!sp.nonConsumed && sp.count > 0 && cs.count > 0 && sp.count != cs.count) continue;
                ItemKey focused = cs.alternatives.get(0);
                if (focused != null && !focused.isFluid() && !focused.isSmelteryFluid()
                        && focused.meta != ItemKey.WILDCARD_META && sp.accepts(focused)) {
                    for (ItemKey existingAlt : sp.alternatives) {
                        if (existingAlt != null && existingAlt.matches(focused)) {
                            locked = existingAlt.meta == ItemKey.WILDCARD_META ? focused : existingAlt;
                            break;
                        }
                    }
                    if (locked == null) locked = focused;
                    usedCard[ci] = true;
                    break;
                }
            }
            if (locked != null) {
                newInputs.add(new IngredientSpec(
                        Collections.singletonList(locked), sp.count, sp.nonConsumed,
                        sp.isProgrammedCircuit, sp.circuitNumber,
                        locked.displayName != null && !locked.displayName.isEmpty() ? locked.displayName : sp.label));
                changed = true;
            } else {
                newInputs.add(sp);
            }
        }
        if (!changed) return step;
        return new RecipeStep(
                step.recipeId, step.kind, step.machineId, step.minTier, step.requiredCircuit,
                step.requiredHeat, step.requiresCleanroom, step.isRecycle,
                step.outputChance, step.actualFluidOutputSlots, step.primaryOutputSlotIndex,
                step.durationTicks, newInputs, step.craftingGrid, step.shaped,
                step.primaryOutput, step.primaryOutputCount, step.extraOutputs, step.toolQualityScore);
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
     * 计算与输入顺序及索引无关的规范化电路号与输入签名，使钉选在通配与具体查询之间保持精确一致。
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

    /** 判断钉选机器 ID 与候选配方机器 ID 是否一致或同属原版熔炉 / GT 电炉烧炼体系（FIX-068）。 */
    public static boolean areCompatiblePinMachines(String pinMachineId, String stepMachineId) {
        if (pinMachineId == null || pinMachineId.isEmpty()) return true;
        if (pinMachineId.equals(stepMachineId)) return true;
        return ("vanilla:furnace".equals(pinMachineId) && "gt.recipe.furnace".equals(stepMachineId))
                || ("gt.recipe.furnace".equals(pinMachineId) && "vanilla:furnace".equals(stepMachineId));
    }

    /** 判断 {@code pin} 是否显式携带了具体配方 ID 或输入签名约束（而非仅指定机器类型）。 */
    public static boolean hasExplicitRecipeConstraint(String pin) {
        if (pin == null || pin.trim().isEmpty()) return false;
        String trimmed = pin.trim();
        if (!trimmed.contains(SEP)) {
            return trimmed.indexOf(':') >= 0 && !trimmed.startsWith("gt.recipe.")
                    && !"vanilla:furnace".equals(trimmed)
                    && !"vanilla:crafting_table".equals(trimmed)
                    && !trimmed.startsWith("tconstruct:")
                    && !"chisel:chisel".equals(trimmed)
                    && !"railcraft:coke_oven".equals(trimmed);
        }
        return !recipeIdOf(trimmed).isEmpty() || !inputSignatureOf(trimmed).isEmpty();
    }

    private static final class ParsedSigToken {
        final ItemKey key;
        final String fluidName;
        final int count;
        final boolean nonConsumed;

        ParsedSigToken(ItemKey key, String fluidName, int count, boolean nonConsumed) {
            this.key = key;
            this.fluidName = fluidName;
            this.count = count;
            this.nonConsumed = nonConsumed;
        }
    }

    private static List<ParsedSigToken> parseSignatureTokens(String sig, int[] circuitOut) {
        if (sig == null || sig.isEmpty()) return Collections.emptyList();
        String[] parts = sig.split(";");
        List<ParsedSigToken> out = new ArrayList<>(parts.length);
        for (int i = 0; i < parts.length; i++) {
            String p = parts[i].trim();
            if (p.isEmpty()) continue;
            if (i == 0 && p.charAt(0) == 'C') {
                try {
                    if (circuitOut != null && circuitOut.length > 0) {
                        circuitOut[0] = Integer.parseInt(p.substring(1));
                    }
                } catch (NumberFormatException ignored) {}
                continue;
            }
            boolean nc = p.startsWith("NC:");
            String body = nc ? p.substring(3) : p;
            int xIdx = body.lastIndexOf('x');
            if (xIdx <= 0 || xIdx >= body.length() - 1) return Collections.emptyList();
            int cnt;
            try {
                cnt = Integer.parseInt(body.substring(xIdx + 1));
            } catch (NumberFormatException e) {
                return Collections.emptyList();
            }
            String itemPart = body.substring(0, xIdx);
            if (itemPart.startsWith("fl:")) {
                out.add(new ParsedSigToken(null, itemPart.substring(3), Math.max(1, cnt), nc));
            } else {
                ItemKey ik = ItemKey.fromCanonicalKey(itemPart);
                if (ik == null) return Collections.emptyList();
                out.add(new ParsedSigToken(ik, null, Math.max(1, cnt), nc));
            }
        }
        return out;
    }

    private static boolean specAcceptsSigToken(IngredientSpec sp, ParsedSigToken tok) {
        if (sp == null || tok == null || sp.isProgrammedCircuit) return false;
        if (sp.nonConsumed != tok.nonConsumed) return false;
        if (!sp.nonConsumed && sp.count != tok.count) return false;
        if (tok.fluidName != null) {
            for (ItemKey alt : sp.alternatives) {
                String fl = ItemKeyAdapter.MatchLogic.extractFluidNameFromKey(alt);
                if (tok.fluidName.equalsIgnoreCase(fl)) return true;
            }
            return false;
        }
        return tok.key != null && sp.accepts(tok.key);
    }

    private static boolean matchesSignatureAgainstAlternatives(RecipeStep step, String sig) {
        if (step == null || sig == null || sig.isEmpty()) return false;
        int[] reqCircuit = new int[]{Integer.MIN_VALUE};
        List<ParsedSigToken> tokens = parseSignatureTokens(sig, reqCircuit);
        if (reqCircuit[0] != Integer.MIN_VALUE && reqCircuit[0] >= 0 && step.requiredCircuit != reqCircuit[0]) {
            return false;
        }
        if (reqCircuit[0] == -1 && step.requiredCircuit >= 0) {
            return false;
        }
        List<IngredientSpec> nonCircuit = new ArrayList<>(step.inputs.size());
        for (IngredientSpec in : step.inputs) {
            if (in != null && !in.isProgrammedCircuit) nonCircuit.add(in);
        }
        if (tokens.isEmpty() || tokens.size() != nonCircuit.size()) return false;
        boolean[] used = new boolean[nonCircuit.size()];
        for (ParsedSigToken tok : tokens) {
            int matchIdx = -1;
            for (int i = 0; i < nonCircuit.size(); i++) {
                if (!used[i] && specAcceptsSigToken(nonCircuit.get(i), tok)) {
                    matchIdx = i;
                    break;
                }
            }
            if (matchIdx < 0) return false;
            used[matchIdx] = true;
        }
        return true;
    }

    private static ItemKey extractFurnaceInputFromRecipeId(String rid) {
        if (rid == null || !rid.startsWith("furnace:")) return null;
        int arrow = rid.indexOf("->");
        if (arrow <= "furnace:".length()) return null;
        return ItemKey.fromCanonicalKey(rid.substring("furnace:".length(), arrow).trim());
    }

    /** 判断 {@code pin} 是否精确命中该 {@link RecipeStep}（支持矿辞替代变体与熔炉/电炉互通匹配，FIX-068）。 */
    public static boolean matchesExactRecipe(RecipeStep step, String pin) {
        if (step == null || pin == null || pin.isEmpty()) return false;
        String trimmed = pin.trim();
        if (trimmed.isEmpty()) return false;
        if (!trimmed.contains(SEP)) {
            if (trimmed.equals(step.recipeId)
                    || (!step.recipeId.isEmpty() && stripFlAlt(step.recipeId).equals(trimmed))) {
                return true;
            }
            ItemKey fIn = extractFurnaceInputFromRecipeId(trimmed);
            return fIn != null && areCompatiblePinMachines("vanilla:furnace", step.machineId)
                    && step.inputs.size() == 1 && step.inputs.get(0).accepts(fIn);
        }
        String mid = machineIdOf(trimmed);
        if (!mid.isEmpty() && !areCompatiblePinMachines(mid, step.machineId)) {
            return false;
        }
        String rid = recipeIdOf(trimmed);
        String sig = inputSignatureOf(trimmed);
        if ("exact-id".equals(sig)) {
            return mid.equals(step.machineId) && rid.equals(step.recipeId);
        }
        if (!sig.isEmpty() && (sig.equals(computeInputSignature(step))
                || matchesSignatureAgainstAlternatives(step, sig))) {
            return true;
        }
        if (!rid.isEmpty()) {
            if (rid.equals(step.recipeId) || stripFlAlt(rid).equals(stripFlAlt(step.recipeId))) {
                return true;
            }
            ItemKey fIn = extractFurnaceInputFromRecipeId(rid);
            if (fIn != null && areCompatiblePinMachines("vanilla:furnace", step.machineId)) {
                List<IngredientSpec> nonCircuit = new ArrayList<>(2);
                for (IngredientSpec in : step.inputs) {
                    if (in != null && !in.isProgrammedCircuit) nonCircuit.add(in);
                }
                if (nonCircuit.size() == 1 && nonCircuit.get(0).accepts(fIn)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * 当用户钉选携带具体非通配输入物品（如在矿辞熔炉配方中钉选 {@code gregtech:gt.metaitem.01@2032} GT 铁粉）时，
     * 将该步骤对应的多替代项 {@link IngredientSpec} 收窄锁定为用户指定的具体物品，确保缺料检测树与取料均严格只认该物品（FIX-068）。
     */
    public static RecipeStep narrowStepToPinnedInputs(RecipeStep step, String pin) {
        if (step == null || pin == null || pin.isEmpty() || step.inputs.isEmpty()) return step;
        String trimmed = pin.trim();
        String sig = trimmed.contains(SEP) ? inputSignatureOf(trimmed) : "";
        String rid = trimmed.contains(SEP) ? recipeIdOf(trimmed) : trimmed;
        if ("exact-id".equals(sig)) return step;
        List<ParsedSigToken> tokens = parseSignatureTokens(sig, null);
        if (tokens.isEmpty()) {
            ItemKey fIn = extractFurnaceInputFromRecipeId(rid);
            if (fIn != null) {
                tokens = Collections.singletonList(new ParsedSigToken(fIn, null, 1, false));
            }
        }
        if (tokens.isEmpty()) return step;

        boolean[] usedTok = new boolean[tokens.size()];
        List<IngredientSpec> narrowedInputs = new ArrayList<>(step.inputs.size());
        boolean changed = false;
        for (IngredientSpec sp : step.inputs) {
            if (sp == null || sp.isProgrammedCircuit) {
                narrowedInputs.add(sp);
                continue;
            }
            ItemKey lockedKey = null;
            for (int ti = 0; ti < tokens.size(); ti++) {
                if (usedTok[ti]) continue;
                ParsedSigToken tok = tokens.get(ti);
                if (tok.key != null && tok.key.meta != ItemKey.WILDCARD_META && specAcceptsSigToken(sp, tok)) {
                    for (ItemKey alt : sp.alternatives) {
                        if (alt != null && alt.matches(tok.key) && alt.meta != ItemKey.WILDCARD_META) {
                            lockedKey = alt;
                            break;
                        }
                    }
                    if (lockedKey == null) lockedKey = tok.key;
                    usedTok[ti] = true;
                    break;
                }
            }
            if (lockedKey != null && (sp.alternatives.size() > 1 || !sp.alternatives.get(0).equals(lockedKey))) {
                String lbl = (lockedKey.displayName != null && !lockedKey.displayName.isEmpty())
                        ? lockedKey.displayName : sp.label;
                narrowedInputs.add(new IngredientSpec(
                        Collections.singletonList(lockedKey), sp.count, sp.nonConsumed,
                        sp.isProgrammedCircuit, sp.circuitNumber, lbl));
                changed = true;
            } else {
                narrowedInputs.add(sp);
            }
        }
        if (!changed) return step;
        List<IngredientSpec> narrowedGrid = step.craftingGrid;
        if (step.isCraftingRecipe() && !step.craftingGrid.isEmpty()) {
            narrowedGrid = new ArrayList<>(step.craftingGrid.size());
            for (IngredientSpec cell : step.craftingGrid) {
                if (cell == null || cell.alternatives.size() <= 1) {
                    narrowedGrid.add(cell);
                    continue;
                }
                IngredientSpec repl = cell;
                for (IngredientSpec ni : narrowedInputs) {
                    if (ni != null && ni.alternatives.size() == 1 && cell.accepts(ni.alternatives.get(0))) {
                        ItemKey lk = ni.alternatives.get(0);
                        repl = new IngredientSpec(Collections.singletonList(lk), 1, cell.nonConsumed,
                                cell.isProgrammedCircuit, cell.circuitNumber,
                                lk.displayName != null && !lk.displayName.isEmpty() ? lk.displayName : cell.label);
                        break;
                    }
                }
                narrowedGrid.add(repl);
            }
        }
        return new RecipeStep(
                step.recipeId, step.kind, step.machineId, step.minTier, step.requiredCircuit,
                step.requiredHeat, step.requiresCleanroom, step.isRecycle,
                step.outputChance, step.actualFluidOutputSlots, step.primaryOutputSlotIndex,
                step.durationTicks, narrowedInputs, narrowedGrid, step.shaped,
                step.primaryOutput, step.primaryOutputCount, step.extraOutputs, step.toolQualityScore);
    }

    /** 判断 {@code pin} 的机器部分是否与 {@code step.machineId} 匹配或兼容。 */
    public static boolean matchesMachine(RecipeStep step, String pin) {
        if (step == null || pin == null || pin.isEmpty()) return false;
        String mid = machineIdOf(pin);
        return !mid.isEmpty() && areCompatiblePinMachines(mid, step.machineId);
    }

    /** 判断 {@code step} 是否通过精确配方或机器类型匹配 {@code pin}。 */
    public static boolean matchesPinned(RecipeStep step, String pin) {
        return matchesExactRecipe(step, pin) || (!hasExplicitRecipeConstraint(pin) && matchesMachine(step, pin));
    }

    /**
     * 针对 {@code pin} 对候选配方排序的优先级等级（0=精确主配方匹配，1=同卡流体替代，2=仅机器匹配，3=未匹配）。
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

    /** 构建配方步骤的编程电路与关键区分原料简短可读摘要。 */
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
            // 保留前 2 项固体输入 + 末尾输入（在 GT 配方中通常为焊料或关键反应流体）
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
     * 将玩家点击的 NEI 配方卡片（机器 ID + 可选编程电路 + 槽位输入）匹配至候选集中最精确对应的 {@link RecipeStep}。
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
