package com.gtnhrts.ui.screen;

import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.production.recipe.ProductionQueue;
import net.minecraft.item.ItemStack;

import java.util.List;

import static com.gtnhrts.client.RtsI18n.zhEn;

/** 图标只在客户端构造。总览与终端用首选样板，样板页可查阅和下单所有做法。 */
final class SavedPattern {
    private static List<ProductionQueue.Pattern> source;
    private static List<SavedPattern> rows;
    final String key;
    final ItemStack icon;
    private final ProductionQueue.Pattern pattern;

    private SavedPattern(ProductionQueue.Pattern pattern) {
        this.pattern = pattern;
        key = pattern.key();
        icon = ItemKeyAdapter.toStack(ItemKey.fromCanonicalKey(key));
    }

    static List<SavedPattern> all() {
        var current = ProductionQueue.get().patternChoices();
        if (current != source) {
            rows = current.stream().map(SavedPattern::new).toList();
            source = current;
        }
        return rows;
    }

    String recipePin() { return pattern.pin(); }
    boolean preferred() { return pattern.preferred(); }
    boolean fromNei() { return pattern.fromNei(); }

    static ActionConfirmation deletion(String name, boolean fromNei, Runnable accept) {
        return new ActionConfirmation(zhEn("删除已存配方？", "Delete saved recipe?"), name + (fromNei
                ? zhEn(" · 保留 NEI 爱心。重新收藏可再次生成", " · Keeps the NEI favorite. Favorite it again to regenerate.") : ""),
                zhEn("删除配方", "Delete recipe"), true, accept);
    }

    String source() { return fromNei() ? zhEn("NEI 收藏", "NEI favorite") : zhEn("手动保存", "Saved manually"); }

    String description() {
        return source() + (preferred() ? zhEn(" · 默认", " · Default") : "") + " · " + RtsI18n.pinSummary(recipePin());
    }

    boolean remove() { return ProductionQueue.get().removePattern(key, recipePin()); }
}
