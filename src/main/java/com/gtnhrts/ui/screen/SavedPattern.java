package com.gtnhrts.ui.screen;

import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.production.recipe.PinnedRecipeSpec;
import com.gtnhrts.production.recipe.ProductionQueue;
import net.minecraft.item.ItemStack;

import java.util.List;

import static com.gtnhrts.client.RtsI18n.zhEn;

/** 图标只在客户端构造。保留同步来源用于去重和删除，界面统一显示样板。 */
final class SavedPattern {
    private static List<ProductionQueue.Pattern> source;
    private static List<SavedPattern> rows;
    private static String language;
    final String key;
    final ItemKey item;
    final ItemKey output;
    final ItemStack icon;
    private final ProductionQueue.Pattern pattern;

    private SavedPattern(ProductionQueue.Pattern pattern) {
        this.pattern = pattern;
        key = pattern.key();
        ItemKey parsed = ItemKey.fromCanonicalKey(key);
        ItemKey shown = displayedOutput(pattern);
        icon = ItemKeyAdapter.toStack(shown);
        output = shown == null ? null : RecipeLabels.localized(shown, icon);
        // 配方源仍按原产物索引，不能拿实际收货物品去查另一张配方。
        item = parsed == null || parsed.equals(shown) ? output : RecipeLabels.localized(parsed, ItemKeyAdapter.toStack(parsed));
    }

    static ItemKey displayedOutput(ProductionQueue.Pattern pattern) {
        ItemKey actual = PinnedRecipeSpec.pinnedOutputOverride(pattern.pin());
        return actual == null ? ItemKey.fromCanonicalKey(pattern.key()) : actual;
    }

    static List<SavedPattern> all() {
        var current = ProductionQueue.get().patternChoices();
        String active = RtsI18n.activeLanguageCode();
        if (current != source || !java.util.Objects.equals(language, active)) {
            language = active;
            rows = current.stream().map(SavedPattern::new).toList();
            source = current;
        }
        return rows;
    }

    String recipePin() { return pattern.pin(); }
    ProductionQueue.Pattern snapshot() { return pattern; }
    boolean preferred() { return pattern.preferred() && !pattern.paused(); }
    boolean paused() { return pattern.paused(); }
    boolean fromNei() { return pattern.fromNei(); }

    static ActionConfirmation deletion(String name, boolean fromNei, Runnable accept) {
        return new ActionConfirmation(zhEn("删除样板？", "Delete pattern?"), name + (fromNei
                ? zhEn(" · 收藏仍会保留，重新收藏可再次生成样板", " · Keeps the favorite. Favorite it again to regenerate.") : ""),
                zhEn("删除样板", "Delete pattern"), true, accept);
    }

    String displayName() {
        return output == null ? zhEn("无法识别的物品", "Unknown item") : RecipeLabels.name(output, icon);
    }

    String description() { return RtsI18n.pinSummary(recipePin()); }

    boolean remove() { return ProductionQueue.get().removePattern(key, recipePin()); }
}
