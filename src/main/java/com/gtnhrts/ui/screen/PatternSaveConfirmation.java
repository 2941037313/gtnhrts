package com.gtnhrts.ui.screen;

import com.gtnhrts.RtsConfig;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.PinnedRecipeSpec;
import com.gtnhrts.ui.glass.CommanderSkin;
import com.gtnhrts.ui.glass.RtsIcons;
import com.gtnhrts.ui.glass.RtsIcons.Icon;

import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

import static com.gtnhrts.client.RtsI18n.zhEn;
import static com.gtnhrts.ui.screen.CommanderWidgets.*;

/** 保存时只确认这次新改成库存的独立样板。不勾选时只写入成品自己的限制。 */
final class PatternSaveConfirmation implements LiquidOverlays.Decision {
    private final String product;
    private final List<Map.Entry<ItemKey, String>> rows;
    private final Predicate<Boolean> save;
    private boolean delete = RtsConfig.deleteStockOnlyPatterns;

    PatternSaveConfirmation(ItemKey product, Map<ItemKey, String> candidates, Predicate<Boolean> save) {
        this.product = RecipeLabels.name(product);
        this.rows = List.copyOf(candidates.entrySet());
        this.save = save;
    }

    @Override public Runnable accept() {
        return () -> {
            if (save.test(delete) && RtsConfig.deleteStockOnlyPatterns != delete) {
                RtsConfig.deleteStockOnlyPatterns = delete;
                RtsConfig.save();
            }
        };
    }

    @Override public CommanderBounds bounds(int w, int h) {
        int width = Math.min(448, w - 16);
        int height = Math.min(h - 16, 174 + Math.min(rows.size(), 7) * 32);
        return new CommanderBounds((w - width) / 2, (h - height) / 2, width, height);
    }

    @Override public void build(CommanderWidgets k, Runnable cancel, Runnable proceed) {
        k.dialog(false);
        var p = k.colors;
        var header = k.header.inset(k.pad, 0);
        k.title(header.before(32), zhEn("保存样板 · ", "Save pattern · ") + product, Icon.SAVE);
        k.icon(header.right(28), Icon.CLOSE, zhEn("返回", "Back"), cancel);
        var body = k.body;
        k.hit(body.top(28), (w, h, over) -> {
            int y = (h - 16) / 2;
            rect(2, y, 16, 16, 1, delete ? p.trmDanger() : over ? p.accent : p.muted);
            if (delete) RtsIcons.draw(Icon.CHECK, 10, y + 8, 14, p.onAccent());
            else rect(3, y + 1, 14, 14, 1, p.trmSurface());
            strong(zhEn("同时删除样板", "Also delete patterns"), 25, 0, w - 25, h, 13, p.ink);
            if (over) k.tooltip(zhEn("记住上一次保存时的选择。删除前仍会显示清单。",
                    "Remember this choice. Always review the list before deletion."));
        }, button -> { if (button == 0) delete = !delete; });
        k.paint(body.below(28).top(24), (w,h,over) -> {
            String message = delete
                    ? zhEn("将删除以下 " + rows.size() + " 张样板，其他订单也会受影响",
                            "Delete " + rows.size() + " patterns. Other orders may use them.")
                    : zhEn("仅此成品使用现货，保留以下 " + rows.size() + " 张样板",
                            "Only this product uses stock. Keep " + rows.size() + " patterns.");
            text(message, 2, 0, w - 4, h, 12, delete ? p.trmDanger() : p.muted);
            if (over) k.tooltip(message);
        });
        k.virtualList("stock_only_review", body.below(54).above(37), rows.size(), 32, 26,
                i -> rows.get(i).getKey(), null, (i, w, h, over) -> {
                    var row = rows.get(i);
                    String name = RecipeLabels.name(row.getKey());
                    String machine = RtsI18n.machineName(PinnedRecipeSpec.machineIdOf(row.getValue()));
                    String label = name + " · " + machine;
                    text(label, 34, 0, w - 62, h, 12, p.ink);
                    RtsIcons.draw(delete ? Icon.TRASH : Icon.PATTERN, w - 14, h / 2d, 14,
                            delete ? p.trmDanger() : p.muted);
                    if (over) k.tooltip(label + "\n" + PinnedRecipeSpec.summaryHintOf(row.getValue()));
                }, null);
        var actions = body.bottom(30);
        int back = Math.min(118, actions.w() / 3);
        k.button(actions.left(back), zhEn("取消", "Cancel"), Style.OUTLINE, cancel);
        k.hit(actions.after(back + 6), (w,h,over) -> {
            if (delete) CommanderSkin.danger(p, 0, 0, w, h, over, true);
            else CommanderSkin.tile(p, 0, 0, w, h, over, true);
            String action = delete ? zhEn("保存并删除 " + rows.size() + " 张样板", "Save and delete " + rows.size())
                    : zhEn("保存样板", "Save pattern");
            center(action, 0, 0, w, h, 13, delete ? p.trmDanger() : p.ink);
        }, button -> { if (button == 0) proceed.run(); });
    }
}
