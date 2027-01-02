package com.gtnhrts.ui.screen;

import com.cleanroommc.modularui.api.widget.IWidget;
import com.cleanroommc.modularui.widget.scroll.VerticalScrollData;
import com.cleanroommc.modularui.widgets.ButtonWidget;
import com.cleanroommc.modularui.widgets.layout.Grid;
import com.gtnhrts.api.ui.CraftingUiApi;
import com.gtnhrts.api.ui.InventoryQuery;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.production.recipe.*;
import com.gtnhrts.ui.glass.CommanderSkin;
import com.gtnhrts.ui.glass.LiquidGlassRenderer;
import com.gtnhrts.ui.glass.RtsIcons;
import com.gtnhrts.ui.glass.RtsIcons.Icon;
import com.gtnhrts.ui.glass.RtsTrueTypeFont;
import com.gtnhrts.world.StationRegistry;
import net.minecraft.client.Minecraft;
import net.minecraft.item.ItemStack;
import net.minecraftforge.oredict.OreDictionary;
import org.lwjgl.input.Keyboard;

import java.util.*;
import java.util.function.Consumer;

import static com.gtnhrts.client.RtsI18n.zhEn;
import static com.gtnhrts.ui.screen.CommanderWidgets.*;

/**
 * 样板库 + 居中置顶「编辑样板」模态窗。
 * 支持输入槽与输出槽选材（带搜索框 + 已有库存置顶 + 可替换的背包物品直接拖入槽位）。
 */
final class PatternEditor {
    private static final int PICK_NONE = -1;
    private static final int PICK_OUTPUT = -2;

    private record BagEntry(ItemKey key, int count) {}
    private record PickerRow(ItemKey item, PatternInputs.Choice inputChoice, String amount,
                             boolean selected, int bagCount, int stockCount, boolean originalOutput) {}

    private final LiquidWidgets ui;
    private final Consumer<String> toast;
    private final LiquidCommanderScreen host;
    private final LiquidWidgets.TextInput search;
    private final LiquidWidgets.TextInput targetSearch;
    private final LiquidWidgets.TextInput materialSearch;
    private final LiquidWidgets.TextInput orderAmount;
    private final VirtualGrid.Position libraryPosition = new VirtualGrid.Position();
    private final VirtualGrid.Position targetPosition = new VirtualGrid.Position();
    private final CommanderWindow modalWindow = new CommanderWindow();

    private String lastSearch = "", lastTargetSearch = "";
    private List<SavedPattern> lastLibrary;
    private List<SavedPattern> filtered = List.of();
    private List<InGameRecipeSource.SearchEntry> targetIndex;
    private long targetRevision = -1;
    private List<ItemKey> targets = List.of();
    private boolean creating;
    private int pitch = InventoryLayout.PREFERRED_PITCH;

    // 居中置顶「编辑样板」弹窗状态
    private SavedPattern editing;
    private ItemKey target;
    private PatternInputs draft;
    private long revision;
    private Consumer<String> treeCommit;
    private int pickingSlot = PICK_NONE;
    private final Map<ButtonWidget<?>, Integer> dropSlots = new LinkedHashMap<>();
    private record Drag(ItemKey item, ItemStack icon, PatternInputs source) {}
    private Drag dragging;
    private int bagStart;
    private String lastMaterialQuery = "";
    private List<BagEntry> bagSnapshot = List.of();
    private Map<ItemKey, Integer> pickerStock = Map.of();
    private RecipeStep variantStep;
    private List<ItemKey> pickerVariants = List.of();
    private int stockTicks;
    private boolean releaseModalWindow;
    private int modalX, modalY, modalW, modalH;

    private record View(List<SavedPattern> saved, String query, boolean creating, List<ItemKey> targets,
                        long targetRevision, int pitch, Detail detail) {}
    private record Detail(ItemKey target, PatternInputs draft, SavedPattern editing, boolean treeMode,
                          int pickingSlot, String materialQuery, List<BagEntry> bag, int bagStart, Map<ItemKey, Integer> stock) {}

    private Detail detail() {
        String query = materialSearch.value.trim();
        if (!query.equals(lastMaterialQuery)) {
            lastMaterialQuery = query;
            ui.setScrollOffset("pattern_picker_list", 0);
        }
        return new Detail(target, draft, editing, treeCommit != null, pickingSlot, query, bagSnapshot, bagStart, pickerStock);
    }

    PatternEditor(LiquidWidgets ui, Consumer<String> toast, LiquidCommanderScreen host) {
        this.ui = ui;
        this.toast = toast;
        this.host = host;
        search = ui.registerInput("pattern_search", "", zhEn("搜样板 / @模组", "Search patterns / @mod"), 96);
        targetSearch = ui.registerInput("pattern_target_search", "", zhEn("搜物品或流体 / @模组", "Find an item or fluid / @mod"), 96);
        materialSearch = ui.registerInput("pattern_material_search", "", zhEn("搜材料 / 拼音 / @模组", "Search material / @mod"), 96);
        orderAmount = ui.registerInput("pattern_order_amount", "1", zhEn("数量", "Qty"), QuantityExpression.MAX_LENGTH);
        orderAmount.imeEnabled = false;
        orderAmount.onEnter = () -> {
            if (inline() && draft != null && pickingSlot == PICK_NONE) submit(Destination.QUEUE);
        };
    }

    boolean hasModal() { return target != null && treeCommit != null; }
    boolean draggingItem() { return dragging != null; }
    boolean inline() { return target != null && treeCommit == null; }

    int[] modalBoundsCss() {
        return hasModal() && modalW > 0 && modalH > 0 ? new int[]{modalX, modalY, modalW, modalH} : null;
    }

    void tickModal() {
        if (target == null) return;
        if (hasModal()) modalWindow.tick();
        bagSnapshot = readBackpackItems();
        if (pickingSlot != PICK_NONE && ++stockTicks >= 10) refreshPickerStock();
    }

    private void refreshPickerStock() {
        stockTicks = 0;
        Map<ItemKey, Integer> stock = StationRegistry.get().terminalStock();
        if (!pickerStock.equals(stock)) {
            pickerStock = stock;
            modalWindow.invalidate();
        }
    }

    void disposeModal() {
        clear();
        modalWindow.release();
    }

    void suspendModal() { modalWindow.release(); }

    void load(ItemKey item, String requested) {
        SavedPattern existing = findSaved(item, requested);
        load(item, existing == null ? requested : existing.recipePin(), existing, null);
    }

    void openForTreeNode(ItemKey item, String requested, Consumer<String> onApply) {
        load(item, requested, null, onApply);
        if (draft == null || treeCommit != onApply) return;
        int slot = resolvedChoices(bagSnapshot).onlyEditableInput();
        if (slot >= 0) openPicker(slot);
    }

    private SavedPattern findSaved(ItemKey item, String requested) {
        if (item == null) return null;
        String key = item.canonicalKey();
        for (var saved : SavedPattern.all()) {
            if (!saved.fromNei() && saved.key.equals(key)
                    && (requested == null || requested.isEmpty() || Objects.equals(saved.recipePin(), requested))) {
                return saved;
            }
        }
        return null;
    }

    private void load(ItemKey item, String requested, SavedPattern saved, Consumer<String> onTreeApply) {
        if (item == null) return;
        var source = InGameRecipeSource.get();
        if (!source.isIndexed()) {
            source.triggerAsyncWarmup();
            toast.accept(zhEn("正在读取合成方式，请稍后再选", "Loading crafting methods. Try again shortly."));
            return;
        }
        creating = false;
        fromTree = null;
        editing = saved;
        target = item;
        treeCommit = onTreeApply;
        pickingSlot = PICK_NONE;
        dragging = null;
        bagStart = 0;
        bagSnapshot = readBackpackItems();
        resetSearch(materialSearch);
        orderAmount.commitEdit(new LiquidWidgets.TextEditPolicy.EditState("1", 1, true));
        var recipes = CraftingUiApi.get().treeRecipeChoices(item).recipes();
        revision = source.getIndexRevision();
        draft = null;
        modalWindow.invalidate();
        if (requested != null && !requested.isEmpty()) {
            for (RecipeStep step : recipes) {
                if (PinnedRecipeSpec.matchesExactRecipe(step, requested)) {
                    draft = inputs(step, recipes, requested);
                    return;
                }
            }
            if (PinnedRecipeSpec.hasExplicitRecipeConstraint(requested)) {
                toast.accept(zhEn("原做法已不可用，请重新选择生产方式", "The original recipe is unavailable. Choose another method."));
                return;
            }
            for (RecipeStep step : recipes) {
                if (PinnedRecipeSpec.matchesMachine(step, requested)) {
                    draft = inputs(step, recipes, null);
                    return;
                }
            }
        }
        if (!recipes.isEmpty()) {
            draft = inputs(recipes.get(0), recipes, null);
        }
    }

    private PatternInputs inputs(RecipeStep step, List<RecipeStep> recipes, String pin) {
        return new PatternInputs(step, recipes, pin, treeCommit == null ? InGameRecipeSource.get() : null,
                CraftingUiApi.get().getAvailableStockMap());
    }

    private enum Destination { SAVE, QUEUE, TREE }

    private ProductionQueue.QueueEntry fromTree;

    void editTree(ProductionQueue.QueueEntry entry, String pin) {
        load(entry.target, pin);
        if (!inline() || !entry.target.equals(target)) return;
        fromTree = entry.previewWithCount(entry.getCount());
        String amount = Integer.toString(entry.getCount());
        orderAmount.commitEdit(new LiquidWidgets.TextEditPolicy.EditState(amount, amount.length(), true));
    }

    private void submit(Destination destination) {
        if (draft == null || revision != InGameRecipeSource.get().getIndexRevision()) {
            toast.accept(zhEn("请重新选择做法", "Choose a method again"));
            return;
        }
        String selected = draft.pin();
        if (selected == null || !PinnedRecipeSpec.matchesExactRecipe(draft.step, selected)) {
            toast.accept(zhEn("无法指定这组材料，请重新选择", "Cannot use these materials. Choose again."));
            return;
        }
        if (treeCommit != null) {
            Consumer<String> commit = treeCommit;
            clear();
            commit.accept(selected);
            return;
        }
        if (destination != Destination.SAVE) {
            var quantity = QuantityExpression.evaluate(orderAmount.value, ProductionQueue.QueueEntry.maxAllowedCount(target));
            if (!quantity.valid()) {
                toast.accept(LiquidOverlays.quantityError(quantity.error(), TerminalCatalog.fluid(target)));
                ui.setFocusedInputId(orderAmount.id);
                return;
            }
            var order = fromTree != null && target.equals(fromTree.target)
                    ? fromTree.previewWithCount(quantity.amount())
                    : new ProductionQueue.QueueEntry(target, ItemKeyAdapter.toStack(draft.output()), quantity.amount(), selected);
            if (fromTree != null && host.selectTreeRecipe(order, target, selected))
                CraftingUiApi.get().requestQueuePreview();
            if (destination == Destination.TREE) {
                clear();
                host.openPatternTree(order);
            } else if (CraftingUiApi.get().enqueueOnly(order, fromTree != null)) {
                ui.setFocusedInputId(null);
                toast.accept(zhEn("已加入任务列表 · ", "Added to tasks · ") + RecipeLabels.name(draft.output())
                        + " " + HomeStatus.count(order.target, order.getCount()));
                host.refreshView();
            }
            return;
        }
        if (!ProductionQueue.get().saveEditedPattern(target, selected, editing == null ? null : editing.snapshot())) {
            toast.accept(zhEn("未能保存样板，请检查做法和存档", "Could not save pattern. Check the method and world storage."));
            return;
        }
        String key = target.canonicalKey();
        editing = SavedPattern.all().stream().filter(saved -> !saved.fromNei() && saved.snapshot().preferred()
                && saved.key.equals(key) && selected.equals(saved.recipePin())).findFirst().orElse(null);
        CraftingUiApi.get().requestQueuePreview();
        toast.accept(zhEn("已保存样板 · ", "Pattern saved · ") + RecipeLabels.name(draft.output()));
        if (inline()) host.refreshView();
        else clear();
    }

    private void chooseRecipe(int x, int y) {
        List<LiquidWidgets.MenuOption> options = new ArrayList<>();
        var indexed = CraftingUiApi.get().treeRecipeChoices(target);
        String current = draft == null ? null : PinnedRecipeSpec.encodeIndexedChoice(draft.step);
        var stock = new RecipeStock(CraftingUiApi.get().getAvailableStockMap());
        for (int i = 0; i < indexed.recipes().size(); i++) {
            RecipeStep step = indexed.recipes().get(i);
            var availability = i < indexed.matchingCount() ? RecipeMenuRow.Equipment.MATCHED : RecipeMenuRow.Equipment.MISSING;
            boolean active = draft != null && PinnedRecipeSpec.matchesExactRecipe(step, current);
            var shown = active ? PinnedRecipeSpec.narrowStepToPinnedInputs(step, draft.pin()) : step;
            options.add(LiquidWidgets.MenuOption.recipe(RecipeMenuRow.compare(shown, availability, indexed.station(step), stock, 0),
                    active, i > 0 && i == indexed.matchingCount(),
                    () -> {
                        ui.closePopup();
                        if (active) return;
                        draft = inputs(step, indexed.recipes(), null);
                        pickingSlot = PICK_NONE;
                        modalWindow.invalidate();
                    }));
        }
        if (!options.isEmpty()) ui.openRecipeMenu("editor_recipes", x, y, zhEn("选择生产方式", "Choose method"), List.of(), options);
        else toast.accept(zhEn("没有可用的做法", "No available method"));
    }

    // 同一做法只查一次通配品种和矿辞。搜索、背包变化和库存刷新不重扫配方索引。
    static List<ItemKey> knownVariants(RecipeStep step) {
        Set<String> ids = new HashSet<>();
        for (var input : step.inputs) {
            if (input == null || input.isProgrammedCircuit) continue;
            for (var key : input.alternatives) if (key != null && key.hasVariantWildcard()) ids.add(key.registryId);
        }
        Set<ItemKey> items = new LinkedHashSet<>();
        if (!ids.isEmpty()) {
            for (var hit : InGameRecipeSource.get().getSearchEntriesNonBlocking()) {
                if (ids.contains(hit.key.registryId) && hit.key.meta != ItemKey.WILDCARD_META) items.add(hit.key);
            }
        }
        for (String tag : step.primaryOutput.oreTags) {
            if (!ItemKeyAdapter.MatchLogic.isSpecificMaterialOreTag(tag)) continue;
            try {
                for (ItemStack stack : OreDictionary.getOres(tag)) {
                    if (stack == null || stack.getItem() == null || stack.getItemDamage() == OreDictionary.WILDCARD_VALUE) continue;
                    ItemKey key = ItemKeyAdapter.fromRecipeOrNeiStack(stack);
                    if (PinnedRecipeSpec.canSpecifyOutput(step.primaryOutput, key)) items.add(key);
                }
            } catch (RuntimeException ignored) {}
        }
        return List.copyOf(items);
    }

    static boolean hasEditableInput(PatternInputs inputs, Map<ItemKey, Integer> stock) {
        if (inputs.hasEditableInput(stock.keySet())) return true;
        for (int slot = 0; slot < inputs.step.inputs.size(); slot++) {
            if (inputs.hasWildcard(slot)) return inputs.hasEditableInput(knownVariants(inputs.step));
        }
        return false;
    }

    private PatternInputs.Choices resolvedChoices(List<BagEntry> bag) {
        if (variantStep != draft.step) {
            variantStep = draft.step;
            pickerVariants = knownVariants(variantStep);
            refreshPickerStock();
        }
        return draft.resolve(() -> java.util.stream.Stream.of(
                bag.stream().map(BagEntry::key), pickerStock.keySet().stream(), pickerVariants.stream())
                .flatMap(s -> s).iterator());
    }

    private void openPicker(int slot) {
        pickingSlot = slot;
        refreshPickerStock();
        resetSearch(materialSearch);
        ui.setScrollOffset("pattern_picker_list", 0);
        ui.setFocusedInputId(materialSearch.id);
        modalWindow.invalidate();
    }

    private void closePicker() {
        pickingSlot = PICK_NONE;
        if (materialSearch.id.equals(ui.getFocusedInputId())) ui.setFocusedInputId(null);
        modalWindow.invalidate();
    }

    private ItemKey cursorItem() {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc != null && mc.thePlayer != null && mc.thePlayer.inventory != null) {
            ItemStack held = mc.thePlayer.inventory.getItemStack();
            if (held != null && held.getItem() != null) {
                ItemKey heldKey = ItemKeyAdapter.fromRecipeOrNeiStack(held);
                if (heldKey != null) return heldKey;
            }
        }
        return null;
    }

    private void clickInputSlot(int inputIndex) {
        if (draft == null) return;
        ItemKey direct = cursorItem();
        if (direct != null) {
            PatternInputs next = draft.chooseItemDirect(inputIndex, direct, draft.recipes);
            if (next != null) {
                draft = next;
                dragging = null;
                modalWindow.invalidate();
                toast.accept(zhEn("已指定材料 · ", "Set input · ") + RecipeLabels.name(direct));
                return;
            }
            toast.accept(zhEn("所选物品不适用于该输入槽", "Selected item is not accepted in this slot"));
            return;
        }
        if (draft.editable(inputIndex)) openPicker(inputIndex);
    }

    private boolean setOutput(ItemKey item) {
        PatternInputs next = draft.chooseOutput(item);
        if (next == null) return false;
        if (next.step != draft.step) target = next.step.primaryOutput;
        draft = next;
        modalWindow.invalidate();
        return true;
    }

    private void clickOutputSlot(int mouse) {
        if (draft == null) return;
        if (mouse == 1) {
            if (!draft.output().equals(draft.step.primaryOutput)) {
                setOutput(draft.step.primaryOutput);
                toast.accept(zhEn("已还原默认输出", "Restored default output"));
            }
            return;
        }
        ItemKey direct = cursorItem();
        if (direct != null) {
            if (setOutput(direct)) {
                dragging = null;
                toast.accept(zhEn("已指定实际输出 · ", "Set output · ") + RecipeLabels.name(direct));
                return;
            }
            toast.accept(treeCommit == null
                    ? zhEn("请选择本配方的产物或同矿辞成品", "Choose a product of this recipe or an equivalent item")
                    : zhEn("本节点只能更换同矿辞成品", "This step requires an equivalent item"));
            return;
        }
        openPicker(PICK_OUTPUT);
    }

    void openSaved(SavedPattern saved, boolean tree) {
        ui.closePopup();
        String chosen = saved.recipePin();
        if (saved.item == null || chosen == null || chosen.isBlank() || live(saved) == null) {
            toast.accept(zhEn("样板已变化，请重新选择", "Pattern changed. Choose again."));
            return;
        }
        if (saved.paused() && !tree) {
            toast.accept(zhEn("样板已暂停，右键可恢复", "Pattern paused. Right-click to resume."));
            return;
        }
        if (tree) host.openPatternTree(new ProductionQueue.QueueEntry(saved.item, saved.icon, 1, chosen));
        else host.openQuantityPicker(saved.item, saved.icon, chosen);
    }

    static boolean matches(String query, String name, String key, String detail) {
        String text = (name + " " + key + " " + detail).toLowerCase(Locale.ROOT);
        for (String word : query.trim().toLowerCase(Locale.ROOT).split("\\s+")) {
            if (!text.contains(word)) return false;
        }
        return true;
    }

    Object prepare() {
        pitch = host.slotPitch();
        String query = search.value.trim();
        var all = SavedPattern.all();
        if (all != lastLibrary || !query.equals(lastSearch)) {
            if (!query.equals(lastSearch)) libraryPosition.startAt(0);
            if (editing != null && all != lastLibrary) {
                var current = live(editing);
                if (current != null) editing = current;
            }
            lastSearch = query;
            lastLibrary = all;
            var parsed = InventoryQuery.parse(query);
            filtered = query.isEmpty() ? all : all.stream().filter(saved -> {
                String name = saved.displayName();
                var key = saved.output;
                if (key == null) return !query.startsWith("@") && matches(query, name, saved.key, saved.description());
                if (!parsed.acceptsMod(key)) return false;
                String detail = saved.description();
                return matches(query, name, saved.key + " " + key.canonicalKey(), detail)
                        || parsed.matches(ItemKey.of(key.registryId, key.meta, name + " " + detail), true, 0);
            }).toList();
        }
        if (creating) refreshTargets();
        return new View(filtered, creating ? lastTargetSearch : query, creating, targets, targetRevision, pitch,
                inline() ? detail() : null);
    }

    private void refreshTargets() {
        String query = targetSearch.value.trim();
        var published = query.isEmpty() ? null : InGameRecipeSource.get().getSearchEntriesNonBlocking();
        long rev = InGameRecipeSource.get().getIndexRevision();
        if (published == targetIndex && rev == targetRevision && query.equals(lastTargetSearch)) return;
        targetIndex = published;
        targetRevision = rev;
        lastTargetSearch = query;
        targetPosition.startAt(0);
        targets = query.isEmpty() ? List.of() : CraftingUiApi.get().searchItems(query, 100).stream()
                .filter(hit -> hit.craftable).map(hit -> hit.key).toList();
    }

    boolean choosingTarget() { return creating; }

    private void create() {
        host.focusRecipe();
        clear();
        creating = true;
        resetSearch(targetSearch);
        focusSearch();
    }

    boolean back() {
        if (pickingSlot != PICK_NONE) {
            closePicker();
            return true;
        }
        if (dragging != null) {
            dragging = null;
            modalWindow.invalidate();
            return true;
        }
        if (!creating && target == null) return false;
        clear();
        return true;
    }

    void clear() {
        fromTree = null;
        if (orderAmount.id.equals(ui.getFocusedInputId())) ui.setFocusedInputId(null);
        if (targetSearch.id.equals(ui.getFocusedInputId())) ui.setFocusedInputId(null);
        if (materialSearch.id.equals(ui.getFocusedInputId())) ui.setFocusedInputId(null);
        creating = false;
        target = null;
        editing = null;
        dropSlots.clear();
        draft = null;
        treeCommit = null;
        pickingSlot = PICK_NONE;
        dragging = null;
        pickerStock = Map.of();
        variantStep = null;
        pickerVariants = List.of();
        bagSnapshot = List.of();
        modalW = modalH = 0;
        modalWindow.invalidate();
        releaseModalWindow = true;
    }

    void focusSearch() {
        ui.setFocusedInputId(creating ? targetSearch.id : search.id);
    }

    record Split(CommanderBounds library, CommanderBounds detail) {
        static Split fit(CommanderBounds area) {
            int width = Math.max(78, Math.min(340, area.w() * 36 / 100));
            if (area.w() < 450) width = Math.max(72, Math.min(width, area.w() - 255));
            return new Split(area.left(width), area.after(width + CommanderBounds.GAP));
        }
    }

    void build(CommanderWidgets k, CommanderBounds area) {
        if (area.h() < 22) return;
        if (inline()) {
            var split = Split.fit(area);
            var pane = split.detail();
            k.surface(pane);
            var content = pane.inset(pane.w() < 240 ? 4 : 8);
            buildDetail(k, content.top(28), content.below(32), bagSnapshot);
            area = split.library();
        }
        var bar = area.top(CraftingLayout.HEADER);
        var list = area.below(CraftingLayout.SEPARATION);
        if (creating) {
            k.icon(bar.left(28), Icon.BACK, zhEn("返回样板", "Back to patterns"), this::clear);
            k.content(bar.after(32), (x,y,w,h,mx,my) -> ui.drawTextInputWithIcon(targetSearch, x, y, w, h, Icon.SEARCH));
            if (targets.isEmpty()) empty(k, list, true);
            else if (list.h() > 0) targets(k, list);
            return;
        }
        var field = bar.before(34);
        k.content(field, (x,y,w,h,mx,my) -> ui.drawTextInputWithIcon(search, x, y, w, h, Icon.SEARCH));
        k.icon(bar.right(28), Icon.PLUS, zhEn("新建样板", "New pattern"), this::create);
        if (filtered.isEmpty()) empty(k, list, false);
        else if (list.h() > 0) library(k, list);
    }

    // Only a temporary edit from a crafting-tree node owns a separate modal window.
    void renderModal(int vw, int vh, int mx, int my) {
        if (releaseModalWindow) {
            modalWindow.release();
            releaseModalWindow = false;
        }
        if (!hasModal()) {
            if (inline()) drawDrag(mx, my);
            return;
        }
        var owner = Minecraft.getMinecraft().currentScreen;
        if (owner == null) return;
        List<BagEntry> bag = bagSnapshot;
        int width = Math.min(560, vw - 36);
        int height = Math.min(480, vh - 36);
        var bounds = new CommanderBounds((vw - width) / 2, (vh - height) / 2, width, height);
        modalX = bounds.x();
        modalY = bounds.y();
        modalW = bounds.w();
        modalH = bounds.h();
        LiquidGlassRenderer.drawRoundedRect(0, 0, vw, vh, 0, 0x80000000);
        ui.beginModalLayer();
        modalWindow.render(owner, ui, bounds, detail(), mx, my, 0,
                k -> buildDetail(k, k.header.inset(k.pad, 0), k.body, bag));
        drawDrag(mx, my);
    }

    private void drawDrag(int mx, int my) {
        if (dragging != null) {
            var mc = Minecraft.getMinecraft();
            LiquidWidgets.drawItemStack(mc, mc.fontRenderer, dragging.icon, mx - 12, my - 12);
        }
    }

    boolean modalClick(int mx, int my, int button) {
        if (!hasModal()) return false;
        if (dragging != null) {
            if (button == 1) dragging = null;
            return true;
        }
        if (ui.handleMouseClicked(mx, my, button)) return true;
        if (modalWindow.press(mx, my, button)) return true;
        if (button == 0 && (mx < modalX || mx >= modalX + modalW || my < modalY || my >= modalY + modalH)) {
            if (pickingSlot != PICK_NONE) closePicker();
            else clear();
        }
        return true;
    }

    boolean modalDrag(int x, int y, int button, long time) {
        return dragging != null || hasModal() && modalWindow.drag(x, y, button, time);
    }

    boolean release(CommanderWindow main, int x, int y, int button) {
        if (!hasModal() && dragging == null) return false;
        boolean handled = (hasModal() ? modalWindow : main).up(x, y, button);
        if (button != 0 || dragging == null) return handled;
        Drag drop = dragging;
        dragging = null;
        if (!handled || draft != drop.source || pickingSlot != PICK_NONE || ui.isPopupOpen()
                || revision != InGameRecipeSource.get().getIndexRevision()
                || readBackpackItems().stream().noneMatch(e -> e.key.equals(drop.item))) return true;
        // 由 MUI 刷新鼠标下的实际控件，滚动或缩放后也只能放入可见的有效槽位。
        for (var slot : dropSlots.entrySet()) {
            if (!slot.getKey().isBelowMouse() || !canDrop(drop.item, slot.getValue())) continue;
            if (slot.getValue() == PICK_OUTPUT) setOutput(drop.item);
            else {
                var next = draft.chooseItemDirect(slot.getValue(), drop.item, draft.recipes);
                if (next != null) {
                    draft = next;
                    modalWindow.invalidate();
                }
            }
            break;
        }
        return true;
    }

    private boolean canDrop(ItemKey item, int slot) {
        return slot == PICK_OUTPUT ? draft.changesOutput(item) : draft.changesInput(slot, item);
    }

    boolean modalScroll(int x, int y, int delta) {
        if (!hasModal()) return false;
        if (dragging == null) modalWindow.wheel(x, y, delta);
        return true;
    }

    boolean modalKey(char ch, int code) {
        if (!hasModal()) return false;
        if (code == Keyboard.KEY_ESCAPE) {
            if (ui.isPopupOpen()) ui.closePopup();
            else back();
            return true;
        }
        if (ui.handleKeyTyped(ch, code)) {
            modalWindow.invalidate();
            return true;
        }
        return true;
    }

    private void buildDetail(CommanderWidgets k, CommanderBounds header, CommanderBounds b, List<BagEntry> bag) {
        var p = k.colors;
        dropSlots.clear();
        var recipe = draft == null ? null : draft.step;
        var saved = editing;
        boolean picking = pickingSlot != PICK_NONE;

        if (picking) {
            k.icon(header.left(28), Icon.BACK, treeCommit == null ? zhEn("返回样板", "Back to pattern")
                    : zhEn("返回用料", "Back to inputs"), this::closePicker);
            String title = pickingSlot == PICK_OUTPUT
                    ? zhEn("指定实际输出", "Choose actual output")
                    : treeCommit == null ? zhEn("指定输入材料", "Choose input material")
                    : zhEn("改用料 · ", "Edit inputs · ") + RecipeLabels.name(target);
            k.title(header.after(32).before(32), title);
            k.icon(header.right(28), Icon.CLOSE, zhEn("关闭", "Close"), this::clear);
            buildMaterialPicker(k, b, bag);
            return;
        }

        String itemName = recipe == null ? RecipeLabels.name(target) : RecipeLabels.name(draft.output());
        String heading = (treeCommit != null ? zhEn("改用料 · ", "Edit inputs · ")
                : zhEn("编辑样板 · ", "Edit pattern · ")) + itemName;
        var titleArea = header.before(saved == null ? 32 : 66);
        k.hit(titleArea, (w, h, over) -> {
            strong(heading, 0, 0, w, h, 14, p.ink);
            if (over) k.tooltip(heading);
        }, null);
        if (saved != null) {
            k.icon(header.right(62).left(28), Icon.MORE, zhEn("管理样板", "Manage pattern"), () -> patternMenu(saved));
        }
        k.icon(header.right(28), Icon.CLOSE, zhEn("关闭", "Close"), this::clear);

        var machine = b.top(30);
        k.button(machine, recipe == null ? zhEn("选择生产方式", "Choose production method")
                        : RtsI18n.machineName(recipe.machineId),
                Icon.CHEVRON_DOWN, Style.OUTLINE, zhEn("切换机器或配方", "Switch machine or recipe"),
                () -> chooseRecipe(host.pointerX(), host.pointerY()));
        if (recipe == null) return;

        boolean stacked = treeCommit == null && b.w() < 316;
        var actions = b.bottom(stacked ? 72 : 34);
        if (treeCommit != null) {
            k.button(actions.cell(0, 2, 8), zhEn("取消", "Cancel"), Style.OUTLINE, this::clear);
            k.button(actions.cell(1, 2, 8), zhEn("应用到本节点", "Apply to node"), Icon.CHECK, Style.PRIMARY,
                    null, () -> submit(Destination.SAVE));
        } else {
            var edit = stacked ? actions.top(33) : actions.cell(0, 2, 6);
            var order = stacked ? actions.bottom(33) : actions.cell(1, 2, 6);
            boolean icons = edit.w() >= 196;
            k.button(edit.cell(0, 2, 6), zhEn("保存样板", "Save pattern"), icons ? Icon.SAVE : null, Style.PRIMARY,
                    null, () -> submit(Destination.SAVE));
            k.button(edit.cell(1, 2, 6), zhEn("去合成树", "Craft tree"), icons ? Icon.TREE : null, Style.OUTLINE,
                    zhEn("带上当前数量和用料，不保存也不下单", "Open with this quantity and recipe without saving or ordering"),
                    () -> submit(Destination.TREE));
            int width = Math.min(105, Math.max(70, order.w() - 84));
            var field = order.before(width + 6);
            k.content(field, (x,y,w,h,mx,my) -> {
                ui.drawTextInput(null, orderAmount, x, y, w, h);
                if (field.contains(mx, my)) k.tooltip(TerminalCatalog.fluid(target)
                        ? zhEn("下单数量（升）", "Quantity in liters") : zhEn("下单数量（件）", "Quantity in items"));
            });
            OrderSheet.queueButton(k, order.right(width), () -> submit(Destination.QUEUE), null);
        }

        var space = b.below(36).above(actions.h() + 6);
        var replacements = bag.stream().filter(e -> draft.canReplace(e.key)).toList();
        if (!replacements.isEmpty() && space.h() >= 132) {
            int bagH = space.h() >= 156 ? 58 : 44;
            buildBagStrip(k, space.bottom(bagH), replacements);
            space = space.above(bagH + 6);
        }

        var choices = resolvedChoices(bag);
        boolean alternates = choices.oreAlternatives();
        if (alternates && space.h() >= 80) {
            var selected = draft;
            k.hit(space.bottom(28), (w, h, over) -> {
                String label = zhEn("允许矿辞替代", "Allow ore dictionary substitutions");
                int x = Math.max(1, (w - 22 - (int) Math.ceil(RtsTrueTypeFont.regular(12).width(label))) / 2);
                int y = (h - 16) / 2;
                rect(x, y, 16, 16, 2, selected.allowOres || over ? p.accent : p.muted);
                if (selected.allowOres) RtsIcons.draw(Icon.CHECK, x + 8, y + 8, 13, p.onAccent());
                else rect(x + 1, y + 1, 14, 14, 2, p.trmSurface());
                text(label, x + 22, 0, w - x - 22, h, 12, over ? p.accent : p.ink);
                if (over) k.tooltip(zhEn("默认只用样板中显示的物品。勾选后可自动使用同一做法接受的其他物品。",
                        "Use the items shown. Check to allow equivalent items accepted by this recipe."));
            }, mouse -> {
                if (mouse == 0 && draft == selected) {
                    draft = selected.toggleOres();
                    modalWindow.invalidate();
                }
            });
            space = space.above(32);
        }

        if (space.h() > 24) ingredients(k, space, choices);
    }

    private void buildBagStrip(CommanderWidgets k, CommanderBounds area, List<BagEntry> bag) {
        var p = k.colors;
        String headerText = zhEn("把背包物品拖到上方对应的格子里", "Drag an inventory item to a matching slot above");
        k.paint(area.top(18), (w, h, over) -> text(headerText, 2, 0, w - 4, h, 11,
                dragging != null ? p.accent : p.muted));
        var strip = area.below(20);
        int cell = Math.min(34, Math.max(26, strip.h()));
        boolean paged = bag.size() * cell > strip.w();
        int cols = Math.max(1, (strip.w() - (paged ? 48 : 0)) / cell);
        int start = Math.min(bagStart / cols, (bag.size() - 1) / cols) * cols;
        if (paged) {
            k.icon(strip.left(24), Icon.CHEVRON_LEFT, zhEn("上一页背包", "Previous inventory page"),
                    start == 0 ? null : () -> bagStart = start - cols);
            k.icon(strip.right(24), Icon.CHEVRON_RIGHT, zhEn("下一页背包", "Next inventory page"),
                    start + cols >= bag.size() ? null : () -> bagStart = start + cols);
        }
        int count = Math.min(bag.size() - start, cols);
        int x0 = strip.x() + (paged ? 24 : 0);
        int y0 = strip.y() + Math.max(0, (strip.h() - cell) / 2);
        for (int i = 0; i < count; i++) {
            BagEntry entry = bag.get(start + i);
            ItemStack stack = ItemKeyAdapter.toStack(entry.key);
            var btn = k.action(cell, cell, (w, h, over) -> {
                inventorySlot(p, 1, 1, w - 2, h - 2, over, dragging != null && entry.key.equals(dragging.item));
                if (over && dragging == null) k.ui.hoverItem(entry.key, stack);
                if (over && dragging == null) k.tooltip(RecipeLabels.name(entry.key, stack) + " × " + entry.count
                        + zhEn("\n拖到高亮格子，不会消耗物品", "\nDrag onto a highlighted slot. No items are consumed."));
            }, mouse -> {
                if (mouse == 0 && stack != null && draft != null && draft.canReplace(entry.key))
                    dragging = new Drag(entry.key, stack, draft);
            });
            int inset = InventoryLayout.iconInset(cell);
            var icon = display(entry.key, stack, cell - 2 * inset).pos(inset, inset);
            if (entry.count > 1) {
                icon.overlay((ctx, x, y, w, h, theme) ->
                        SlotBadge.draw(TerminalCatalog.compact(entry.count), 0, 0, w));
            }
            btn.child(icon);
            k.root.child(btn.pos(x0 + i * cell, y0));
        }
    }

    private void buildMaterialPicker(CommanderWidgets k, CommanderBounds area, List<BagEntry> bag) {
        var p = k.colors;
        var searchBar = area.top(28);
        k.content(searchBar, (x, y, w, h, mx, my) -> ui.drawTextInputWithIcon(materialSearch, x, y, w, h, Icon.SEARCH));
        var listArea = area.below(34);
        int slot = pickingSlot;
        var opened = draft;
        List<PickerRow> rows = buildPickerRows(bag, materialSearch.value.trim());
        if (rows.isEmpty()) {
            k.paint(listArea.top(48), (w, h, over) ->
                    center(zhEn("没有匹配的材料", "No matching materials"), 0, 0, w, h, 12, p.muted));
            return;
        }
        int lineH = Math.max(30, UiDensity.current().line);
        k.virtualList("pattern_picker_list", listArea, rows.size(), lineH, 22, i -> rows.get(i).item, null,
                (i, w, h, over) -> {
                    PickerRow row = rows.get(i);
                    if (row.selected) rect(0, 0, w, h - 1, 4, p.trmAccentSoft());
                    else if (over) rect(0, 0, w, h - 1, 4, p.hover);
                    rect(0, h - 1, w, 1, 0, p.trmHairline());
                    boolean output = slot == PICK_OUTPUT;
                    var supply = output ? null : row.inputChoice.supply(slot, row.bagCount, row.stockCount);
                    String badge = output ? row.amount : supply.quantity();
                    int badgeColor = output ? p.accent : supply.enough() ? p.trmOk() : p.trmDanger();
                    int badgeW = output ? Math.min(w / 2, 150) : Math.min(w / 3, 120);
                    String name = RecipeLabels.name(row.item);
                    text(name, 32, 0, w - badgeW - 36, h, 12.5f, row.selected ? p.accent : p.ink);
                    right(badge, w - badgeW, 0, badgeW - 6, h, 11, badgeColor);
                    if (over) {
                        String tip = name + " (" + row.item.canonicalKey() + ")";
                        if (row.bagCount > 0) tip += "\n" + zhEn("背包已有：", "In bag: ") + OrderMaterials.amount(row.item, row.bagCount);
                        if (row.stockCount > 0) tip += "\n" + zhEn("仓库已有：", "In stock: ") + OrderMaterials.amount(row.item, row.stockCount);
                        if (!row.amount.isEmpty()) tip += "\n" + (output ? zhEn("每批产出 ", "Yield per batch ")
                                : zhEn("用量：", "Amount: ")) + row.amount;
                        k.tooltip(tip);
                    }
                }, (i, mouse) -> {
                    if (mouse != 0 || i < 0 || i >= rows.size() || draft != opened || pickingSlot != slot) return;
                    PickerRow row = rows.get(i);
                    if (pickingSlot == PICK_OUTPUT) {
                        setOutput(row.item);
                    } else if (row.inputChoice != null) {
                        draft = draft.choose(pickingSlot, row.inputChoice, draft.recipes);
                    }
                    closePicker();
                });
    }

    private List<PickerRow> buildPickerRows(List<BagEntry> bag, String rawQuery) {
        if (draft == null) return List.of();
        Map<ItemKey, Integer> bagMap = new LinkedHashMap<>();
        for (BagEntry e : bag) bagMap.put(e.key, e.count);
        var choices = resolvedChoices(bag);
        var parsed = rawQuery.isEmpty() ? null : InventoryQuery.parse(rawQuery);
        List<PickerRow> result = new ArrayList<>();

        if (pickingSlot == PICK_OUTPUT) {
            ItemKey orig = draft.step.primaryOutput;
            ItemKey current = draft.output();
            for (var entry : choices.outputs().entrySet()) {
                ItemKey item = entry.getKey();
                if (parsed != null && !matchesItemQuery(item, rawQuery, parsed)) continue;
                RecipeStep product = entry.getValue();
                result.add(new PickerRow(item, null, yieldLabel(product),
                        item.equals(current), bagMap.getOrDefault(item, 0), pickerStock.getOrDefault(item, 0),
                        item.equals(orig)));
            }
        } else if (pickingSlot >= 0) {
            for (var choice : choices.inputs().get(pickingSlot)) {
                ItemKey item = choice.item();
                if (parsed != null && !matchesItemQuery(item, rawQuery, parsed)) continue;
                String amount = choice.step().inputs.get(pickingSlot).nonConsumed ? zhEn("不消耗", "Reusable")
                        : TerminalCatalog.fluid(item) ? choice.count() + " L" : "× " + choice.count();
                result.add(new PickerRow(item, choice, amount, draft.selected(pickingSlot, choice),
                        bagMap.getOrDefault(item, 0), pickerStock.getOrDefault(item, 0), false));
            }
        }

        // 输入按背包与仓库合计排序，平手时保留原先的选择。
        result.sort((a, b) -> {
            if (pickingSlot != PICK_OUTPUT) {
                int byCount = Long.compare((long) b.bagCount + b.stockCount, (long) a.bagCount + a.stockCount);
                if (byCount != 0) return byCount;
                int byTier = Boolean.compare(com.gtnhrts.production.recipe.CircuitIngredient.generic(a.item),
                        com.gtnhrts.production.recipe.CircuitIngredient.generic(b.item));
                if (byTier != 0) return byTier;
            }
            if ((a.bagCount > 0) != (b.bagCount > 0)) return a.bagCount > 0 ? -1 : 1;
            if ((a.stockCount > 0) != (b.stockCount > 0)) return a.stockCount > 0 ? -1 : 1;
            if (a.selected != b.selected) return a.selected ? -1 : 1;
            if (a.bagCount != b.bagCount) return Integer.compare(b.bagCount, a.bagCount);
            if (a.stockCount != b.stockCount) return Integer.compare(b.stockCount, a.stockCount);
            if (a.originalOutput != b.originalOutput) return a.originalOutput ? -1 : 1;
            return RecipeLabels.name(a.item).compareToIgnoreCase(RecipeLabels.name(b.item));
        });
        return result;
    }

    static String yieldLabel(RecipeStep product) {
        String amount = TerminalCatalog.fluid(product.primaryOutput)
                ? product.primaryOutputCount + " L" : "× " + product.primaryOutputCount;
        return product.outputChance < 10000 ? amount + " · " + product.outputChance / 100.0 + "%" : amount;
    }

    private static boolean matchesItemQuery(ItemKey item, String rawQuery, InventoryQuery parsed) {
        String name = RecipeLabels.name(item);
        if (!parsed.acceptsMod(item)) return false;
        return matches(rawQuery, name, item.canonicalKey(), "")
                || parsed.matches(ItemKey.of(item.registryId, item.meta, name), true, 0);
    }

    private static List<BagEntry> readBackpackItems() {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.thePlayer == null || mc.thePlayer.inventory == null) return List.of();
        ItemStack[] inv = mc.thePlayer.inventory.mainInventory;
        if (inv == null) return List.of();
        Map<ItemKey, Integer> merged = new LinkedHashMap<>();
        for (ItemStack stack : inv) {
            if (stack == null || stack.getItem() == null || stack.stackSize <= 0) continue;
            ItemKey key = ItemKeyAdapter.fromRecipeOrNeiStack(stack);
            if (key == null) continue;
            merged.merge(key, stack.stackSize, Integer::sum);
        }
        return merged.entrySet().stream().map(e -> new BagEntry(e.getKey(), e.getValue())).toList();
    }

    // ======================== 样板库列表 ========================

    private void empty(CommanderWidgets k, CommanderBounds list, boolean creating) {
        if (list.h() < 1) return;
        boolean query = !(creating ? lastTargetSearch : lastSearch).isEmpty();
        boolean loading = creating && query && !InGameRecipeSource.get().hasSearchCatalog();
        int top = Math.max(0, Math.min(78, list.h() - 62));
        k.illustration(list.top(top).above(6), query ? com.gtnhrts.ui.glass.RtsPixelIcons.PixelIcon.EMPTY_SEARCH
                : com.gtnhrts.ui.glass.RtsPixelIcons.PixelIcon.EMPTY_PATTERNS);
        String message = loading ? zhEn("正在查找可合成的物品…", "Looking up craftable items…")
                : creating ? query ? zhEn("没有匹配的成品", "No matching outputs")
                                   : zhEn("输入物品或流体名称选择成品", "Search for an item or fluid")
                : query ? zhEn("没有匹配的样板", "No matching patterns")
                        : zhEn("还没有样板，可新建或在合成树中保存", "Create a pattern or save one from the crafting tree");
        k.paint(list.below(top).top(24), (w,h,over) -> center(message, 0, 0, w, h, 12, k.colors.muted));
        if ((!creating || query) && !loading && list.h() >= 52) {
            k.button(list.below(top + 24).top(28).inset(Math.max(0, list.w() - 120) / 2, 0),
                    query ? zhEn("清空搜索", "Clear search") : zhEn("新建样板", "New pattern"), Style.OUTLINE,
                    query ? () -> resetSearch(creating ? targetSearch : search) : this::create);
        }
    }

    private static void resetSearch(LiquidWidgets.TextInput input) {
        input.value = "";
        input.syncCaret();
    }

    private void targets(CommanderWidgets k, CommanderBounds list) {
        var shown = targets;
        int inset = InventoryLayout.iconInset(pitch);
        k.root.child(VirtualGrid.items(k, list, shown, targetPosition, pitch, pitch, pitch - 2 * inset, inset, inset,
                (icon, item) -> icon.show(item, ItemKeyAdapter::toStack), (item, w, h, over) -> {
                    inventorySlot(k.colors, 1, 1, w - 2, h - 2, over, false);
                    if (over && !host.isModalOpen()) {
                        k.tooltip(item.displayName);
                    }
                }, (item, mouse) -> {
                    if (!creating || !targetSearch.value.trim().equals(lastTargetSearch) || !shown.equals(targets)
                            || targetRevision != InGameRecipeSource.get().getIndexRevision()
                            || targetIndex != InGameRecipeSource.get().getSearchEntriesNonBlocking()) return;
                    if (mouse == 2) host.openQuantityPicker(item, ItemKeyAdapter.toStack(item));
                    else if (mouse == 1) host.openPatternTree(new ProductionQueue.QueueEntry(item, ItemKeyAdapter.toStack(item), 1, null));
                    else if (mouse == 0) {
                        host.focusRecipe();
                        load(item, null, null, null);
                        if (target != null && draft == null) chooseRecipe(host.pointerX(), host.pointerY());
                    }
                }));
    }

    private void library(CommanderWidgets k, CommanderBounds list) {
        var shown = filtered;
        int inset = InventoryLayout.iconInset(pitch);
        k.root.child(VirtualGrid.items(k, list, shown, libraryPosition, pitch, pitch, pitch - 2 * inset, inset, inset,
                (icon, saved) -> icon.show(saved.output, key -> saved.icon), (saved, w, h, over) -> {
                    inventorySlot(k.colors, 1, 1, w - 2, h - 2, over, saved == editing);
                    if (saved.icon == null && (saved.output == null || !TerminalCatalog.fluid(saved.output)))
                        RtsIcons.draw(Icon.WARNING, w / 2d, h / 2d, Math.min(18, w - 4), k.colors.trmWarn());
                    if (over && !host.isModalOpen()) {
                        String controls = saved.paused()
                                ? zhEn("已暂停 · 左键编辑 · 右键恢复或管理", "Paused · Left: edit · Right: resume or manage")
                                : zhEn("左键编辑 · 中键下单预览 · 右键管理",
                                        "Left: edit · Middle: craft preview · Right: manage");
                        ui.deferTooltip(saved.displayName(), saved.description() + "\n" + controls, host.pointerX(), host.pointerY());
                    }
                }, (saved, w, h, over) -> {
                    if (!saved.paused()) return;
                    int size = Math.min(15, w / 2);
                    CommanderSkin.badge(k.colors, 1, 1, size, size, k.colors.plate());
                    RtsIcons.draw(Icon.PAUSE, 1 + size / 2d, 1 + size / 2d, size - 1, k.colors.trmWarn());
                }, (saved, mouse) -> {
                    if (creating || !search.value.trim().equals(lastSearch) || lastLibrary != SavedPattern.all()
                            || shown != filtered) return;
                    if (mouse == 2) openSaved(saved, false);
                    else if (mouse == 1) patternMenu(saved);
                    else if (mouse == 0) {
                        if (saved.item == null) {
                            patternMenu(saved);
                            return;
                        }
                        host.focusRecipe();
                        load(saved.item, saved.recipePin(), saved, null);
                    }
                }));
    }

    private void patternMenu(SavedPattern saved) {
        var options = new ArrayList<LiquidWidgets.MenuOption>();
        if (saved.item != null) {
            options.add(LiquidWidgets.MenuOption.action(zhEn("编辑合成树", "Edit crafting tree"), Icon.TREE,
                    false, () -> openSaved(saved, true)));
            boolean paused = saved.paused();
            options.add(new LiquidWidgets.MenuOption(
                    paused ? zhEn("恢复样板", "Resume pattern") : zhEn("暂停样板", "Pause pattern"),
                    paused ? zhEn("允许其他订单补做", "Allow other orders to craft it")
                            : zhEn("保留样板，其他订单只用现货", "Keep pattern. Other orders use existing stock."),
                    paused ? Icon.RESUME : Icon.PAUSE, false, false, false, () -> {
                        ui.closePopup();
                        if (live(saved) == null || !ProductionQueue.get().setPatternPaused(saved.snapshot(), !paused)) {
                            toast.accept(zhEn("未能更新样板，请重新选择", "Could not update pattern. Select it again."));
                            return;
                        }
                        CraftingUiApi.get().requestQueuePreview();
                        toast.accept((paused ? zhEn("已恢复样板 · ", "Resumed · ") : zhEn("已暂停样板 · ", "Paused · "))
                                + saved.displayName());
                    }));
        }
        options.add(new LiquidWidgets.MenuOption(zhEn("删除样板", "Delete pattern"), "", Icon.TRASH,
                false, true, true, () -> remove(saved)));
        ui.openContextMenu("pattern_actions", host.pointerX(), host.pointerY(), saved.displayName(), options);
    }

    private static SavedPattern live(SavedPattern saved) {
        for (var current : SavedPattern.all()) {
            if (current.snapshot().equals(saved.snapshot())) return current;
        }
        return null;
    }

    private void remove(SavedPattern saved) {
        ui.closePopup();
        if (live(saved) == null || !saved.remove()) {
            toast.accept(zhEn("样板已变化，请重新选择", "Pattern changed. Choose again."));
            return;
        }
        if (editing == saved || draft != null && saved.item != null && saved.item.equals(target)
                && Objects.equals(draft.pin(), saved.recipePin())) clear();
        CraftingUiApi.get().requestQueuePreview();
        toast.accept(zhEn("已删除样板", "Pattern deleted"));
    }

    record IngredientGrid(int pitch, int columns, int rows) {
        static IngredientGrid fit(CommanderBounds b, boolean shaped, int count, int preferred) {
            int room = b.w() - 9;
            int pitch = Math.min(Math.min(room / 5, b.h()),
                    Math.min(preferred, Math.max(18, b.h() / 3)));
            if (pitch < 18) return null;
            int columns = shaped ? 3 : Math.max(1, Math.min(count, room / pitch - 2));
            return new IngredientGrid(pitch, columns, Math.max(1, (count + columns - 1) / columns));
        }

        int width() { return pitch * columns + 9; }
    }

    private void ingredients(CommanderWidgets k, CommanderBounds b, PatternInputs.Choices choices) {
        RecipeStep recipe = draft.step;
        boolean shaped = recipe.isCraftingRecipe() && !recipe.craftingGrid.isEmpty();
        var cells = shaped ? recipe.craftingGrid : recipe.inputs;
        int preferredPitch = Math.max(pitch, 38);
        var layout = IngredientGrid.fit(b, shaped, cells.size(), preferredPitch);
        if (layout == null) return;
        int cellPitch = layout.pitch(), columns = layout.columns();
        int height = Math.min(b.h(), layout.rows() * cellPitch);
        int gridWidth = layout.width();
        int left = b.cx() - (gridWidth + 2 * cellPitch) / 2, top = b.cy() - height / 2;
        var grid = new Grid().pos(left, top).size(gridWidth, height).showScrollShadows(false);
        var scroll = new VerticalScrollData(false, 5);
        scroll.setScrollSpeed(cellPitch);
        grid.scrollable(scroll);
        for (int r = 0; r < layout.rows(); r++) {
            IWidget[] slots = new IWidget[shaped ? columns : Math.min(columns, cells.size() - r * columns)];
            for (int c = 0; c < slots.length; c++) {
                int i = r * columns + c;
                var spec = i < cells.size() ? cells.get(i) : null;
                if (spec != null && spec.isProgrammedCircuit) {
                    var circuit = RecipeMenuRow.Cell.circuit(spec.circuitNumber);
                    slots[c] = slot(k, circuit.key(), cellPitch, "", circuit.tooltip(), false, PICK_NONE, null);
                    continue;
                }
                int match = shaped ? inputFor(spec) : i;
                ItemKey item = spec == null ? null : draft.get(match);
                if (item == null && spec != null) item = spec.displayAlternative();
                boolean editable = item != null && choices.editable(match);
                String count = spec == null ? ""
                        : spec.nonConsumed ? "◇" : spec.count > 1 || item != null && TerminalCatalog.fluid(item) ? TerminalCatalog.badge(item, spec.count) : "";
                String tip = spec == null ? null : item == null ? spec.label : RecipeLabels.name(item)
                        + (spec.nonConsumed ? zhEn(" · 不消耗", " · Reusable") : " × " + OrderMaterials.amount(item, spec.count));
                if (editable) tip += zhEn("\n点击更换材料",
                        "\nClick to change material");
                final int inputIdx = match;
                slots[c] = slot(k, item, cellPitch, count, tip, editable, inputIdx,
                        editable ? mouse -> { if (mouse == 0) clickInputSlot(inputIdx); } : null);
            }
            grid.row(slots);
        }
        k.root.child(grid);
        k.paint(new CommanderBounds(left + gridWidth, top, cellPitch, height),
                (w,h,over) -> center("→",0,0,w,h,18,k.colors.muted));
        ItemKey outItem = draft.output();
        boolean outOverridden = !outItem.equals(recipe.primaryOutput);
        String outTip = RecipeLabels.name(outItem) + " " + yieldLabel(recipe)
                + (outOverridden ? zhEn("\n已改实际输出（原配方：", "\nOverridden output (default: ")
                + RecipeLabels.name(recipe.primaryOutput) + zhEn("）· 右键还原", ") · Right-click to reset")
                : !choices.editableOutput() ? ""
                : draft.products().size() > 1
                ? zhEn("\n点击选择本配方的其他产物或同矿辞成品", "\nClick to select another product or equivalent item")
                : zhEn("\n点击更换同矿辞成品", "\nClick to select an equivalent item"));
        var result = slot(k, outItem, cellPitch, TerminalCatalog.badge(outItem, recipe.primaryOutputCount),
                outTip, choices.editableOutput(), PICK_OUTPUT, choices.editableOutput() ? this::clickOutputSlot : null);
        k.root.child(result.pos(left + gridWidth + cellPitch, b.cy() - cellPitch / 2));
    }

    private ButtonWidget<?> slot(CommanderWidgets k, ItemKey item, int size,
                                                                 String amount, String hint, boolean editable, int slot,
                                                                 java.util.function.IntConsumer onMouse) {
        var p = k.colors;
        var button = k.action(size, size, (w,h,over) -> {
            if (dragging == null) {
                inventorySlot(p, 1, 1, w - 2, h - 2, over, editable);
                if (over) k.ui.hoverItem(item, null);
                if (over && hint != null) k.tooltip(hint);
            } else {
                boolean accepts = editable && canDrop(dragging.item, slot);
                backpackSlot(p, 1, 1, w - 2, h - 2, over && accepts, accepts, accepts);
            }
        }, onMouse);
        if (editable) dropSlots.put(button, slot);
        if (item != null) {
            int inset = InventoryLayout.iconInset(size);
            var icon = display(item, ItemKeyAdapter.toStack(item), size - 2 * inset).pos(inset, inset);
            if (editable || !amount.isEmpty()) icon.overlay((ctx,x,y,w,h,theme) -> {
                if (editable) {
                    int n = Math.min(11, w / 2);
                    rect(0, 0, n, n, 2, p.accent);
                    RtsIcons.draw(Icon.CHEVRON_DOWN, n / 2d, n / 2d, n, p.onAccent());
                }
                if (!amount.isEmpty()) SlotBadge.draw(amount, 0, 0, w);
            });
            button.child(icon);
        } else if (!amount.isEmpty()) button.overlay((ctx,x,y,w,h,theme) ->
                center(amount, 2, 0, w - 4, h, 11, p.ink));
        return button;
    }

    private int inputFor(IngredientSpec cell) {
        if (cell == null) return -1;
        var inputs = draft.step.inputs;
        int index = inputs.indexOf(cell);
        if (index >= 0) return index;
        for (int i = 0; i < inputs.size(); i++) {
            var input = inputs.get(i);
            if (input != null && input.nonConsumed == cell.nonConsumed
                    && input.alternatives.equals(cell.alternatives)) return i;
        }
        return -1;
    }
}
