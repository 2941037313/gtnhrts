package com.gtnhrts.compat.nei;

import codechicken.nei.FavoriteRecipes;
import codechicken.nei.NEIClientConfig;
import codechicken.nei.recipe.Recipe.RecipeId;
import codechicken.nei.recipe.RecipeHandlerRef;
import codechicken.nei.recipe.StackInfo;
import codechicken.nei.util.FavoriteStorage;
import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.production.recipe.InGameRecipeSource;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.production.recipe.PinnedRecipeSpec;
import com.gtnhrts.production.recipe.ProductionQueue;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 在客户端线程读取 NEI 爱心收藏。NEI 负责收藏的保存、删改和按世界切换。 */
public final class NeiFavoriteRecipes {
    private static final String UNAVAILABLE = "nei:unavailable_favorite";
    private static FavoriteStorage storage;
    private static Integer revision;
    private static boolean unsupported;
    private static List<Entry> entries = Collections.emptyList();
    private static Map<NBTTagCompound, Entry> previous = Collections.emptyMap();
    private static int next;
    private static List<SavedRecipe> combined;
    private static long combinedRevision;

    public static final class SavedRecipe {
        public final ItemStack icon;
        public final String key;
        private final Entry favorite;
        private final String manualPin;
        private final boolean pattern;

        private SavedRecipe(String key, Entry favorite, String manualPin, boolean pattern) {
            this.pattern = pattern;
            this.key = key;
            this.favorite = favorite;
            this.manualPin = manualPin;
            ItemKey item = ItemKey.fromCanonicalKey(key);
            this.icon = favorite != null ? favorite.icon : item == null ? null : ItemKeyAdapter.toStack(item);
        }

        public boolean isPattern() { return pattern; }
        public boolean isNeiFavorite() { return favorite != null; }

        public String recipePin() { return favorite == null ? manualPin : favorite.pin; }

        public String description() {
            if (pattern) return RtsI18n.zhEn("样板 · ", "Pattern · ") + RtsI18n.pinSummary(manualPin);
            String source = favorite == null ? RtsI18n.zhEn("收藏", "Favorite") : RtsI18n.zhEn("NEI 收藏", "NEI favorite");
            return source + " · " + (favorite != null ? favorite.description() : RtsI18n.pinSummary(manualPin));
        }

        public boolean remove() {
            if (pattern) return ProductionQueue.get().removePattern(key, manualPin);
            if (favorite != null) {
                if (!favorite.card.equals(FavoriteRecipes.getManualFavorite(icon))) return false;
                FavoriteRecipes.setFavorite(icon, null);
            }
            ProductionQueue queue = ProductionQueue.get();
            if (manualPin != null && manualPin.equals(queue.manualPins().get(key))) queue.unpinRecipe(key);
            tick();
            return true;
        }
    }

    public static List<SavedRecipe> savedRecipes() {
        ProductionQueue queue = ProductionQueue.get();
        if (combined != null && combinedRevision == queue.manualPinsRevision()) return combined;
        List<SavedRecipe> rows = new ArrayList<>();
        queue.patterns().forEach((key, pin) -> rows.add(new SavedRecipe(key, null, pin, true)));
        Map<String, String> remaining = new LinkedHashMap<>(queue.manualPins());
        for (Entry entry : entries) {
            String key = entry.target == null ? "" : entry.target.canonicalKey();
            String manual = remaining.get(key);
            boolean same = PinnedRecipeSpec.sameSavedChoice(entry.pin, manual);
            rows.add(new SavedRecipe(key, entry, same ? remaining.remove(key) : null, false));
        }
        remaining.forEach((key, pin) -> rows.add(new SavedRecipe(key, null, pin, false)));
        combinedRevision = queue.manualPinsRevision();
        return combined = Collections.unmodifiableList(rows);
    }

    public static final class Entry {
        public final ItemStack icon;
        private final ItemKey target;
        private final RecipeId card;
        private String pin;
        private boolean checked;

        private Entry(ItemStack icon, RecipeId card) {
            this.icon = icon;
            this.target = ItemKeyAdapter.fromRecipeOrNeiStack(icon);
            this.card = card;
        }

        public String description() {
            if (pin != null) return RtsI18n.pinSummary(pin);
            String status = checked
                    ? RtsI18n.zhEn("当前无法自动制作", "Unavailable for automation")
                    : RtsI18n.zhEn("正在匹配配方", "Matching recipe");
            return card.getHandlerName() + " · " + status;
        }
    }

    private NeiFavoriteRecipes() {}

    public static List<Entry> entries() { return entries; }
    public static boolean unsupported() { return unsupported; }

    /**
     * 尽力将 RTS 中新收藏的配方反向同步到 NEI 爱心收藏（找不到 1:1 NEI 配方卡时静默跳过，仍保留 RTS 收藏生效）。
     */
    public static void syncFavoriteToNei(ItemKey item, String pin) {
        if (unsupported || item == null || pin == null || pin.isEmpty()) return;
        try {
            if (!NEIClientConfig.favoritesEnabled()) return;
            var id = matchingCard(item, pin);
            if (id == null) return;
            FavoriteRecipes.setFavorite(ItemKeyAdapter.toStack(item), id);
            revision = null;
            tick();
        } catch (Throwable ignored) {
            // 非 NEI 可表示的合成/流体单元/产线配方静默回退到 RTS 本地收藏。
        }
    }

    /** 若该物品在 NEI 中存在手动收藏，则一并移除其 NEI 爱心。 */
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

    public static void removeFavoriteFromNei(ItemKey item) {
        if (unsupported || item == null) return;
        try {
            if (!NEIClientConfig.favoritesEnabled()) return;
            ItemStack stack = ItemKeyAdapter.toStack(item);
            if (stack == null) return;
            if (FavoriteRecipes.getManualFavorite(stack) != null) {
                FavoriteRecipes.setFavorite(stack, null);
                revision = null;
                tick();
            }
        } catch (Throwable ignored) {}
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
        next = 0;
        entries = Collections.emptyList();
        previous = Collections.emptyMap();
        publish();
    }

    public static void tick() {
        if (unsupported) return;
        try {
            if (!NEIClientConfig.favoritesEnabled()) {
                if (revision != null) reset();
                return;
            }
            int current = FavoriteRecipes.getRevision();
            if (revision == null || revision != current) {
                if (storage == null) {
                    // NEI 提供单项查询，完整列表只通过它自己的手动收藏仓库公开。
                    Field f = FavoriteRecipes.class.getDeclaredField("manualFavorites");
                    f.setAccessible(true);
                    storage = (FavoriteStorage) f.get(null);
                }
                Map<NBTTagCompound, Entry> updated = new LinkedHashMap<>();
                for (Map.Entry<NBTTagCompound, RecipeId> saved : storage.getAllFavorites()) {
                    RecipeId card = saved.getValue();
                    if (card == null || FavoriteRecipes.FAVORITE_ITEM.equals(card.getHandlerName())) continue;
                    NBTTagCompound nbt = saved.getKey();
                    Entry entry = previous.get(nbt);
                    if (entry == null || !entry.card.equals(card)) {
                        ItemStack icon = StackInfo.loadFromNBT(nbt);
                        if (icon == null) continue;
                        entry = new Entry(icon, card);
                    }
                    updated.put(nbt, entry);
                }
                previous = updated;
                entries = Collections.unmodifiableList(new ArrayList<>(updated.values()));
                next = 0;
                revision = current;
                publish();
            }
            while (next < entries.size() && entries.get(next).checked) next++;
            if (next < entries.size() && InGameRecipeSource.get().isIndexed()) {
                Entry entry = entries.get(next++);
                try {
                    RecipeHandlerRef ref = RecipeHandlerRef.of(entry.card);
                    if (ref != null && entry.target != null) {
                        String machine = RtsRecipeButton.resolveMachineId(ref.handler);
                        entry.pin = RtsRecipeButton.resolvePinSpec(ref, machine, entry.target, null);
                    }
                } catch (RuntimeException | LinkageError e) {
                    GtnhRtsMod.LOG.debug("Cannot resolve NEI favorite {}", entry.target, e);
                }
                entry.checked = true;
                publish();
            }
        } catch (java.util.ConcurrentModificationException e) {
            // NEI 正在重新载入世界收藏，下个 tick 读取完整列表。
            revision = null;
        } catch (ReflectiveOperationException | LinkageError e) {
            unsupported = true;
            reset();
            GtnhRtsMod.LOG.warn("Cannot read the NEI manual recipe favorites", e);
        }
    }

    private static void publish() {
        combined = null;
        Map<String, String> pins = new LinkedHashMap<>();
        for (Entry entry : entries) {
            if (entry.target == null) continue;
            String key = entry.target.canonicalKey();
            String pin = entry.pin == null ? UNAVAILABLE : entry.pin;
            pins.merge(key, pin, (a, b) -> a.equals(b) ? a : UNAVAILABLE);
        }
        ProductionQueue.get().replaceNeiFavorites(pins);
    }
}
