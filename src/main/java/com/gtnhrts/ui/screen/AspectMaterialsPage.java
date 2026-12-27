package com.gtnhrts.ui.screen;

import com.gtnhrts.api.ui.RtsUiApi;
import com.gtnhrts.building.topdown.platform.client.GuiCompat;
import com.gtnhrts.features.thaumcraft.Tc4AspectMaterials.AspectInfo;
import com.gtnhrts.features.thaumcraft.Tc4AspectMaterials.Material;
import com.gtnhrts.features.thaumcraft.Tc4AspectMaterials.Snapshot;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.ui.glass.CommanderSkin;
import com.gtnhrts.ui.glass.LiquidGlassRenderer;
import com.gtnhrts.ui.glass.RtsIcons;
import com.gtnhrts.ui.glass.RtsTrueTypeFont;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.FontRenderer;
import org.lwjgl.opengl.GL11;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.stream.Collectors;

import static com.gtnhrts.client.RtsI18n.zhEn;

/** 按要素选择供体。一次点击只改变这一种要素对这一件物品的授权。 */
final class AspectMaterialsPage {
    private static final String ASPECTS = "tc4_aspect_list", SOURCES = "tc4_material_list";
    private LiquidWidgets.TextInput aspectInput, materialInput;
    private String selectedTag = "";
    private boolean checkedOnly;
    private Snapshot indexed;
    private final Map<String, Integer> checked = new HashMap<>();
    private final Map<String, String> names = new HashMap<>();
    private String filterKey = "";
    private SourceRows sourceRows = new SourceRows(List.of(), Set.of());

    record SourceRows(List<Material> rows, Set<String> showOrigin) {}

    // A selected IC2 dust may have been unified to a GT dust with a different translation.
    // Extend only the search results. Feeding still requires the exact item selected for this aspect.
    static SourceRows filterSources(List<Material> rows, String query, boolean checkedOnly) {
        String search = query.trim().toLowerCase(Locale.ROOT);
        Set<String> seen = new HashSet<>(), origins = new HashSet<>(), related = new HashSet<>();
        for (Material row : rows) {
            String name = row.key().displayName;
            if (!seen.add(name)) origins.add(name);
            if (row.selected() && row.stock() == 0 && !search.isEmpty() && name.equalsIgnoreCase(search)) {
                related.addAll(row.key().oreTags);
                origins.add(name);
            }
        }
        List<Material> matches = new ArrayList<>();
        for (Material row : rows) {
            if (checkedOnly && !row.selected()) continue;
            var item = row.key();
            if (!related.isEmpty() && !Collections.disjoint(item.oreTags, related)) {
                origins.add(item.displayName);
            } else if (!search.isEmpty() && !item.displayName.toLowerCase(Locale.ROOT).contains(search)
                    && !item.registryId.toLowerCase(Locale.ROOT).contains(search)
                    && item.oreTags.stream().noneMatch(t -> t != null && t.toLowerCase(Locale.ROOT).contains(search))) {
                continue;
            }
            matches.add(row);
        }
        return new SourceRows(matches, origins);
    }

    void register(LiquidWidgets ui) {
        aspectInput = ui.registerInput("tc4_aspect_search", "", "", 48);
        materialInput = ui.registerInput("tc4_material_search", "", "", 64);
        aspectInput.onChange = () -> ui.setScrollOffset(ASPECTS, 0);
        materialInput.onChange = () -> ui.setScrollOffset(SOURCES, 0);
    }

    void render(FontRenderer fr, LiquidWidgets ui, int x, int y, int w, int h, int mx, int my,
                Consumer<String> toast, boolean installed) {
        var palette = CommanderSkin.palette();
        var title = RtsTrueTypeFont.bold(13.5f);
        var normal = RtsTrueTypeFont.regular(12f);
        var small = RtsTrueTypeFont.regular(11f);
        Minecraft mc = Minecraft.getMinecraft();
        var snapshot = RtsUiApi.tc4().getAspectMaterials();
        if (!installed || snapshot.aspects().isEmpty()) {
            ui.drawCard(x, y, w, h, false);
            normal.draw(installed ? zhEn("暂无可用要素，请检查当前存档的用料设置", "No aspects available in this world")
                    : zhEn("未安装神秘时代 4", "Thaumcraft 4 is missing"), x + 14, y + 14, palette.muted);
            return;
        }
        if (indexed != snapshot) {
            indexed = snapshot;
            checked.clear();
            names.clear();
            for (AspectInfo info : snapshot.aspects()) {
                names.put(info.tag(), info.name());
                checked.put(info.tag(), (int) snapshot.rows(info.tag()).stream().filter(Material::selected).count());
            }
            filterKey = "";
        }
        int panel = Math.min(242, Math.max(136, w * 30 / 100));
        int sx = x + panel + 10, sw = w - panel - 10;
        ui.drawCard(x, y, panel, h, false);
        ui.drawCard(sx, y, sw, h, false);
        title.draw(zhEn("要素", "Aspects") + " · " + snapshot.aspects().size(), x + 12, y + 10, palette.ink);
        aspectInput.placeholder = zhEn("搜索要素", "Find an aspect");
        ui.drawTextInputWithIcon(aspectInput, x + 10, y + 33, panel - 20, 27, RtsIcons.Icon.SEARCH);
        String q = aspectInput.value.trim().toLowerCase(Locale.ROOT);
        List<AspectInfo> list = q.isEmpty() ? snapshot.aspects() : snapshot.aspects().stream()
                .filter(a -> a.tag().contains(q) || a.name().toLowerCase(Locale.ROOT).contains(q)).toList();
        AspectInfo selected = list.stream().filter(a -> a.tag().equals(selectedTag)).findFirst()
                .orElse(list.isEmpty() ? null : list.get(0));
        if (selected != null && !selected.tag().equals(selectedTag)) select(ui, selected.tag());
        int top = y + 66, space = h - 74;
        int step = h >= 330 ? 39 : 34, visible = Math.max(1, space / step);
        int start = ui.registerScrollRegion(ASPECTS, x + 6, top, panel - 12, space, list.size(), visible);
        int rowW = panel - (list.size() > visible ? 24 : 16);
        for (int i = start; i < Math.min(list.size(), start + visible); i++) {
            AspectInfo a = list.get(i);
            boolean current = a == selected;
            int ry = top + (i - start) * step;
            boolean hover = inside(mx, my, x + 8, ry, rowW, step - 2);
            ui.drawRow(x + 8, ry, rowW, step - 2, current, hover);
            int iconX = x + 15, iconY = ry + (step - 22) / 2;
            CommanderSkin.inventorySlot(palette, iconX - 2, iconY - 2, 24, 24, hover, current, false);
            drawAspect(mc, a, iconX, iconY);
            String count = checked.getOrDefault(a.tag(), 0) + "/" + snapshot.rows(a.tag()).size();
            int countW = (int) Math.ceil(small.width(count));
            normal.draw(normal.trim(a.name(), rowW - countW - 48), x + 42, ry + 3,
                    current ? palette.trmAccentText() : palette.ink);
            small.draw(small.trim(a.tag(), rowW - 42), x + 42, ry + 17, palette.muted);
            small.draw(count, x + rowW - countW, ry + (step - 14) / 2,
                    checked.get(a.tag()) > 0 ? palette.trmAccentText() : palette.muted);
            if (hover) ui.deferTooltip(a.name() + " · " + a.tag(), zhEn("已勾选 / 全部材料  ", "Selected / all  ") + count, mx, my);
            ui.addHit(x + 8, ry, rowW, step - 2, () -> select(ui, a.tag()));
        }
        ui.drawThinScrollBar(x + panel - 9, top, space, start, visible, list.size());
        if (selected == null) {
            normal.draw(zhEn("没有匹配的要素", "No matching aspects"), sx + 12, y + 14, palette.muted);
            return;
        }
        String tag = selected.tag();
        int count = checked.get(tag);
        String header = selected.name() + " · " + zhEn("已选 ", "Selected ") + count;
        title.draw(title.trim(header, sw - 120), sx + 12, y + 10, palette.ink);
        String progress = snapshot.loading() ? snapshot.scanned() + "/" + snapshot.total()
                : zhEn("库存 ", "Stock ") + snapshot.total() + zhEn(" 种", " types");
        small.draw(progress, sx + sw - 12 - small.width(progress), y + 11, palette.muted);
        materialInput.placeholder = zhEn("搜索材料、物品 ID 或矿辞", "Material, ID or ore name");
        int toggleW = Math.min(96, Math.max(72, sw / 4));
        ui.drawTextInputWithIcon(materialInput, sx + 10, y + 33, sw - 26 - toggleW, 27, RtsIcons.Icon.SEARCH);
        ui.drawButton(fr, sx + sw - toggleW - 10, y + 33, toggleW, 27, zhEn("只看已选", "Selected"),
                checkedOnly ? "primary" : "ghost", mx, my, () -> {
                    checkedOnly = !checkedOnly;
                    ui.setScrollOffset(SOURCES, 0);
                });
        String search = materialInput.value.trim().toLowerCase(Locale.ROOT);
        String key = tag + "/" + checkedOnly + "/" + search;
        if (!key.equals(filterKey)) {
            filterKey = key;
            sourceRows = filterSources(snapshot.rows(tag), search, checkedOnly);
        }
        List<Material> filtered = sourceRows.rows();
        int bodyX = sx + 8, bodyW = sw - 24;
        int headY = y + 69;
        int unitX = bodyX + bodyW - (bodyW > 330 ? 158 : 136);
        int stockX = bodyX + bodyW - 64;
        small.draw(zhEn("材料", "Material"), bodyX + 7, headY, palette.muted);
        small.draw(zhEn("每件 ↓", "Each ↓"), unitX, headY, palette.muted);
        String stock = zhEn("库存", "Stock");
        small.draw(stock, stockX - small.width(stock), headY, palette.muted);
        small.draw(zhEn("使用", "Use"), bodyX + bodyW - 38, headY, palette.muted);
        int bodyY = y + 86, bodyH = h - 116;
        int rowH = h >= 350 ? 42 : 38;
        int rows = Math.max(1, bodyH / rowH);
        int first = ui.registerScrollRegion(SOURCES, bodyX, bodyY, sw - 16, bodyH, filtered.size(), rows);
        for (int i = first; i < Math.min(first + rows, filtered.size()); i++) {
            var m = filtered.get(i);
            int ry = bodyY + (i - first) * rowH;
            boolean hover = inside(mx, my, bodyX, ry, bodyW, rowH - 2);
            ui.drawRow(bodyX, ry, bodyW, rowH - 2, m.selected(), hover);
            if (hover) ui.hoverItem(m.key(), null);
            LiquidWidgets.drawItemStack(mc, fr, ItemKeyAdapter.toStack(m.key(), 1), bodyX + 7, ry + (rowH - 26) / 2);
            int textX = bodyX + 38, nameW = unitX - textX - 7;
            String others = m.aspects().entrySet().stream().filter(e -> !tag.equals(e.getKey()))
                    .sorted(Map.Entry.comparingByKey())
                    .map(e -> names.getOrDefault(e.getKey(), e.getKey()) + " " + e.getValue())
                    .collect(Collectors.joining(" · "));
            String note = !m.eligible() ? zhEn("受保护或已失效", "Protected or missing")
                    : m.stock() == 0 ? zhEn("暂无库存", "Out of stock") : others;
            if (sourceRows.showOrigin().contains(m.key().displayName)) {
                String id = m.key().registryId;
                int split = id.indexOf(':');
                String mod = split > 0 ? id.substring(0, split) : id;
                note = note.isEmpty() ? mod : mod + " · " + note;
            }
            normal.draw(normal.trim(m.key().displayName, nameW), textX, ry + (note.isEmpty() ? (rowH - 16) / 2 : 4),
                    m.eligible() ? palette.ink : palette.muted);
            if (!note.isEmpty()) small.draw(small.trim(note, nameW), textX, ry + 20, palette.muted);
            int mid = ry + (rowH - 16) / 2;
            title.draw("" + m.amount(), unitX + 2, mid, palette.trmAccentText());
            String total = "" + m.stock();
            small.draw(small.trim(total, stockX - unitX - 32), stockX - Math.min(small.width(total), stockX - unitX - 32),
                    mid + 1, palette.muted);
            if (m.eligible() || m.selected()) {
                ui.drawSwitch("aspect_" + tag + "/" + m.key().canonicalKey(), bodyX + bodyW - 43,
                        ry + (rowH - 22) / 2, m.selected(), null);
                ui.addHit(bodyX, ry, bodyW, rowH - 2, () -> {
                    if (!RtsUiApi.tc4().setAspectMaterial(tag, m.key(), !m.selected())) {
                        toast.accept(zhEn("用料设置未保存，请检查该材料和存档权限", "Could not save this aspect source"));
                    }
                });
            } else {
                small.draw(zhEn("保护", "Locked"), bodyX + bodyW - 42, mid, palette.muted);
            }
            if (hover) ui.deferTooltip(m.key().displayName + " · " + total,
                    selected.name() + " " + m.amount() + (others.isEmpty() ? "" : " · " + others)
                            + "\n" + m.key().registryId + "@" + m.key().meta, mx, my);
        }
        if (filtered.isEmpty()) {
            String empty = snapshot.loading() ? zhEn("正在核对背包和仓储…", "Reading inventory and storage…")
                    : checkedOnly ? zhEn("没有匹配的已选材料", "No matching selections")
                    : zhEn("没有匹配的材料", "No matching materials");
            normal.draw(normal.trim(empty, bodyW - 16), bodyX + 7, bodyY + 10, palette.muted);
        }
        ui.drawThinScrollBar(sx + sw - 9, bodyY, bodyH, first, rows, filtered.size());
        String hint = count == 0 ? zhEn("未勾选材料，不会为该要素自动投料。", "No materials selected for this aspect.")
                : zhEn("炼金与蒸馏只投已选材料，副产要素一并利用。", "Only selected materials are fed. Other aspects count too.");
        small.draw(small.trim(hint, sw - 24), sx + 12, y + h - 21, count == 0 ? palette.trmWarn() : palette.muted);
    }

    private void select(LiquidWidgets ui, String tag) {
        selectedTag = tag;
        ui.setScrollOffset(SOURCES, 0);
    }

    private static boolean inside(int mx, int my, int x, int y, int w, int h) {
        return mx >= x && mx < x + w && my >= y && my < y + h;
    }

    private static void drawAspect(Minecraft mc, AspectInfo info, int x, int y) {
        int color = info.color();
        if (info.icon() == null) {
            LiquidGlassRenderer.drawCircle(x + 10, y + 10, 5, color | 0xff000000);
            return;
        }
        GL11.glPushAttrib(GL11.GL_CURRENT_BIT | GL11.GL_COLOR_BUFFER_BIT | GL11.GL_ENABLE_BIT | GL11.GL_TEXTURE_BIT);
        try {
            GL11.glEnable(GL11.GL_TEXTURE_2D);
            GL11.glEnable(GL11.GL_BLEND);
            GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
            mc.getTextureManager().bindTexture(info.icon());
            GL11.glColor4f(((color >> 16) & 255) / 255f, ((color >> 8) & 255) / 255f,
                    (color & 255) / 255f, LiquidGlassRenderer.currentAlpha());
            GuiCompat.drawModalRectWithCustomSizedTexture(x, y, 0, 0, 20, 20, 20, 20);
        } finally {
            GL11.glPopAttrib();
        }
    }
}
