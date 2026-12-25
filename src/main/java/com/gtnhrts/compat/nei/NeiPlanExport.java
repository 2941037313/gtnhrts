package com.gtnhrts.compat.nei;

import codechicken.nei.BookmarkPanel;
import codechicken.nei.ItemPanels;
import codechicken.nei.bookmark.BookmarkGroup;
import codechicken.nei.recipe.Recipe;
import codechicken.nei.recipe.StackInfo;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.production.recipe.PinnedRecipeSpec;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.ui.planner.RecipeTreeSummary;
import cpw.mods.fml.common.Loader;
import net.minecraft.item.ItemStack;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import static com.gtnhrts.client.RtsI18n.zhEn;

/** A one-way export into a separate NEI group. Never modifies favorites or production orders. */
public final class NeiPlanExport {
    public enum Kind { MISSING, MATERIALS, RECIPES }
    private record Choice(ItemKey key, String pin) {}
    private record Request(Choice choice, int batches) {}
    private Work pending;
    private final java.util.function.Supplier<BookmarkPanel> destination;

    public NeiPlanExport() { this(null); }

    /** An isolated destination lets the dev client exercise NEI without touching the player's bookmarks. */
    public NeiPlanExport(java.util.function.Supplier<BookmarkPanel> destination) {
        this.destination = destination;
    }

    public static boolean available() {
        return Loader.isModLoaded("NotEnoughItems");
    }

    public void start(ProductionPlan plan, Kind kind, Consumer<String> message) {
        if (pending != null) {
            message.accept(zhEn("正在导出，请稍候", "Export in progress"));
            return;
        }
        if (plan == null || !available()) return;
        try {
            pending = new Work(plan, kind, message);
            if (pending.requests.size() > 1) message.accept(zhEn("正在查找对应的 NEI 配方…", "Matching NEI recipes…"));
            tick();
        } catch (RuntimeException | LinkageError failure) {
            pending = null;
            message.accept(zhEn("无法读取 NEI 书签", "Cannot access NEI bookmarks"));
        }
    }

    public void cancel() { pending = null; }

    public void tick() {
        if (pending == null) return;
        var work = pending;
        try {
            if (!work.advance()) return;
            pending = null;
            work.commit(destination == null ? ItemPanels.bookmarkPanel : destination.get());
        } catch (RuntimeException | LinkageError failure) {
            pending = null;
            work.message.accept(zhEn("导出未完成，请检查 NEI 书签", "Export interrupted. Check NEI bookmarks."));
        }
    }

    /** Recipe handlers must run on the client thread. Spread large lookups over multiple ticks. */
    private static final class Work {
        final List<ItemStack> items = new ArrayList<>();
        final List<Request> requests = new ArrayList<>();
        final Map<Recipe.RecipeId, Recipe> cards = new LinkedHashMap<>();
        final Map<Recipe.RecipeId, Integer> quantities = new LinkedHashMap<>();
        final Consumer<String> message;
        final int session = com.gtnhrts.client.lifecycle.ClientWarmupManager.currentSessionGeneration();
        int cursor, skipped;

        Work(ProductionPlan plan, Kind kind, Consumer<String> message) {
            this.message = message;
            if (kind == Kind.RECIPES) {
                var choices = new LinkedHashMap<Choice, Integer>();
                for (var stage : plan.stages) {
                    if (stage.recipe.isProductionLineRecipe()) { skipped++; continue; }
                    var choice = new Choice(stage.recipe.primaryOutput,
                            PinnedRecipeSpec.encodeMenuChoice(stage.recipe.physical(), stage));
                    choices.merge(choice, stage.batches, Math::addExact);
                }
                choices.forEach((choice, count) -> requests.add(new Request(choice, count)));
                return;
            }
            var summary = RecipeTreeSummary.from(plan);
            var source = kind == Kind.MISSING ? summary.missing : summary.materials;
            source.forEach((key, count) -> {
                if (count == null || count <= 0) return;
                var stack = ItemKeyAdapter.toStack(key);
                if (stack == null || key.isSmelteryFluid() || key.isFluid() && !StackInfo.isFluidDisplayItem(stack)) {
                    skipped++;
                    return;
                }
                var copy = StackInfo.withAmount(stack.copy(), count);
                if (copy == null || StackInfo.getAmount(copy) != count) skipped++;
                else items.add(copy);
            });
        }

        boolean advance() {
            if (cursor == requests.size()) return true;
            var request = requests.get(cursor++);
            try {
                var id = NeiFavoriteRecipes.matchingCard(request.choice.key, request.choice.pin);
                var recipe = Recipe.of(id);
                if (recipe == null) skipped++;
                else {
                    cards.putIfAbsent(id, recipe);
                    quantities.merge(id, request.batches, Math::addExact);
                }
            } catch (RuntimeException | LinkageError unavailable) {
                skipped++;
            }
            return cursor == requests.size();
        }

        private boolean alreadySaved(BookmarkPanel panel) {
            var grid = panel.getGrid();
            var byGroup = new LinkedHashMap<Integer, List<codechicken.nei.bookmark.BookmarkItem>>();
            for (int i = 0; i < grid.size(); i++) {
                var item = grid.getBookmarkItem(i);
                if (item == null || item.groupId == codechicken.nei.bookmark.BookmarkGrid.DEFAULT_GROUP_ID) continue;
                byGroup.computeIfAbsent(item.groupId, ignored -> new ArrayList<>()).add(item);
            }
            for (var group : byGroup.values()) {
                if (!items.isEmpty() && group.size() == items.size() && items.stream().allMatch(stack ->
                        group.stream().anyMatch(entry -> entry.recipeId == null && entry.getAmount() == StackInfo.getAmount(stack)
                                && StackInfo.equalItemAndNBT(entry.itemStack, stack, true)))) return true;
                if (!cards.isEmpty()) {
                    var counts = new LinkedHashMap<Recipe.RecipeId, Integer>();
                    for (var item : group) if (item.recipeId != null) counts.put(item.recipeId, (int) item.multiplier);
                    if (counts.equals(quantities)) return true;
                }
            }
            return false;
        }

        void commit(BookmarkPanel panel) {
            if (session != com.gtnhrts.client.lifecycle.ClientWarmupManager.currentSessionGeneration()) return;
            if (panel == null || panel.getGrid() == null) {
                message.accept(zhEn("请先打开 NEI 书签", "Open the NEI bookmarks panel first"));
                return;
            }
            int total = cards.size() + items.size();
            if (total == 0) {
                message.accept(skipped > 0 ? zhEn("NEI 找不到对应的配方或材料", "No compatible NEI entries")
                        : zhEn("没有需要导出的内容", "Nothing to export"));
                return;
            }
            if (alreadySaved(panel)) {
                message.accept(zhEn("NEI 已有相同的书签组", "An identical bookmark group already exists"));
                return;
            }
            if (!items.isEmpty()) {
                if (!panel.addGroup(items, BookmarkPanel.BookmarkViewMode.DEFAULT, false)) {
                    message.accept(zhEn("无法添加 NEI 书签组", "Could not add a bookmark group"));
                    return;
                }
            } else {
                var grid = panel.getGrid();
                int id = grid.addGroup(new BookmarkGroup(BookmarkPanel.BookmarkViewMode.TODO_LIST, true));
                cards.forEach((key, recipe) -> grid.addRecipe(recipe, quantities.get(key), id));
            }
            panel.save();
            message.accept(zhEn("已导出 " + total + " 项到 NEI", "Exported " + total + " entries to NEI")
                    + (skipped == 0 ? "" : zhEn("，跳过 " + skipped + " 项", " · Skipped " + skipped)));
        }
    }
}
