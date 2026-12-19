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

        public String recipePin() { return favorite == null ? manualPin : favorite.pin; }

        public String description() {
            if (pattern) return RtsI18n.zhEn("样板 · ", "Pattern · ") + RtsI18n.pinSummary(manualPin);
            String source = favorite == null ? "RTS" : manualPin == null ? "NEI" : "NEI + RTS";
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
