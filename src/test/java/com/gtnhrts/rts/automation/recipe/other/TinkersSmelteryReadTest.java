package com.gtnhrts.rts.automation.recipe.other;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.plan.*;
import com.gtnhrts.rts.api.recipe.*;
import com.gtnhrts.rts.api.resource.*;
import com.gtnhrts.rts.autocore.recipe.model.RecipeModelLimits;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import org.junit.jupiter.api.Test;

public final class TinkersSmelteryReadTest {
    public static final class Fixtures {
        private Fixtures() { }
        public static ItemKey item(String id) { return new ItemKey(id, 0, ""); }
        public static ItemKey item(String id, int meta) { return new ItemKey(id, meta, ""); }
        public static FluidKey fluid(String name) { return new FluidKey(name, ""); }
        public static RecipeConditions conditions(int minTier, int heat, boolean cleanroom, int circuit,
                List<ItemKey> controller, Set<String> allowed, boolean formed, boolean maintenance) {
            return new RecipeConditions(minTier, heat, cleanroom, circuit, controller, allowed, formed, maintenance);
        }
        public static RecipeConditions baseConditions() {
            return conditions(0, 0, false, -1, List.of(), Set.of(), false, false);
        }
        public static RecipeConditions allowedConditions(String machineId, boolean formed, boolean maintenance) {
            return conditions(0, 0, false, -1, List.of(), Set.of(machineId), formed, maintenance);
        }
        public static OtherReadContext ctx(String catalogId) {
            return new OtherReadContext(catalogId, 7L, 42L, RecipeModelLimits.standard(), OtherReadLimits.standard());
        }
        public static OtherReadContext ctx(String catalogId, OtherReadLimits limits) {
            return new OtherReadContext(catalogId, 7L, 42L, RecipeModelLimits.standard(), limits);
        }
        public static OtherSourceStatus availableStatus(String sourceId) {
            OtherSourceTable.Entry entry = OtherSourceTable.find(sourceId).orElseThrow();
            return OtherSourceStatus.available(sourceId, entry.apiMode(), "fixture");
        }
        public static List<OtherSourceStatus> allAvailableStatuses() {
            List<OtherSourceStatus> list = new ArrayList<>();
            for (OtherSourceTable.Entry entry : OtherSourceTable.all()) {
                list.add(OtherSourceStatus.available(entry.sourceId(), entry.apiMode(), "fixture"));
            }
            return list;
        }
        public static OtherRawInput input(List<ItemKey> items, List<FluidKey> fluids, int count,
                IngredientUse use, int chanceCode, int batchQuantum, int toolUses) {
            return new OtherRawInput(items, fluids, count, use, chanceCode, batchQuantum, toolUses);
        }
        public static OtherRawInput consumeItem(ItemKey key, int count, int chanceCode, int batchQuantum) {
            return input(List.of(key), List.of(), count, IngredientUse.CONSUME, chanceCode, batchQuantum, 0);
        }
        public static OtherRawInput consumeItems(List<ItemKey> keys, int count, int chanceCode, int batchQuantum) {
            return input(keys, List.of(), count, IngredientUse.CONSUME, chanceCode, batchQuantum, 0);
        }
        public static OtherRawInput consumeFluid(FluidKey key, int amountMb, int chanceCode, int batchQuantum) {
            return input(List.of(), List.of(key), amountMb, IngredientUse.CONSUME, chanceCode, batchQuantum, 0);
        }
        public static OtherRawInput catalyst(ItemKey key) {
            return input(List.of(key), List.of(), 0, IngredientUse.CATALYST, 0, 0, 0);
        }
        public static OtherRawInput tool(ItemKey key, int toolUses) {
            return input(List.of(key), List.of(), 0, IngredientUse.TOOL, 0, 0, toolUses);
        }
        public static OtherRawOutput itemOutput(ItemKey key, int count, int chanceCode, OutputRole role) {
            return new OtherRawOutput(key, null, count, chanceCode, role);
        }
        public static OtherRawOutput fluidOutput(FluidKey key, int amountMb, int chanceCode, OutputRole role) {
            return new OtherRawOutput(null, key, amountMb, chanceCode, role);
        }
        public static OtherRawRecipe raw(String sourceId, RecipeKind kind, List<OtherRawInput> inputs,
                List<OtherRawOutput> outputs, int durationTicks, RecipeConditions conditions, FuelSpec fuel) {
            return raw(sourceId, kind, inputs, outputs, durationTicks, conditions, fuel, Set.of(), Map.of(),
                    OtherRawRecipe.VERIFIED);
        }
        public static OtherRawRecipe raw(String sourceId, RecipeKind kind, List<OtherRawInput> inputs,
                List<OtherRawOutput> outputs, int durationTicks, RecipeConditions conditions, FuelSpec fuel,
                Set<RecipeFlag> flags, Map<String, String> hints, String verification) {
            String group = OtherSourceTable.find(sourceId).map(OtherSourceTable.Entry::machineGroup).orElse(sourceId);
            return raw(sourceId, group, kind, inputs, outputs, durationTicks, conditions, fuel, flags, hints, verification);
        }
        public static OtherRawRecipe raw(String sourceId, String machineGroup, RecipeKind kind,
                List<OtherRawInput> inputs, List<OtherRawOutput> outputs, int durationTicks,
                RecipeConditions conditions, FuelSpec fuel, Set<RecipeFlag> flags,
                Map<String, String> hints, String verification) {
            return new OtherRawRecipe(sourceId, machineGroup, kind, inputs, outputs, durationTicks,
                    conditions, fuel, flags, hints, verification);
        }
        public static OtherRecipeSnapshot snapshot(List<OtherRawRecipe> raws, List<OtherSourceStatus> statuses) {
            return new OtherRecipeSnapshot(15L, raws, List.of(), statuses);
        }
        public static OtherRecipeSnapshot snapshot(List<OtherRawRecipe> raws, List<OtherSourceStatus> statuses,
                List<OtherScanIssue> issues) {
            return new OtherRecipeSnapshot(15L, raws, issues, statuses);
        }
        public static OtherRecipeSnapshot snapshot(List<OtherRawRecipe> raws) {
            return snapshot(raws, allAvailableStatuses());
        }
        public static OtherRecipeReader reader(OtherRecipeSnapshot snapshot) {
            return new OtherRecipeReader(c -> snapshot);
        }
        public static OtherRecipeReadResult read(OtherRecipeSnapshot snapshot) {
            return reader(snapshot).readAll(ctx("other-fixture"));
        }
        public static OtherRecipeReadResult read(OtherRecipeSnapshot snapshot, OtherReadLimits limits) {
            return reader(snapshot).readAll(ctx("other-fixture", limits));
        }
        public static Recipe onlyRecipe(OtherRecipeReadResult result) {
            assertEquals(1, result.catalog().recipes().size());
            return result.catalog().recipes().get(0);
        }
        public static Recipe bySource(OtherRecipeReadResult result, String sourceId) {
            return result.catalog().recipes().stream().filter(r -> r.sourceId().equals(sourceId))
                    .findFirst().orElseThrow();
        }
        public static void assertNoWarnOrError(OtherRecipeReadResult result) {
            assertTrue(result.catalog().diagnostics().stream().noneMatch(d -> d.severity() != PlanSeverity.INFO),
                    () -> "unexpected WARN/ERROR diagnostics: " + result.catalog().diagnostics());
        }
        public static PlanDiagnostic diagnostic(OtherRecipeReadResult result, String sourceId, String reason) {
            String key = OtherRecipeDiagnostics.KEY_PREFIX + reason;
            return result.catalog().diagnostics().stream()
                    .filter(d -> d.nodeKey().equals(sourceId) && d.messageKey().equals(key))
                    .findFirst().orElseThrow();
        }
        public static FuelSpec tinkersFuel(FluidKey lava) {
            return new FuelSpec(List.of(), List.of(lava), 1, 1000, false);
        }

        /** Test-only fake of the reflective port; exercises the real extractor state machine. */
        public static final class FakePort implements McOtherRecipeScanner.ReflectivePort {
            private final Set<String> present = new LinkedHashSet<>();
            private final Map<String, Object> statics = new LinkedHashMap<>();
            private final Map<String, Function<Object[], Object>> staticCalls = new LinkedHashMap<>();

            public FakePort() {
                for (OtherSourceTable.Entry entry : OtherSourceTable.all()) {
                    for (String target : entry.probeTargets()) {
                        present.add(target);
                        int hash = target.indexOf('#');
                        if (hash >= 0) present.add(target.substring(0, hash));
                    }
                }
            }
            public FakePort hideClass(String className) {
                present.removeIf(target -> target.equals(className) || target.startsWith(className + "#"));
                return this;
            }
            public FakePort hideMember(String classMember) {
                present.remove(classMember);
                return this;
            }
            public FakePort staticField(String classMember, Object value) {
                statics.put(classMember, value);
                return this;
            }
            public FakePort staticCall(String classMember, Function<Object[], Object> call) {
                staticCalls.put(classMember, call);
                return this;
            }
            @Override public McOtherRecipeScanner.Probe probe(String target) {
                int hash = target.indexOf('#');
                String type = hash < 0 ? target : target.substring(0, hash);
                if (!present.contains(type)) return McOtherRecipeScanner.Probe.MISSING_CLASS;
                if (hash >= 0 && !present.contains(target)) return McOtherRecipeScanner.Probe.MISSING_MEMBER;
                return McOtherRecipeScanner.Probe.OK;
            }
            @Override public Object staticField(String className, String fieldName) {
                String key = className + "#" + fieldName;
                if (!statics.containsKey(key)) throw new IllegalStateException("no fake static " + key);
                return statics.get(key);
            }
            @Override public Object inspectField(Object target, String fieldName) {
                if (target instanceof Map<?, ?> map && map.containsKey(fieldName)) return map.get(fieldName);
                throw new IllegalStateException("no fake field " + fieldName);
            }
            @Override public Object invoke(Object target, String methodName, Object... args) {
                if (target instanceof Map<?, ?> map && map.containsKey(methodName)) return map.get(methodName);
                throw new IllegalStateException("no fake method " + methodName);
            }
            @Override public Object invokeStatic(String className, String methodName, Object... args) {
                Function<Object[], Object> call = staticCalls.get(className + "#" + methodName);
                if (call == null) throw new IllegalStateException("no fake static call " + className + "#" + methodName);
                return call.apply(args);
            }
            @Override public ItemKey itemKey(Object stack) {
                if (stack == null) return null;
                if (stack instanceof ItemKey key) return key;
                if (!(stack instanceof Map<?, ?> map)) return null;
                if (Boolean.TRUE.equals(map.get("empty")) || Boolean.TRUE.equals(map.get("unreadable"))) return null;
                Object nbt = map.get("nbt");
                if (nbt != null && !String.valueOf(nbt).isEmpty()) return null;
                Object itemId = map.get("itemId");
                if (!(itemId instanceof String id) || id.isBlank()) return null;
                Object metaObj = map.get("meta");
                int meta = metaObj instanceof Number n ? n.intValue() : 0;
                return new ItemKey(id, meta, "");
            }
            @Override public int itemCount(Object stack) {
                if (stack instanceof Map<?, ?> map && map.get("count") instanceof Number n) return n.intValue();
                return 0;
            }
            @Override public FluidKey fluidKey(Object fluid) {
                if (fluid == null) return null;
                if (fluid instanceof FluidKey key) return key;
                if (!(fluid instanceof Map<?, ?> map)) return null;
                Object nbt = map.get("nbt");
                if (nbt != null && !String.valueOf(nbt).isEmpty()) return null;
                Object name = map.get("fluid");
                return name instanceof String s && !s.isBlank() ? new FluidKey(s, "") : null;
            }
            @Override public int fluidAmount(Object fluid) {
                if (fluid instanceof Map<?, ?> map && map.get("amount") instanceof Number n) return n.intValue();
                return 0;
            }
            @Override public boolean isEmptyStack(Object stack) {
                return stack == null || (stack instanceof Map<?, ?> map && Boolean.TRUE.equals(map.get("empty")));
            }
        }

        public static Map<String, Object> fakeItem(String id, int count) {
            return Map.of("itemId", id, "meta", 0, "count", count);
        }
        public static Map<String, Object> fakeFluid(String fluid, int amount) {
            return Map.of("fluid", fluid, "amount", amount);
        }
    }

    @Test
    void smeltingAndAlloyRecipesKeepMillibucketsFuelCatalystAndKind() {
        ItemKey ore = Fixtures.item("test:ore");
        FluidKey lava = Fixtures.fluid("minecraft:lava");
        FluidKey moltenIron = Fixtures.fluid("test:molten_iron");
        FluidKey moltenGold = Fixtures.fluid("test:molten_gold");
        FluidKey alloy = Fixtures.fluid("test:alloy");
        RecipeConditions tinkersConditions = Fixtures.conditions(0, 0, false, -1, List.of(),
                Set.of("tinkers.smeltery"), true, false);
        FuelSpec fuel = Fixtures.tinkersFuel(lava);
        OtherRawRecipe smelt = Fixtures.raw("tinkers.smeltery", RecipeKind.SMELTERY,
                List.of(Fixtures.consumeItem(ore, 1, 0, 1)),
                List.of(Fixtures.fluidOutput(moltenIron, 144, 0, OutputRole.PRIMARY)), 40,
                tinkersConditions, fuel);
        OtherRawRecipe alloyRecipe = Fixtures.raw("tinkers.smeltery", RecipeKind.SMELTERY,
                List.of(Fixtures.consumeFluid(moltenIron, 144, 0, 1),
                        Fixtures.consumeFluid(moltenGold, 72, 0, 1)),
                List.of(Fixtures.fluidOutput(alloy, 216, 0, OutputRole.PRIMARY)), 20,
                tinkersConditions, fuel);
        OtherRecipeSnapshot snapshot = Fixtures.snapshot(List.of(smelt, alloyRecipe));
        OtherRecipeReadResult result = Fixtures.read(snapshot);
        assertEquals(2, result.catalog().recipes().size());
        for (Recipe recipe : result.catalog().recipes()) {
            assertTrue(recipe.id().canonical().matches("tinkers:smeltery/[0-9a-f]{16}"));
            assertEquals("tinkers.smeltery", recipe.sourceId());
            assertEquals(RecipeKind.SMELTERY, recipe.kind());
            assertEquals("tinkers.smeltery", recipe.machineGroup());
            assertEquals(0, recipe.conditions().minTier());
            assertTrue(recipe.conditions().requireFormedStructure());
            assertFalse(recipe.conditions().requireMaintenance());
            assertEquals(Set.of("tinkers.smeltery"), recipe.conditions().allowedMachineIds());
            assertNotNull(recipe.fuel());
            assertEquals(List.of(lava), recipe.fuel().anyOfFluids());
            assertTrue(recipe.fuel().anyOfItems().isEmpty());
            assertEquals(1, recipe.fuel().minUnitsPerBatch());
            assertEquals(1000, recipe.fuel().burnTicksPerUnit());
            assertFalse(recipe.fuel().residualAllowed());
            assertEquals(OutputRole.PRIMARY, recipe.outputs().get(0).role());
            assertEquals(10_000, recipe.outputs().get(0).chanceBp());
            assertTrue(result.layouts().layoutOf(recipe.id()).isPresent());
            assertNull(result.layouts().layoutOf(recipe.id()).orElseThrow().toolInput());
            assertNull(result.layouts().layoutOf(recipe.id()).orElseThrow().castInput());
        }
        Recipe smelting = result.catalog().recipes().stream().filter(r -> r.durationTicks() == 40)
                .findFirst().orElseThrow();
        Ingredient smeltInput = smelting.inputs().get(0);
        assertEquals(List.of(ore), smeltInput.anyOfItems());
        assertEquals(1, smeltInput.count());
        assertEquals(1, smeltInput.batchQuantum());
        assertEquals(10_000, smeltInput.consumeChanceBp());
        OutputSpec smeltOutput = smelting.outputs().get(0);
        assertNull(smeltOutput.item());
        assertEquals(moltenIron, smeltOutput.fluid());
        assertEquals(144, smeltOutput.count());
        Recipe alloying = result.catalog().recipes().stream().filter(r -> r.durationTicks() == 20)
                .findFirst().orElseThrow();
        assertEquals(2, alloying.inputs().size());
        assertEquals(List.of(moltenIron), alloying.inputs().get(0).anyOfFluids());
        assertEquals(144, alloying.inputs().get(0).count());
        assertEquals(List.of(moltenGold), alloying.inputs().get(1).anyOfFluids());
        assertEquals(72, alloying.inputs().get(1).count());
        assertEquals(1, alloying.inputs().get(0).batchQuantum());
        assertEquals(216, alloying.outputs().get(0).count());
        assertTrue(result.issues().isEmpty());
        Fixtures.assertNoWarnOrError(result);
        // All Tinkers limitations are exported and aggregated once per source as INFO.
        assertTrue(result.limitations().containsAll(OtherRecipeLimitations.of("tinkers.smeltery")));
        assertEquals(3, OtherRecipeLimitations.of("tinkers.smeltery").size());
        PlanDiagnostic limitations = Fixtures.diagnostic(result, "tinkers.smeltery", "limitations");
        assertEquals(PlanSeverity.INFO, limitations.severity());
        assertEquals(3, limitations.args().get("count"));
        assertEquals(-1, limitations.stageIndex());
        assertEquals(result, Fixtures.read(snapshot));
    }

    @Test
    void castingMoldIsCatalystAndLayoutResolvesCastInputHint() {
        FluidKey molten = Fixtures.fluid("test:molten");
        ItemKey mold = Fixtures.item("test:cast_mold");
        ItemKey ingot = Fixtures.item("test:ingot");
        FluidKey lava = Fixtures.fluid("minecraft:lava");
        OtherRawRecipe raw = Fixtures.raw("tinkers.smeltery", RecipeKind.SMELTERY,
                List.of(Fixtures.consumeFluid(molten, 144, 0, 1), Fixtures.catalyst(mold)),
                List.of(Fixtures.itemOutput(ingot, 1, 0, OutputRole.PRIMARY)), 10,
                Fixtures.allowedConditions("tinkers.smeltery", true, false), Fixtures.tinkersFuel(lava),
                Set.of(), Map.of("castInput", mold.canonical()), OtherRawRecipe.VERIFIED);
        OtherRecipeReadResult result = Fixtures.read(Fixtures.snapshot(List.of(raw)));
        Recipe recipe = Fixtures.onlyRecipe(result);
        assertEquals(2, recipe.inputs().size());
        assertEquals(IngredientUse.CONSUME, recipe.inputs().get(0).use());
        assertEquals(List.of(molten), recipe.inputs().get(0).anyOfFluids());
        Ingredient moldInput = recipe.inputs().get(1);
        assertEquals(IngredientUse.CATALYST, moldInput.use());
        assertEquals(0, moldInput.count());
        assertEquals(0, moldInput.consumeChanceBp());
        assertEquals(0, moldInput.batchQuantum());
        assertEquals(0, moldInput.toolUsesPerBatch());
        assertEquals(List.of(mold), moldInput.anyOfItems());
        OutputSpec output = recipe.outputs().get(0);
        assertEquals(ingot, output.item());
        assertEquals(1, output.count());
        assertEquals(10_000, output.chanceBp());
        OtherRecipeLayout layout = result.layouts().layoutOf(recipe.id()).orElseThrow();
        assertEquals(mold, layout.castInput());
        assertNull(layout.toolInput());
        assertEquals("tinkers.smeltery", layout.sourceId());
        assertEquals(0, layout.gridWidth());
        assertEquals(0, layout.gridHeight());
        assertTrue(layout.slotToInput().isEmpty());
        assertNull(layout.emptyContainer());
        assertNull(layout.filledContainer());
        assertEquals(0, layout.containedFluidMb());
        assertTrue(result.issues().isEmpty());
        Fixtures.assertNoWarnOrError(result);
    }

    @Test
    void unverifiedTinkersRecipeIsNotPublishedAndReportsUnverified() {
        ItemKey ore = Fixtures.item("test:ore");
        FluidKey molten = Fixtures.fluid("test:molten");
        FluidKey lava = Fixtures.fluid("minecraft:lava");
        OtherRawRecipe raw = Fixtures.raw("tinkers.smeltery", RecipeKind.SMELTERY,
                List.of(Fixtures.consumeItem(ore, 1, 0, 1)),
                List.of(Fixtures.fluidOutput(molten, 144, 0, OutputRole.PRIMARY)), 40,
                Fixtures.allowedConditions("tinkers.smeltery", true, false), Fixtures.tinkersFuel(lava),
                Set.of(), Map.of(), "unverified");
        OtherRecipeReadResult result = Fixtures.read(Fixtures.snapshot(List.of(raw)));
        assertTrue(result.catalog().recipes().isEmpty());
        assertEquals(1, result.issues().size());
        OtherScanIssue issue = result.issues().get(0);
        assertEquals("tinkers.smeltery", issue.sourceId());
        assertEquals(PlanSeverity.WARN, issue.severity());
        assertEquals("rts.automation.recipe.other.diag.unverified", issue.messageKey());
        assertEquals("tinkers.smeltery#0", issue.args().get("sample"));
        PlanDiagnostic diagnostic = Fixtures.diagnostic(result, "tinkers.smeltery", "unverified");
        assertEquals("RTS-PLAN-002", diagnostic.code());
        assertEquals(PlanSeverity.WARN, diagnostic.severity());
        assertEquals(-1, diagnostic.stageIndex());
        assertEquals("RTS-PLAN-002", result.catalog().diagnostics().get(0).code());
    }

    @Test
    void reflectiveExtractionReadsSmeltingAlloyAndCastingFromRegistryAndHonoursMissingThreeStates() {
        Fixtures.FakePort port = new Fixtures.FakePort();
        Map<Object, Object> smeltRecipes = new LinkedHashMap<>();
        smeltRecipes.put(List.of(Fixtures.fakeItem("test:ore", 1)),
                Fixtures.fakeFluid("test:molten_iron", 144));
        List<Object> alloyRecipes = List.of(Map.<String, Object>of(
                "getResult", Fixtures.fakeFluid("test:alloy", 216),
                "getInputs", List.of(Fixtures.fakeFluid("test:molten_iron", 144),
                        Fixtures.fakeFluid("test:molten_gold", 72))));
        List<Object> castingRecipes = List.of(Map.<String, Object>of(
                "getInput", Fixtures.fakeFluid("test:molten_iron", 144),
                "getCast", Fixtures.fakeItem("test:cast_mold", 1),
                "getOutput", Fixtures.fakeItem("test:cast_ingot", 1)));
        port.staticField("tconstruct.library.crafting.Smeltery#smelteryRecipes", smeltRecipes)
                .staticField("tconstruct.library.crafting.Smeltery#alloyRecipes", alloyRecipes)
                .staticField("tconstruct.library.crafting.Smeltery#castingRecipes", castingRecipes);
        OtherRecipeReader reader = new OtherRecipeReader(new McOtherRecipeScanner(port));
        OtherRecipeReadResult result = reader.readSource("tinkers.smeltery", Fixtures.ctx("tinkers-reflect"));
        OtherSourceStatus status = result.statuses().stream().filter(s -> s.sourceId().equals("tinkers.smeltery"))
                .findFirst().orElseThrow();
        assertTrue(status.available());
        assertEquals("reflection", status.verification());
        assertEquals(3, result.catalog().recipes().size());
        for (Recipe recipe : result.catalog().recipes()) {
            assertTrue(recipe.id().canonical().matches("tinkers:smeltery/[0-9a-f]{16}"));
            assertEquals("tinkers.smeltery", recipe.sourceId());
            assertEquals(RecipeKind.SMELTERY, recipe.kind());
            assertEquals("tinkers.smeltery", recipe.machineGroup());
            assertTrue(recipe.conditions().requireFormedStructure());
            assertFalse(recipe.conditions().requireMaintenance());
            assertEquals(Set.of("tinkers.smeltery"), recipe.conditions().allowedMachineIds());
            assertNotNull(recipe.fuel());
            assertEquals(List.of(Fixtures.fluid("minecraft:lava")), recipe.fuel().anyOfFluids());
            assertEquals(1, recipe.fuel().minUnitsPerBatch());
            assertEquals(1000, recipe.fuel().burnTicksPerUnit());
            assertFalse(recipe.fuel().residualAllowed());
            assertTrue(result.layouts().layoutOf(recipe.id()).isPresent());
        }
        Recipe smelt = result.catalog().recipes().stream().filter(r -> r.outputs().size() == 1
                && r.outputs().get(0).fluid() != null && r.outputs().get(0).fluid().fluidName().equals("test:molten_iron")
                && r.inputs().size() == 1).findFirst().orElseThrow();
        assertEquals(144, smelt.outputs().get(0).count());
        assertEquals(1, smelt.inputs().get(0).count());
        assertEquals(List.of(Fixtures.item("test:ore")), smelt.inputs().get(0).anyOfItems());
        Ingredient catalyst = result.catalog().recipes().stream()
                .filter(r -> r.outputs().get(0).item() != null
                        && r.outputs().get(0).item().equals(Fixtures.item("test:cast_ingot")))
                .findFirst().orElseThrow().inputs().get(1);
        assertEquals(IngredientUse.CATALYST, catalyst.use());
        assertEquals(0, catalyst.count());
        Recipe casting = result.catalog().recipes().stream()
                .filter(r -> r.outputs().get(0).item() != null
                        && r.outputs().get(0).item().equals(Fixtures.item("test:cast_ingot")))
                .findFirst().orElseThrow();
        assertEquals(Fixtures.item("test:cast_mold"),
                result.layouts().layoutOf(casting.id()).orElseThrow().castInput());
        assertTrue(result.issues().isEmpty(), () -> "unexpected issues " + result.issues());
        Fixtures.assertNoWarnOrError(result);
        // Normal path produces recipes; missing class and missing member degrade explicitly.
        OtherSourceTable.Entry tinkersEntry = OtherSourceTable.find("tinkers.smeltery").orElseThrow();
        McOtherRecipeScanner.Probe sourceProbe = port.probe(tinkersEntry.probeTargets().get(0));
        assertEquals(McOtherRecipeScanner.Probe.OK, sourceProbe);
        Fixtures.FakePort missingClass = new Fixtures.FakePort()
                .hideClass("tconstruct.library.crafting.Smeltery");
        OtherRecipeReadResult absent = new OtherRecipeReader(new McOtherRecipeScanner(missingClass))
                .readSource("tinkers.smeltery", Fixtures.ctx("tinkers-absent"));
        assertTrue(absent.catalog().recipes().isEmpty());
        assertFalse(absent.statuses().get(0).available());
        assertEquals("provider_unavailable", absent.statuses().get(0).reason());
        assertEquals("rts.automation.recipe.other.diag.provider_unavailable", absent.issues().get(0).messageKey());
        Fixtures.FakePort missingMember = new Fixtures.FakePort()
                .hideMember("tconstruct.library.crafting.Smeltery#castingRecipes");
        OtherRecipeReadResult mismatch = new OtherRecipeReader(new McOtherRecipeScanner(missingMember))
                .readSource("tinkers.smeltery", Fixtures.ctx("tinkers-mismatch"));
        assertTrue(mismatch.catalog().recipes().isEmpty());
        assertFalse(mismatch.statuses().get(0).available());
        assertEquals("api_mismatch", mismatch.statuses().get(0).reason());
        assertEquals("rts.automation.recipe.other.diag.api_mismatch", mismatch.issues().get(0).messageKey());
    }
}
