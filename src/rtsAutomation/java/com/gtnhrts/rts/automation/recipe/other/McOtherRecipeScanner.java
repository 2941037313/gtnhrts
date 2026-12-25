package com.gtnhrts.rts.automation.recipe.other;

import com.gtnhrts.rts.api.plan.PlanSeverity;
import com.gtnhrts.rts.api.recipe.*;
import com.gtnhrts.rts.api.resource.FluidKey;
import com.gtnhrts.rts.api.resource.ItemKey;
import java.lang.reflect.*;
import java.util.*;

/**
 * Sole optional-mod adapter. Registry/recipe enumeration is purely read-only and fail-closed.
 * All extraction logic goes through the {@link ReflectivePort} so normal, missing-class and
 * signature-mismatch paths can be exercised with a package-internal fake structure.
 */
public final class McOtherRecipeScanner implements OtherRecipeScanner {
    private static final String RECIPE_MAP = "gregtech.api.recipes.RecipeMap";
    private static final String ITEM = "net.minecraft.item.Item";
    private static final String WATER_REGISTRY = "net.minecraftforge.fluids.FluidContainerRegistry";
    private static final String RC_MANAGER = "mods.railcraft.common.util.crafting.RailcraftCraftingManager";
    private static final String NASA_UTIL = "micdoodle8.mods.galacticraft.core.util.RecipeUtil";
    private static final String TC_SMELTERY = "tconstruct.library.crafting.Smeltery";
    private static final FluidKey TINKERS_LAVA = new FluidKey("minecraft:lava", "");
    private static final FuelSpec TINKERS_FUEL = new FuelSpec(List.of(), List.of(TINKERS_LAVA), 1, 1000, false);

    public enum Probe { OK, MISSING_CLASS, MISSING_MEMBER }

    /** Narrow read-only port used by every extractor; real implementation is reflection-only. */
    public interface ReflectivePort {
        Probe probe(String classMember);
        Object staticField(String className, String fieldName);
        Object inspectField(Object target, String fieldName);
        Object invoke(Object target, String methodName, Object... args);
        Object invokeStatic(String className, String methodName, Object... args);
        ItemKey itemKey(Object stack);
        int itemCount(Object stack);
        FluidKey fluidKey(Object fluid);
        int fluidAmount(Object fluid);
        boolean isEmptyStack(Object stack);
    }

    private final ReflectivePort port;

    public McOtherRecipeScanner() { this(new ReflectionPort()); }
    public McOtherRecipeScanner(ReflectivePort port) {
        if (port == null) throw new IllegalArgumentException("port must not be null");
        this.port = port;
    }

    @Override
    public OtherRecipeSnapshot scan(OtherReadContext ctx) {
        if (ctx == null) throw new IllegalArgumentException("ctx must not be null");
        Scan scan = new Scan(ctx);
        List<OtherSourceStatus> statuses = new ArrayList<>();
        for (OtherSourceTable.Entry entry : OtherSourceTable.all()) {
            statuses.add(switch (entry.sourceId()) {
                case "gt.cokeoven", "gt.industrialcokeoven", "chisel", "cauldron" ->
                        scanGtSpecial(entry, scan);
                case "water.fill" -> scanWaterFill(entry, scan);
                case "railcraft.coke_oven" -> scanRailcraftCokeOven(entry, scan);
                case "nasa.workbench" -> scanNasaWorkbench(entry, scan);
                case "tinkers.smeltery" -> scanTinkersSmeltery(entry, scan);
                default -> probeFailure(entry, new ProbeCheck(Probe.MISSING_CLASS, entry.sourceId()), scan);
            });
        }
        applyIssueLimit(scan);
        scan.issues.sort(Comparator.comparing(OtherScanIssue::sourceId).thenComparing(OtherScanIssue::messageKey)
                .thenComparing(i -> OtherRecipeDiagnostics.argsCanonical(i.args())));
        return new OtherRecipeSnapshot(ctx.tick(), scan.raws, List.copyOf(scan.issues), statuses);
    }

    private record ProbeCheck(Probe probe, String target) { }

    private ProbeCheck checkEntry(OtherSourceTable.Entry entry) {
        for (String target : entry.requiredTargets()) {
            Probe result = port.probe(target);
            if (result != Probe.OK) return new ProbeCheck(result, target);
        }
        return new ProbeCheck(Probe.OK, "");
    }

    private OtherSourceStatus probeFailure(OtherSourceTable.Entry entry, ProbeCheck check, Scan scan) {
        String reason = check.probe() == Probe.MISSING_CLASS ? "provider_unavailable" : "api_mismatch";
        scan.issue(PlanSeverity.WARN, reason, entry.sourceId(), Map.of("sample", check.target()));
        return OtherSourceStatus.unavailable(entry.sourceId(), entry.apiMode(), reason, "unverified");
    }
    private OtherSourceStatus registryFailure(OtherSourceTable.Entry entry, String sample, Scan scan) {
        scan.issue(PlanSeverity.WARN, "api_mismatch", entry.sourceId(), Map.of("sample", sample));
        return OtherSourceStatus.unavailable(entry.sourceId(), entry.apiMode(), "api_mismatch", "reflection");
    }

    private static Object safeField(ReflectivePort port, Object target, String name) {
        try { return port.inspectField(target, name); }
        catch (Throwable failure) { if (failure instanceof ThreadDeath td) throw td; return null; }
    }
    private static Object safeInvoke(ReflectivePort port, Object target, String name) {
        try { return port.invoke(target, name); }
        catch (Throwable failure) { if (failure instanceof ThreadDeath td) throw td; return null; }
    }
    private static Object safeStatic(ReflectivePort port, String className, String field) {
        try { return port.staticField(className, field); }
        catch (Throwable failure) { if (failure instanceof ThreadDeath td) throw td; return null; }
    }
    private static List<?> asList(Object value) {
        if (value instanceof List<?> list) return list;
        if (value instanceof Object[] array) return Arrays.asList(array);
        return null;
    }
    private static boolean waterFluid(FluidKey key) {
        String name = key.fluidName();
        return "water".equalsIgnoreCase(name) || (name != null && name.toLowerCase(Locale.ROOT).endsWith(":water"));
    }
    private static OtherRawInput consumeInput(ItemKey key, int count, int batch) {
        return new OtherRawInput(List.of(key), List.of(), count, IngredientUse.CONSUME, 0, batch, 0);
    }
    private static OtherRawInput consumeFluidInput(FluidKey key, int amount, int batch) {
        return new OtherRawInput(List.of(), List.of(key), amount, IngredientUse.CONSUME, 0, batch, 0);
    }
    private static OtherRawOutput itemPrimary(ItemKey key, int count) {
        return new OtherRawOutput(key, null, count, 0, OutputRole.PRIMARY);
    }
    private static OtherRawOutput fluidPrimary(FluidKey key, int amount) {
        return new OtherRawOutput(null, key, amount, 0, OutputRole.PRIMARY);
    }
    private static OtherRawOutput fluidExtra(FluidKey key, int amount) {
        return new OtherRawOutput(null, key, amount, 0, OutputRole.EXTRA);
    }
    private static RecipeConditions conditions(String machineId, int minTier, boolean formed, boolean maintenance) {
        return new RecipeConditions(minTier, 0, false, -1, List.of(), Set.of(machineId), formed, maintenance);
    }

    // ------------------------------------------------------------------ water.fill
    private OtherSourceStatus scanWaterFill(OtherSourceTable.Entry entry, Scan scan) {
        ProbeCheck check = checkEntry(entry);
        if (check.probe() != Probe.OK) return probeFailure(entry, check, scan);
        Object registry;
        try { registry = port.staticField(WATER_REGISTRY, "fluidContainers"); }
        catch (Throwable failure) {
            if (failure instanceof ThreadDeath td) throw td;
            return registryFailure(entry, WATER_REGISTRY + "#fluidContainers", scan);
        }
        if (!(registry instanceof Map<?, ?> containers)) {
            return registryFailure(entry, WATER_REGISTRY + "#fluidContainers", scan);
        }
        int index = 0;
        for (Map.Entry<?, ?> container : containers.entrySet()) {
            String sample = "fluidContainers#" + index++;
            try {
                Object filledStack = container.getKey();
                Object fluidStack = container.getValue();
                if (fluidStack == null) continue;
                FluidKey fluid = port.fluidKey(fluidStack);
                int capacity = port.fluidAmount(fluidStack);
                if (fluid == null) {
                    scan.issue(PlanSeverity.WARN, "unregistered_container", entry.sourceId(), Map.of("sample", sample));
                    continue;
                }
                if (!waterFluid(fluid)) {
                    scan.issue(PlanSeverity.WARN, "not_water", entry.sourceId(), Map.of("sample", fluid.canonical()));
                    continue;
                }
                if (capacity <= 0) {
                    scan.issue(PlanSeverity.WARN, "unregistered_container", entry.sourceId(), Map.of("sample", sample));
                    continue;
                }
                ItemKey filledKey = port.itemKey(filledStack);
                Object emptyStack = port.invokeStatic(WATER_REGISTRY, "getContainerForFilledItem", filledStack);
                ItemKey emptyKey = port.itemKey(emptyStack);
                if (filledKey == null || emptyKey == null || filledKey.equals(emptyKey)) {
                    scan.issue(PlanSeverity.WARN, "unregistered_container", entry.sourceId(), Map.of("sample", sample));
                    continue;
                }
                Map<String, String> hints = new LinkedHashMap<>();
                hints.put("emptyContainer", emptyKey.canonical());
                hints.put("filledContainer", filledKey.canonical());
                hints.put("containedFluidMb", Integer.toString(capacity));
                OtherRawRecipe raw = new OtherRawRecipe("water.fill", entry.machineGroup(), RecipeKind.CUSTOM,
                        List.of(consumeInput(emptyKey, 1, 1)), List.of(itemPrimary(filledKey, 1)), 0,
                        conditions("water.source", 0, false, false), null, Set.of(), hints, OtherRawRecipe.VERIFIED);
                scan.raws.add(raw);
            } catch (Throwable failure) {
                if (failure instanceof ThreadDeath td) throw td;
                scan.issue(PlanSeverity.WARN, "unregistered_container", entry.sourceId(), Map.of("sample", sample));
            }
        }
        return OtherSourceStatus.available(entry.sourceId(), entry.apiMode(), "reflection");
    }

    // ------------------------------------------------------------ railcraft.coke_oven
    private OtherSourceStatus scanRailcraftCokeOven(OtherSourceTable.Entry entry, Scan scan) {
        ProbeCheck check = checkEntry(entry);
        if (check.probe() != Probe.OK) return probeFailure(entry, check, scan);
        Object registry;
        try { registry = port.staticField(RC_MANAGER, "cokeOven"); }
        catch (Throwable failure) {
            if (failure instanceof ThreadDeath td) throw td;
            return registryFailure(entry, RC_MANAGER + "#cokeOven", scan);
        }
        List<?> recipes = asList(registry);
        if (recipes == null) return registryFailure(entry, RC_MANAGER + "#cokeOven", scan);
        int index = 0;
        for (Object recipe : recipes) {
            String sample = "cokeOven#" + index++;
            if (recipe == null) continue;
            try {
                Object inputStack = port.invoke(recipe, "getInput");
                Object outputStack = port.invoke(recipe, "getOutput");
                Object fluidOutput = port.invoke(recipe, "getFluidOutput");
                Object cookTime = port.invoke(recipe, "getCookTime");
                ItemKey input = port.itemKey(inputStack);
                int inputCount = port.itemCount(inputStack);
                ItemKey output = port.itemKey(outputStack);
                int outputCount = port.itemCount(outputStack);
                if (input == null || inputCount <= 0 || output == null) {
                    scan.issue(PlanSeverity.WARN, "unreadable_input", entry.sourceId(), Map.of("sample", sample));
                    continue;
                }
                if (outputCount <= 0) {
                    scan.issue(PlanSeverity.WARN, "empty_output", entry.sourceId(), Map.of("sample", sample));
                    continue;
                }
                if (!(cookTime instanceof Number cook) || cook.longValue() <= 0L || cook.longValue() > Integer.MAX_VALUE) {
                    scan.issue(PlanSeverity.WARN, "missing_duration", entry.sourceId(), Map.of("sample", sample));
                    continue;
                }
                List<OtherRawOutput> outputs = new ArrayList<>();
                outputs.add(itemPrimary(output, outputCount));
                if (fluidOutput != null) {
                    FluidKey fluid = port.fluidKey(fluidOutput);
                    int amount = port.fluidAmount(fluidOutput);
                    if (fluid == null || amount <= 0) {
                        scan.issue(PlanSeverity.WARN, "unreadable_input", entry.sourceId(), Map.of("sample", sample));
                        continue;
                    }
                    outputs.add(fluidExtra(fluid, amount));
                }
                scan.raws.add(new OtherRawRecipe("railcraft.coke_oven", entry.machineGroup(), RecipeKind.MACHINE,
                        List.of(consumeInput(input, inputCount, 1)), outputs, (int) cook.longValue(),
                        conditions("railcraft.coke_oven", 0, true, false), null, Set.of(), Map.of(),
                        OtherRawRecipe.VERIFIED));
            } catch (Throwable failure) {
                if (failure instanceof ThreadDeath td) throw td;
                scan.issue(PlanSeverity.WARN, "unreadable_input", entry.sourceId(), Map.of("sample", sample));
            }
        }
        return OtherSourceStatus.available(entry.sourceId(), entry.apiMode(), "reflection");
    }

    // --------------------------------------------------------------- nasa.workbench
    private OtherSourceStatus scanNasaWorkbench(OtherSourceTable.Entry entry, Scan scan) {
        ProbeCheck check = checkEntry(entry);
        if (check.probe() != Probe.OK) return probeFailure(entry, check, scan);
        Object registry;
        try { registry = port.staticField(NASA_UTIL, "nasaWorkbenchRecipes"); }
        catch (Throwable failure) {
            if (failure instanceof ThreadDeath td) throw td;
            return registryFailure(entry, NASA_UTIL + "#nasaWorkbenchRecipes", scan);
        }
        List<?> recipes = asList(registry);
        if (recipes == null) return registryFailure(entry, NASA_UTIL + "#nasaWorkbenchRecipes", scan);
        int index = 0;
        for (Object recipe : recipes) {
            String sample = "nasaWorkbenchRecipes#" + index++;
            if (recipe == null) continue;
            try {
                Object tierObj = port.invoke(recipe, "getTier");
                if (!(tierObj instanceof Number tierNum)) {
                    scan.issue(PlanSeverity.WARN, "unverified", entry.sourceId(), Map.of("sample", sample));
                    continue;
                }
                if (tierNum.intValue() != 1) continue; // Tier-2+ limitation is exported by OtherRecipeLimitations.
                Object inputObj = port.invoke(recipe, "getInput");
                Object outputObj = port.invoke(recipe, "getOutput");
                List<?> cells = asList(inputObj);
                if (cells == null || cells.size() != 9 || outputObj == null) {
                    scan.issue(PlanSeverity.WARN, "non_static_output", entry.sourceId(), Map.of("sample", sample));
                    continue;
                }
                List<OtherRawInput> inputs = new ArrayList<>();
                List<String> slots = new ArrayList<>();
                boolean bad = false;
                for (int slot = 0; slot < 9; slot++) {
                    Object stack = cells.get(slot);
                    if (port.isEmptyStack(stack)) {
                        slots.add("-1");
                        continue;
                    }
                    ItemKey key = port.itemKey(stack);
                    int count = port.itemCount(stack);
                    if (key == null || count <= 0) { bad = true; break; }
                    slots.add(Integer.toString(inputs.size()));
                    inputs.add(consumeInput(key, count, 1));
                }
                if (bad || inputs.isEmpty()) {
                    scan.issue(PlanSeverity.WARN, bad ? "unreadable_input" : "non_static_output", entry.sourceId(),
                            Map.of("sample", sample));
                    continue;
                }
                ItemKey output = port.itemKey(outputObj);
                int outputCount = port.itemCount(outputObj);
                if (output == null) {
                    scan.issue(PlanSeverity.WARN, "non_static_output", entry.sourceId(), Map.of("sample", sample));
                    continue;
                }
                if (outputCount <= 0) {
                    scan.issue(PlanSeverity.WARN, "empty_output", entry.sourceId(), Map.of("sample", sample));
                    continue;
                }
                Map<String, String> hints = new LinkedHashMap<>();
                hints.put("gridWidth", "3");
                hints.put("gridHeight", "3");
                hints.put("slotToInput", String.join(",", slots));
                scan.raws.add(new OtherRawRecipe("nasa.workbench", entry.machineGroup(), RecipeKind.CUSTOM,
                        inputs, List.of(itemPrimary(output, outputCount)), 0,
                        conditions("nasa.workbench", 0, false, false), null, Set.of(), hints,
                        OtherRawRecipe.VERIFIED));
            } catch (Throwable failure) {
                if (failure instanceof ThreadDeath td) throw td;
                scan.issue(PlanSeverity.WARN, "non_static_output", entry.sourceId(), Map.of("sample", sample));
            }
        }
        return OtherSourceStatus.available(entry.sourceId(), entry.apiMode(), "reflection");
    }

    // ------------------------------------------------------------ tinkers.smeltery
    private OtherSourceStatus scanTinkersSmeltery(OtherSourceTable.Entry entry, Scan scan) {
        ProbeCheck check = checkEntry(entry);
        if (check.probe() != Probe.OK) return probeFailure(entry, check, scan);
        Object smelteryObj, alloyObj, castingObj;
        try {
            smelteryObj = port.staticField(TC_SMELTERY, "smelteryRecipes");
            alloyObj = port.staticField(TC_SMELTERY, "alloyRecipes");
            castingObj = port.staticField(TC_SMELTERY, "castingRecipes");
        } catch (Throwable failure) {
            if (failure instanceof ThreadDeath td) throw td;
            return registryFailure(entry, TC_SMELTERY, scan);
        }
        if (!(smelteryObj instanceof Map<?, ?> smeltery) || alloyObj == null || castingObj == null) {
            return registryFailure(entry, TC_SMELTERY, scan);
        }
        List<?> alloys = asList(alloyObj);
        List<?> castings = asList(castingObj);
        if (alloys == null || castings == null) return registryFailure(entry, TC_SMELTERY, scan);
        RecipeConditions cond = conditions("tinkers.smeltery", 0, true, false);
        int index = 0;
        for (Map.Entry<?, ?> recipe : smeltery.entrySet()) {
            String sample = "smelteryRecipes#" + index++;
            try {
                List<OtherRawInput> inputs = smelteryInputs(recipe.getKey());
                Object fluidObj = recipe.getValue();
                FluidKey fluid = fluidObj == null ? null : port.fluidKey(fluidObj);
                int amount = fluidObj == null ? 0 : port.fluidAmount(fluidObj);
                if (inputs == null || inputs.isEmpty() || fluid == null || amount <= 0) {
                    scan.issue(PlanSeverity.WARN, "unreadable_input", entry.sourceId(), Map.of("sample", sample));
                    continue;
                }
                scan.raws.add(new OtherRawRecipe("tinkers.smeltery", entry.machineGroup(), RecipeKind.SMELTERY,
                        inputs, List.of(fluidPrimary(fluid, amount)), 0, cond, TINKERS_FUEL, Set.of(), Map.of(),
                        OtherRawRecipe.VERIFIED));
            } catch (Throwable failure) {
                if (failure instanceof ThreadDeath td) throw td;
                scan.issue(PlanSeverity.WARN, "unreadable_input", entry.sourceId(), Map.of("sample", sample));
            }
        }
        index = 0;
        for (Object recipe : alloys) {
            String sample = "alloyRecipes#" + index++;
            if (recipe == null) continue;
            try {
                Object result = safeInvoke(port, recipe, "getResult");
                if (result == null) result = safeInvoke(port, recipe, "getOutput");
                Object inputObj = safeInvoke(port, recipe, "getInputs");
                if (inputObj == null) inputObj = safeInvoke(port, recipe, "getFluidInputs");
                if (inputObj == null) inputObj = safeField(port, recipe, "inputs");
                List<?> fluidList = asList(inputObj);
                FluidKey resultKey = result == null ? null : port.fluidKey(result);
                int resultAmount = result == null ? 0 : port.fluidAmount(result);
                if (fluidList == null || fluidList.isEmpty() || resultKey == null || resultAmount <= 0) {
                    scan.issue(PlanSeverity.WARN, "unreadable_input", entry.sourceId(), Map.of("sample", sample));
                    continue;
                }
                List<OtherRawInput> inputs = new ArrayList<>();
                boolean bad = false;
                for (Object fluidObj : fluidList) {
                    FluidKey key = port.fluidKey(fluidObj);
                    int amount = port.fluidAmount(fluidObj);
                    if (key == null || amount <= 0) { bad = true; break; }
                    inputs.add(consumeFluidInput(key, amount, 1));
                }
                if (bad || inputs.isEmpty()) {
                    scan.issue(PlanSeverity.WARN, "unreadable_input", entry.sourceId(), Map.of("sample", sample));
                    continue;
                }
                scan.raws.add(new OtherRawRecipe("tinkers.smeltery", entry.machineGroup(), RecipeKind.SMELTERY,
                        inputs, List.of(fluidPrimary(resultKey, resultAmount)), 0, cond, TINKERS_FUEL, Set.of(),
                        Map.of(), OtherRawRecipe.VERIFIED));
            } catch (Throwable failure) {
                if (failure instanceof ThreadDeath td) throw td;
                scan.issue(PlanSeverity.WARN, "unreadable_input", entry.sourceId(), Map.of("sample", sample));
            }
        }
        index = 0;
        for (Object recipe : castings) {
            String sample = "castingRecipes#" + index++;
            if (recipe == null) continue;
            try {
                Object molten = port.invoke(recipe, "getInput");
                Object cast = port.invoke(recipe, "getCast");
                Object outputStack = port.invoke(recipe, "getOutput");
                FluidKey inputFluid = molten == null ? null : port.fluidKey(molten);
                int inputAmount = molten == null ? 0 : port.fluidAmount(molten);
                ItemKey castKey = cast == null ? null : port.itemKey(cast);
                ItemKey output = outputStack == null ? null : port.itemKey(outputStack);
                int outputCount = outputStack == null ? 0 : port.itemCount(outputStack);
                if (inputFluid == null || inputAmount <= 0 || castKey == null || output == null) {
                    scan.issue(PlanSeverity.WARN, "unreadable_input", entry.sourceId(), Map.of("sample", sample));
                    continue;
                }
                if (outputCount <= 0) {
                    scan.issue(PlanSeverity.WARN, "empty_output", entry.sourceId(), Map.of("sample", sample));
                    continue;
                }
                List<OtherRawInput> inputs = List.of(
                        consumeFluidInput(inputFluid, inputAmount, 1),
                        new OtherRawInput(List.of(castKey), List.of(), 0, IngredientUse.CATALYST, 0, 0, 0));
                Map<String, String> hints = new LinkedHashMap<>();
                hints.put("castInput", castKey.canonical());
                scan.raws.add(new OtherRawRecipe("tinkers.smeltery", entry.machineGroup(), RecipeKind.SMELTERY,
                        inputs, List.of(itemPrimary(output, outputCount)), 0, cond, TINKERS_FUEL, Set.of(), hints,
                        OtherRawRecipe.VERIFIED));
            } catch (Throwable failure) {
                if (failure instanceof ThreadDeath td) throw td;
                scan.issue(PlanSeverity.WARN, "unreadable_input", entry.sourceId(), Map.of("sample", sample));
            }
        }
        return OtherSourceStatus.available(entry.sourceId(), entry.apiMode(), "reflection");
    }

    private List<OtherRawInput> smelteryInputs(Object key) {
        if (key == null) return null;
        List<?> elements;
        if (key instanceof List<?> list) elements = list;
        else if (key instanceof Object[] array) elements = Arrays.asList(array);
        else elements = List.of(key);
        if (elements.isEmpty()) return null;
        List<OtherRawInput> inputs = new ArrayList<>();
        for (Object element : elements) {
            if (element instanceof List<?> alternatives) {
                List<ItemKey> keys = new ArrayList<>();
                int count = 0;
                for (Object stack : alternatives) {
                    ItemKey item = port.itemKey(stack);
                    if (item == null) return null;
                    if (count == 0) count = port.itemCount(stack);
                    keys.add(item);
                }
                if (keys.isEmpty() || count <= 0) return null;
                inputs.add(new OtherRawInput(keys, List.of(), count, IngredientUse.CONSUME, 0, 1, 0));
            } else {
                ItemKey item = port.itemKey(element);
                int count = port.itemCount(element);
                if (item == null || count <= 0) return null;
                inputs.add(consumeInput(item, count, 1));
            }
        }
        return inputs;
    }

    // ----------------------------------------------------------- GT special maps
    private OtherSourceStatus scanGtSpecial(OtherSourceTable.Entry entry, Scan scan) {
        ProbeCheck check = checkEntry(entry);
        if (check.probe() != Probe.OK) return probeFailure(entry, check, scan);
        String sourceId = entry.sourceId();
        String registeredName = switch (sourceId) {
            case "gt.cokeoven" -> "gt.recipe.cokeoven";
            case "gt.industrialcokeoven" -> "gt.recipe.industrialcokeoven";
            case "chisel" -> "gt.recipe.industrialchisel";
            case "cauldron" -> "gt.recipe.cauldron";
            default -> null;
        };
        Object mapsObj;
        try { mapsObj = port.staticField(RECIPE_MAP, "ALL_RECIPE_MAPS"); }
        catch (Throwable failure) {
            if (failure instanceof ThreadDeath td) throw td;
            scan.issue(PlanSeverity.WARN, "provider_unavailable", sourceId, Map.of("sample", RECIPE_MAP));
            return OtherSourceStatus.unavailable(sourceId, entry.apiMode(), "provider_unavailable", "unverified");
        }
        if (!(mapsObj instanceof Map<?, ?> maps)) {
            scan.issue(PlanSeverity.WARN, "provider_unavailable", sourceId, Map.of("sample", RECIPE_MAP));
            return OtherSourceStatus.unavailable(sourceId, entry.apiMode(), "provider_unavailable", "unverified");
        }
        Object manager = maps.get(registeredName);
        if (manager == null) {
            scan.issue(PlanSeverity.WARN, "source_unavailable", sourceId, Map.of("sample", registeredName));
            return OtherSourceStatus.unavailable(sourceId, entry.apiMode(), "source_unavailable", "unverified");
        }
        Object listObj = safeInvoke(port, manager, "getRecipeList");
        if (listObj == null) listObj = safeField(port, manager, "mRecipeList");
        List<?> recipes = asList(listObj);
        if (recipes == null) {
            scan.issue(PlanSeverity.WARN, "api_mismatch", sourceId, Map.of("sample", registeredName));
            return OtherSourceStatus.unavailable(sourceId, entry.apiMode(), "api_mismatch", "unverified");
        }
        int index = 0;
        for (Object recipe : recipes) {
            if (recipe == null) { index++; continue; }
            String sample = registeredName + "#" + index;
            try {
                OtherRawRecipe raw = parseGtRecipe(entry, recipe, sample, scan);
                if (raw != null) scan.raws.add(raw);
            } catch (Throwable failure) {
                if (failure instanceof ThreadDeath td) throw td;
                scan.issue(PlanSeverity.WARN, "unreadable_input", sourceId, Map.of("sample", sample));
            }
            index++;
        }
        return OtherSourceStatus.available(sourceId, entry.apiMode(), "reflection");
    }

    private OtherRawRecipe parseGtRecipe(OtherSourceTable.Entry entry, Object recipe, String sample, Scan scan) {
        String sourceId = entry.sourceId();
        List<Object> inStacks = objects(safeField(port, recipe, "mInputs"));
        List<Object> outStacks = objects(safeField(port, recipe, "mOutputs"));
        List<Object> inFluids = objects(safeField(port, recipe, "mFluidInputs"));
        List<Object> outFluids = objects(safeField(port, recipe, "mFluidOutputs"));
        Object altFluidObj = safeField(port, recipe, "mAltFluidInputs");
        if (altFluidObj instanceof Object[] arr && arr.length > 0) {
            scan.issue(PlanSeverity.WARN, "unverified", sourceId, Map.of("sample", sample));
            return null;
        }
        List<Integer> inChances = ints(safeField(port, recipe, "mInputChances"));
        List<Integer> inFluidChances = ints(safeField(port, recipe, "mFluidInputChances"));
        List<Integer> outChances = ints(safeField(port, recipe, "mOutputChances"));
        List<Integer> outFluidChances = ints(safeField(port, recipe, "mFluidOutputChances"));
        if ((!inChances.isEmpty() && inChances.size() != inStacks.size())
                || (!inFluidChances.isEmpty() && inFluidChances.size() != inFluids.size())
                || (!outChances.isEmpty() && outChances.size() != outStacks.size())
                || (!outFluidChances.isEmpty() && outFluidChances.size() != outFluids.size())) {
            scan.issue(PlanSeverity.WARN, "chance_mismatch", sourceId, Map.of("sample", sample));
            return null;
        }
        List<OtherRawInput> inputs = new ArrayList<>();
        for (int i = 0; i < inStacks.size(); i++) {
            ItemKey key = port.itemKey(inStacks.get(i));
            if (key == null) { scan.issue(PlanSeverity.WARN, "unreadable_input", sourceId, Map.of("sample", sample)); return null; }
            inputs.add(new OtherRawInput(List.of(key), List.of(), port.itemCount(inStacks.get(i)),
                    IngredientUse.CONSUME, chance(inChances, i), 0, 0));
        }
        for (int i = 0; i < inFluids.size(); i++) {
            FluidKey key = port.fluidKey(inFluids.get(i));
            int amount = port.fluidAmount(inFluids.get(i));
            if (key == null || amount <= 0) { scan.issue(PlanSeverity.WARN, "unreadable_input", sourceId, Map.of("sample", sample)); return null; }
            inputs.add(new OtherRawInput(List.of(), List.of(key), amount, IngredientUse.CONSUME,
                    chance(inFluidChances, i), 0, 0));
        }
        List<Object> specials = objects(safeField(port, recipe, "mSpecialItems"));
        if (!specials.isEmpty()) {
            if ("chisel".equals(sourceId)) {
                scan.issue(PlanSeverity.WARN, "tool_semantics_unverified", sourceId, Map.of("sample", sample));
                return null;
            }
            for (Object special : specials) {
                ItemKey key = port.itemKey(special);
                if (key == null) { scan.issue(PlanSeverity.WARN, "unreadable_input", sourceId, Map.of("sample", sample)); return null; }
                inputs.add(new OtherRawInput(List.of(key), List.of(), 0, IngredientUse.CATALYST, 0, 0, 0));
            }
        }
        List<OtherRawOutput> rawOutputs = new ArrayList<>();
        List<Integer> rawChances = new ArrayList<>();
        for (int i = 0; i < outStacks.size(); i++) {
            ItemKey key = port.itemKey(outStacks.get(i));
            int count = port.itemCount(outStacks.get(i));
            if (key == null || count <= 0) { scan.issue(PlanSeverity.WARN, "unreadable_input", sourceId, Map.of("sample", sample)); return null; }
            int code = chance(outChances, i);
            rawOutputs.add(new OtherRawOutput(key, null, count, code, OutputRole.EXTRA));
            rawChances.add(code);
        }
        for (int i = 0; i < outFluids.size(); i++) {
            FluidKey key = port.fluidKey(outFluids.get(i));
            int amount = port.fluidAmount(outFluids.get(i));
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
        Object durationObj = safeField(port, recipe, "mDuration");
        int duration = durationObj instanceof Number n ? n.intValue() : 0;
        if (!"cauldron".equals(sourceId) && duration <= 0) {
            scan.issue(PlanSeverity.WARN, "missing_duration", sourceId, Map.of("sample", sample));
            return null;
        }
        if ("cauldron".equals(sourceId) && duration < 0) {
            scan.issue(PlanSeverity.WARN, "invalid_duration", sourceId, Map.of("sample", sample));
            return null;
        }
        long euT = safeField(port, recipe, "mEUt") instanceof Number n ? n.longValue() : 0L;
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

    /** Default production adapter: reflective, read-only, no compile-time optional-mod types. */
    public static final class ReflectionPort implements ReflectivePort {
        @Override
        public Probe probe(String target) {
            int hash = target.indexOf('#');
            String className = hash < 0 ? target : target.substring(0, hash);
            String member = hash < 0 ? "" : target.substring(hash + 1);
            Class<?> type;
            try { type = Class.forName(className, false, McOtherRecipeScanner.class.getClassLoader()); }
            catch (Throwable failure) {
                if (failure instanceof ThreadDeath td) throw td;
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

        @Override
        public Object staticField(String className, String fieldName) {
            try {
                Class<?> type = Class.forName(className, false, McOtherRecipeScanner.class.getClassLoader());
                Class<?> current = type;
                while (current != null) {
                    try {
                        Field field = current.getDeclaredField(fieldName);
                        field.setAccessible(true);
                        return field.get(null);
                    } catch (NoSuchFieldException ignored) { current = current.getSuperclass(); }
                }
                throw new IllegalStateException("static field missing: " + className + "#" + fieldName);
            } catch (RuntimeException failure) {
                throw failure;
            } catch (Throwable failure) {
                if (failure instanceof ThreadDeath td) throw td;
                throw new IllegalStateException("static field read failed: " + className + "#" + fieldName, failure);
            }
        }

        @Override
        public Object inspectField(Object target, String fieldName) {
            if (target == null) throw new IllegalArgumentException("target must not be null");
            Class<?> current = target.getClass();
            while (current != null) {
                try {
                    Field field = current.getDeclaredField(fieldName);
                    field.setAccessible(true);
                    return field.get(target);
                } catch (NoSuchFieldException ignored) { current = current.getSuperclass(); }
                catch (Throwable failure) {
                    if (failure instanceof ThreadDeath td) throw td;
                    throw new IllegalStateException("field read failed: " + fieldName, failure);
                }
            }
            throw new IllegalStateException("field missing: " + fieldName);
        }

        @Override
        public Object invoke(Object target, String methodName, Object... args) {
            if (target == null) throw new IllegalArgumentException("target must not be null");
            return rawInvoke(target, target.getClass(), methodName, args);
        }

        @Override
        public Object invokeStatic(String className, String methodName, Object... args) {
            try {
                Class<?> type = Class.forName(className, false, McOtherRecipeScanner.class.getClassLoader());
                return rawInvoke(null, type, methodName, args);
            } catch (RuntimeException failure) {
                throw failure;
            } catch (Throwable failure) {
                if (failure instanceof ThreadDeath td) throw td;
                throw new IllegalStateException("static invoke failed: " + className + "#" + methodName, failure);
            }
        }

        private static Object rawInvoke(Object target, Class<?> type, String name, Object... args) {
            Class<?> current = type;
            while (current != null) {
                for (Method method : current.getDeclaredMethods()) {
                    if (!method.getName().equals(name) || method.getParameterCount() != args.length) continue;
                    try {
                        method.setAccessible(true);
                        return method.invoke(target, args);
                    } catch (Throwable failure) {
                        if (failure instanceof ThreadDeath td) throw td;
                        if (failure instanceof InvocationTargetException ite && ite.getCause() instanceof ThreadDeath td) throw td;
                        throw new IllegalStateException("invoke failed: " + name, failure);
                    }
                }
                current = current.getSuperclass();
            }
            throw new IllegalStateException("method missing: " + name);
        }

        @Override
        public ItemKey itemKey(Object stack) {
            if (stack == null) return null;
            try {
                Object tag = callQuiet(stack, "getTagCompound");
                if (tag != null) return null;
                Object item = callQuiet(stack, "getItem");
                if (item == null) return null;
                Object registry = fieldOfClass(ITEM, "itemRegistry");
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

        @Override
        public int itemCount(Object stack) {
            if (stack == null) return 0;
            Object count = fieldQuiet(stack, "stackSize");
            return count instanceof Number n ? n.intValue() : 0;
        }

        @Override
        public FluidKey fluidKey(Object fluid) {
            if (fluid == null) return null;
            try {
                if (fieldQuiet(fluid, "tag") != null) return null;
                Object fluidType = callQuiet(fluid, "getFluid");
                if (fluidType == null) return null;
                Object name = fieldQuiet(fluidType, "name");
                if (!(name instanceof String s) || s.isBlank()) name = callQuiet(fluidType, "getName");
                return name instanceof String s && !s.isBlank() ? new FluidKey(s, "") : null;
            } catch (Throwable failure) {
                if (failure instanceof ThreadDeath td) throw td;
                return null;
            }
        }

        @Override
        public int fluidAmount(Object fluid) {
            if (fluid == null) return 0;
            Object amount = fieldQuiet(fluid, "amount");
            return amount instanceof Number n ? n.intValue() : 0;
        }

        @Override
        public boolean isEmptyStack(Object stack) {
            if (stack == null) return true;
            try { return callQuiet(stack, "getItem") == null; }
            catch (Throwable failure) {
                if (failure instanceof ThreadDeath td) throw td;
                return false;
            }
        }

        private static Object fieldOfClass(String className, String name) {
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
            Class<?> current = target.getClass();
            while (current != null) {
                try {
                    Field field = current.getDeclaredField(name);
                    field.setAccessible(true);
                    return field.get(target);
                } catch (NoSuchFieldException ignored) { current = current.getSuperclass(); }
                catch (Throwable failure) {
                    if (failure instanceof ThreadDeath td) throw td;
                    return null;
                }
            }
            return null;
        }
        private static Object callQuiet(Object target, String name) {
            if (target == null) return null;
            Class<?> current = target.getClass();
            while (current != null) {
                for (Method method : current.getDeclaredMethods()) {
                    if (!method.getName().equals(name) || method.getParameterCount() != 0) continue;
                    try {
                        method.setAccessible(true);
                        return method.invoke(target);
                    } catch (Throwable failure) {
                        if (failure instanceof ThreadDeath td) throw td;
                        if (failure instanceof InvocationTargetException ite && ite.getCause() instanceof ThreadDeath td) throw td;
                        return null;
                    }
                }
                current = current.getSuperclass();
            }
            return null;
        }
    }
}
