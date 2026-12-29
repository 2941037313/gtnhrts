package com.rtsforeman.legacy.ui.screen;

import com.rtsforeman.legacy.api.ui.CraftingUiApi;
import com.rtsforeman.legacy.client.RtsI18n;
import com.rtsforeman.legacy.compat.nei.NeiBridge;
import com.rtsforeman.legacy.compat.nei.NeiFavoriteRecipes;
import com.rtsforeman.legacy.production.recipe.*;
import com.rtsforeman.legacy.ui.glass.*;
import com.rtsforeman.legacy.ui.theme.RtsTheme;
import net.minecraft.client.Minecraft;

import java.util.*;
import java.util.function.Consumer;

import static com.rtsforeman.legacy.client.RtsI18n.zhEn;

/** 只编辑索引中真实存在的配方。点击保存前，草稿不改变生产规则。 */
final class PatternEditor {
    private final LiquidWidgets ui;
    private final Consumer<String> toast;
    private ItemKey target;
    private List<RecipeStep> recipes = List.of();
    private RecipeStep recipe;
    private String pin;
    private boolean substitutes;
    private long revision;
    private final Map<Integer, ItemKey> choices = new HashMap<>();

    PatternEditor(LiquidWidgets ui, Consumer<String> toast) {
        this.ui = ui;
        this.toast = toast;
    }

    void load(ItemKey item, String requested) {
        if (item == null) return;
        var source = InGameRecipeSource.get();
        if (!source.isIndexed()) {
            source.triggerAsyncWarmup();
            toast.accept(zhEn("正在读取配方，请稍后再选", "Recipes are loading"));
            return;
        }
        target = item;
        recipes = ProductionPlanner.diagnosticRecipeChoices(item, source);
        revision = source.getIndexRevision();
        select(null, null);
        for (RecipeStep step : recipes) {
            if (PinnedRecipeSpec.matchesExactRecipe(step, requested)) {
                select(step, requested);
                return;
            }
        }
        toast.accept(zhEn("收藏未匹配到原配方，请手动选择", "Select a matching recipe"));
    }

    private void select(RecipeStep step, String imported) {
        recipe = step;
        choices.clear();
        pin = imported;
        ui.setScrollOffset("editor_inputs", 0);
        if (step == null) return;
        substitutes = imported == null || PinnedRecipeSpec.encodeIndexedChoice(step).equals(imported);
        RecipeStep focused = substitutes ? step : PinnedRecipeSpec.narrowStepToPinnedInputs(step, imported);
        for (int i = 0; i < focused.inputs.size(); i++) {
            var input = focused.inputs.get(i);
            if (input != null && !input.alternatives.isEmpty()) choices.put(i, input.alternatives.get(0));
        }
    }

    private String selectedPin() {
        if (pin != null) return pin;
        if (substitutes) return PinnedRecipeSpec.encodeIndexedChoice(recipe);
        List<PinnedRecipeSpec.SlotInput> inputs = new ArrayList<>();
        for (int i = 0; i < recipe.inputs.size(); i++) {
            if (choices.containsKey(i)) inputs.add(PinnedRecipeSpec.SlotInput.single(choices.get(i), recipe.inputs.get(i).count));
        }
        return PinnedRecipeSpec.encodeWithFocusedInputs(recipe, inputs);
    }

    private void save() {
        if (recipe == null || revision != InGameRecipeSource.get().getIndexRevision()) {
            toast.accept(zhEn("请重新选择配方", "Select the recipe again"));
            return;
        }
        String selected = selectedPin();
        if (!substitutes) {
            var checked = PinnedRecipeSpec.narrowStepToPinnedInputs(recipe, selected);
            for (var entry : choices.entrySet()) {
                var alternatives = checked.inputs.get(entry.getKey()).alternatives;
                if (alternatives.size() != 1 || !alternatives.contains(entry.getValue())) {
                    toast.accept(zhEn("无法锁定该材料，请重新选材或允许替代", "Cannot lock this material. Allow substitutions or choose again."));
                    return;
                }
            }
        }
        if (!ProductionQueue.get().savePattern(target, selected)) {
            toast.accept(zhEn("样板未保存，请检查配方", "Pattern could not be saved"));
            return;
        }
        pin = selected;
        CraftingUiApi.get().requestQueuePreview();
        toast.accept(zhEn("已保存样板 · ", "Pattern saved · ") + recipe.primaryOutput.displayName);
    }

    private void chooseRecipe(int x, int y) {
        List<LiquidWidgets.MenuOption> options = new ArrayList<>();
        for (RecipeStep step : recipes) {
            options.add(LiquidWidgets.MenuOption.recipe(RecipeMenuRow.of(step, null), step == recipe, () -> {
                select(step, null);
                ui.closePopup();
            }));
        }
        if (!options.isEmpty()) ui.openRecipeMenu("editor_recipes", x, y, zhEn("选择配方", "Select recipe"), List.of(), options);
        else toast.accept(zhEn("没有匹配的可执行配方", "No executable recipe"));
    }

    private void chooseMaterial(int input, int x, int y) {
        List<LiquidWidgets.MenuOption> options = new ArrayList<>();
        for (ItemKey item : recipe.inputs.get(input).alternatives) {
            if (item == null || item.meta == ItemKey.WILDCARD_META) continue;
            options.add(new LiquidWidgets.MenuOption(item.displayName, item.canonicalKey(), null,
                    item.equals(choices.get(input)), false, false, () -> {
                choices.put(input, item);
                substitutes = false;
                pin = null;
            }));
        }
        if (!options.isEmpty()) ui.openContextMenu("editor_material", x, y, zhEn("指定材料", "Material"), options);
    }

    void draw(int x, int y, int w, int h, int mx, int my) {
        var mc = Minecraft.getMinecraft();
        var pal = RtsTheme.resolvedPalette();
        var font = RtsTrueTypeFont.regular(11.5f);
        var title = RtsTrueTypeFont.bold(13);
        var library = NeiFavoriteRecipes.savedRecipes();
        int left = Math.max(126, w * 43 / 100);
        int right = x + left + 14, width = w - left - 14;
        int visible = Math.max(1, h / 44);
        int start = ui.registerScrollRegion("pattern_library", x, y, left, h, library.size(), visible);
        for (int i = start; i < Math.min(start + visible, library.size()); i++) {
            int top = y + (i - start) * 44;
            var saved = library.get(i);
            String name = saved.icon == null ? saved.key : saved.icon.getDisplayName();
            boolean hover = mx >= x && mx < x + left - 40 && my >= top && my < top + 40;
            ui.drawRow(x, top, left - 8, 40, target != null && target.canonicalKey().equals(saved.key), hover);
            LiquidWidgets.drawItemStack(mc, mc.fontRenderer, saved.icon, x + 6, top + 8);
            font.draw(font.trim(name, left - 78), x + 35, top + 4, pal.ink);
            font.draw(font.trim(saved.description(), left - 78), x + 35, top + 21, pal.muted);
            if (hover) ui.deferTooltip(name, saved.description(), mx, my);
            ui.addHit(x, top, left - 42, 40, () -> load(ItemKey.fromCanonicalKey(saved.key), saved.recipePin()),
                    () -> NeiBridge.openRecipesFor(saved.icon));
            ui.icon(x + left - 40, top + 6, 28, RtsIcons.Icon.TRASH, "text",
                    saved.isPattern() ? zhEn("删除样板", "Delete pattern") : zhEn("移除收藏", "Remove favorite"), mx, my, () -> {
                if (saved.remove()) {
                    if (target != null && saved.key.equals(target.canonicalKey())) target = null;
                    CraftingUiApi.get().requestQueuePreview();
                    toast.accept(zhEn("已移除", "Removed"));
                } else toast.accept(zhEn("配方已变化，请重新选择", "Recipe changed. Select again."));
            });
        }
        ui.drawThinScrollBar(x + left - 5, y, h, start, visible, library.size());
        if (library.isEmpty()) font.draw(zhEn("还没有样板或收藏", "No patterns or favorites"), x + 6, y + 8, pal.muted);
        ui.drawCard(right, y, width, h, false);
        int inner = right + 12, available = width - 24;
        if (target == null) {
            title.draw(zhEn("新样板", "New pattern"), inner, y + 14, pal.ink);
            String hint = zhEn("点右侧 NEI 物品，再点配方旁的蓝色 ＋ 导入。也可以点左侧收藏。",
                    "Pick an NEI item and click the blue + beside a recipe, or select a favorite.");
            int lineY = y + 44;
            for (String line : font.wrap(hint, available, 5)) {
                font.draw(line, inner, lineY, pal.muted);
                lineY += 18;
            }
            return;
        }
        String name = recipe == null ? target.displayName : recipe.primaryOutput.displayName;
        title.draw(title.trim(name, available - 32), inner, y + 12, pal.ink);
        ui.icon(right + width - 38, y + 6, 26, RtsIcons.Icon.CLOSE, "text", zhEn("清空草稿", "Clear draft"),
                mx, my, () -> target = null);
        ui.drawIconTextButton(inner, y + 39, available, 28, RtsIcons.Icon.CHEVRON_DOWN,
                recipe == null ? zhEn("选择机器和配方", "Select recipe") : RtsI18n.machineName(recipe.machineId),
                "ghost", mx, my, () -> chooseRecipe(inner, y + 67), null);
        if (recipe == null) return;
        int pitch = Math.max(28, Math.min(42, Math.min(available / 5, (h - 148) / 3)));
        boolean grid = recipe.isCraftingRecipe() && !recipe.craftingGrid.isEmpty();
        var cells = grid ? recipe.craftingGrid : recipe.inputs;
        int shown = Math.max(1, Math.min(3, (h - 148) / pitch));
        int total = Math.max(1, (cells.size() + 2) / 3);
        int top = y + 76;
        int offset = ui.registerScrollRegion("editor_inputs", inner, top, 3 * pitch, shown * pitch, total, shown);
        for (int j = 0; j < shown * 3; j++) {
            int idx = offset * 3 + j;
            IngredientSpec spec = idx < cells.size() ? cells.get(idx) : null;
            int sx = inner + j % 3 * pitch, sy = top + j / 3 * pitch;
            int match = grid ? inputFor(spec) : idx;
            ItemKey item = spec == null ? null : choices.get(match);
            if (item == null && spec != null && !spec.alternatives.isEmpty()) item = spec.alternatives.get(0);
            boolean editable = match >= 0 && spec != null && recipe.inputs.get(match).alternatives.size() > 1;
            String qty = spec == null ? "" : spec.isProgrammedCircuit ? "#" + spec.circuitNumber
                    : spec.nonConsumed ? "◇" : spec.count > 1 ? TerminalCatalog.compact(spec.count) : "";
            if (CraftTerminal.slot(sx, sy, pitch, mx, my, item == null ? null : ItemKeyAdapter.toStack(item), qty, editable)
                    && spec != null) {
                String desc = item == null ? spec.label : item.displayName + (spec.nonConsumed ? "" : " ×" + spec.count);
                ui.deferTooltip(desc, editable ? zhEn("点击指定材料", "Choose material") : spec.label, mx, my);
            }
            if (editable) ui.addHit(sx, sy, pitch - 2, pitch - 2, () -> chooseMaterial(match, sx, sy + pitch));
        }
        ui.drawThinScrollBar(inner + pitch * 3 + 1, top, shown * pitch, offset, shown, total);
        int outputX = inner + available - pitch, outputY = top + (shown - 1) * pitch / 2;
        title.drawCentered("→", (outputX + inner + pitch * 3) / 2, outputY + pitch / 2 - 8, pal.muted);
        if (CraftTerminal.slot(outputX, outputY, pitch, mx, my, ItemKeyAdapter.toStack(recipe.primaryOutput),
                TerminalCatalog.compact(recipe.primaryOutputCount), false)) {
            ui.deferTooltip(name, PinnedRecipeSpec.buildSummaryHint(recipe), mx, my);
        }
        int bottom = y + h - 42;
        font.draw(zhEn("矿辞替代", "Substitutions"), inner, bottom - 24, pal.ink);
        ui.drawSwitch("pattern_substitutes", inner + available - 40, bottom - 27, substitutes, () -> {
            substitutes = !substitutes;
            pin = null;
        });
        ui.drawIconTextButton(inner, bottom, available, 30, RtsIcons.Icon.SAVE, zhEn("保存样板", "Save pattern"),
                "primary", mx, my, this::save, null);
    }

    private int inputFor(IngredientSpec cell) {
        if (cell == null) return -1;
        for (int i = 0; i < recipe.inputs.size(); i++) {
            var input = recipe.inputs.get(i);
            if (cell == input || input != null && input.nonConsumed == cell.nonConsumed
                    && input.alternatives.equals(cell.alternatives)) return i;
        }
        return -1;
    }
}
