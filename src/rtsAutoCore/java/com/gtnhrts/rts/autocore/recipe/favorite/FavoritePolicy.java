package com.gtnhrts.rts.autocore.recipe.favorite;

import com.gtnhrts.rts.api.plan.PlanPolicy;
import com.gtnhrts.rts.api.recipe.Recipe;
import com.gtnhrts.rts.api.recipe.RecipeCatalog;
import com.gtnhrts.rts.api.recipe.RecipeFlag;
import com.gtnhrts.rts.api.recipe.RecipeId;
import com.gtnhrts.rts.api.resource.ResourceKey;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Explicit bridge from favorites to C04 planning policy. Only {@link FavoriteSelectionMode#PINNED}
 * can add a pin, and only when live catalog evidence still matches the favorite recipe. Existing
 * caller pins always win; conflicting favorites do not silently pick one. Preferences are exposed
 * as read-only advisory order for an explicit planner/UI consumer, never as automatic pins. This
 * class changes no inventory, permission, world state, task or running order.
 */
public final class FavoritePolicy {

    private FavoritePolicy() {}

    public record Conflict(ResourceKey targetKey, String reason) {
        public Conflict {
            Objects.requireNonNull(targetKey, "targetKey");
            Objects.requireNonNull(reason, "reason");
            if (reason.isEmpty() || !reason.matches("[a-z][a-z0-9_]*")) {
                throw new FavoriteException(FavoriteCodes.INVALID, FavoriteCodes.INVALID_KEY);
            }
        }

        public String messageKey() {
            return "rts.automation.favorite.conflict." + reason;
        }
    }

    public record Result(PlanPolicy policy, List<Conflict> conflicts, boolean changed) {
        public Result {
            Objects.requireNonNull(policy, "policy");
            conflicts = List.copyOf(Objects.requireNonNull(conflicts, "conflicts"));
        }
    }

    public static Result apply(PlanPolicy base, List<FavoriteEntry> favorites, RecipeCatalog catalog) {
        Objects.requireNonNull(base, "base");
        Objects.requireNonNull(favorites, "favorites");
        Objects.requireNonNull(catalog, "catalog");
        FavoriteMatcher.Index index = FavoriteMatcher.index(catalog);
        List<FavoriteEntry> ordered = new ArrayList<>();
        for (FavoriteEntry favorite : favorites) {
            ordered.add(Objects.requireNonNull(favorite, "favorite"));
        }
        ordered.sort(Comparator.comparing(FavoriteEntry::id));
        Map<ResourceKey, TreeSet<RecipeId>> candidates = new TreeMap<>(
                Comparator.comparing(ResourceKey::canonical));
        List<Conflict> conflicts = new ArrayList<>();
        Set<String> conflictKeys = new LinkedHashSet<>();
        for (FavoriteEntry favorite : ordered) {
            if (favorite.selectionMode() != FavoriteSelectionMode.PINNED) {
                continue;
            }
            ResourceKey target = favorite.targetKey();
            FavoriteMatcher.Resolution resolution = index.resolve(favorite.selection(), -1);
            if (resolution.status() == FavoriteMatchStatus.RECIPE_UNAVAILABLE) {
                addConflict(conflicts, conflictKeys, target, "recipe_unavailable");
                continue;
            }
            if (resolution.status() == FavoriteMatchStatus.MULTIPLE_CANDIDATES) {
                addConflict(conflicts, conflictKeys, target, "recipe_ambiguous");
                continue;
            }
            if (resolution.status() == FavoriteMatchStatus.EQUIVALENT_REBIND) {
                addConflict(conflicts, conflictKeys, target, "recipe_id_changed");
                continue;
            }
            if (resolution.status() != FavoriteMatchStatus.EXACT || resolution.resolvedRecipe() == null) {
                addConflict(conflicts, conflictKeys, target, "recipe_changed");
                continue;
            }
            Recipe live = resolution.resolvedRecipe();
            Set<RecipeFlag> flags = live.flags();
            if ((flags.contains(RecipeFlag.RECYCLE) || flags.contains(RecipeFlag.DISASSEMBLY))
                    && !base.allowRecycle()) {
                addConflict(conflicts, conflictKeys, target, "recycle_disabled");
                continue;
            }
            candidates.computeIfAbsent(target, ignored -> new TreeSet<>(
                    Comparator.comparing(RecipeId::canonical))).add(live.id());
        }
        LinkedHashMap<ResourceKey, RecipeId> next = new LinkedHashMap<>(base.pins());
        for (Map.Entry<ResourceKey, TreeSet<RecipeId>> entry : candidates.entrySet()) {
            ResourceKey target = entry.getKey();
            TreeSet<RecipeId> options = entry.getValue();
            RecipeId existing = base.pins().get(target);
            if (existing != null) {
                for (RecipeId option : options) {
                    if (!existing.equals(option)) {
                        addConflict(conflicts, conflictKeys, target, "base_pin_conflict");
                    }
                }
                continue;
            }
            if (options.size() > 1) {
                addConflict(conflicts, conflictKeys, target, "favorite_pin_conflict");
                continue;
            }
            next.put(target, options.first());
        }
        conflicts.sort(Comparator.comparing((Conflict conflict) -> conflict.targetKey().canonical())
                .thenComparing(Conflict::reason));
        boolean changed = !next.equals(base.pins());
        if (!changed) {
            return new Result(base, conflicts, false);
        }
        PlanPolicy policy = new PlanPolicy(base.mode(), next, base.allowRecycle(),
                base.allowChancedTarget(), base.allowUnverifiedStation(), base.costOrder(),
                base.tieBreakVersion());
        return new Result(policy, conflicts, true);
    }

    private static void addConflict(List<Conflict> conflicts, Set<String> keys, ResourceKey target,
            String reason) {
        if (keys.add(target.canonical() + "|" + reason)) {
            conflicts.add(new Conflict(target, reason));
        }
    }

    /**
     * Advisory order for an explicit P064/UI consumer: PREFERRED rows first, then MANUAL rows,
     * each sorted by stable favorite id. PINNED rows belong in explicit pins, not this list.
     */
    public static Map<ResourceKey, List<RecipeId>> advisoryPreferences(List<FavoriteEntry> favorites) {
        Objects.requireNonNull(favorites, "favorites");
        List<FavoriteEntry> ordered = new ArrayList<>();
        for (FavoriteEntry favorite : favorites) {
            Objects.requireNonNull(favorite, "favorite");
            if (favorite.selectionMode() != FavoriteSelectionMode.PINNED) {
                ordered.add(favorite);
            }
        }
        ordered.sort(Comparator.comparingInt((FavoriteEntry entry) -> entry.selectionMode() ==
                        FavoriteSelectionMode.PREFERRED ? 0 : 1)
                .thenComparing(FavoriteEntry::id));
        TreeMap<ResourceKey, LinkedHashSet<RecipeId>> grouped = new TreeMap<>(
                Comparator.comparing(ResourceKey::canonical));
        for (FavoriteEntry favorite : ordered) {
            grouped.computeIfAbsent(favorite.targetKey(), ignored -> new LinkedHashSet<>())
                    .add(favorite.recipeId());
        }
        Map<ResourceKey, List<RecipeId>> result = new TreeMap<>(Comparator.comparing(ResourceKey::canonical));
        for (Map.Entry<ResourceKey, LinkedHashSet<RecipeId>> entry : grouped.entrySet()) {
            result.put(entry.getKey(), List.copyOf(entry.getValue()));
        }
        return Collections.unmodifiableMap(result);
    }
}
