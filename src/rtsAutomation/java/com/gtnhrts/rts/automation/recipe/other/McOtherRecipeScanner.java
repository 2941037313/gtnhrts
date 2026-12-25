package com.gtnhrts.rts.automation.recipe.other;

import com.gtnhrts.rts.api.plan.PlanSeverity;
import com.gtnhrts.rts.api.recipe.*;
import com.gtnhrts.rts.api.resource.FluidKey;
import com.gtnhrts.rts.api.resource.ItemKey;
import java.lang.reflect.*;
import java.util.*;

/**
 * Sole optional-mod adapter. It is read-only, reflection-only, whitelist-bound and fail-closed.
 * GT special maps are mapped best-effort; other optional sources are probed but never fabricated.
 */
public final class McOtherRecipeScanner implements OtherRecipeScanner {
    private static final String RECIPE_MAP = "gregtech.api.recipes.RecipeMap";
    private static final String ITEM = "net.minecraft.item.Item";

    @Override
    public OtherRecipeSnapshot scan(OtherReadContext ctx) {
        if (ctx == null) throw new IllegalArgumentException("ctx must not be null");
        Scan scan = new Scan(ctx);
        Map<?, ?> recipeMaps = staticFieldQuiet(RECIPE_MAP, "ALL_RECIPE_MAPS") instanceof Map<?, ?> m ? m : null;
        List<OtherSourceStatus> statuses = new ArrayList<>();
        for (OtherSourceTable.Entry entry : OtherSourceTable.all()) {
            switch (entry.sourceId()) {
                case "gt.cokeoven", "gt.industrialcokeoven", "chisel", "cauldron" ->
                        statuses.add(scanGtSpecial(entry, recipeMaps, scan));
                default -> statuses.add(probeOptional(entry, scan));
            }
        }
        applyIssueLimit(scan);
        scan.issues.sort(Comparator.comparing(OtherScanIssue::sourceId).thenComparing(OtherScanIssue::messageKey)
                .thenComparing(i -> OtherRecipeDiagnostics.argsCanonical(i.args())));
        return new OtherRecipeSnapshot(ctx.tick(), scan.raws, List.copyOf(scan.issues), statuses);
    }

    private static OtherSourceStatus scanGtSpecial(OtherSourceTable.Entry entry, Map<?, ?> maps, Scan scan) {
        String sourceId = entry.sourceId();
        String registeredName = switch (sourceId) {
            case "gt.cokeoven" -> "gt.recipe.cokeoven";
            case "gt.industrialcokeoven" -> "gt.recipe.industrialcokeoven";
            case "chisel" -> "gt.recipe.industrialchisel";
            case "cauldron" -> "gt.recipe.cauldron";
            default -> null;
        };
        if (maps == null) {
            scan.issue(PlanSeverity.WARN, "provider_unavailable", sourceId, Map.of("sample", RECIPE_MAP));
            return OtherSourceStatus.unavailable(sourceId, entry.apiMode(), "provider_unavailable", "unverified");
        }
        Object manager = maps.get(registeredName);
        if (manager == null) {
            scan.issue(PlanSeverity.WARN, "source_unavailable", sourceId, Map.of("sample", registeredName));
            return OtherSourceStatus.unavailable(sourceId, entry.apiMode(), "source_unavailable", "unverified");
        }
        Object listObj = invokeQuiet(manager, "getRecipeList", new Class<?>[0]);
        if (listObj == null) listObj = fieldQuiet(manager, "mRecipeList");
        if (!(listObj instanceof List<?> recipes)) {
            scan.issue(PlanSeverity.WARN, "api_mismatch", sourceId, Map.of("sample", registeredName));
            return OtherSourceStatus.unavailable(sourceId, entry.apiMode(), "api_mismatch", "unverified");
        }
        int index = 0;
        for (Object recipe : recipes) {
            if (recipe == null) { index++; continue; }
            try {
                OtherRawRecipe raw = parseGtRecipe(entry, recipe, registeredName + "#" + index, scan);
                if (raw != null) scan.raws.add(raw);
            } catch (Throwable failure) {
                if (failure instanceof ThreadDeath td) throw td;
                scan.issue(PlanSeverity.WARN, "unreadable_input", sourceId,
                        Map.of("sample", registeredName + "#" + index));
            }
            index++;
        }
        return OtherSourceStatus.available(sourceId, entry.apiMode(), "reflection_probe");
    }

    private static OtherRawRecipe parseGtRecipe(OtherSourceTable.Entry entry, Object recipe,
            String sample, Scan scan) throws Exception {
        String sourceId = entry.sourceId();
        List<Object> inStacks = objects(fieldQuiet(recipe, "mInputs"));
        List<Object> outStacks = objects(fieldQuiet(recipe, "mOutputs"));
        List<Object> inFluids = objects(fieldQuiet(recipe, "mFluidInputs"));
        List<Object> outFluids = objects(fieldQuiet(recipe, "mFluidOutputs"));
        Object altFluidObj = fieldQuiet(recipe, "mAltFluidInputs");
        if (altFluidObj instanceof Object[] arr && arr.length > 0) {
            scan.issue(PlanSeverity.WARN, "unverified", sourceId, Map.of("sample", sample));
            return null;
        }
        List<Integer> inChances = ints(fieldQuiet(recipe, "mInputChances"));
        List<Integer> inFluidChances = ints(fieldQuiet(recipe, "mFluidInputChances"));
        List<Integer> outChances = ints(fieldQuiet(recipe, "mOutputChances"));
        List<Integer> outFluidChances = ints(fieldQuiet(recipe, "mFluidOutputChances"));
        if ((!inChances.isEmpty() && inChances.size() != inStacks.size())
                || (!inFluidChances.isEmpty() && inFluidChances.size() != inFluids.size())
                || (!outChances.isEmpty() && outChances.size() != outStacks.size())
                || (!outFluidChances.isEmpty() && outFluidChances.size() != outFluids.size())) {
            scan.issue(PlanSeverity.WARN, "chance_mismatch", sourceId, Map.of("sample", sample));
            return null;
        }
        List<OtherRawInput> inputs = new ArrayList<>();
        for (int i = 0; i < inStacks.size(); i++) {
            ItemKey key = stackKey(inStacks.get(i));
            if (key == null) { scan.issue(PlanSeverity.WARN, "unreadable_input", sourceId, Map.of("sample", sample)); return null; }
            inputs.add(new OtherRawInput(List.of(key), List.of(), stackCount(inStacks.get(i)),
                    IngredientUse.CONSUME, chance(inChances, i), 0, 0));
        }
        for (int i = 0; i < inFluids.size(); i++) {
            FluidKey key = fluidKey(inFluids.get(i));
            int amount = fluidAmount(inFluids.get(i));
            if (key == null || amount <= 0) { scan.issue(PlanSeverity.WARN, "unreadable_input", sourceId, Map.of("sample", sample)); return null; }
            inputs.add(new OtherRawInput(List.of(), List.of(key), amount, IngredientUse.CONSUME,
                    chance(inFluidChances, i), 0, 0));
        }
        List<Object> specials = objects(fieldQuiet(recipe, "mSpecialItems"));
        if (!specials.isEmpty()) {
            if ("chisel".equals(sourceId)) {
                scan.issue(PlanSeverity.WARN, "tool_semantics_unverified", sourceId, Map.of("sample", sample));
                return null;
            }
            for (Object special : specials) {
                ItemKey key = stackKey(special);
                if (key == null) { scan.issue(PlanSeverity.WARN, "unreadable_input", sourceId, Map.of("sample", sample)); return null; }
                inputs.add(new OtherRawInput(List.of(key), List.of(), 0, IngredientUse.CATALYST, 0, 0, 0));
            }
        }
        List<OtherRawOutput> rawOutputs = new ArrayList<>();
        List<Integer> rawChances = new ArrayList<>();
        for (int i = 0; i < outStacks.size(); i++) {
            ItemKey key = stackKey(outStacks.get(i));
            int count = stackCount(outStacks.get(i));
            if (key == null || count <= 0) { scan.issue(PlanSeverity.WARN, "unreadable_input", sourceId, Map.of("sample", sample)); return null; }
            int code = chance(outChances, i);
            rawOutputs.add(new OtherRawOutput(key, null, count, code, OutputRole.EXTRA));
            rawChances.add(code);
        }
        for (int i = 0; i < outFluids.size(); i++) {
            FluidKey key = fluidKey(outFluids.get(i));
            int amount = fluidAmount(outFluids.get(i));
            if (key == null || amount <= 0) { scan.issue(PlanSeverity.WARN, "unreadable_input", sourceId, Map.of("sample", sample)); return null; }
            int code = chance(outFluidChances, i);
            rawOutputs.add(new OtherRawOutput(null, key, amount, code, OutputRole.EXTRA));
            rawChances.add(code);
        }
        if (rawOutputs.isEmpty()) {
            scan.issue(PlanSeverity.WARN, "empty_output", sourceId, Map.of("sample", sample));
            return null;
        }
        int primary = -1;
        for (int i = 0; i < rawChances.size(); i++) {
            int code = rawChances.get(i);
            if (code == 0 || code == 10_000) { primary = i; break; }
        }
        if (primary < 0) primary = 0;
        List<OtherRawOutput> outputs = new ArrayList<>();
        for (int i = 0; i < rawOutputs.size(); i++) {
            OtherRawOutput out = rawOutputs.get(i);
            outputs.add(new OtherRawOutput(out.item(), out.fluid(), out.count(), out.chanceCode(),
                    i == primary ? OutputRole.PRIMARY : OutputRole.EXTRA));
        }
        int duration = intField(recipe, "mDuration", 0);
        if (!"cauldron".equals(sourceId) && duration <= 0) {
            scan.issue(PlanSeverity.WARN, "missing_duration", sourceId, Map.of("sample", sample));
            return null;
        }
        if ("cauldron".equals(sourceId) && duration < 0) {
            scan.issue(PlanSeverity.WARN, "invalid_duration", sourceId, Map.of("sample", sample));
            return null;
        }
        long euT = longField(recipe, "mEUt", 0L);
        RecipeConditions conditions;
        switch (sourceId) {
            case "gt.cokeoven" -> conditions = new RecipeConditions(0, 0, false, -1, List.of(),
                    Set.of("gt.cokeoven"), true, false);
            case "gt.industrialcokeoven" -> {
                int tier = tierFor(euT);
                if (tier < 0) { scan.issue(PlanSeverity.WARN, "tier_out_of_range", sourceId, Map.of("sample", sample)); return null; }
                conditions = new RecipeConditions(tier, 0, false, -1, List.of(),
                        Set.of("gt.industrialcokeoven"), true, true);
            }
            case "chisel" -> {
                int tier = tierFor(euT);
                if (tier < 0) { scan.issue(PlanSeverity.WARN, "tier_out_of_range", sourceId, Map.of("sample", sample)); return null; }
                conditions = new RecipeConditions(tier, 0, false, -1, List.of(),
                        Set.of("gt.industrialchisel"), false, false);
            }
            default -> conditions = new RecipeConditions(0, 0, false, -1, List.of(),
                    Set.of("cauldron"), false, false);
        }
        return new OtherRawRecipe(sourceId, entry.machineGroup(), RecipeKind.MACHINE, inputs, outputs,
                duration, conditions, null, Set.of(), Map.of(), OtherRawRecipe.VERIFIED);
    }

    private static int tierFor(long euT) {
        if (euT <= 0L) return 0;
        long[] tiers = {32L, 128L, 512L, 2048L, 8192L, 32_768L, 131_072L, 524_288L, 2_097_152L};
        for (int i = 0; i < tiers.length; i++) if (euT <= tiers[i]) return i + 1;
        return -1;
    }

    private static OtherSourceStatus probeOptional(OtherSourceTable.Entry entry, Scan scan) {
        String sourceId = entry.sourceId();
        for (String target : entry.requiredTargets()) {
            Probe probe = probe(target);
            if (probe == Probe.MISSING_CLASS) {
                scan.issue(PlanSeverity.WARN, "provider_unavailable", sourceId, Map.of("sample", target));
                return OtherSourceStatus.unavailable(sourceId, entry.apiMode(), "provider_unavailable", "unverified");
            }
            if (probe == Probe.MISSING_MEMBER) {
                scan.issue(PlanSeverity.WARN, "api_mismatch", sourceId, Map.of("sample", target));
                return OtherSourceStatus.unavailable(sourceId, entry.apiMode(), "api_mismatch", "unverified");
            }
        }
        // Presence/signature probes passed, but extraction from these optional mod APIs is not
        // verified in this package; fail closed instead of guessing fields or emitting fake recipes.
        scan.issue(PlanSeverity.WARN, "api_mismatch", sourceId,
                Map.of("sample", "extraction_unverified:" + sourceId));
        return OtherSourceStatus.unavailable(sourceId, entry.apiMode(), "api_mismatch", "unverified");
    }

    private enum Probe { OK, MISSING_CLASS, MISSING_MEMBER }
    private static Probe probe(String target) {
        int hash = target.indexOf('#');
        String className = hash < 0 ? target : target.substring(0, hash);
        String member = hash < 0 ? "" : target.substring(hash + 1);
        Class<?> type;
        try {
            type = Class.forName(className, false, McOtherRecipeScanner.class.getClassLoader());
        } catch (Throwable failure) {
            return Probe.MISSING_CLASS;
        }
        if (member.isEmpty()) return Probe.OK;
        Class<?> current = type;
        while (current != null) {
            for (Field field : current.getDeclaredFields()) if (field.getName().equals(member)) return Probe.OK;
            for (Method method : current.getDeclaredMethods()) if (method.getName().equals(member)) return Probe.OK;
            current = current.getSuperclass();
        }
        return Probe.MISSING_MEMBER;
    }

    private static List<Object> objects(Object value) {
        if (value == null) return List.of();
        if (value instanceof Object[] array) return Arrays.asList(array);
        if (value instanceof List<?> list) return new ArrayList<>(list);
        return List.of(value);
    }
    private static List<Integer> ints(Object value) {
        if (!(value instanceof int[] array)) return List.of();
        List<Integer> out = new ArrayList<>();
        for (int v : array) out.add(v);
        return out;
    }
    private static int chance(List<Integer> list, int index) { return list.isEmpty() ? 0 : list.get(index); }
    private static ItemKey stackKey(Object stack) {
        if (stack == null) return null;
        try {
            if (invokeQuiet(stack, "getTagCompound", new Class<?>[0]) != null) return null;
            Object item = invokeQuiet(stack, "getItem", new Class<?>[0]);
            if (item == null) return null;
            Object registry = staticFieldQuiet(ITEM, "itemRegistry");
            if (!(registry instanceof Map<?, ?> map)) return null;
            String id = null;
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (entry.getValue() == item && entry.getKey() instanceof String s) { id = s; break; }
            }
            if (id == null) return null;
            Object damage = fieldQuiet(stack, "itemDamage");
            int meta = damage instanceof Number n ? n.intValue() : 0;
            if (meta < 0 || meta > 32767) return null;
            return new ItemKey(id, meta, "");
        } catch (Throwable failure) {
            if (failure instanceof ThreadDeath td) throw td;
            return null;
        }
    }
    private static int stackCount(Object stack) {
        Object count = fieldQuiet(stack, "stackSize");
        return count instanceof Number n ? n.intValue() : 0;
    }
    private static FluidKey fluidKey(Object stack) {
        if (stack == null) return null;
        try {
            if (fieldQuiet(stack, "tag") != null) return null;
            Object fluid = invokeQuiet(stack, "getFluid", new Class<?>[0]);
            if (fluid == null) return null;
            Object name = fieldQuiet(fluid, "name");
            if (!(name instanceof String s) || s.isBlank()) {
                name = invokeQuiet(fluid, "getName", new Class<?>[0]);
            }
            return name instanceof String s && !s.isBlank() ? new FluidKey(s, "") : null;
        } catch (Throwable failure) {
            return null;
        }
    }
    private static int fluidAmount(Object stack) {
        Object amount = fieldQuiet(stack, "amount");
        return amount instanceof Number n ? n.intValue() : 0;
    }
    private static Object staticFieldQuiet(String className, String name) {
        try {
            Class<?> type = Class.forName(className, false, McOtherRecipeScanner.class.getClassLoader());
            Class<?> current = type;
            while (current != null) {
                try {
                    Field field = current.getDeclaredField(name);
                    field.setAccessible(true);
                    return field.get(null);
                } catch (NoSuchFieldException ignored) { current = current.getSuperclass(); }
            }
        } catch (Throwable failure) {
            if (failure instanceof ThreadDeath td) throw td;
        }
        return null;
    }
    private static Object fieldQuiet(Object target, String name) {
        if (target == null) return null;
        try {
            Class<?> type = target.getClass();
            Class<?> current = type;
            while (current != null) {
                try {
                    Field field = current.getDeclaredField(name);
                    field.setAccessible(true);
                    return field.get(target);
                } catch (NoSuchFieldException ignored) { current = current.getSuperclass(); }
            }
        } catch (Throwable failure) {
            if (failure instanceof ThreadDeath td) throw td;
        }
        return null;
    }
    private static Object invokeQuiet(Object target, String name, Class<?>[] params) {
        if (target == null) return null;
        try {
            Class<?> current = target.getClass();
            while (current != null) {
                try {
                    Method method = current.getDeclaredMethod(name, params);
                    method.setAccessible(true);
                    return method.invoke(target);
                } catch (NoSuchMethodException ignored) { current = current.getSuperclass(); }
            }
        } catch (Throwable failure) {
            if (failure instanceof ThreadDeath td) throw td;
        }
        return null;
    }
    private static int intField(Object target, String name, int fallback) {
        Object value = fieldQuiet(target, name);
        return value instanceof Number n ? n.intValue() : fallback;
    }
    private static long longField(Object target, String name, long fallback) {
        Object value = fieldQuiet(target, name);
        return value instanceof Number n ? n.longValue() : fallback;
    }
    private static void applyIssueLimit(Scan scan) {
        if (!scan.overflow) return;
        int max = scan.ctx.limits().maxIssues();
        int total = scan.issues.size() + scan.dropped;
        if (scan.issues.size() >= max) scan.issues.remove(scan.issues.size() - 1);
        scan.issues.add(OtherRecipeDiagnostics.issue(PlanSeverity.ERROR, "limit_exceeded", "other",
                Map.of("count", total, "limit", max)));
    }

    private static final class Scan {
        final OtherReadContext ctx;
        final List<OtherRawRecipe> raws = new ArrayList<>();
        final List<OtherScanIssue> issues = new ArrayList<>();
        int dropped;
        boolean overflow;
        Scan(OtherReadContext ctx) { this.ctx = ctx; }
        void issue(PlanSeverity severity, String reason, String sourceId, Map<String, Object> args) {
            if (issues.size() >= ctx.limits().maxIssues()) { overflow = true; dropped++; return; }
            issues.add(OtherRecipeDiagnostics.issue(severity, reason, sourceId, args));
        }
    }
}
