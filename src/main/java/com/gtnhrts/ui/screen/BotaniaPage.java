package com.gtnhrts.ui.screen;

import com.gtnhrts.api.ui.BotaniaUiApi;
import com.gtnhrts.api.ui.RtsUiApi;
import com.gtnhrts.compat.botania.BotaniaBridge.Kind;
import com.gtnhrts.compat.botania.BotaniaBridge.RecipeInfo;
import com.gtnhrts.compat.botania.BotaniaBridge.StationSnapshot;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.ui.glass.CommanderSkin;
import com.gtnhrts.ui.glass.RtsIcons;
import com.gtnhrts.ui.glass.RtsTrueTypeFont;
import com.gtnhrts.ui.island.MuoniumIslandBridge;
import com.gtnhrts.world.BlockPos3;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.FontRenderer;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;
import java.util.stream.Collectors;

import static com.gtnhrts.client.RtsI18n.zhEn;

/** 工具中的独立植物魔法任务。按设备保留显式选择，设备失效后由玩家决定是否改为自动选择。 */
final class BotaniaPage {
    private static final String LIST = "botania_recipe_list";
    private static final String INPUTS = "botania_ingredients";
    private static final Kind[] KINDS = Kind.values();
    private final Map<Kind, BlockPos3> preferred = new EnumMap<>(Kind.class);
    private final Map<Kind, String> selectedIds = new EnumMap<>(Kind.class);
    private Kind kind = Kind.APOTHECARY;
    private LiquidWidgets.TextInput search, quantity;
    private List<RecipeInfo> recipes = List.of(), matches = List.of();
    private List<StationSnapshot> stations = List.of();
    private long refreshed;
    private String query, detailId;
    private Object world;

    void register(LiquidWidgets ui) {
        search = ui.registerInput("botania_recipe_search", "", "", 64);
        search.onChange = () -> ui.setScrollOffset(LIST, 0);
        quantity = ui.registerInput("botania_count", "1", "1", 8);
        quantity.imeEnabled = false;
    }

    void render(FontRenderer fr, LiquidWidgets ui, int x, int y, int w, int h, int mx, int my, Consumer<String> toast) {
        var api = RtsUiApi.botania();
        var status = api.getStatus();
        Minecraft mc = Minecraft.getMinecraft();
        if (world != mc.theWorld) {
            preferred.clear();
            refreshed = 0;
            world = mc.theWorld;
        }
        var pal = CommanderSkin.palette();
        var title = RtsTrueTypeFont.bold(13.5f);
        var normal = RtsTrueTypeFont.regular(12);
        var small = RtsTrueTypeFont.regular(11);
        if (!status.available) {
            ui.drawCard(x, y, w, h, false);
            normal.draw(zhEn("未安装植物魔法或当前版本不支持", "Botania is missing or unsupported"),
                    x + 14, y + 14, pal.muted);
            return;
        }
        String[] labels = Arrays.stream(KINDS).map(k -> k.label).toArray(String[]::new);
        if (w < 700) labels[Kind.TERRA_PLATE.ordinal()] = zhEn("泰拉凝聚板", "Terra Plate");
        ui.drawTabs("botania_kinds", x, y, w, 28, labels, kind.ordinal(), mx, my, i -> {
            if (kind == KINDS[i]) return;
            kind = KINDS[i];
            search.value = "";
            search.syncCaret();
            ui.setScrollOffset(LIST, 0);
            refreshed = 0;
            query = null;
        });
        long now = System.currentTimeMillis();
        if (refreshed == 0 || now - refreshed >= 1000) {
            refreshed = now;
            var catalog = api.getRecipes(kind);
            if (recipes != catalog) query = null;
            recipes = catalog;
            stations = api.scanNearby(kind);
        }
        String q = search.value.trim().toLowerCase(Locale.ROOT);
        if (!q.equals(query)) {
            query = q;
            matches = q.isEmpty() ? recipes : recipes.stream()
                    .filter(r -> contains(r.output, q) || r.choices.stream()
                            .anyMatch(slot -> slot.stream().anyMatch(k -> contains(k, q)))).toList();
        }
        String id = selectedIds.get(kind);
        RecipeInfo selected = matches.stream().filter(r -> r.id.equals(id)).findFirst()
                .orElse(matches.isEmpty() ? null : matches.get(0));
        if (selected == null) selectedIds.remove(kind);
        else selectedIds.put(kind, selected.id);

        String showing = selected == null ? null : selected.id;
        if (!java.util.Objects.equals(showing, detailId)) {
            detailId = showing;
            ui.setScrollOffset(INPUTS, 0);
        }

        int top = y + 36, height = h - 36, left = (w - 10) * 46 / 100;
        int right = x + left + 10, rw = w - left - 10;
        ui.drawCard(x, top, left, height, false);
        ui.drawCard(right, top, rw, height, false);
        search.placeholder = zhEn("搜索产物或材料", "Output or ingredient");
        ui.drawTextInputWithIcon(search, x + 10, top + 10, left - 20, 28, RtsIcons.Icon.SEARCH);
        int listY = top + 46, listH = height - 55, step = height < 270 ? 36 : 42;
        int rows = Math.max(1, listH / step);
        int first = ui.registerScrollRegion(LIST, x + 6, listY, left - 12, listH, matches.size(), rows);
        int rowW = left - (matches.size() > rows ? 24 : 16);
        for (int i = first; i < Math.min(matches.size(), first + rows); i++) {
            var r = matches.get(i);
            int ry = listY + (i - first) * step;
            boolean hover = mx >= x + 8 && mx < x + 8 + rowW && my >= ry && my < ry + step - 2;
            if (hover) ui.hoverItem(null, r.outputStack());
            ui.drawRow(x + 8, ry, rowW, step - 2, r == selected, hover);
            LiquidWidgets.drawItemStack(mc, fr, r.outputStack(), x + 15, ry + (step - 26) / 2);
            String output = r.output.displayName + (r.outputCount > 1 ? " ×" + r.outputCount : "");
            normal.draw(normal.trim(output, rowW - 48), x + 46, ry + (step - 32) / 2,
                    r == selected ? pal.trmAccentText() : pal.ink);
            String inputs = ingredientsText(r);
            small.draw(small.trim(inputs, rowW - 48), x + 46, ry + (step - 32) / 2 + 16, pal.muted);
            ui.addHit(x + 8, ry, rowW, step - 2, () -> selectedIds.put(r.kind, r.id));
            if (hover) ui.deferTooltip(r.displaySummary(), inputs, mx, my);
        }
        if (matches.isEmpty()) {
            String empty = recipes.isEmpty() ? zhEn("暂无可用配方", "No compatible recipes")
                    : zhEn("没有匹配的配方", "No matching recipes");
            normal.draw(normal.trim(empty, left - 24), x + 12, listY + 8, pal.muted);
        }
        ui.drawThinScrollBar(x + left - 9, listY, listH, first, rows, matches.size());
        int px = right + 12, width = rw - 24, bottom = top + height;
        int buttonY = bottom - 40;
        boolean compact = height < 262;
        int stationY = buttonY - (compact ? 76 : 106);
        int amountY = stationY + 34;
        int infoH = stationY - top - 14;
        if (selected != null) {
            String output = selected.output.displayName + " ×" + selected.outputCount;
            String mana = selected.mana > 0 ? selected.mana + zhEn(" 魔力", " mana") : "";
            int manaW = mana.isEmpty() ? 0 : (int) Math.ceil(small.width(mana)) + 8;
            title.draw(title.trim(output, width - manaW), px, top + 10, pal.ink);
            small.draw(mana, px + width - small.width(mana), top + 12, pal.trmAccentText());
            if (infoH >= 34) {
                small.draw(small.trim(selected.requirements, width), px, top + 31, pal.muted);
            }
            if (infoH >= 64) {
                drawInputs(mc, fr, ui, selected, px, top + 51, width, infoH - 43, mx, my);
            }
            if (mx >= px && mx < px + width && my >= top && my < Math.min(top + 48, stationY)) {
                ui.deferTooltip(selected.displaySummary(), selected.requirements + "\n" + ingredientsText(selected), mx, my);
            }
        } else {
            normal.draw(zhEn("请选择配方", "Select a recipe"), px, top + 12, pal.muted);
        }

        BlockPos3 saved = preferred.get(kind);
        boolean stale = saved != null && stations.stream().noneMatch(s -> s.pos.equals(saved));
        List<String> options = new ArrayList<>();
        options.add(stations.isEmpty() ? zhEn("没有可用设备", "No available stations")
                : zhEn("自动选择可用设备", "Auto-select station") + " · " + stations.size());
        if (stale) options.add(zhEn("已失效或无权限 ", "Unavailable ") + saved);
        int posIndex = stale ? 1 : 0;
        for (var station : stations) {
            if (station.pos.equals(saved)) posIndex = options.size();
            options.add(station.pos + " · " + station.status);
        }
        var displayed = stations;
        Kind pageKind = kind;
        ui.drawDropdown("botania_station_" + kind, px, stationY, width, 28,
                options.get(posIndex), options.toArray(String[]::new), posIndex, mx, my, idx -> {
                    if (idx == 0) preferred.remove(pageKind);
                    else {
                        int station = idx - (stale ? 2 : 1);
                        if (station >= 0 && station < displayed.size()) preferred.put(pageKind, displayed.get(station).pos);
                    }
                });
        int box = Math.min(90, Math.max(56, width / 3));
        int inputX = px + width - box - 32;
        normal.draw(normal.trim(zhEn("目标数量", "Target"), inputX - px - 34), px, amountY + 7, pal.ink);
        ui.drawIconButton(inputX - 32, amountY, 28, 28, RtsIcons.Icon.MINUS, "ghost", mx, my, () -> adjust(-1));
        ui.drawTextInput(fr, quantity, inputX, amountY, box, 28);
        ui.drawIconButton(inputX + box + 4, amountY, 28, 28, RtsIcons.Icon.PLUS, "ghost", mx, my, () -> adjust(1));

        boolean busy = status.active || status.paused;
        String state = !busy && stale ? options.get(1)
                : !busy && stations.isEmpty() ? zhEn("工作范围内没有可用的", "No permitted ") + kind.label
                : busy || status.recipe != null && status.recipe.id.equals(showing) ? status.statusText
                : selected == null ? "" : selected.requirements;
        if (!compact) {
            int sy = amountY + 35;
            for (String line : small.wrap(state, width, 2)) {
                small.draw(line, px, sy, !busy && (stale || stations.isEmpty()) ? pal.trmWarn() : pal.muted);
                sy += 14;
            }
            if (mx >= px && mx < px + width && my >= amountY + 32 && my < buttonY) ui.deferTooltip(state, mx, my);
        }
        boolean ready = selected != null && !stale && !stations.isEmpty() && count() > 0;
        int mainW = busy ? (width - 8) / 2 : width;
        String action = status.active ? zhEn("暂停", "Pause") : status.paused ? zhEn("继续", "Resume") : zhEn("开始", "Start");
        boolean hovered = ui.drawIconTextButton(px, buttonY, mainW, 30, status.active ? RtsIcons.Icon.PAUSE : RtsIcons.Icon.PLAY,
                action, ready || busy ? "primary" : "ghost", mx, my, () -> {
                    if (status.active) toast.accept(api.pause().message);
                    else if (status.paused) toast.accept(api.resume().message);
                    else start(api, selected, saved, stale, toast);
                    refreshed = 0;
                }, null);
        if (hovered && !state.isEmpty()) ui.deferTooltip(state, mx, my);
        if (busy) ui.drawIconTextButton(px + mainW + 8, buttonY, width - mainW - 8, 30, RtsIcons.Icon.STOP,
                zhEn("停止", "Stop"), "danger", mx, my, () -> toast.accept(api.stop().message), null);
    }

    private static void drawInputs(Minecraft mc, FontRenderer fr, LiquidWidgets ui, RecipeInfo recipe,
                                   int x, int y, int w, int h, int mx, int my) {
        var small = RtsTrueTypeFont.regular(11f);
        var normal = RtsTrueTypeFont.regular(12);
        var pal = CommanderSkin.palette();
        Map<ItemKey, Integer> counts = new LinkedHashMap<>();
        for (ItemKey item : recipe.inputs) counts.merge(item, 1, Integer::sum);
        if (recipe.kind == Kind.APOTHECARY) {
            counts.merge(recipe.seed, 1, Integer::sum);
            counts.merge(recipe.waterBucket, 1, Integer::sum);
        } else if (recipe.kind == Kind.RUNIC_ALTAR) {
            counts.merge(recipe.livingrock, 1, Integer::sum);
            counts.merge(recipe.wand, 1, Integer::sum);
        }

        boolean compact = h < 58;
        int cols = compact ? Math.max(1, (w - 8) / 46) : 1;
        int step = compact ? 28 : 32;
        if (!compact) {
            small.draw(zhEn("每轮用料", "Per craft"), x + 3, y + 2, pal.muted);
            y += 20;
            h -= 20;
        }
        int lines = (counts.size() + cols - 1) / cols;
        int rows = Math.max(1, h / step);
        int first = ui.registerScrollRegion(INPUTS, x, y, w, h, lines, rows);
        int cell = (w - (lines > rows ? 9 : 0)) / cols;
        int index = 0;
        for (var part : counts.entrySet()) {
            int offset = index++ - first * cols;
            if (offset < 0) continue;
            if (offset >= cols * rows) break;
            int ix = x + offset % cols * cell, iy = y + offset / cols * step;
            ItemKey key = part.getKey();
            boolean hover = mx >= ix && mx < ix + cell && my >= iy && my < iy + step;
            if (hover) ui.hoverItem(key, null);
            String use = recipe.returnsRune(key) ? zhEn("返还", "Returned")
                    : key.equals(recipe.wand) ? zhEn("保留", "Kept")
                    : key.equals(recipe.waterBucket) ? recipe.waterInput ? zhEn("返空桶", "Bucket back")
                    : zhEn("缺水时用，返空桶", "If dry, bucket back") : "";
            String amount = "×" + part.getValue();
            ui.drawRow(ix, iy, cell, step - 2, false, hover);
            LiquidWidgets.drawItemStack(mc, fr, ItemKeyAdapter.toStack(key, 1), ix + 2, iy + (step - 26) / 2);
            if (compact) {
                if (part.getValue() > 1) small.draw(amount, ix + 26, iy + 7, pal.muted);
            } else {
                int end = ix + cell - 5;
                normal.draw(amount, end - normal.width(amount), iy + 8, pal.ink);
                int roleStart = end - Math.max(34, (int) normal.width(amount) + 12) - (int) small.width(use);
                if (roleStart < ix + 90) roleStart = end - Math.max(34, (int) normal.width(amount) + 12);
                else small.draw(use, roleStart, iy + 9, pal.trmAccentText());
                normal.draw(normal.trim(key.displayName, roleStart - ix - 39), ix + 32, iy + 8, pal.ink);
            }
            if (hover) {
                String choices = recipe.choices.stream().filter(c -> c.size() > 1 && c.get(0).equals(key))
                        .findFirst().map(c -> c.stream().skip(1).limit(5).map(k -> k.displayName)
                                .collect(Collectors.joining(" · "))).orElse("");
                String help = choices.isEmpty() ? recipe.requirements : zhEn("可替换为 ", "Alternatives ") + choices;
                ui.deferTooltip(key.displayName + " " + amount + (use.isEmpty() ? "" : " · " + use), help, mx, my);
            }
        }
        ui.drawThinScrollBar(x + w - 3, y, h, first, rows, lines);
    }

    private static String ingredientsText(RecipeInfo r) {
        Map<ItemKey, Integer> counts = new LinkedHashMap<>();
        for (ItemKey item : r.inputs) counts.merge(item, 1, Integer::sum);
        return counts.entrySet().stream().map(e -> e.getKey().displayName + (e.getValue() > 1 ? " ×" + e.getValue() : ""))
                .collect(Collectors.joining(" · "));
    }

    private static boolean contains(ItemKey item, String q) {
        return item.displayName.toLowerCase(Locale.ROOT).contains(q) || item.registryId.toLowerCase(Locale.ROOT).contains(q);
    }

    private int count() {
        try {
            return Integer.parseInt(quantity.value.trim());
        } catch (NumberFormatException invalid) {
            return 0;
        }
    }

    private void adjust(int delta) {
        quantity.value = "" + Math.max(1, Math.min(99_999_999, count() + delta));
        quantity.syncCaret();
    }

    private void start(BotaniaUiApi api, RecipeInfo selected, BlockPos3 station, boolean stale, Consumer<String> toast) {
        if (count() <= 0) {
            toast.accept(zhEn("请输入正整数数量", "Enter a positive quantity"));
        } else if (selected == null || stale || stations.isEmpty()) {
            toast.accept(zhEn("请选择有效配方和可用设备", "Choose a recipe and an available station"));
        } else {
            var result = api.start(selected, count(), station);
            toast.accept(result.message);
            if (result.ok) MuoniumIslandBridge.publishNotice(zhEn("植物魔法", "Botania"), selected.output.displayName, "ok");
        }
    }
}
