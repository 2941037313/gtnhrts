package com.gtnhrts.rts.automation.recipe.vanilla;

import com.gtnhrts.rts.api.plan.PlanSeverity;
import com.gtnhrts.rts.api.resource.ItemKey;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.*;

/**
 * Read-only reflective adapter for vanilla/Forge registries and optional IC2 managers.
 * MC/IC2 classes are never initialized eagerly; every registry/entry access is try/catch isolated.
 */
public final class McVanillaRecipeScanner implements VanillaRecipeScanner {
    private static final String CM = "net.minecraft.item.crafting.CraftingManager";
    private static final String SHAPED = "net.minecraft.item.crafting.ShapedRecipes";
    private static final String SHAPELESS = "net.minecraft.item.crafting.ShapelessRecipes";
    private static final String FORGE_SHAPED = "net.minecraftforge.oredict.ShapedOreRecipe";
    private static final String FORGE_SHAPELESS = "net.minecraftforge.oredict.ShapelessOreRecipe";
    private static final String STACK = "net.minecraft.item.ItemStack";
    private static final String ITEM = "net.minecraft.item.Item";
    private static final Map<String, String> IC2_FIELDS = new LinkedHashMap<>();
    private static final CraftingIngredientResolver CRAFTING_INPUTS =
            new CraftingIngredientResolver(new CraftingBackend());
    private static volatile boolean oreDictionaryResolved;
    private static volatile Class<?> oreDictionaryClass;
    static {
        IC2_FIELDS.put("macerator", "macerator");
        IC2_FIELDS.put("compressor", "compressor");
        IC2_FIELDS.put("extractor", "extractor");
        IC2_FIELDS.put("ore_washer", "oreWasher");
        IC2_FIELDS.put("centrifuge", "centrifuge");
        IC2_FIELDS.put("metal_former", "metalFormer");
        IC2_FIELDS.put("block_cutter", "blockCutter");
    }

    @Override
    public VanillaRecipeSnapshot scan(RecipeReadContext ctx) {
        Objects.requireNonNull(ctx, "ctx");
        Scan scan = new Scan(ctx);
        scanCrafting(scan);
        scanFurnace(scan);
        scanIc2(scan);
        if (scan.overflow && scan.issues.size() < ctx.limits().maxIssues() + 1) {
            scan.issues.add(VanillaRecipeDiagnostics.issue(PlanSeverity.ERROR, "limit_exceeded", "vanilla",
                    Map.of("limit", ctx.limits().maxIssues())));
        }
        return new VanillaRecipeSnapshot(ctx.tick(), scan.crafting, scan.custom, scan.furnace,
                scan.fuels, scan.ic2, scan.issues);
    }

    private static void scanCrafting(Scan scan) {
        try {
            Class<?> managerClass = cls(CM);
            Object manager = staticField(managerClass, "instance");
            Object listObject = invoke(manager, "getRecipeList");
            if (!(listObject instanceof List<?> list)) {
                scan.issue(PlanSeverity.ERROR, "scan_failed", VanillaRecipeDiagnostics.VANILLA_CRAFTING,
                        Map.of("sample", "craftingManager"));
                return;
            }
            for (Object recipe : list) {
                try {
                    if (recipe == null) continue;
                    String className = recipe.getClass().getName();
                    if (SHAPED.equals(className)) {
                        RawCraftingEntry entry = parseShaped(scan, recipe, false);
                        if (entry != null) scan.crafting.add(entry);
                    } else if (SHAPELESS.equals(className)) {
                        RawCraftingEntry entry = parseShapeless(scan, recipe);
                        if (entry != null) scan.crafting.add(entry);
                    } else if (FORGE_SHAPED.equals(className)) {
                        RawCraftingEntry entry = parseShaped(scan, recipe, true);
                        if (entry != null) scan.crafting.add(entry);
                    } else if (FORGE_SHAPELESS.equals(className)) {
                        RawCraftingEntry entry = parseForgeShapeless(scan, recipe);
                        if (entry != null) scan.crafting.add(entry);
                    } else {
                        // Fail closed: arbitrary IRecipe static/dynamic output cannot be proven without
                        // constructing live input stacks; do not fabricate custom recipes.
                        parseCustom(scan, recipe);
                    }
                } catch (Throwable failure) {
                    if (failure instanceof ThreadDeath td) throw td;
                    scan.issue(PlanSeverity.WARN, "unreadable_input", VanillaRecipeDiagnostics.VANILLA_CRAFTING,
                            Map.of("sample", recipe.getClass().getSimpleName()));
                }
            }
        } catch (Throwable failure) {
            if (failure instanceof ThreadDeath td) throw td;
            scan.issue(PlanSeverity.ERROR, "scan_failed", VanillaRecipeDiagnostics.VANILLA_CRAFTING,
                    Map.of("sample", "CraftingManager"));
        }
    }

    private static RawCraftingEntry parseShaped(Scan scan, Object recipe, boolean forge) throws Exception {
        Object outputStack = invoke(recipe, "getRecipeOutput");
        if (outputStack == null) {
            scan.issue(PlanSeverity.WARN, "empty_output", VanillaRecipeDiagnostics.VANILLA_CRAFTING,
                    Map.of("sample", "shaped"));
            return null;
        }
        ItemKey output = outputKey(outputStack);
        int outputCount = stackCount(outputStack);
        if (output == null || outputCount <= 0) {
            scan.issue(PlanSeverity.WARN, "empty_output", VanillaRecipeDiagnostics.VANILLA_CRAFTING,
                    Map.of("sample", "shaped"));
            return null;
        }
        if (!forge) {
            int width = intField(recipe, "recipeWidth");
            int height = intField(recipe, "recipeHeight");
            Object itemsObj = field(recipe, "recipeItems");
            if (!(itemsObj instanceof Object[] items) || width < 1 || width > 3 || height < 1 || height > 3
                    || items.length != width * height) {
                scan.issue(PlanSeverity.WARN, "invalid_grid", VanillaRecipeDiagnostics.VANILLA_CRAFTING,
                        Map.of("sample", "shaped"));
                return null;
            }
            List<List<ItemKey>> slots = new ArrayList<>();
            for (Object stack : items) {
                if (stack == null) { slots.add(List.of()); continue; }
                CraftingIngredientResolver.Resolution resolved = CRAFTING_INPUTS.resolveInput(stack);
                if (!resolved.ok()) {
                    scan.issue(PlanSeverity.WARN, resolved.failure(), VanillaRecipeDiagnostics.VANILLA_CRAFTING,
                            Map.of("sample", "shaped-slot"));
                    return null;
                }
                slots.add(resolved.alternatives());
            }
            return new RawCraftingEntry(RawCraftingEntry.Shape.SHAPED, width, height, slots, output, outputCount);
        }
        int width = intField(recipe, "width");
        int height = intField(recipe, "height");
        Object inputObj = field(recipe, "input");
        if (!(inputObj instanceof Object[] inputs) || width < 1 || width > 3 || height < 1 || height > 3
                || inputs.length != width * height) {
            scan.issue(PlanSeverity.WARN, "invalid_grid", VanillaRecipeDiagnostics.VANILLA_CRAFTING,
                    Map.of("sample", "shaped-ore"));
            return null;
        }
        List<List<ItemKey>> slots = new ArrayList<>();
        for (Object input : inputs) {
            if (input == null) {
                // Shaped ore recipes keep empty grid cells as null.
                slots.add(List.of());
                continue;
            }
            CraftingIngredientResolver.Resolution resolved = CRAFTING_INPUTS.resolveInput(input);
            if (!resolved.ok()) {
                scan.issue(PlanSeverity.WARN, resolved.failure(), VanillaRecipeDiagnostics.VANILLA_CRAFTING,
                        Map.of("sample", "shaped-ore-slot"));
                return null;
            }
            slots.add(resolved.alternatives());
        }
        return new RawCraftingEntry(RawCraftingEntry.Shape.SHAPED, width, height, slots, output, outputCount);
    }

    private static RawCraftingEntry parseShapeless(Scan scan, Object recipe) throws Exception {
        Object outputStack = invoke(recipe, "getRecipeOutput");
        ItemKey output = outputStack == null ? null : outputKey(outputStack);
        int outputCount = outputStack == null ? 0 : stackCount(outputStack);
        if (output == null || outputCount <= 0) {
            scan.issue(PlanSeverity.WARN, "empty_output", VanillaRecipeDiagnostics.VANILLA_CRAFTING,
                    Map.of("sample", "shapeless"));
            return null;
        }
        Object itemsObj = field(recipe, "recipeItems");
        if (!(itemsObj instanceof List<?> items)) {
            scan.issue(PlanSeverity.WARN, "invalid_grid", VanillaRecipeDiagnostics.VANILLA_CRAFTING,
                    Map.of("sample", "shapeless"));
            return null;
        }
        List<List<ItemKey>> slots = new ArrayList<>();
        for (Object stack : items) {
            if (stack == null) {
                scan.issue(PlanSeverity.WARN, "unreadable_input", VanillaRecipeDiagnostics.VANILLA_CRAFTING,
                        Map.of("sample", "shapeless-slot"));
                return null;
            }
            CraftingIngredientResolver.Resolution resolved = CRAFTING_INPUTS.resolveInput(stack);
            if (!resolved.ok()) {
                scan.issue(PlanSeverity.WARN, resolved.failure(), VanillaRecipeDiagnostics.VANILLA_CRAFTING,
                        Map.of("sample", "shapeless-slot"));
                return null;
            }
            slots.add(resolved.alternatives());
        }
        return new RawCraftingEntry(RawCraftingEntry.Shape.SHAPELESS, 0, 0, slots, output, outputCount);
    }

    private static RawCraftingEntry parseForgeShapeless(Scan scan, Object recipe) throws Exception {
        Object outputStack = invoke(recipe, "getRecipeOutput");
        ItemKey output = outputStack == null ? null : outputKey(outputStack);
        int outputCount = outputStack == null ? 0 : stackCount(outputStack);
        if (output == null || outputCount <= 0) {
            scan.issue(PlanSeverity.WARN, "empty_output", VanillaRecipeDiagnostics.VANILLA_CRAFTING,
                    Map.of("sample", "shapeless-ore"));
            return null;
        }
        Object inputObj = field(recipe, "input");
        if (!(inputObj instanceof List<?> input)) {
            scan.issue(PlanSeverity.WARN, "invalid_grid", VanillaRecipeDiagnostics.VANILLA_CRAFTING,
                    Map.of("sample", "shapeless-ore"));
            return null;
        }
        List<List<ItemKey>> slots = new ArrayList<>();
        for (Object element : input) {
            Object unit = element instanceof List<?> list && list.size() == 1 ? list.get(0) : element;
            CraftingIngredientResolver.Resolution resolved = CRAFTING_INPUTS.resolveInput(unit);
            if (!resolved.ok()) {
                scan.issue(PlanSeverity.WARN, resolved.failure(), VanillaRecipeDiagnostics.VANILLA_CRAFTING,
                        Map.of("sample", "shapeless-ore-slot"));
                return null;
            }
            slots.add(resolved.alternatives());
        }
        return new RawCraftingEntry(RawCraftingEntry.Shape.SHAPELESS, 0, 0, slots, output, outputCount);
    }

    private static void parseCustom(Scan scan, Object recipe) {
        // Static custom IRecipe output requires constructing InventoryCrafting from live stacks and calling
        // getCraftingResult; without a verified stack round-trip this scanner rejects instead of guessing.
        scan.issue(PlanSeverity.INFO, "unsupported_dynamic_output", VanillaRecipeDiagnostics.CUSTOM_WORKBENCH,
                Map.of("sample", recipe.getClass().getSimpleName()));
    }

    private static void scanFurnace(Scan scan) {
        try {
            Class<?> furnaceClass = cls("net.minecraft.item.crafting.FurnaceRecipes");
            Object manager = staticField(furnaceClass, "instance");
            Object mapObj = invoke(manager, "getSmeltingList");
            if (!(mapObj instanceof Map<?, ?> map)) {
                scan.issue(PlanSeverity.ERROR, "scan_failed", VanillaRecipeDiagnostics.VANILLA_FURNACE,
                        Map.of("sample", "FurnaceRecipes"));
                return;
            }
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                try {
                    ItemKey input = stackKey(entry.getKey());
                    ItemKey output = stackKey(entry.getValue());
                    int count = stackCount(entry.getValue());
                    if (input == null || output == null || count <= 0) {
                        scan.issue(PlanSeverity.WARN, "empty_output", VanillaRecipeDiagnostics.VANILLA_FURNACE,
                                Map.of("sample", "furnace"));
                        continue;
                    }
                    scan.furnace.add(new RawFurnaceEntry(input, output, count));
                } catch (Throwable failure) {
                    if (failure instanceof ThreadDeath td) throw td;
                    scan.issue(PlanSeverity.WARN, "unreadable_input", VanillaRecipeDiagnostics.VANILLA_FURNACE,
                            Map.of("sample", "furnace-entry"));
                }
            }
            scanFuels(scan);
        } catch (Throwable failure) {
            if (failure instanceof ThreadDeath td) throw td;
            scan.issue(PlanSeverity.ERROR, "scan_failed", VanillaRecipeDiagnostics.VANILLA_FURNACE,
                    Map.of("sample", "FurnaceRecipes"));
        }
    }

    private static void scanFuels(Scan scan) {
        try {
            Class<?> itemClass = cls(ITEM);
            Object registryObj = staticField(itemClass, "itemRegistry");
            if (!(registryObj instanceof Map<?, ?> registry)) {
                scan.issue(PlanSeverity.WARN, "scan_failed", VanillaRecipeDiagnostics.VANILLA_FURNACE,
                        Map.of("sample", "fuelRegistry"));
                return;
            }
            Class<?> stackClass = cls(STACK);
            Class<?> furnaceClass = cls("net.minecraft.tileentity.TileEntityFurnace");
            Set<Object> seenItems = Collections.newSetFromMap(new IdentityHashMap<>());
            Set<String> seenKeys = new HashSet<>();
            List<ItemKey> ordered = new ArrayList<>();
            for (Object item : registry.values()) {
                if (item == null || !seenItems.add(item)) continue;
                boolean subtypes = Boolean.TRUE.equals(invoke(item, "getHasSubtypes"));
                int max = subtypes ? 16 : 1;
                for (int meta = 0; meta < max; meta++) {
                    Object stack = stackClass.getConstructor(itemClass, int.class, int.class)
                            .newInstance(item, 1, meta);
                    ItemKey key = stackKey(stack);
                    if (key == null) continue;
                    Integer burn = (Integer) invokeStatic(furnaceClass, "getItemBurnTime", stack);
                    if (burn == null || burn <= 0) continue;
                    if (seenKeys.add(key.canonical() + ":" + burn)) {
                        scan.fuels.add(new FuelCandidate(key, burn));
                    }
                }
            }
        } catch (Throwable failure) {
            if (failure instanceof ThreadDeath td) throw td;
            scan.issue(PlanSeverity.WARN, "scan_failed", VanillaRecipeDiagnostics.VANILLA_FURNACE,
                    Map.of("sample", "fuelProbe"));
        }
    }

    private static void scanIc2(Scan scan) {
        Class<?> recipes;
        try {
            recipes = cls("ic2.api.recipe.Recipes");
        } catch (Throwable failure) {
            if (failure instanceof ThreadDeath td) throw td;
            scan.issue(PlanSeverity.INFO, "provider_unavailable", VanillaRecipeDiagnostics.IC2,
                    Map.of("sample", "ic2"));
            return;
        }
        if (recipes == null) {
            scan.issue(PlanSeverity.INFO, "provider_unavailable", VanillaRecipeDiagnostics.IC2,
                    Map.of("sample", "ic2"));
            return;
        }
        for (Map.Entry<String, String> mapping : IC2_FIELDS.entrySet()) {
            String machineId = mapping.getKey();
            try {
                Object manager = staticField(recipes, mapping.getValue());
                if (manager == null) {
                    scan.issue(PlanSeverity.INFO, "provider_unavailable", VanillaRecipeDiagnostics.IC2,
                            Map.of("sample", machineId));
                    continue;
                }
                Object recipesObj = invoke(manager, "getRecipes");
                if (!(recipesObj instanceof Map<?, ?> map)) {
                    scan.issue(PlanSeverity.INFO, "provider_unavailable", VanillaRecipeDiagnostics.IC2,
                            Map.of("sample", machineId));
                    continue;
                }
                for (Map.Entry<?, ?> entry : map.entrySet()) {
                    try {
                        Object recipeInput = entry.getKey();
                        Object output = entry.getValue();
                        Object inputsObj = invoke(recipeInput, "getInputs");
                        if (!(inputsObj instanceof List<?> stacks)) {
                            scan.issue(PlanSeverity.WARN, "unreadable_input", VanillaRecipeDiagnostics.IC2,
                                    Map.of("sample", machineId));
                            continue;
                        }
                        List<ItemKey> alts = new ArrayList<>();
                        boolean bad = false;
                        for (Object stack : stacks) {
                            ItemKey key = stackKey(stack);
                            if (key == null) { bad = true; break; }
                            alts.add(key);
                        }
                        if (bad || alts.isEmpty()) {
                            scan.issue(PlanSeverity.WARN, "unreadable_input", VanillaRecipeDiagnostics.IC2,
                                    Map.of("sample", machineId));
                            continue;
                        }
                        Object outputStack = invoke(output, "getOutput");
                        ItemKey outputKey = stackKey(outputStack);
                        int count = stackCount(outputStack);
                        if (outputKey == null || count <= 0) {
                            scan.issue(PlanSeverity.WARN, "empty_output", VanillaRecipeDiagnostics.IC2,
                                    Map.of("sample", machineId));
                            continue;
                        }
                        int chance = 10_000;
                        try {
                            Object chanceValue = invoke(output, "getChance");
                            if (chanceValue instanceof Number n) {
                                double raw = n.doubleValue();
                                chance = raw <= 1.0D ? (int) Math.round(raw * 10_000D) : (int) Math.round(raw);
                                chance = Math.max(0, Math.min(10_000, chance));
                            }
                        } catch (Throwable ignored) { }
                        int duration = 0;
                        try {
                            Object durationValue = invoke(output, "getDuration");
                            if (durationValue instanceof Number n) duration = n.intValue();
                        } catch (Throwable ignored) { }
                        scan.ic2.add(new RawIc2Entry(machineId, alts, 1,
                                List.of(new RawIc2Output(outputKey, count, chance)), duration));
                    } catch (Throwable failure) {
                        if (failure instanceof ThreadDeath td) throw td;
                        scan.issue(PlanSeverity.WARN, "unreadable_input", VanillaRecipeDiagnostics.IC2,
                                Map.of("sample", machineId));
                    }
                }
            } catch (Throwable failure) {
                if (failure instanceof ThreadDeath td) throw td;
                scan.issue(PlanSeverity.INFO, "provider_unavailable", VanillaRecipeDiagnostics.IC2,
                        Map.of("sample", machineId));
            }
        }
    }

    /** Outputs must be concrete: NBT and wildcard-metadata outputs are never guessed. */
    private static ItemKey outputKey(Object stack) {
        ItemKey key = stackKey(stack);
        if (key == null || key.meta() == CraftingIngredientResolver.WILDCARD_META) return null;
        return key;
    }

    private static Class<?> oreDictionaryClass() {
        if (!oreDictionaryResolved) {
            Class<?> resolved;
            try {
                resolved = Class.forName("net.minecraftforge.oredict.OreDictionary", false,
                        McVanillaRecipeScanner.class.getClassLoader());
            } catch (Throwable failure) {
                resolved = null;
            }
            oreDictionaryClass = resolved;
            oreDictionaryResolved = true;
        }
        return oreDictionaryClass;
    }

    /** Reflection-backed resolver backend; every call is isolated so unreadable entries fail closed. */
    private static final class CraftingBackend implements CraftingIngredientResolver.Backend {
        @Override public String itemId(Object stack) {
            try {
                Object item = invoke(stack, "getItem");
                return item == null ? null : McVanillaRecipeScanner.itemId(item);
            } catch (Throwable failure) {
                return null;
            }
        }

        @Override public int meta(Object stack) {
            try {
                Object value = field(stack, "itemDamage");
                return value instanceof Number n ? n.intValue() : -1;
            } catch (Throwable failure) {
                return -1;
            }
        }

        @Override public boolean hasNbt(Object stack) {
            try {
                return invoke(stack, "getTagCompound") != null;
            } catch (Throwable failure) {
                return true;
            }
        }

        @Override public boolean hasSubtypes(Object stack) {
            try {
                Object item = invoke(stack, "getItem");
                return item != null && Boolean.TRUE.equals(invoke(item, "getHasSubtypes"));
            } catch (Throwable failure) {
                return false;
            }
        }

        @Override public boolean damageable(Object stack) {
            try {
                Object item = invoke(stack, "getItem");
                return item != null && Boolean.TRUE.equals(invoke(item, "isDamageable"));
            } catch (Throwable failure) {
                return false;
            }
        }

        @Override public List<Object> subtypes(Object stack) {
            try {
                Object item = invoke(stack, "getItem");
                if (item == null) return List.of();
                List<Object> out = new ArrayList<>();
                Method method = findMethod(item.getClass(), "getSubItems", item, null, out);
                method.setAccessible(true);
                method.invoke(item, item, null, out);
                return out;
            } catch (Throwable failure) {
                return List.of();
            }
        }

        @Override public List<String> oreNames(Object stack) {
            Class<?> dictionary = oreDictionaryClass();
            if (dictionary == null) return List.of();
            try {
                Object ids = dictionary.getMethod("getOreIDs", Class.forName(STACK, false,
                        McVanillaRecipeScanner.class.getClassLoader())).invoke(null, stack);
                if (!(ids instanceof int[] values) || values.length == 0) return List.of();
                Method name = dictionary.getMethod("getOreName", int.class);
                List<String> names = new ArrayList<>();
                for (int id : values) {
                    Object value = name.invoke(null, id);
                    if (value instanceof String text && !text.isEmpty()) names.add(text);
                }
                return names;
            } catch (Throwable failure) {
                return List.of();
            }
        }

        @Override public List<Object> ores(String name) {
            Class<?> dictionary = oreDictionaryClass();
            if (dictionary == null || name == null) return List.of();
            try {
                Object value = dictionary.getMethod("getOres", String.class).invoke(null, name);
                if (!(value instanceof List<?> list)) return List.of();
                List<Object> out = new ArrayList<>();
                for (Object stack : list) if (stack != null) out.add(stack);
                return out;
            } catch (Throwable failure) {
                return List.of();
            }
        }
    }

    private static ItemKey stackKey(Object stack) {
        if (stack == null) return null;
        try {
            Object item = invoke(stack, "getItem");
            if (item == null) return null;
            Object nbt = invoke(stack, "getTagCompound");
            if (nbt != null) return null; // no raw-NBT guessing; canonical expansion belongs to P030
            String id = itemId(item);
            if (id == null) return null;
            int meta = 0;
            try {
                Object metaObj = field(stack, "itemDamage");
                if (metaObj instanceof Number n) meta = n.intValue();
            } catch (Throwable ignored) { }
            return new ItemKey(id, meta, "");
        } catch (Throwable failure) {
            return null;
        }
    }

    private static String itemId(Object item) {
        try {
            Object registry = staticField(cls(ITEM), "itemRegistry");
            if (registry instanceof Map<?, ?> map) {
                for (Map.Entry<?, ?> entry : map.entrySet()) {
                    if (entry.getValue() == item && entry.getKey() instanceof String id) return id;
                }
            }
        } catch (Throwable ignored) { }
        return null;
    }

    private static int stackCount(Object stack) {
        try {
            Object value = field(stack, "stackSize");
            if (value instanceof Number n) return n.intValue();
        } catch (Throwable ignored) { }
        return 0;
    }

    private static Class<?> cls(String name) {
        try {
            return Class.forName(name, false, McVanillaRecipeScanner.class.getClassLoader());
        } catch (Throwable failure) {
            return null;
        }
    }

    private static Object staticField(Class<?> type, String name) throws Exception {
        if (type == null) return null;
        Field field = findField(type, name);
        field.setAccessible(true);
        return field.get(null);
    }

    private static Object field(Object target, String name) throws Exception {
        Field field = findField(target.getClass(), name);
        field.setAccessible(true);
        return field.get(target);
    }

    private static Field findField(Class<?> type, String name) throws NoSuchFieldException {
        Class<?> current = type;
        while (current != null) {
            try { return current.getDeclaredField(name); } catch (NoSuchFieldException ignored) { current = current.getSuperclass(); }
        }
        throw new NoSuchFieldException(name);
    }

    private static int intField(Object target, String name) throws Exception {
        Object value = field(target, name);
        if (!(value instanceof Number n)) throw new IllegalStateException("not numeric: " + name);
        return n.intValue();
    }

    private static Object invoke(Object target, String name, Object... args) throws Exception {
        if (target == null) return null;
        Method method = findMethod(target.getClass(), name, args);
        method.setAccessible(true);
        return method.invoke(target, args);
    }

    private static Object invokeStatic(Class<?> type, String name, Object... args) throws Exception {
        Method method = findMethod(type, name, args);
        method.setAccessible(true);
        return method.invoke(null, args);
    }

    private static Method findMethod(Class<?> type, String name, Object... args) throws NoSuchMethodException {
        for (Method method : type.getMethods()) {
            if (method.getName().equals(name) && method.getParameterCount() == args.length) return method;
        }
        Class<?> current = type;
        while (current != null) {
            for (Method method : current.getDeclaredMethods()) {
                if (method.getName().equals(name) && method.getParameterCount() == args.length) return method;
            }
            current = current.getSuperclass();
        }
        throw new NoSuchMethodException(name);
    }

    private static final class Scan {
        final RecipeReadContext ctx;
        final List<RawCraftingEntry> crafting = new ArrayList<>();
        final List<RawCustomEntry> custom = new ArrayList<>();
        final List<RawFurnaceEntry> furnace = new ArrayList<>();
        final List<FuelCandidate> fuels = new ArrayList<>();
        final List<RawIc2Entry> ic2 = new ArrayList<>();
        final List<VanillaScanIssue> issues = new ArrayList<>();
        boolean overflow;
        Scan(RecipeReadContext ctx) { this.ctx = ctx; }
        void issue(PlanSeverity severity, String reason, String provider, Map<String, Object> args) {
            if (issues.size() >= ctx.limits().maxIssues()) { overflow = true; return; }
            issues.add(VanillaRecipeDiagnostics.issue(severity, reason, provider, args));
        }
    }
}
