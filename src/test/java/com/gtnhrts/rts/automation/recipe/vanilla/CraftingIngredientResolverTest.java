package com.gtnhrts.rts.automation.recipe.vanilla;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.resource.ItemKey;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Pure resolution tests for ore-dictionary names, wildcard metadata and NBT fail-closed behaviour.
 * No Minecraft classes or registries are touched: the resolver talks to a fake backend.
 */
final class CraftingIngredientResolverTest {

    private record Stack(String id, int meta, boolean nbt, boolean hasSubtypes, boolean damageable,
            List<Stack> subs, List<String> oreNames) {
        static Stack item(String id, int meta) {
            return new Stack(id, meta, false, false, false, List.of(), List.of());
        }

        static Stack nbt(String id, int meta) {
            return new Stack(id, meta, true, false, false, List.of(), List.of());
        }
    }

    private static final class Backend implements CraftingIngredientResolver.Backend {
        final Map<String, List<Stack>> ores = new LinkedHashMap<>();
        final List<String> oreNameCalls = new ArrayList<>();
        final List<String> oreCalls = new ArrayList<>();

        @Override public String itemId(Object stack) {
            return ((Stack) stack).id;
        }

        @Override public int meta(Object stack) {
            return ((Stack) stack).meta;
        }

        @Override public boolean hasNbt(Object stack) {
            return ((Stack) stack).nbt;
        }

        @Override public boolean hasSubtypes(Object stack) {
            return ((Stack) stack).hasSubtypes;
        }

        @Override public boolean damageable(Object stack) {
            return ((Stack) stack).damageable;
        }

        @Override public List<Object> subtypes(Object stack) {
            List<Object> out = new ArrayList<>();
            out.addAll(((Stack) stack).subs);
            return out;
        }

        @Override public List<String> oreNames(Object stack) {
            oreNameCalls.add(((Stack) stack).id);
            return ((Stack) stack).oreNames;
        }

        @Override public List<Object> ores(String name) {
            oreCalls.add(name);
            List<Object> out = new ArrayList<>();
            out.addAll(ores.getOrDefault(name, List.of()));
            return out;
        }
    }

    @Test
    void oreNameExpandsConcreteStacksThroughOreLookup() {
        Backend backend = new Backend();
        backend.ores.put("ingotIron", List.of(Stack.item("minecraft:iron_ingot", 0),
                Stack.item("mod:iron_ingot", 2)));
        CraftingIngredientResolver resolver = new CraftingIngredientResolver(backend);
        CraftingIngredientResolver.Resolution resolved = resolver.resolveInput("ingotIron");
        assertTrue(resolved.ok(), resolved.failure());
        assertEquals(List.of(new ItemKey("mod:iron_ingot", 2, ""),
                new ItemKey("minecraft:iron_ingot", 0, "")), sorted(resolved.alternatives()));
        assertEquals(List.of("ingotIron"), backend.oreCalls);
    }

    @Test
    void wildcardExpandsThroughOreNamesAndRegisteredSubtypes() {
        Stack planks0 = Stack.item("minecraft:planks", 0);
        Stack planks1 = Stack.item("minecraft:planks", 1);
        Stack planks2 = Stack.item("minecraft:planks", 2);
        Stack wildcard = new Stack("minecraft:planks", 32767, false, true, false,
                List.of(planks0, planks1, planks2), List.of("plankWood"));
        Stack oreWildcard = new Stack("minecraft:planks", 32767, false, true, false,
                List.of(planks0, planks1, planks2), List.of());
        Backend backend = new Backend();
        backend.ores.put("plankWood", List.of(oreWildcard));
        CraftingIngredientResolver.Resolution resolved =
                new CraftingIngredientResolver(backend).resolveInput(wildcard);
        assertTrue(resolved.ok(), resolved.failure());
        List<String> keys = resolved.alternatives().stream().map(ItemKey::canonical).toList();
        assertEquals(3, keys.size());
        assertTrue(keys.contains(new ItemKey("minecraft:planks", 0, "").canonical()));
        assertTrue(keys.contains(new ItemKey("minecraft:planks", 1, "").canonical()));
        assertTrue(keys.contains(new ItemKey("minecraft:planks", 2, "").canonical()));
        assertTrue(resolved.alternatives().stream().noneMatch(k -> k.meta() == 32767));
        assertEquals(List.of("plankWood"), backend.oreCalls);
    }

    @Test
    void wildcardWithoutAnyConcreteResolutionFailsClosed() {
        // A damageable subtype item with no enumerable subtypes/ore entries cannot be expanded.
        Stack wildcard = new Stack("mod:weird", 32767, false, true, true, List.of(), List.of());
        CraftingIngredientResolver.Resolution resolved =
                new CraftingIngredientResolver(new Backend()).resolveInput(wildcard);
        assertFalse(resolved.ok());
        assertEquals("wildcard_unresolved", resolved.failure());
        assertTrue(resolved.alternatives().isEmpty());
    }

    @Test
    void plainWildcardSingleMetaItemResolvesToMetaZero() {
        Stack wildcard = new Stack("minecraft:stick", 32767, false, false, true, List.of(), List.of());
        CraftingIngredientResolver.Resolution resolved =
                new CraftingIngredientResolver(new Backend()).resolveInput(wildcard);
        assertTrue(resolved.ok(), resolved.failure());
        assertEquals(List.of(new ItemKey("minecraft:stick", 0, "")), resolved.alternatives());
    }

    @Test
    void nbtStacksAndNbtOreEntriesFailClosed() {
        CraftingIngredientResolver resolver = new CraftingIngredientResolver(new Backend());
        CraftingIngredientResolver.Resolution direct = resolver.resolveInput(Stack.nbt("minecraft:cobblestone", 0));
        assertFalse(direct.ok());
        assertEquals("unreadable_input", direct.failure());
        assertTrue(direct.alternatives().isEmpty());

        Backend backend = new Backend();
        backend.ores.put("ingotIron", List.of(Stack.item("minecraft:iron_ingot", 0),
                Stack.nbt("mod:special_iron", 0)));
        CraftingIngredientResolver.Resolution ore =
                new CraftingIngredientResolver(backend).resolveInput("ingotIron");
        assertFalse(ore.ok());
        assertEquals("unreadable_input", ore.failure());
    }

    @Test
    void listsMergeAlternativesAndEmptyOrMissingInputsFailClosed() {
        Backend backend = new Backend();
        backend.ores.put("ingotIron", List.of(Stack.item("minecraft:iron_ingot", 0)));
        CraftingIngredientResolver resolver = new CraftingIngredientResolver(backend);
        CraftingIngredientResolver.Resolution list = resolver.resolveInput(List.of(
                "ingotIron", Stack.item("mod:iron_ingot", 2)));
        assertTrue(list.ok(), list.failure());
        assertEquals(List.of(new ItemKey("mod:iron_ingot", 2, ""),
                new ItemKey("minecraft:iron_ingot", 0, "")), sorted(list.alternatives()));
        assertEquals("unreadable_input", resolver.resolveInput(List.of()).failure());
        assertEquals("unreadable_input", resolver.resolveInput("ingotMissing").failure());
        assertEquals("unreadable_input", resolver.resolveInput(null).failure());
        assertEquals("unreadable_input", resolver.resolveInput(new Object()).failure());
    }

    private static List<ItemKey> sorted(List<ItemKey> keys) {
        List<ItemKey> out = new ArrayList<>(keys);
        out.sort(java.util.Comparator.comparing(ItemKey::canonical));
        return out;
    }
}
