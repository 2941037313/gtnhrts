package com.rtsforeman.legacy.ai;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.rtsforeman.legacy.api.ui.CraftingUiApi;
import com.rtsforeman.legacy.production.recipe.ItemKey;
import com.rtsforeman.legacy.production.recipe.ItemKeyAdapter;
import codechicken.nei.ItemList;
import net.minecraft.client.Minecraft;
import net.minecraft.item.ItemStack;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 外部页面的「NEI 物品列表 + 物品图标」工具。
 *
 * <ul>
 *   <li>{@code autobuild_items {query, offset, limit}}：NEI 物品全表（{@code codechicken.nei.ItemList.items}），
 *       分页 + 关键词过滤。每项 { key, registryId, meta, name }。</li>
 *   <li>{@code autobuild_item_icon {itemKey | registryId+meta}}：32×32 PNG data URL（{@link ItemIconService}）。</li>
 * </ul>
 */
final class ItemBrowserTools {
    private ItemBrowserTools() {}

    private static volatile List<ItemKey> keyIndex;
    private static volatile int keyIndexSourceSize = -1;

    private static List<ItemKey> index() {
        List<ItemStack> all = ItemList.items;
        if (all == null) return null;
        List<ItemKey> cached = keyIndex;
        if (cached != null && keyIndexSourceSize == all.size()) return cached;
        List<ItemKey> out = new ArrayList<>(all.size());
        Set<String> seen = new HashSet<>();
        for (ItemStack st : all) {
            if (st == null || st.getItem() == null) continue;
            ItemKey k = null;
            try {
                k = ItemKeyAdapter.fromRecipeOrNeiStack(st);
            } catch (Throwable ignored) {
            }
            if (k != null && seen.add(k.canonicalKey())) out.add(k);
        }
        keyIndex = out;
        keyIndexSourceSize = all.size();
        return out;
    }

    static String items(Minecraft mc, JsonObject a) {
        JsonObject out = new JsonObject();
        out.addProperty("ok", true);
        try {
            if (!ItemList.loadFinished) {
                out.addProperty("ok", false);
                out.addProperty("error", "NEI 物品列表还没加载完");
                return out.toString();
            }
            List<ItemKey> idx = index();
            if (idx == null) {
                out.addProperty("ok", false);
                out.addProperty("error", "NEI 物品列表为空");
                return out.toString();
            }
            String query = str(a, "query", "").trim();
            int offset = Math.max(0, num(a, "offset", 0));
            int limit = Math.max(1, Math.min(300, num(a, "limit", 60)));
            List<ItemKey> matched;
            if (query.isEmpty()) {
                matched = idx;
            } else {
                String ql = query.toLowerCase(Locale.ROOT);
                List<int[]> scored = new ArrayList<>();
                for (int i = 0; i < idx.size(); i++) {
                    ItemKey k = idx.get(i);
                    int sc = 0;
                    if (k.displayName != null && k.displayName.toLowerCase(Locale.ROOT).contains(ql)) sc = 100;
                    else if (k.registryId != null && k.registryId.toLowerCase(Locale.ROOT).contains(ql)) sc = 50;
                    try {
                        int full = AiToolSchema.scoreItemSearchMatch(query, k.displayName, k.registryId, k.meta, true, 0);
                        if (full > sc) sc = full;
                    } catch (Throwable ignored) {
                    }
                    if (sc > 0) scored.add(new int[]{i, sc});
                }
                scored.sort(Comparator.comparingInt((int[] p) -> -p[1]).thenComparingInt(p -> idx.get(p[0]).displayName == null ? 0 : idx.get(p[0]).displayName.length()));
                matched = new ArrayList<>(scored.size());
                for (int[] p : scored) matched.add(idx.get(p[0]));
            }
            out.addProperty("total", idx.size());
            out.addProperty("matched", matched.size());
            out.addProperty("offset", offset);
            out.addProperty("limit", limit);
            JsonArray arr = new JsonArray();
            for (int i = offset; i < matched.size() && i < offset + limit; i++) {
                ItemKey k = matched.get(i);
                JsonObject o = new JsonObject();
                o.addProperty("key", k.canonicalKey());
                o.addProperty("registryId", k.registryId == null ? "" : k.registryId);
                o.addProperty("meta", k.meta);
                o.addProperty("name", k.displayName == null ? "" : k.displayName);
                arr.add(o);
            }
            out.add("items", arr);
        } catch (Throwable t) {
            out.addProperty("ok", false);
            out.addProperty("error", t.getClass().getSimpleName() + ": " + t.getMessage());
        }
        return out.toString();
    }

    static String icon(Minecraft mc, JsonObject a) {
        JsonObject out = new JsonObject();
        try {
            ItemKey key = null;
            String itemKey = str(a, "itemKey", "");
            if (!itemKey.trim().isEmpty()) {
                key = ItemKey.fromCanonicalKey(itemKey.trim());
            } else {
                String reg = str(a, "registryId", "");
                if (!reg.trim().isEmpty()) key = CraftingUiApi.get().resolveExactItem(reg.trim(), num(a, "meta", 0));
            }
            if (key == null) {
                out.addProperty("ok", false);
                out.addProperty("error", "找不到物品（需要 itemKey 或 registryId+meta）");
                return out.toString();
            }
            ItemStack stack = ItemKeyAdapter.toStack(key, 1);
            if (stack == null) {
                out.addProperty("ok", false);
                out.addProperty("error", "无法构造物品栈: " + key.canonicalKey());
                return out.toString();
            }
            String url = ItemIconService.dataUrl(mc, stack);
            if (url == null) {
                out.addProperty("ok", false);
                out.addProperty("error", "图标渲染失败");
                return out.toString();
            }
            out.addProperty("ok", true);
            out.addProperty("key", key.canonicalKey());
            out.addProperty("dataUrl", url);
        } catch (Throwable t) {
            out.addProperty("ok", false);
            out.addProperty("error", t.getClass().getSimpleName() + ": " + t.getMessage());
        }
        return out.toString();
    }

    private static String str(JsonObject o, String k, String def) {
        try {
            if (o != null && o.has(k) && !o.get(k).isJsonNull()) return o.get(k).getAsString();
        } catch (Throwable ignored) {
        }
        return def;
    }

    private static int num(JsonObject o, String k, int def) {
        try {
            if (o != null && o.has(k) && !o.get(k).isJsonNull()) return o.get(k).getAsInt();
        } catch (Throwable ignored) {
        }
        return def;
    }
}
