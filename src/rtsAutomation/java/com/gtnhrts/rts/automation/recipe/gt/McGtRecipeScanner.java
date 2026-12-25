package com.gtnhrts.rts.automation.recipe.gt;

import com.gtnhrts.rts.api.plan.PlanSeverity;
import com.gtnhrts.rts.api.resource.FluidKey;
import com.gtnhrts.rts.api.resource.ItemKey;
import java.lang.reflect.*;
import java.util.*;

/** Sole optional GT/MC reflective adapter; every lookup is read-only and try/catch fail-closed. */
public final class McGtRecipeScanner implements GtRecipeScanner {
    private static final String RECIPE_MAP = "gregtech.api.recipes.RecipeMap";
    private static final String GT_RECIPE = "gregtech.api.util.GTRecipe";
    private static final String GT_UTILITY = "gregtech.api.util.GTUtility";
    private static final String ITEM_STACK = "net.minecraft.item.ItemStack";
    private static final String FLUID_STACK = "net.minecraftforge.fluids.FluidStack";
    private static final String ITEM = "net.minecraft.item.Item";

    @Override
    public GtRecipeSnapshot scan(GtReadContext ctx) {
        Objects.requireNonNull(ctx, "ctx");
        Scan scan = new Scan(ctx);
        GtCircuitTable circuits = scanCircuits(scan, ctx.limits().maxCircuitConfig());
        if (!circuits.available()) return new GtRecipeSnapshot(ctx.tick(), List.of(), scan.issues, circuits);
        Object recipeMaps = staticFieldQuiet(RECIPE_MAP, "ALL_RECIPE_MAPS");
        if (!(recipeMaps instanceof Map<?, ?> map)) {
            scan.issue(PlanSeverity.ERROR, "gt_api_incompatible", "gt.recipe",
                    Map.of("sample", "RecipeMap.ALL_RECIPE_MAPS"));
            return new GtRecipeSnapshot(ctx.tick(), List.of(), scan.issues, GtCircuitTable.unavailable());
        }
        List<Map.Entry<?, ?>> entries = new ArrayList<>(map.entrySet());
        entries.sort(Comparator.comparing(e -> String.valueOf(e.getKey())));
        List<GtMapScan> maps = new ArrayList<>();
        for (Map.Entry<?, ?> entry : entries) {
            String registeredName = entry.getKey() instanceof String s ? s : String.valueOf(entry.getKey());
            String mapKey = GtRecipeMapper.mapKeyOf(registeredName);
            if (entry.getValue() == null) {
                scan.issue(PlanSeverity.ERROR, "map_scan_failed", mapKey, Map.of("sample", registeredName));
                continue;
            }
            Object listObj = invokeQuiet(entry.getValue(), "getRecipeList", new Class<?>[0]);
            if (!(listObj instanceof List<?> recipes)) {
                listObj = fieldQuiet(entry.getValue(), "mRecipeList");
            }
            if (!(listObj instanceof List<?> recipes)) {
                scan.issue(PlanSeverity.ERROR, "map_scan_failed", mapKey, Map.of("sample", registeredName));
                continue;
            }
            List<GtRawRecipe> raws = new ArrayList<>();
            int index = 0;
            for (Object recipe : recipes) {
                if (recipe == null) { index++; continue; }
                try {
                    GtRawRecipe raw = parseRecipe(recipe, mapKey + "#" + index, scan, mapKey);
                    if (raw != null) raws.add(raw);
                } catch (Throwable failure) {
                    if (failure instanceof ThreadDeath td) throw td;
                    scan.issue(PlanSeverity.WARN, "unreadable_input", mapKey,
                            Map.of("sample", mapKey + "#" + index));
                }
                index++;
            }
            maps.add(new GtMapScan(registeredName, raws));
        }
        List<GtRawRecipe> al = scanAssemblyLine(scan);
        if (al != null) maps.add(new GtMapScan("gt.recipe.assemblyline", al));
        maps.sort(Comparator.comparing(GtMapScan::registeredName));
        applyIssueLimit(scan);
        return new GtRecipeSnapshot(ctx.tick(), maps, List.copyOf(scan.issues), circuits);
    }

    private static GtCircuitTable scanCircuits(Scan scan, int maxCircuitConfig) {
        Map<ItemKey, Integer> entries = new LinkedHashMap<>();
        for (int config = 1; config <= maxCircuitConfig; config++) {
            try {
                Object stack = invokeStaticQuiet(GT_UTILITY, "getIntegratedCircuit", new Class<?>[]{int.class}, config);
                ItemKey key = stackKey(stack);
                if (key != null) entries.put(key, config);
            } catch (Throwable failure) {
                if (failure instanceof ThreadDeath td) throw td;
                scan.issue(PlanSeverity.ERROR, "gt_api_incompatible", "gt.recipe",
                        Map.of("sample", "GTUtility.getIntegratedCircuit"));
                return GtCircuitTable.unavailable();
            }
        }
        if (entries.isEmpty()) {
            scan.issue(PlanSeverity.INFO, "circuit_table_unavailable", "gt.recipe",
                    Map.of("sample", "integratedCircuit"));
            return GtCircuitTable.unavailable();
        }
        return GtCircuitTable.ofEntries(entries);
    }

    private static List<GtRawRecipe> scanAssemblyLine(Scan scan) {
        try {
            Class<?> alClass = Class.forName("gregtech.api.util.GTRecipe$RecipeAssemblyLine", false,
                    McGtRecipeScanner.class.getClassLoader());
            Field field = findField(alClass, "sAssemblylineRecipes");
            field.setAccessible(true);
            Object value = field.get(null);
            if (!(value instanceof List<?> entries)) throw new IllegalStateException("not a list");
            List<GtRawRecipe> out = new ArrayList<>();
            int index = 0;
            for (Object wrapper : entries) {
                Object recipe = wrapper;
                if (wrapper != null && wrapper.getClass().getName().contains("RecipeAssemblyLine")) {
                    Object inner = fieldQuiet(wrapper, "mRecipe");
                    if (inner != null) recipe = inner;
                }
                if (recipe != null) {
                    try {
                        GtRawRecipe raw = parseRecipe(recipe, "assemblyline#" + index, scan, "assemblyline");
                        if (raw != null) out.add(raw);
                    } catch (Throwable failure) {
                        if (failure instanceof ThreadDeath td) throw td;
                        scan.issue(PlanSeverity.WARN, "unreadable_input", "assemblyline",
                                Map.of("sample", "assemblyline#" + index));
                    }
                }
                index++;
            }
            return out;
        } catch (Throwable failure) {
            if (failure instanceof ThreadDeath td) throw td;
            scan.issue(PlanSeverity.WARN, "assemblyline_unavailable", "assemblyline",
                    Map.of("sample", "sAssemblylineRecipes"));
            return null;
        }
    }

    private static GtRawRecipe parseRecipe(Object recipe, String sample, Scan scan, String mapKey) throws Exception {
        List<Object> inStacks = objectList(field(recipe, "mInputs"));
        List<Object> outStacks = objectList(field(recipe, "mOutputs"));
        List<Object> inFluids = objectList(fieldQuiet(recipe, "mFluidInputs"));
        List<Object> outFluids = objectList(fieldQuiet(recipe, "mFluidOutputs"));
        Object altObj = fieldQuiet(recipe, "mAltFluidInputs");
        List<List<GtRawFluidStack>> altFluids = new ArrayList<>();
        if (altObj instanceof Object[] groups) {
            for (Object group : groups) {
                List<GtRawFluidStack> alternatives = new ArrayList<>();
                for (Object fluid : objectList(group)) {
                    GtRawFluidStack converted = fluidStack(fluid);
                    if (converted != null) alternatives.add(converted);
                }
                altFluids.add(alternatives);
            }
        } else if (altObj instanceof List<?> groups) {
            for (Object group : groups) {
                List<GtRawFluidStack> alternatives = new ArrayList<>();
                for (Object fluid : objectList(group)) {
                    GtRawFluidStack converted = fluidStack(fluid);
                    if (converted != null) alternatives.add(converted);
                }
                altFluids.add(alternatives);
            }
        }
        boolean nbtSensitive = false;
        List<GtRawItemStack> itemInputs = new ArrayList<>();
        for (Object stack : inStacks) {
            ItemKey key = stackKey(stack);
            if (key == null) { nbtSensitive = hasNbt(stack); continue; }
            itemInputs.add(new GtRawItemStack(key, stackCount(stack)));
        }
        List<GtRawItemStack> itemOutputs = new ArrayList<>();
        for (Object stack : outStacks) {
            ItemKey key = stackKey(stack);
            if (key == null) { nbtSensitive = hasNbt(stack); continue; }
            itemOutputs.add(new GtRawItemStack(key, stackCount(stack)));
        }
        List<GtRawFluidStack> fluidInputs = new ArrayList<>();
        for (Object fluid : inFluids) {
            GtRawFluidStack converted = fluidStack(fluid);
            if (converted != null) fluidInputs.add(converted);
            else nbtSensitive = true;
        }
        List<GtRawFluidStack> fluidOutputs = new ArrayList<>();
        for (Object fluid : outFluids) {
            GtRawFluidStack converted = fluidStack(fluid);
            if (converted != null) fluidOutputs.add(converted);
            else nbtSensitive = true;
        }
        List<GtRawSpecialSlot> specials = new ArrayList<>();
        Object specialObj = fieldQuiet(recipe, "mSpecialItems");
        for (Object stack : objectList(specialObj)) {
            ItemKey key = stackKey(stack);
            if (key != null) specials.add(new GtRawSpecialSlot(List.of(key)));
            else nbtSensitive = true;
        }
        int specialValue = intFieldQuiet(recipe, "mSpecialValue", 0);
        long euT = longFieldQuiet(recipe, "mEUt", 0L);
        int duration = intFieldQuiet(recipe, "mDuration", 0);
        boolean enabled = boolFieldQuiet(recipe, "mEnabled", true);
        boolean hidden = boolFieldQuiet(recipe, "mHidden", false);
        boolean fake = boolFieldQuiet(recipe, "mFakeRecipe", false);
        return new GtRawRecipe(sample, itemInputs, intArray(recipe, "mInputChances"),
                fluidInputs, altFluids, intArray(recipe, "mFluidInputChances"),
                itemOutputs, intArray(recipe, "mOutputChances"),
                fluidOutputs, intArray(recipe, "mFluidOutputChances"), specials,
                specialValue, euT, duration, enabled, hidden, fake, nbtSensitive);
    }

    private static boolean hasNbt(Object stack) {
        if (stack == null) return false;
        Object tag = invokeQuiet(stack, "getTagCompound", new Class<?>[0]);
        return tag != null;
    }

    private static List<Integer> intArray(Object target, String name) {
        Object value = fieldQuiet(target, name);
        return new ArrayList<>(objectInts(value));
    }
    private static List<Integer> objectInts(Object value) {
        if (value instanceof int[] values) {
            List<Integer> list = new ArrayList<>();
            for (int v : values) list.add(v);
            return list;
        }
        return List.of();
    }
    private static List<Object> objectList(Object value) {
        if (value == null) return List.of();
        if (value instanceof Object[] array) return Arrays.asList(array);
        if (value instanceof List<?> list) return new ArrayList<>(list);
        return List.of(value);
    }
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
            int meta = 0;
            Object md = invokeQuiet(stack, "getItemDamage", new Class<?>[0]);
            if (md instanceof Number n) meta = n.intValue();
            else {
                Object damage = fieldQuiet(stack, "itemDamage");
                if (damage instanceof Number n) meta = n.intValue();
            }
            return new ItemKey(id, Math.max(0, Math.min(32767, meta)), "");
        } catch (Throwable failure) {
            if (failure instanceof ThreadDeath td) throw td;
            return null;
        }
    }
    private static int stackCount(Object stack) {
        Object count = fieldQuiet(stack, "stackSize");
        return count instanceof Number n ? n.intValue() : 0;
    }
    private static GtRawFluidStack fluidStack(Object fluid) {
        if (fluid == null) return null;
        try {
            Object inner = invokeQuiet(fluid, "getFluid", new Class<?>[0]);
            if (inner == null) return null;
            Object name = fieldQuiet(inner, "name");
            if (!(name instanceof String s) || s.isBlank()) return null;
            Object amount = fieldQuiet(fluid, "amount");
            int mb = amount instanceof Number n ? n.intValue() : 0;
            return new GtRawFluidStack(new FluidKey(s, ""), mb);
        } catch (Throwable failure) {
            return null;
        }
    }
    private static Object staticFieldQuiet(String className, String name) {
        try {
            Class<?> cls = Class.forName(className, false, McGtRecipeScanner.class.getClassLoader());
            Field field = findField(cls, name);
            field.setAccessible(true);
            return field.get(null);
        } catch (Throwable failure) {
            return null;
        }
    }
    private static Object fieldQuiet(Object target, String name) {
        if (target == null) return null;
        try {
            Field field = findField(target.getClass(), name);
            field.setAccessible(true);
            return field.get(target);
        } catch (Throwable failure) {
            return null;
        }
    }
    private static Object field(Object target, String name) throws Exception {
        Field field = findField(target.getClass(), name);
        field.setAccessible(true);
        return field.get(target);
    }
    private static int intFieldQuiet(Object target, String name, int fallback) {
        Object value = fieldQuiet(target, name);
        return value instanceof Number n ? n.intValue() : fallback;
    }
    private static long longFieldQuiet(Object target, String name, long fallback) {
        Object value = fieldQuiet(target, name);
        return value instanceof Number n ? n.longValue() : fallback;
    }
    private static boolean boolFieldQuiet(Object target, String name, boolean fallback) {
        Object value = fieldQuiet(target, name);
        return value instanceof Boolean b ? b : fallback;
    }
    private static Object invokeQuiet(Object target, String name, Class<?>[] params, Object... args) {
        try {
            Method method = findMethod(target.getClass(), name, params);
            method.setAccessible(true);
            return method.invoke(target, args);
        } catch (Throwable failure) {
            return null;
        }
    }
    private static Object invokeStaticQuiet(String className, String name, Class<?>[] params, Object... args) {
        try {
            Class<?> cls = Class.forName(className, false, McGtRecipeScanner.class.getClassLoader());
            Method method = findMethod(cls, name, params);
            method.setAccessible(true);
            return method.invoke(null, args);
        } catch (Throwable failure) {
            return null;
        }
    }
    private static Method findMethod(Class<?> type, String name, Class<?>[] params) throws NoSuchMethodException {
        Class<?> current = type;
        while (current != null) {
            try { return current.getDeclaredMethod(name, params); } catch (NoSuchMethodException ignored) { current = current.getSuperclass(); }
        }
        throw new NoSuchMethodException(name);
    }
    private static Field findField(Class<?> type, String name) throws NoSuchFieldException {
        Class<?> current = type;
        while (current != null) {
            try { return current.getDeclaredField(name); } catch (NoSuchFieldException ignored) { current = current.getSuperclass(); }
        }
        throw new NoSuchFieldException(name);
    }

    private static final class Scan {
        final GtReadContext ctx;
        final List<GtScanIssue> issues = new ArrayList<>();
        int droppedIssues;
        boolean overflow;
        Scan(GtReadContext ctx) { this.ctx = ctx; }
        void issue(PlanSeverity severity, String reason, String mapKey, Map<String, Object> args) {
            if (issues.size() >= ctx.limits().maxIssues()) { overflow = true; droppedIssues++; return; }
            issues.add(GtRecipeDiagnostics.issue(severity, reason, mapKey, args));
        }
    }
    private static void applyIssueLimit(Scan scan) {
        if (!scan.overflow) return;
        int max = scan.ctx.limits().maxIssues();
        int total = scan.issues.size() + scan.droppedIssues;
        if (scan.issues.size() >= max) scan.issues.remove(scan.issues.size() - 1);
        scan.issues.add(GtRecipeDiagnostics.issue(PlanSeverity.ERROR, "limit_exceeded", "gt.recipe",
                Map.of("count", total, "limit", max)));
    }
}
