package com.gtnhrts.compat.nei;

import codechicken.nei.FavoriteRecipes;
import codechicken.nei.NEIClientConfig;
import codechicken.nei.recipe.Recipe.RecipeId;
import codechicken.nei.recipe.RecipeHandlerRef;
import codechicken.nei.recipe.StackInfo;
import codechicken.nei.util.FavoriteStorage;
import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.production.recipe.InGameRecipeSource;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.production.recipe.PinnedRecipeSpec;
import com.gtnhrts.production.recipe.ProductionQueue;
import net.minecraft.item.ItemStack;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 在客户端线程读取 NEI 爱心收藏。NEI 负责收藏的保存、删改和按世界切换。 */
public final class NeiFavoriteRecipes {
    private static FavoriteStorage storage;
    private static boolean unsupported;
    private static Integer revision;
    private static long indexRevision;
    private static List<Entry> pending;
    private static int next, retryTicks;
    private record Match(RecipeId card, String pin) {}
    private static final Map<ItemKey, Match> matches = new HashMap<>();
    private static final Map<String, String> resolved = new LinkedHashMap<>();
    private static final HashSet<String> ambiguous = new HashSet<>();

    private record Entry(ItemKey target, RecipeId card) {}

    private NeiFavoriteRecipes() {}

    /** Resolve the exact machine and input choice without changing the default recipe. */
    static RecipeId matchingCard(ItemKey item, String pin) {
        ItemStack targetStack = ItemKeyAdapter.toStack(item);
        if (targetStack == null) return null;
        for (codechicken.nei.recipe.ICraftingHandler raw : codechicken.nei.recipe.GuiCraftingRecipe.craftinghandlers) {
            if (raw == null) continue;
            codechicken.nei.recipe.ICraftingHandler handler = raw.getRecipeHandler("item", targetStack);
            if (handler == null || handler.numRecipes() <= 0) continue;
            String machine = RtsRecipeButton.resolveMachineId(handler);
            if (!PinnedRecipeSpec.areCompatiblePinMachines(PinnedRecipeSpec.machineIdOf(pin), machine)) continue;
            int limit = Math.min(handler.numRecipes(), 64);
            for (int idx = 0; idx < limit; idx++) {
                RecipeId id = resolveNeiRecipeId(handler, idx);
                if (id == null) continue;
                RecipeHandlerRef ref = RecipeHandlerRef.of(id);
                if (ref == null) continue;
                String candidatePin = RtsRecipeButton.resolvePinSpec(ref, machine, item, null);
                if (candidatePin != null && PinnedRecipeSpec.sameSavedChoice(candidatePin, pin)) {
                    return id;
                }
            }
        }
        return null;
    }

    private static RecipeId resolveNeiRecipeId(codechicken.nei.recipe.IRecipeHandler handler, int recipeIndex) {
        try {
            var m = codechicken.nei.recipe.Recipe.RecipeId.class.getMethod("of",
                    codechicken.nei.recipe.IRecipeHandler.class, int.class);
            Object res = m.invoke(null, handler, recipeIndex);
            if (res instanceof RecipeId rid) return rid;
        } catch (Throwable ignored) {}
        try {
            var m = codechicken.nei.recipe.Recipe.class.getMethod("of",
                    codechicken.nei.recipe.IRecipeHandler.class, int.class);
            Object rec = m.invoke(null, handler, recipeIndex);
            if (rec != null) {
                var getId = rec.getClass().getMethod("getRecipeId");
                Object rid = getId.invoke(rec);
                if (rid instanceof RecipeId id) return id;
            }
        } catch (Throwable ignored) {}
        return null;
    }

    public static void reset() {
        revision = null;
        pending = null;
        matches.clear();
        retryTicks = 0;
        resolved.clear();
        ambiguous.clear();
    }

    private static List<Entry> snapshot() throws ReflectiveOperationException {
        if (storage == null) {
            // NEI 对外只公开单项查询。这里仅读取玩家手选的配方，不读取普通物品或自动推荐。
            Field field = FavoriteRecipes.class.getDeclaredField("manualFavorites");
            field.setAccessible(true);
            storage = (FavoriteStorage) field.get(null);
        }
        List<Entry> entries = new ArrayList<>();
        for (var saved : storage.getAllFavorites()) {
            RecipeId card = saved.getValue();
            if (card == null || FavoriteRecipes.FAVORITE_ITEM.equals(card.getHandlerName())) continue;
            try {
                ItemStack icon = StackInfo.loadFromNBT(saved.getKey());
                if (icon == null) continue;
                ItemKey target = ItemKeyAdapter.fromRecipeOrNeiStack(icon);
                if (target != null) entries.add(new Entry(target, card));
            } catch (RuntimeException e) {
                GtnhRtsMod.LOG.debug("Cannot read an NEI favorite item", e);
            }
        }
        return entries;
    }

    // 保留同一索引下未变化的卡。只删爱心无需重新查询其他配方，也不会等整本收藏重新解析。
    private static void startScan(int current, long index) throws ReflectiveOperationException {
        List<Entry> entries = snapshot();
        if (index != indexRevision) matches.clear();
        var known = new HashMap<>(matches);
        matches.clear();
        resolved.clear();
        ambiguous.clear();
        pending = new ArrayList<>();
        next = retryTicks = 0;
        for (Entry entry : entries) {
            Match cached = known.get(entry.target);
            if (cached != null && cached.card == entry.card) accept(entry, cached.pin);
            else pending.add(entry);
        }
        revision = current;
        indexRevision = index;
    }

    // 每 tick 最多解析一张卡。换世界、索引刷新或收藏改变会废弃半成品，整批完成才更新样板。
    public static void tick() {
        if (unsupported) return;
        try {
            if (!NEIClientConfig.favoritesEnabled() || !InGameRecipeSource.get().isIndexed()) {
                if (revision != null) reset();
                return;
            }
            int current = FavoriteRecipes.getRevision();
            long index = InGameRecipeSource.get().getIndexRevision();
            if (revision == null || revision != current || indexRevision != index) {
                startScan(current, index);
            }
            if (pending == null) return;
            if (retryTicks > 0) {
                retryTicks--;
                return;
            }
            if (next < pending.size()) resolve(pending.get(next++));
            if (next == pending.size() && FavoriteRecipes.getRevision() == current
                    && InGameRecipeSource.get().getIndexRevision() == index) {
                if (!ProductionQueue.get().replaceNeiFavorites(resolved)) {
                    retryTicks = 400;
                    return;
                }
                pending = null;
                resolved.clear();
                ambiguous.clear();
            }
        } catch (java.util.ConcurrentModificationException e) {
            reset(); // NEI 正在重新载入世界，下个 tick 重试。
        } catch (ReflectiveOperationException | LinkageError e) {
            unsupported = true;
            reset();
            GtnhRtsMod.LOG.warn("Cannot read the NEI manual recipe favorites", e);
        }
    }

    private static void resolve(Entry entry) {
        try {
            RecipeHandlerRef ref = RecipeHandlerRef.of(entry.card);
            String pin = ref == null ? null : RtsRecipeButton.resolvePinSpec(
                    ref, RtsRecipeButton.resolveMachineId(ref.handler), entry.target, null);
            accept(entry, pin);
        } catch (RuntimeException | LinkageError e) {
            GtnhRtsMod.LOG.debug("Cannot resolve NEI favorite {}", entry.target, e);
        }
    }

    private static void accept(Entry entry, String pin) {
        matches.put(entry.target, new Match(entry.card, pin));
        if (pin == null) return;
        String key = entry.target.canonicalKey();
        if (ambiguous.contains(key)) return;
        String previous = resolved.putIfAbsent(key, pin);
        if (previous != null && !previous.equals(pin)) {
            // 无法区分的 NBT 产物不应替玩家选错做法，也不能阻断其他可用配方。
            resolved.remove(key);
            ambiguous.add(key);
        }
    }
}
