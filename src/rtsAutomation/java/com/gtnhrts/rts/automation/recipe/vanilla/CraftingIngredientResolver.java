package com.gtnhrts.rts.automation.recipe.vanilla;

import com.gtnhrts.rts.api.resource.ItemKey;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;

/**
 * Pure crafting-input resolver shared by the real MC scanner and headless fixtures.
 *
 * <p>Ore names are expanded through the injected ore lookup (the real scanner uses
 * {@code OreDictionary.getOres}). Wildcard damage stacks ({@code 32767}) are expanded to concrete
 * alternatives through their ore entries and registered subtypes; when that is impossible the
 * recipe fails closed with {@code wildcard_unresolved} instead of leaking an unmatchable wildcard
 * key into planning. NBT-bearing stacks fail closed with {@code unreadable_input}.
 */
final class CraftingIngredientResolver {

    static final int WILDCARD_META = 32767;
    static final String UNREADABLE = "unreadable_input";
    static final String WILDCARD_UNRESOLVED = "wildcard_unresolved";

    /** Reflection-free seam over the game registry; the real scanner supplies one backed by MC/Forge. */
    interface Backend {
        String itemId(Object stack);

        int meta(Object stack);

        boolean hasNbt(Object stack);

        boolean hasSubtypes(Object stack);

        boolean damageable(Object stack);

        List<Object> subtypes(Object stack);

        List<String> oreNames(Object stack);

        List<Object> ores(String name);
    }

    record Resolution(List<ItemKey> alternatives, String failure) {
        Resolution {
            alternatives = List.copyOf(Objects.requireNonNull(alternatives, "alternatives"));
            if (failure != null && !failure.isEmpty()) {
                if (!alternatives.isEmpty()) throw new IllegalArgumentException("failed resolution cannot carry alternatives");
            } else {
                failure = "";
            }
        }

        static Resolution ok(List<ItemKey> alternatives) {
            return new Resolution(alternatives, "");
        }

        static Resolution fail(String reason) {
            return new Resolution(List.of(), Objects.requireNonNull(reason, "reason"));
        }

        boolean ok() {
            return failure.isEmpty();
        }
    }

    private final Backend backend;

    CraftingIngredientResolver(Backend backend) {
        this.backend = Objects.requireNonNull(backend, "backend");
    }

    /** Resolves one raw crafting slot entry: ore name String, ItemStack, or a List of alternatives. */
    Resolution resolveInput(Object entry) {
        try {
            return resolve(entry);
        } catch (RuntimeException | LinkageError unreadable) {
            return Resolution.fail(UNREADABLE);
        }
    }

    private Resolution resolve(Object entry) {
        if (entry == null) return Resolution.fail(UNREADABLE);
        if (entry instanceof String ore) return resolveOreName(ore);
        if (entry instanceof List<?> list) {
            if (list.isEmpty()) return Resolution.fail(UNREADABLE);
            LinkedHashMap<String, ItemKey> merged = new LinkedHashMap<>();
            for (Object element : list) {
                if (element == null) return Resolution.fail(UNREADABLE);
                Resolution part = resolveInput(element);
                if (!part.ok()) return part;
                for (ItemKey key : part.alternatives()) merged.putIfAbsent(key.canonical(), key);
            }
            return merged.isEmpty() ? Resolution.fail(UNREADABLE) : Resolution.ok(sorted(merged.values()));
        }
        return resolveStack(entry, 0);
    }

    private Resolution resolveOreName(String name) {
        if (name == null || name.isBlank()) return Resolution.fail(UNREADABLE);
        List<Object> stacks;
        try {
            stacks = backend.ores(name);
        } catch (RuntimeException | LinkageError unavailable) {
            stacks = null;
        }
        if (stacks == null || stacks.isEmpty()) return Resolution.fail(UNREADABLE);
        LinkedHashMap<String, ItemKey> merged = new LinkedHashMap<>();
        for (Object stack : stacks) {
            Resolution part = resolveStack(stack, 1);
            if (!part.ok()) return part;
            for (ItemKey key : part.alternatives()) merged.putIfAbsent(key.canonical(), key);
        }
        return merged.isEmpty() ? Resolution.fail(UNREADABLE) : Resolution.ok(sorted(merged.values()));
    }

    private Resolution resolveStack(Object stack, int depth) {
        if (stack == null || backend.hasNbt(stack)) return Resolution.fail(UNREADABLE);
        String id = backend.itemId(stack);
        int meta = backend.meta(stack);
        if (id == null || id.isEmpty() || meta < 0 || meta > WILDCARD_META) return Resolution.fail(UNREADABLE);
        if (meta != WILDCARD_META) return Resolution.ok(List.of(new ItemKey(id, meta, "")));

        LinkedHashMap<String, ItemKey> merged = new LinkedHashMap<>();
        if (depth == 0) {
            for (String ore : safeOreNames(stack)) {
                Resolution part = resolveOreName(ore);
                if (!part.ok()) {
                    if (UNREADABLE.equals(part.failure())) return part;
                    continue;
                }
                for (ItemKey key : part.alternatives()) merged.putIfAbsent(key.canonical(), key);
            }
        }
        boolean hasSubtypes = backend.hasSubtypes(stack);
        if (hasSubtypes) {
            List<Object> subs;
            try {
                subs = backend.subtypes(stack);
            } catch (RuntimeException | LinkageError unavailable) {
                subs = List.of();
            }
            for (Object sub : subs == null ? List.of() : subs) {
                if (sub == null) continue;
                if (backend.hasNbt(sub)) return Resolution.fail(UNREADABLE);
                Resolution part = resolveStack(sub, depth + 1);
                if (!part.ok()) continue;
                for (ItemKey key : part.alternatives()) merged.putIfAbsent(key.canonical(), key);
            }
        }
        if (!hasSubtypes || !backend.damageable(stack)) {
            ItemKey zero = new ItemKey(id, 0, "");
            merged.putIfAbsent(zero.canonical(), zero);
        }
        if (merged.isEmpty()) return Resolution.fail(WILDCARD_UNRESOLVED);
        return Resolution.ok(sorted(merged.values()));
    }

    private List<String> safeOreNames(Object stack) {
        try {
            List<String> names = backend.oreNames(stack);
            return names == null ? List.of() : names;
        } catch (RuntimeException | LinkageError unavailable) {
            return List.of();
        }
    }

    private static List<ItemKey> sorted(java.util.Collection<ItemKey> keys) {
        List<ItemKey> out = new ArrayList<>(keys);
        out.sort(java.util.Comparator.comparing(ItemKey::canonical));
        return Collections.unmodifiableList(out);
    }
}
