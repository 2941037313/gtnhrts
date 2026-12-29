package com.rtsforeman.legacy.external;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.rtsforeman.legacy.api.ui.CraftingUiApi;
import com.rtsforeman.legacy.api.ui.UiActionResult;
import com.rtsforeman.legacy.building.construction.BuildOrderStore;
import com.rtsforeman.legacy.client.RtsI18n;
import com.rtsforeman.legacy.client.lifecycle.ClientWarmupManager;
import com.rtsforeman.legacy.compat.nei.NeiFavoriteRecipes;
import com.rtsforeman.legacy.production.execution.TaskManager;
import com.rtsforeman.legacy.production.recipe.FeasibilitySimulator;
import com.rtsforeman.legacy.production.recipe.IngredientSpec;
import com.rtsforeman.legacy.production.recipe.InGameRecipeSource;
import com.rtsforeman.legacy.production.recipe.ItemKey;
import com.rtsforeman.legacy.production.recipe.ItemKeyAdapter;
import com.rtsforeman.legacy.production.recipe.PinnedRecipeSpec;
import com.rtsforeman.legacy.production.recipe.ProductionPlan;
import com.rtsforeman.legacy.production.recipe.ProductionPlanner;
import com.rtsforeman.legacy.production.recipe.ProductionQueue;
import com.rtsforeman.legacy.production.recipe.RecipeStep;
import com.rtsforeman.legacy.production.recipe.RecipeTreeNode;
import com.rtsforeman.legacy.ui.planner.TreeProcess;
import com.rtsforeman.legacy.world.WorldStation;
import net.minecraft.client.Minecraft;
import net.minecraft.item.ItemStack;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * {@link CraftTreePort} 的 RTS 适配器：唯一接触 ProductionQueue / ProductionPlanner / RecipeStep /
 * WorldStation / Minecraft 等 RTS 类型的地方。
 *
 * <p>页面契约全部是 {@link JsonObject}；这里把树节点、计划、配方候选、pin/样板/手动树等既有
 * 游戏内状态/计算翻译成 JSON 并调用既有公有方法修改状态。**不复制规划内核**（`ProductionPlanner` /
 * `RecipeSearch` 原样当「合成器」用），也不引用游戏内 UI 类（RecipeTreeCanvas/TreePatternDialog/
 * LiquidCommanderScreen）。版本/新鲜度语义尽量与游戏内配方树一致（见各方法注释）。</p>
 *
 * <p>所有方法都应在客户端线程执行（AutoBuildTools 的调用链已保证）。</p>
 */
public final class RtsCraftTreeAdapter implements CraftTreePort {
    public static final RtsCraftTreeAdapter INSTANCE = new RtsCraftTreeAdapter();

    private static final int DEFAULT_MAX_NODES = 600;
    private static final int MAX_NODES_CAP = 4000;
    private static final int MIN_NODES = 50;

    private RtsCraftTreeAdapter() {}

    // =====================================================================
    //  status / select / replan
    // =====================================================================

    @Override
    public JsonObject status(JsonObject a) {
        Minecraft mc = Minecraft.getMinecraft();
        if (!inWorld(mc)) return fail("NOT_IN_WORLD", "玩家当前未进入世界");
        CraftingUiApi api = CraftingUiApi.get();
        ProductionQueue q = ProductionQueue.get();
        boolean rescan = bool(a, "rescan", false);
        boolean request = bool(a, "request", false) || rescan;
        if (request) api.requestQueuePreview(rescan);

        int maxNodes = bool(a,"exportSvg",false) ? 16000
                : clamp(num(a, "maxNodes", DEFAULT_MAX_NODES), MIN_NODES, MAX_NODES_CAP);
        String wantedId = str(a, "entryId", null);
        ProductionQueue.QueueEntry requested = wantedId != null ? q.findByEntryId(wantedId) : q.getSelectedEntry();
        if (wantedId != null && requested == null) return fail("ENTRY_NOT_FOUND", "队列里没有这个 entryId");
        ProductionQueue.QueueEntry diag = q.getLastDiagnosticEntry();
        boolean useDiag = diag != null && diag.getLastPlan() != null && diag.getLastPlan().rootTree != null
                && (requested == null || requested.entryId.equals(diag.entryId)) && !diag.isManualTree();
        ProductionQueue.QueueEntry entry = useDiag ? diag : requested;

        String source = "none";
        ProductionPlan plan = null;
        if (entry != null) {
            ProductionPlan preview = api.previewTree(entry);
            if (preview != null && preview.rootTree != null) {
                plan = preview;
                source = "snapshot";
            } else if (entry.getLastPlan() != null) {
                plan = entry.getLastPlan();
                source = "lastPlan";
            }
        }
        boolean pending = api.isPreviewPending();
        String revision = revision(api, q, entry, plan, pending);

        JsonObject preview = new JsonObject();
        preview.addProperty("pending", pending);
        preview.addProperty("fresh", "snapshot".equals(source));
        preview.addProperty("showingPrevious", api.showingPreviousSnapshot());
        preview.addProperty("source", source);

        String known = str(a, "knownRevision", null);
        if (known != null && known.equals(revision)) {
            JsonObject same = ok();
            same.addProperty("unchanged", true);
            same.addProperty("revision", revision);
            same.add("preview", preview);
            same.addProperty("generation", ClientWarmupManager.currentSessionGeneration());
            return same;
        }

        JsonObject out = ok();
        out.addProperty("inWorld", true);
        out.addProperty("dim", mc.theWorld.provider != null ? mc.theWorld.provider.dimensionId : 0);
        try {
            out.addProperty("worldKey", BuildOrderStore.currentWorldKey(mc));
        } catch (Throwable ignored) {
        }
        out.addProperty("recipeIndexReady", InGameRecipeSource.get().isIndexed());
        out.addProperty("generation", ClientWarmupManager.currentSessionGeneration());
        out.addProperty("revision", revision);
        out.addProperty("unchanged", false);
        out.add("preview", preview);

        JsonArray entries = new JsonArray();
        List<ProductionQueue.QueueEntry> list = q.getEntries();
        int selIdx = q.getSelectedIndex();
        for (int i = 0; i < list.size(); i++) {
            ProductionQueue.QueueEntry e = list.get(i);
            if (e == null) continue;
            entries.add(entryJson(e, i, i == selIdx));
        }
        out.add("entries", entries);
        out.addProperty("selectedEntryId", requested != null ? requested.entryId : null);
        out.addProperty("diagnosticEntryActive", useDiag);
        if (entry == null) {
            out.add("entry", JsonNull.INSTANCE);
            out.add("plan", JsonNull.INSTANCE);
            return out;
        }
        JsonObject ej = entryJson(entry, useDiag ? q.indexOfEntryId(entry.entryId) : indexOfIdentity(list, entry),
                useDiag || (requested != null && requested == entry && indexOfIdentity(list, entry) == selIdx));
        out.add("entry", ej);
        if (plan == null) {
            out.add("plan", JsonNull.INSTANCE);
        } else {
            JsonObject pj = planJson(plan, source, "snapshot".equals(source), maxNodes);
            pj.addProperty("pending", pending);
            out.add("plan", pj);
        }
        return out;
    }

    @Override
    public JsonObject select(JsonObject a) {
        Minecraft mc = Minecraft.getMinecraft();
        if (!inWorld(mc)) return fail("NOT_IN_WORLD", "玩家当前未进入世界");
        ProductionQueue q = ProductionQueue.get();
        String entryId = str(a, "entryId", null);
        int idx = entryId != null ? q.indexOfEntryId(entryId) : num(a, "index", -1);
        if (idx < 0 || idx >= q.size()) return fail("ENTRY_NOT_FOUND", "队列里没有这个条目");
        q.setSelectedIndex(idx);
        CraftingUiApi.get().requestQueuePreview(true);
        ProductionQueue.QueueEntry e = q.getEntries().get(idx);
        JsonObject out = ok();
        out.addProperty("entryId", e.entryId);
        out.addProperty("index", idx);
        out.addProperty("pending", true);
        return out;
    }

    @Override
    public JsonObject replan(JsonObject a) {
        Minecraft mc = Minecraft.getMinecraft();
        if (!inWorld(mc)) return fail("NOT_IN_WORLD", "玩家当前未进入世界");
        ProductionQueue q = ProductionQueue.get();
        String entryId = str(a, "entryId", null);
        if (entryId != null) {
            int idx = q.indexOfEntryId(entryId);
            if (idx < 0) return fail("ENTRY_NOT_FOUND", "队列里没有这个条目");
            q.setSelectedIndex(idx);
        }
        boolean rescan = bool(a, "rescan", true);
        CraftingUiApi.get().requestQueuePreview(rescan);
        JsonObject out = ok();
        out.addProperty("pending", true);
        out.addProperty("rescan", rescan);
        return out;
    }

    // =====================================================================
    //  recipe choices
    // =====================================================================

    @Override
    public JsonObject recipeChoices(JsonObject a) {
        Minecraft mc = Minecraft.getMinecraft();
        if (!inWorld(mc)) return fail("NOT_IN_WORLD", "玩家当前未进入世界");
        ProductionQueue q = ProductionQueue.get();
        CraftingUiApi api = CraftingUiApi.get();
        ProductionQueue.QueueEntry entry = resolveEntry(q, a);
        if (entry == null) return fail("ENTRY_NOT_FOUND", "需要 entryId（或先选中一个队列条目）");
        ProductionPlan displayed = displayedPlan(api, entry);
        if (displayed == null || displayed.rootTree == null) {
            return fail("NO_TREE", "当前条目还没有配方树（先调用 autobuild_tree_replan / status?request=true）");
        }
        RecipeTreeNode node = nodeAt(displayed, str(a, "path", null), str(a, "item", null));
        if (node == null) return fail("NODE_NOT_FOUND", "配方树里没有这个节点");
        ItemKey item = displayed.rootTree == node ? entry.target : node.item;
        if (item == null) return fail("NODE_NOT_FOUND", "节点没有物品");
        String mode = str(a, "mode", "feasible").toLowerCase(Locale.ROOT);
        Map<String, String> effective = q.getEffectivePinnedRecipes(entry);
        String selected = ProductionQueue.lookupPinnedValue(effective, item);
        InGameRecipeSource source = InGameRecipeSource.get();

        JsonObject out = ok();
        out.add("item", itemRef(item));
        out.addProperty("mode", mode);
        out.addProperty("currentPin", selected);
        out.addProperty("contextToken", contextToken(entry, displayed));
        out.addProperty("indexed", source.isIndexed());

        if ("feasible".equals(mode)) {
            CraftingUiApi.RecipeChoices rc = api.previewRecipeChoices(entry, displayed, node, false);
            JsonArray choices = new JsonArray();
            Set<String> seen = new HashSet<>();
            if (rc != null) {
                for (ProductionPlan.PlannedStage st : rc.ready) {
                    if (st == null || st.recipe == null) continue;
                    String pin = PinnedRecipeSpec.encodeIndexedChoice(st.recipe);
                    if (!seen.add(pin)) continue;
                    choices.add(stageChoiceJson(st, pin, PinnedRecipeSpec.matchesExactRecipe(st.recipe, selected)));
                }
                out.addProperty("finished", rc.finished);
                out.addProperty("failed", rc.failed);
                out.addProperty("cancelled", rc.cancelled);
            } else {
                out.addProperty("finished", true);
                out.addProperty("failed", true);
            }
            out.add("choices", choices);
            out.add("processes", new JsonArray());
            return out;
        }

        // mode = all：诊断配方列表（按工序分组；可选按 TreeProcess 过滤）
        JsonArray processes = new JsonArray();
        JsonArray choices = new JsonArray();
        out.add("processes", processes);
        out.add("choices", choices);
        if (!source.isIndexed()) {
            source.triggerAsyncWarmup();
            out.addProperty("indexed", false);
            out.addProperty("finished", false);
            out.addProperty("failed", false);
            return out;
        }
        String processKind = str(a, "processKind", null);
        String processMap = str(a, "processMap", null);
        List<RecipeStep> all = ProductionPlanner.diagnosticRecipeChoices(item, source);
        Set<String> seen = new HashSet<>();
        TreeProcess current = node.recipe != null ? TreeProcess.of(node.recipe) : null;
        for (Map.Entry<TreeProcess, Integer> pe : TreeProcess.counts(all).entrySet()) {
            TreeProcess tp = pe.getKey();
            if (tp == null) continue;
            JsonObject po = new JsonObject();
            po.addProperty("key", tp.kind() + "|" + tp.map());
            po.addProperty("kind", tp.kind() == null ? "" : tp.kind().name());
            po.addProperty("map", tp.map() == null ? "" : tp.map());
            po.addProperty("name", tp.name());
            po.addProperty("count", pe.getValue());
            po.addProperty("current", tp.equals(current));
            processes.add(po);
        }
        for (RecipeStep step : all) {
            if (step == null) continue;
            if (processKind != null && (step.kind == null || !step.kind.name().equals(processKind))) continue;
            if (processMap != null && !processMap.equals(step.machineId)) continue;
            String pin = PinnedRecipeSpec.encodeMenuChoice(step, null);
            if (!seen.add(pin)) continue;
            choices.add(stepChoiceJson(step, pin, PinnedRecipeSpec.matchesExactRecipe(step, selected)));
        }
        out.addProperty("finished", true);
        out.addProperty("failed", false);
        return out;
    }

    @Override
    public JsonObject pickRecipe(JsonObject a) {
        Minecraft mc = Minecraft.getMinecraft();
        if (!inWorld(mc)) return fail("NOT_IN_WORLD", "玩家当前未进入世界");
        ProductionQueue q = ProductionQueue.get();
        CraftingUiApi api = CraftingUiApi.get();
        ProductionQueue.QueueEntry entry = resolveEntry(q, a);
        if (entry == null) return fail("ENTRY_NOT_FOUND", "需要 entryId");
        ItemKey item = itemFromArg(a, "item");
        if (item == null) return fail("BAD_ITEM", "需要 item（节点 ItemRef.key）");
        if (TaskManager.get().isExecutingEntry(entry)) return fail("RUNNING", "此订单已开始执行，不能更改配方");
        String token = str(a, "contextToken", null);
        if (token != null) {
            String now = contextToken(entry, displayedPlan(api, entry));
            if (!token.equals(now)) return fail("STALE", "订单/配方树已变化，请重新读取合成树");
        }
        String save = str(a, "save", "order").toLowerCase(Locale.ROOT);
        String pin = optionalString(a, "pin");
        boolean root = entry.target != null && entry.target.equals(item);
        if ("pattern".equals(save) || "favorite".equals(save)) {
            if (pin == null || pin.isEmpty()) return fail("PIN_REQUIRED", save + " 保存需要 pin");
            if ("pattern".equals(save)) {
                if (!q.savePattern(item, pin)) return fail("SAVE_FAILED", "样板未保存（请检查配方和世界存储）");
                entry.setRoutePin(item, null);
                if (root) entry.setPinnedRecipeOverride(null);
            } else {
                String oldPattern = q.patternFor(item);
                if (oldPattern != null) q.removePattern(item.canonicalKey(), oldPattern);
                q.pinRecipe(item, pin);
                try {
                    NeiFavoriteRecipes.syncFavoriteToNei(item, pin);
                } catch (Throwable ignored) {
                }
                entry.setRoutePin(item, null);
                if (root) entry.setPinnedRecipeOverride(null);
            }
        } else {
            save = "order";
            entry.setRoutePin(item, pin);
            if (pin == null && root) entry.setPinnedRecipeOverride(null);
        }
        q.invalidateAfter(entry);
        api.requestQueuePreview();
        JsonObject out = ok();
        out.addProperty("entryId", entry.entryId);
        out.addProperty("save", save);
        out.addProperty("itemKey", item.canonicalKey());
        out.addProperty("pin", pin);
        out.addProperty("root", root);
        return out;
    }

    @Override
    public JsonObject setManualTree(JsonObject a) {
        Minecraft mc = Minecraft.getMinecraft();
        if (!inWorld(mc)) return fail("NOT_IN_WORLD", "玩家当前未进入世界");
        ProductionQueue q = ProductionQueue.get();
        CraftingUiApi api = CraftingUiApi.get();
        ProductionQueue.QueueEntry entry = resolveEntry(q, a);
        if (entry == null) return fail("ENTRY_NOT_FOUND", "需要 entryId");
        if (TaskManager.get().isExecutingEntry(entry)) return fail("RUNNING", "此订单已开始执行，不能切换手选");
        String token = str(a, "contextToken", null);
        if (token != null) {
            String now = contextToken(entry, displayedPlan(api, entry));
            if (!token.equals(now)) return fail("STALE", "订单/配方树已变化，请重新读取合成树");
        }
        boolean manual = bool(a, "manual", !entry.isManualTree());
        entry.setManualTree(manual);
        q.invalidateAfter(entry);
        api.requestQueuePreview();
        JsonObject out = ok();
        out.addProperty("entryId", entry.entryId);
        out.addProperty("manualTree", entry.isManualTree());
        return out;
    }

    @Override
    public JsonObject startEntry(JsonObject a) {
        Minecraft mc = Minecraft.getMinecraft();
        if (!inWorld(mc)) return fail("NOT_IN_WORLD", "玩家当前未进入世界");
        ProductionQueue q = ProductionQueue.get();
        String entryId = str(a, "entryId", null);
        int idx = entryId != null ? q.indexOfEntryId(entryId) : q.getSelectedIndex();
        if (idx < 0 || idx >= q.size()) return fail("ENTRY_NOT_FOUND", "需要 entryId（或先选中一个队列条目）");
        UiActionResult res = CraftingUiApi.get().startQueueEntry(idx);
        if (res == null) return fail("START_FAILED", "合成启动失败");
        if (!res.ok) return fail(res.code == null ? "START_FAILED" : res.code, res.message);
        JsonObject out = ok();
        out.addProperty("entryId", q.getEntries().get(idx).entryId);
        out.addProperty("message", res.message);
        return out;
    }

    // =====================================================================
    //  disable / restore
    // =====================================================================

    @Override
    public JsonObject disableRecipe(JsonObject a) {
        Minecraft mc = Minecraft.getMinecraft();
        if (!inWorld(mc)) return fail("NOT_IN_WORLD", "玩家当前未进入世界");
        ProductionQueue q = ProductionQueue.get();
        CraftingUiApi api = CraftingUiApi.get();
        ProductionQueue.QueueEntry entry = resolveEntry(q, a);
        RecipeStep step = null;
        String path = str(a, "path", null);
        String itemArg = str(a, "item", null);
        if (entry != null && (path != null || itemArg != null)) {
            ProductionPlan displayed = displayedPlan(api, entry);
            RecipeTreeNode node = nodeAt(displayed, path, itemArg);
            if (node != null) step = node.recipe;
        }
        String pin = str(a, "pin", null);
        if (step == null && pin != null) {
            ItemKey item = null;
            if (itemArg != null) item = itemFromArg(a, "item");
            if (item == null && entry != null) {
                ProductionPlan displayed = displayedPlan(api, entry);
                RecipeTreeNode node = nodeAt(displayed, path, null);
                if (node != null) item = displayed.rootTree == node ? entry.target : node.item;
            }
            if (item != null) {
                for (RecipeStep s : ProductionPlanner.diagnosticRecipeChoices(item, InGameRecipeSource.get())) {
                    if (PinnedRecipeSpec.matchesExactRecipe(s, pin)) {
                        step = s;
                        break;
                    }
                }
            }
        }
        if (step == null) return fail("NO_RECIPE", "没有可禁用的当前配方（需要 entryId+path/item 或 item+pin）");
        if (q.disabledRecipes().contains(step)) return fail("ALREADY_DISABLED", "这条配方已经禁用");
        if (q.usesPattern(step)) return fail("PATTERN_IN_USE", "这条配方是样板在用的，不能禁用");
        Set<String> before = new HashSet<>(q.disabledRecipes().entries().keySet());
        q.disableRecipe(step);
        String signature = null;
        for (String key : q.disabledRecipes().entries().keySet()) {
            if (!before.contains(key)) {
                signature = key;
                break;
            }
        }
        if (signature == null) return fail("NOT_DISABLEABLE", "未能禁用这条配方");
        api.requestQueuePreview();
        JsonObject out = ok();
        out.addProperty("signature", signature);
        return out;
    }

    @Override
    public JsonObject restoreRecipe(JsonObject a) {
        Minecraft mc = Minecraft.getMinecraft();
        if (!inWorld(mc)) return fail("NOT_IN_WORLD", "玩家当前未进入世界");
        String signature = str(a, "signature", null);
        if (signature == null || signature.isEmpty()) return fail("SIGNATURE_REQUIRED", "需要 signature");
        ProductionQueue q = ProductionQueue.get();
        if (!q.disabledRecipes().entries().containsKey(signature)) return fail("NOT_FOUND", "没有这条已禁用配方");
        q.restoreRecipe(signature);
        CraftingUiApi.get().requestQueuePreview();
        JsonObject out = ok();
        out.addProperty("signature", signature);
        return out;
    }

    // =====================================================================
    //  patterns / favorites
    // =====================================================================

    private static final class PatternRow {
        ItemKey item;
        String pin;
        String machineLabel;
        boolean root;
        boolean autoPlanned;
        String originBadge;
        String initialTarget;
    }

    @Override
    public JsonObject patternDraft(JsonObject a) {
        Minecraft mc = Minecraft.getMinecraft();
        if (!inWorld(mc)) return fail("NOT_IN_WORLD", "玩家当前未进入世界");
        ProductionQueue q = ProductionQueue.get();
        CraftingUiApi api = CraftingUiApi.get();
        ProductionQueue.QueueEntry entry = resolveEntry(q, a);
        if (entry == null) return fail("ENTRY_NOT_FOUND", "需要 entryId");
        ProductionPlan displayed = displayedPlan(api, entry);
        if (displayed == null || displayed.rootTree == null) return fail("NO_TREE", "当前条目还没有配方树");
        Map<String, String> effective = q.getEffectivePinnedRecipes(entry);
        Map<String, PatternRow> collected = new LinkedHashMap<>();
        collectPatternRows(displayed.rootTree, true, entry, q, effective, collected);
        JsonArray rows = new JsonArray();
        int autoCount = 0;
        for (PatternRow r : collected.values()) {
            JsonObject ro = new JsonObject();
            ro.add("item", itemRef(r.item));
            ro.addProperty("itemKey", r.item.canonicalKey());
            ro.addProperty("pin", r.pin);
            ro.addProperty("machineLabel", r.machineLabel);
            ro.addProperty("root", r.root);
            ro.addProperty("autoPlanned", r.autoPlanned);
            ro.addProperty("originBadge", r.originBadge);
            ro.addProperty("initialTarget", r.initialTarget);
            rows.add(ro);
            if (r.autoPlanned) autoCount++;
        }
        JsonObject out = ok();
        out.addProperty("entryId", entry.entryId);
        out.add("rows", rows);
        out.addProperty("autoCount", autoCount);
        out.addProperty("contextToken", contextToken(entry, displayed));
        return out;
    }

    private static void collectPatternRows(RecipeTreeNode node, boolean isRoot, ProductionQueue.QueueEntry entry,
                                           ProductionQueue q, Map<String, String> effective,
                                           Map<String, PatternRow> out) {
        if (node == null || node.item == null) return;
        ItemKey item = isRoot && entry.target != null ? entry.target : node.item;
        String key = item.canonicalKey();
        if (node.recipe != null && !out.containsKey(key)) {
            String selected = ProductionQueue.lookupPinnedValue(effective, item);
            String pin = PinnedRecipeSpec.matchesExactRecipe(node.recipe, selected)
                    ? selected : PinnedRecipeSpec.encodeIndexedChoice(node.recipe);
            String identity = pin == null ? "" : PinnedRecipeSpec.recipeIdentityOf(pin);
            if (!identity.isEmpty() && !q.disabledRecipes().entries().containsKey(identity)) {
                boolean hasRoutePin = entry.hasRoutePin(item) || (isRoot && entry.getPinnedRecipeOverride() != null);
                boolean hasPattern = q.patternFor(item) != null;
                boolean hasFavorite = q.favoriteFor(item) != null;
                boolean autoPlanned = !isRoot && !hasRoutePin && !hasPattern && !hasFavorite;
                PatternRow r = new PatternRow();
                r.item = item;
                r.pin = pin;
                r.machineLabel = RtsI18n.machineName(node.recipe.machineId);
                r.root = isRoot;
                r.autoPlanned = autoPlanned;
                if (isRoot) {
                    r.initialTarget = "pattern";
                    r.originBadge = hasPattern ? "成品 · 原样板" : "成品";
                } else if (hasPattern) {
                    r.initialTarget = "pattern";
                    r.originBadge = "原样板";
                } else if (hasRoutePin) {
                    r.initialTarget = "favorite";
                    r.originBadge = "本单手选";
                } else if (hasFavorite) {
                    r.initialTarget = "favorite";
                    r.originBadge = "已收藏";
                } else {
                    r.initialTarget = "skip";
                    r.originBadge = "自动规划";
                }
                out.put(key, r);
            }
        }
        for (RecipeTreeNode child : node.children) {
            collectPatternRows(child, false, entry, q, effective, out);
        }
    }

    @Override
    public JsonObject savePatterns(JsonObject a) {
        Minecraft mc = Minecraft.getMinecraft();
        if (!inWorld(mc)) return fail("NOT_IN_WORLD", "玩家当前未进入世界");
        ProductionQueue q = ProductionQueue.get();
        CraftingUiApi api = CraftingUiApi.get();
        ProductionQueue.QueueEntry entry = resolveEntry(q, a);
        if (entry == null) return fail("ENTRY_NOT_FOUND", "需要 entryId");
        String token = str(a, "contextToken", null);
        if (token != null) {
            String now = contextToken(entry, displayedPlan(api, entry));
            if (!token.equals(now)) return fail("STALE", "订单/配方树已变化，请重新读取合成树");
        }
        JsonElement rowsEl = a.get("rows");
        if (rowsEl != null && rowsEl.isJsonPrimitive()) {
            try {
                rowsEl = new com.google.gson.JsonParser().parse(rowsEl.getAsString());
            } catch (Throwable ignored) {
            }
        }
        if (rowsEl == null || !rowsEl.isJsonArray()) return fail("NO_ROWS", "需要 rows 数组");
        Map<ItemKey, String> patterns = new LinkedHashMap<>();
        Map<ItemKey, String> favorites = new LinkedHashMap<>();
        for (JsonElement el : rowsEl.getAsJsonArray()) {
            if (el == null || !el.isJsonObject()) continue;
            JsonObject row = el.getAsJsonObject();
            String itemKey = str(row, "itemKey", str(row, "item", null));
            String pin = str(row, "pin", null);
            String target = str(row, "target", "skip").toLowerCase(Locale.ROOT);
            if (itemKey == null || pin == null || pin.isEmpty()) continue;
            ItemKey item = ItemKey.fromCanonicalKey(itemKey);
            if (item == null) continue;
            if ("pattern".equals(target)) patterns.put(item, pin);
            else if ("favorite".equals(target)) favorites.put(item, pin);
        }
        if (patterns.isEmpty() && favorites.isEmpty()) return fail("NOTHING_SELECTED", "未选择需要保存的条目");
        boolean ok = true;
        if (!patterns.isEmpty()) ok = q.savePatterns(patterns);
        if (!favorites.isEmpty()) {
            for (Map.Entry<ItemKey, String> e : favorites.entrySet()) {
                String oldPattern = q.patternFor(e.getKey());
                if (oldPattern != null) q.removePattern(e.getKey().canonicalKey(), oldPattern);
            }
            q.saveFavorites(favorites);
            for (Map.Entry<ItemKey, String> e : favorites.entrySet()) {
                try {
                    NeiFavoriteRecipes.syncFavoriteToNei(e.getKey(), e.getValue());
                } catch (Throwable ignored) {
                }
            }
        }
        for (ItemKey item : patterns.keySet()) {
            entry.setRoutePin(item, null);
            if (item.equals(entry.target)) entry.setPinnedRecipeOverride(null);
        }
        for (ItemKey item : favorites.keySet()) {
            entry.setRoutePin(item, null);
            if (item.equals(entry.target)) entry.setPinnedRecipeOverride(null);
        }
        q.invalidateAfter(entry);
        api.requestQueuePreview();
        JsonObject out = ok();
        out.addProperty("entryId", entry.entryId);
        out.addProperty("patterns", patterns.size());
        out.addProperty("favorites", favorites.size());
        out.addProperty("saved", ok);
        return out;
    }

    @Override
    public JsonObject listPatterns(JsonObject a) {
        ProductionQueue q = ProductionQueue.get();
        JsonObject out = ok();
        JsonArray patterns = new JsonArray();
        for (Map.Entry<String, String> e : q.patterns().entrySet()) patterns.add(pinListRow(e.getKey(), e.getValue()));
        JsonArray favorites = new JsonArray();
        for (Map.Entry<String, String> e : q.manualPins().entrySet()) favorites.add(pinListRow(e.getKey(), e.getValue()));
        JsonArray disabled = disabledArray(q);
        out.add("patterns", patterns);
        out.add("favorites", favorites);
        out.add("disabled", disabled);
        return out;
    }

    private static JsonArray disabledArray(ProductionQueue q) {
        JsonArray disabled = new JsonArray();
        for (Map.Entry<String, ?> e : q.disabledRecipes().entries().entrySet()) {
            JsonObject o = new JsonObject();
            o.addProperty("signature", e.getKey());
            Object v = e.getValue();
            if (v != null) {
                o.addProperty("name", stringField(v, "name"));
                o.addProperty("machine", stringField(v, "machine"));
                o.addProperty("ingredients", stringField(v, "ingredients"));
            }
            disabled.add(o);
        }
        return disabled;
    }

    private static String stringField(Object target, String name) {
        try {
            Object v = target.getClass().getField(name).get(target);
            return v == null ? "" : String.valueOf(v);
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static JsonObject pinListRow(String itemKey, String pin) {
        JsonObject o = new JsonObject();
        o.addProperty("itemKey", itemKey);
        o.addProperty("pin", pin);
        o.addProperty("machineId", pin == null ? "" : PinnedRecipeSpec.machineIdOf(pin));
        o.addProperty("recipeId", pin == null ? "" : PinnedRecipeSpec.recipeIdOf(pin));
        o.addProperty("summary", pin == null ? "" : PinnedRecipeSpec.summaryHintOf(pin));
        ItemKey item = ItemKey.fromCanonicalKey(itemKey);
        if (item != null) {
            o.addProperty("displayName", item.displayName == null ? itemKey : item.displayName);
            o.add("item", itemRef(item));
        } else {
            o.addProperty("displayName", itemKey);
            o.add("item", JsonNull.INSTANCE);
        }
        return o;
    }

    @Override
    public JsonObject deletePattern(JsonObject a) {
        ProductionQueue q = ProductionQueue.get();
        String itemKey = str(a, "itemKey", null);
        if (itemKey == null || itemKey.isEmpty()) return fail("ITEM_REQUIRED", "需要 itemKey");
        String kind = str(a, "kind", "pattern").toLowerCase(Locale.ROOT);
        ItemKey item = ItemKey.fromCanonicalKey(itemKey);
        if ("favorite".equals(kind)) {
            boolean removed = q.unpinRecipe(itemKey);
            if (removed) {
                try {
                    if (item != null) NeiFavoriteRecipes.removeFavoriteFromNei(item);
                } catch (Throwable ignored) {
                }
            }
            JsonObject out = ok();
            out.addProperty("removed", removed);
            return out;
        }
        String expected = item != null ? q.patternFor(item) : q.patterns().get(itemKey);
        if (expected == null) return fail("NOT_FOUND", "没有这个样板");
        boolean removed = q.removePattern(itemKey, expected);
        JsonObject out = ok();
        out.addProperty("removed", removed);
        return out;
    }

    // =====================================================================
    //  queue editing
    // =====================================================================

    @Override
    public JsonObject addQueueEntry(JsonObject a) {
        Minecraft mc = Minecraft.getMinecraft();
        if (!inWorld(mc)) return fail("NOT_IN_WORLD", "玩家当前未进入世界");
        ProductionQueue q = ProductionQueue.get();
        ItemKey key = resolveItemArg(a);
        if (key == null) return fail("ITEM_NOT_FOUND", "找不到物品（需要 itemKey 或 registryId+meta 或 query）");
        int count = clamp(num(a, "count", 1), 1, ProductionQueue.QueueEntry.maxAllowedCount(key));
        ItemStack icon = null;
        try {
            icon = ItemKeyAdapter.toStack(key);
        } catch (Throwable ignored) {
        }
        boolean manual = bool(a, "manual", false);
        String pin = str(a, "pin", null);
        int idx;
        if (manual) idx = q.addManualTreeEntry(key, icon, count, pin);
        else if (pin != null && !pin.isEmpty()) idx = q.addNewEntryWithPinnedRecipe(key, icon, count, pin);
        else idx = q.setOrAdd(key, icon, count);
        if (idx < 0 || idx >= q.size()) return fail("ADD_FAILED", "加入队列失败");
        q.setSelectedIndex(idx);
        CraftingUiApi.get().requestQueuePreview(true);
        JsonObject out = ok();
        out.addProperty("entryId", q.getEntries().get(idx).entryId);
        out.addProperty("index", idx);
        out.addProperty("itemKey", key.canonicalKey());
        out.addProperty("manualTree", q.getEntries().get(idx).isManualTree());
        return out;
    }

    @Override
    public JsonObject removeQueueEntry(JsonObject a) {
        Minecraft mc = Minecraft.getMinecraft();
        if (!inWorld(mc)) return fail("NOT_IN_WORLD", "玩家当前未进入世界");
        ProductionQueue q = ProductionQueue.get();
        String entryId = str(a, "entryId", null);
        int idx = entryId != null ? q.indexOfEntryId(entryId) : num(a, "index", -1);
        if (idx < 0 || idx >= q.size()) return fail("ENTRY_NOT_FOUND", "队列里没有这个条目");
        if (TaskManager.get().isExecutingEntry(q.getEntries().get(idx))) return fail("RUNNING", "正在执行的条目不能删除");
        q.remove(idx);
        CraftingUiApi.get().requestQueuePreview();
        JsonObject out = ok();
        out.addProperty("removed", true);
        return out;
    }

    @Override
    public JsonObject setQueueCount(JsonObject a) {
        Minecraft mc = Minecraft.getMinecraft();
        if (!inWorld(mc)) return fail("NOT_IN_WORLD", "玩家当前未进入世界");
        ProductionQueue q = ProductionQueue.get();
        String entryId = str(a, "entryId", null);
        int idx = entryId != null ? q.indexOfEntryId(entryId) : num(a, "index", -1);
        if (idx < 0 || idx >= q.size()) return fail("ENTRY_NOT_FOUND", "队列里没有这个条目");
        ProductionQueue.QueueEntry entry = q.getEntries().get(idx);
        if (TaskManager.get().isExecutingEntry(entry)) return fail("RUNNING", "正在执行的条目不能改数量");
        int max = ProductionQueue.QueueEntry.maxAllowedCount(entry.target);
        int count = clamp(num(a, "count", entry.getCount()), 1, max);
        entry.setCount(count);
        q.invalidateAfter(entry);
        CraftingUiApi.get().requestQueuePreview();
        JsonObject out = ok();
        out.addProperty("entryId", entry.entryId);
        out.addProperty("count", entry.getCount());
        return out;
    }

    @Override
    public JsonObject clearQueue(JsonObject a) {
        Minecraft mc = Minecraft.getMinecraft();
        if (!inWorld(mc)) return fail("NOT_IN_WORLD", "玩家当前未进入世界");
        ProductionQueue.get().clear();
        CraftingUiApi.get().requestQueuePreview();
        JsonObject out = ok();
        out.addProperty("cleared", true);
        return out;
    }

    // =====================================================================
    //  JSON model (静态纯函数；无 MC 依赖，方便无头单测)
    // =====================================================================

    static JsonObject itemRef(ItemKey key) {
        if (key == null) return null;
        JsonObject o = new JsonObject();
        o.addProperty("key", key.canonicalKey());
        o.addProperty("registryId", key.registryId == null ? "" : key.registryId);
        o.addProperty("meta", key.meta);
        o.addProperty("displayName", key.displayName == null ? "" : key.displayName);
        o.addProperty("fluid", key.isFluid() || key.isSmelteryFluid());
        return o;
    }

    /**
     * 递归序列化配方树节点（path 根 "0"，第 i 个子节点 path+"/"+i）。超过 maxNodes 时截断。
     *
     * <p>ghost（待建机器，§1 契约）新增字段：所有节点都有 {@code ghost}(bool)、{@code machineName}(string)、
     * {@code machineItemKey}(string，非 ghost 为 "")、{@code place}(object|null)、{@code machineTree}(object|null)。
     * ghost 节点的 {@code station} 恒为 null，{@code place}={title:"放置 &lt;machineName&gt;", machineId,
     * machineName, minTier, deviceId, itemKey}，{@code machineTree} 是机器物品 ×1 的生产子树（同一套节点 JSON，
     * path 为 {@code <ghostPath>/machine}；保留库存、缺料与未核实叶）。children 先于 machineTree 序列化，maxNodes 预算
     * 优先保证主树。真实站点节点 ghost=false、machineName=站点 displayName / recipe.machineName。
     * 机器图标：ghost 用 machineItemKey；真实站点优先 metaTileId；否则按配方 kind 兜底（熔炉/工作台）。</p>
     */
    public static JsonObject treeNodeJson(RecipeTreeNode n, String path, int[] counter, int maxNodes) {
        if (n == null) return null;
        // 先写完整主配方，再按依赖层级写机器树，避免一台机器挤掉其他放置节点。
        List<Map.Entry<RecipeTreeNode, JsonObject>> pending = new ArrayList<>();
        JsonObject root = recipeBranch(n, path, counter, maxNodes, pending);
        var expanded = new java.util.HashSet<String>();
        for (int i = 0; i < pending.size(); i++) {
            var entry = pending.get(i);
            JsonObject owner = entry.getValue();
            if (maxNodes == Integer.MAX_VALUE && !expanded.add(owner.get("machineItemKey").getAsString())) {
                owner.addProperty("sharedMachine",true);
                continue;
            }
            String childPath = owner.get("path").getAsString() + "/machine";
            JsonObject mt = recipeBranch(entry.getKey(), childPath, counter, maxNodes, pending);
            if (mt == null) owner.addProperty("truncated", true);
            else owner.add("machineTree", mt);
        }
        return root;
    }

    public static JsonObject stepTreeJson(RecipeTreeNode node) {
        return recipeBranch(node,"0",new int[1],Integer.MAX_VALUE,new ArrayList<>());
    }

    private static JsonObject recipeBranch(RecipeTreeNode n, String path, int[] counter, int maxNodes,
                                           List<Map.Entry<RecipeTreeNode, JsonObject>> pending) {
        if (counter[0] >= maxNodes) return null;
        counter[0]++;
        JsonObject o = new JsonObject();
        o.addProperty("path", path);
        if (n.item != null) o.add("item", itemRef(n.item));
        o.addProperty("required", n.requiredCount);
        o.addProperty("stock", n.fromStockCount);
        o.addProperty("earlier", n.fromEarlierStages);
        o.addProperty("crafted", n.craftedCount);
        o.addProperty("batches", n.batches);
        o.addProperty("missing", n.missing);
        o.addProperty("catalyst", n.catalyst);
        if (n.tool != null) o.add("tool", new com.google.gson.Gson().toJsonTree(n.tool));
        o.addProperty("unverified", n.hasUnverifiedBranch);
        o.addProperty("shortage", n.isGatherableShortage() ? "gather" : (n.isUntracedShortage() ? "untraced" : ""));
        o.addProperty("stationMissing", n.isStationMissing());
        o.addProperty("statusNote", n.statusNote == null ? "" : n.statusNote);
        o.add("station", n.station == null ? JsonNull.INSTANCE : stationJson(n.station));
        o.add("recipe", n.recipe == null ? JsonNull.INSTANCE : nodeRecipeJson(n.recipe));

        // ---- ghost（待建机器）/ 机器名 / 机器物品 / 放置步骤 ----
        boolean ghost = n.isGhost();
        String machineName = nodeMachineName(n);
        String machineItemKey = ghost ? (n.ghostItemKey == null ? "" : n.ghostItemKey) : "";
        o.addProperty("ghost", ghost);
        o.addProperty("machineName", machineName);
        o.addProperty("machineItemKey", machineItemKey);
        if (ghost) {
            JsonObject place = new JsonObject();
            place.addProperty("action", "PLACE");
            place.addProperty("title", RtsI18n.zhEn("放置 " + machineName, "Place " + machineName));
            place.addProperty("machineId", n.ghostMachineId == null ? "" : n.ghostMachineId);
            place.addProperty("machineName", machineName);
            place.addProperty("minTier", n.ghostMinTier);
            place.addProperty("deviceId", n.ghostDeviceId == null ? "" : n.ghostDeviceId);
            place.addProperty("itemKey", machineItemKey);
            o.add("place", place);
        } else {
            o.add("place", JsonNull.INSTANCE);
        }
        // 承担该工序的机器图标（itemKey，页面用 GtnhIcons 显示；点图标查机器状态/位置/区域）。
        String machineIcon = machineIconKey(n);
        if (machineIcon != null) o.addProperty("machineIcon", machineIcon);

        o.add("machineTree", JsonNull.INSTANCE);
        if (ghost && n.machineTree != null) pending.add(Map.entry(n.machineTree, o));
        JsonArray children = new JsonArray();
        if (n.children != null) {
            for (int i = 0; i < n.children.size(); i++) {
                RecipeTreeNode c = n.children.get(i);
                if (c == null) continue;
                JsonObject cj = recipeBranch(c, path + "/" + i, counter, maxNodes, pending);
                if (cj == null) {
                    o.addProperty("truncated", true);
                    break;
                }
                children.add(cj);
            }
        }
        o.add("children", children);
        return o;
    }

    /**
     * SimulationResult.ghostMachines → JSON 数组：{machineId, machineName, minTier, deviceId, itemKey, count}。
     * 供 {@code autobuild_tree_sim_status} 一行输出（顶层 ghostMachines / ghostCount）。
     */
    public static JsonArray ghostMachinesJson(List<FeasibilitySimulator.GhostMachine> ghostMachines) {
        JsonArray out = new JsonArray();
        if (ghostMachines == null) return out;
        for (FeasibilitySimulator.GhostMachine gm : ghostMachines) {
            if (gm == null) continue;
            JsonObject o = new JsonObject();
            o.addProperty("machineId", gm.machineId == null ? "" : gm.machineId);
            o.addProperty("machineName", gm.machineName == null ? "" : gm.machineName);
            o.addProperty("minTier", gm.minTier);
            o.addProperty("deviceId", gm.deviceId == null ? "" : gm.deviceId);
            o.addProperty("itemKey", gm.itemKey == null ? "" : gm.itemKey);
            o.addProperty("count", gm.count);
            out.add(o);
        }
        return out;
    }

    static JsonObject stationJson(WorldStation s) {
        if (s == null) return null;
        JsonObject o = new JsonObject();
        o.addProperty("displayName", s.displayName == null ? "" : s.displayName);
        o.addProperty("machineId", s.machineId == null ? "" : s.machineId);
        o.addProperty("tier", s.tier);
        o.addProperty("type", s.type == null ? "" : s.type.name());
        o.addProperty("metaTileId", s.metaTileId);
        if (s.pos != null) {
            o.addProperty("x", s.pos.x);
            o.addProperty("y", s.pos.y);
            o.addProperty("z", s.pos.z);
        }
        return o;
    }

    /**
     * 承担该工序的机器名（§1 契约 {@code machineName}）：
     * <ul>
     *   <li>ghost（待建机器）：ghost 机器名（候选设备 displayName，否则 recipe.machineName）；</li>
     *   <li>真实站点：站点 displayName；没有站点（如 2x2 背包合成）时退回 recipe.machineName；</li>
     *   <li>无 recipe 的叶子（库存 / 缺口叶）：空字符串。</li>
     * </ul>
     */
    public static String nodeMachineName(RecipeTreeNode n) {
        if (n == null || n.recipe == null) return "";
        if (n.isGhost()) {
            if (n.ghostMachineName != null && !n.ghostMachineName.trim().isEmpty()) return n.ghostMachineName;
            return n.recipe.machineId == null ? "" : RtsI18n.machineName(n.recipe.machineId);
        }
        if (n.station != null && n.station.displayName != null && !n.station.displayName.trim().isEmpty()) {
            return n.station.displayName;
        }
        return n.recipe.machineId == null ? "" : RtsI18n.machineName(n.recipe.machineId);
    }

    /**
     * 承担该工序的机器图标（与游戏内 RecipeTreeCanvas.machineIcon 同思路，但优先用实际站点方块）：
     * ghost 步骤 → 机器物品 machineItemKey（没有候选时按配方类型兜底）；真实站点有 GT metaTileId →
     * gregtech:gt.blockmachines@metaTileId；否则按配方类型（合成台 / 熔炉）。
     */
    public static String machineIconKey(RecipeTreeNode n) {
        if (n == null || n.recipe == null) return null;
        try {
            if (n.isGhost()) {
                if (n.ghostItemKey != null && !n.ghostItemKey.isEmpty()) return n.ghostItemKey;
            } else if (n.station != null && n.station.metaTileId > 0) {
                return ItemKey.of("gregtech:gt.blockmachines", n.station.metaTileId).canonicalKey();
            }
            RecipeStep.Kind k = n.recipe.kind;
            if (k == RecipeStep.Kind.CRAFTING_2X2 || k == RecipeStep.Kind.CRAFTING_3X3)
                return ItemKey.of("minecraft:crafting_table").canonicalKey();
            if (k == RecipeStep.Kind.SMELTING) return ItemKey.of("minecraft:furnace").canonicalKey();
        } catch (Throwable ignored) {
        }
        return null;
    }

    static JsonObject nodeRecipeJson(RecipeStep r) {
        JsonObject o = new JsonObject();
        o.addProperty("pin", PinnedRecipeSpec.encodeIndexedChoice(r));
        o.addProperty("recipeId", r.recipeId == null ? "" : r.recipeId);
        o.addProperty("machineId", r.machineId == null ? "" : r.machineId);
        o.addProperty("machineName", r.machineId == null ? "" : RtsI18n.machineName(r.machineId));
        o.addProperty("kind", r.kind == null ? "" : r.kind.name());
        o.addProperty("minTier", r.minTier);
        o.addProperty("durationTicks", r.durationTicks);
        o.addProperty("eut", r.eut);
        o.addProperty("requiredCircuit", r.requiredCircuit);
        return o;
    }

    static JsonObject planJson(ProductionPlan p, String source, boolean fresh, int maxNodes) {
        JsonObject o = new JsonObject();
        o.addProperty("source", source == null ? "" : source);
        o.addProperty("fresh", fresh);
        o.addProperty("success", p.success);
        if (p.target != null) o.add("target", itemRef(p.target));
        o.addProperty("targetCount", p.targetCount);
        o.addProperty("summary", p.summary == null ? "" : p.summary);
        o.addProperty("stageCount", p.stages == null ? 0 : p.stages.size());
        o.addProperty("routeMaterialShortfalls", p.routeMaterialShortfalls == null ? "" : p.routeMaterialShortfalls);
        o.addProperty("routeStationShortfalls", p.routeStationShortfalls == null ? "" : p.routeStationShortfalls);
        o.addProperty("routeDiagnosticNote", p.routeDiagnosticNote == null ? "" : p.routeDiagnosticNote);
        JsonArray missing = new JsonArray();
        if (p.missing != null) {
            for (ProductionPlan.MissingRequirement mr : p.missing) {
                if (mr == null) continue;
                JsonObject mo = new JsonObject();
                if (mr.item != null) mo.add("item", itemRef(mr.item));
                mo.addProperty("missingCount", mr.missingCount);
                mo.addProperty("reason", mr.reason == null ? "" : mr.reason);
                mo.addProperty("stationMissing", mr.stationMissing);
                mo.addProperty("machineId", mr.machineId == null ? "" : mr.machineId);
                mo.addProperty("minTier", mr.minTier);
                missing.add(mo);
            }
        }
        o.add("missing", missing);
        int[] counter = new int[1];
        boolean truncated = false;
        if (p.rootTree != null) {
            o.add("root", treeNodeJson(p.rootTree, "0", counter, maxNodes));
            truncated = counter[0] >= maxNodes;
        } else {
            o.add("root", JsonNull.INSTANCE);
        }
        o.addProperty("truncated", truncated);
        return o;
    }

    static JsonObject stepChoiceJson(RecipeStep step, String pin, boolean matched) {
        JsonObject o = new JsonObject();
        o.addProperty("pin", pin);
        o.addProperty("recipeId", step.recipeId == null ? "" : step.recipeId);
        o.addProperty("machineId", step.machineId == null ? "" : step.machineId);
        o.addProperty("machineName", step.machineId == null ? "" : RtsI18n.machineName(step.machineId));
        o.addProperty("kind", step.kind == null ? "" : step.kind.name());
        o.addProperty("minTier", step.minTier);
        o.addProperty("durationTicks", step.durationTicks);
        o.addProperty("chance", step.outputChance);
        o.addProperty("matched", matched);
        o.addProperty("summary", PinnedRecipeSpec.buildSummaryHint(step));
        o.addProperty("detail", stepDetail(step));
        o.addProperty("batches", 1);
        if (step.primaryOutput != null) o.add("output", itemCountRef(step.primaryOutput, step.primaryOutputCount));
        JsonArray inputs = new JsonArray();
        if (step.inputs != null) {
            for (IngredientSpec in : step.inputs) {
                if (in == null) continue;
                if (in.isProgrammedCircuit) {
                    JsonObject io = new JsonObject();
                    io.addProperty("circuit", in.circuitNumber);
                    io.addProperty("tool", false);
                    inputs.add(io);
                    continue;
                }
                JsonObject io = new JsonObject();
                ItemKey key = in.alternatives != null && !in.alternatives.isEmpty() ? in.alternatives.get(0) : null;
                if (key != null) io.add("item", itemRef(key));
                io.addProperty("label", in.label == null ? "" : in.label);
                io.addProperty("count", in.count);
                io.addProperty("tool", in.nonConsumed);
                io.addProperty("alternatives", in.alternatives == null ? 0 : in.alternatives.size());
                inputs.add(io);
            }
        }
        o.add("inputs", inputs);
        return o;
    }

    static JsonObject stageChoiceJson(ProductionPlan.PlannedStage st, String pin, boolean matched) {
        RecipeStep step = st.recipe;
        JsonObject o = stepChoiceJson(step, pin, matched);
        o.addProperty("batches", st.batches);
        o.addProperty("outputCount", st.expectedOutputCount);
        o.addProperty("stationName", st.station == null ? "" : (st.station.displayName == null ? "" : st.station.displayName));
        o.addProperty("detail", stageDetail(st));
        JsonArray inputs = new JsonArray();
        if (st.consumedInputs != null) {
            for (Map.Entry<ItemKey, Integer> e : st.consumedInputs.entrySet()) {
                if (e.getKey() == null) continue;
                JsonObject io = new JsonObject();
                io.add("item", itemRef(e.getKey()));
                io.addProperty("count", e.getValue() == null ? 0 : e.getValue());
                io.addProperty("tool", false);
                inputs.add(io);
            }
        }
        if (st.requiredTools != null) {
            for (ItemKey t : st.requiredTools) {
                if (t == null) continue;
                JsonObject io = new JsonObject();
                io.add("item", itemRef(t));
                io.addProperty("count", 1);
                io.addProperty("tool", true);
                inputs.add(io);
            }
        }
        o.add("inputs", inputs);
        return o;
    }

    static String stepDetail(RecipeStep step) {
        String machine = (step.machineId == null ? "" : RtsI18n.machineName(step.machineId));
        if (step.minTier > 0) machine += " T" + step.minTier;
        String s = machine + " · " + step.durationTicks + " tick";
        if (step.outputChance < 10000) s += " · " + (step.outputChance / 100.0) + "%";
        return s;
    }

    static String stageDetail(ProductionPlan.PlannedStage st) {
        RecipeStep step = st.recipe;
        String machine = st.station != null && st.station.displayName != null
                ? st.station.displayName : (step.machineId == null ? "" : RtsI18n.machineName(step.machineId));
        if (step.minTier > 0) machine += " T" + step.minTier;
        String s = machine + " · " + (st.batches > 1 ? st.batches + " × " : "") + step.durationTicks + " tick";
        if (step.outputChance < 10000) s += " · " + (step.outputChance / 100.0) + "%";
        return s;
    }

    static JsonObject itemCountRef(ItemKey key, int count) {
        JsonObject o = new JsonObject();
        o.add("item", itemRef(key));
        o.addProperty("count", count);
        return o;
    }

    // =====================================================================
    //  helpers (RTS/MC)
    // =====================================================================

    private static boolean inWorld(Minecraft mc) {
        return mc != null && mc.thePlayer != null && mc.theWorld != null;
    }

    private static ProductionQueue.QueueEntry resolveEntry(ProductionQueue q, JsonObject a) {
        String entryId = str(a, "entryId", null);
        if (entryId != null) return q.findByEntryId(entryId);
        return q.getSelectedEntry();
    }

    /** 与游戏内合成树 tab 相同：优先队列预览快照（previewTree），没有就退回 lastPlan。 */
    private static ProductionPlan displayedPlan(CraftingUiApi api, ProductionQueue.QueueEntry entry) {
        if (entry == null) return null;
        ProductionPlan preview = api.previewTree(entry);
        if (preview != null && preview.rootTree != null) return preview;
        return entry.getLastPlan();
    }

    private static RecipeTreeNode nodeAt(ProductionPlan p, String path, String itemKey) {
        if (p == null || p.rootTree == null) return null;
        if (path != null && !path.isEmpty()) {
            String[] parts = path.split("/");
            if (parts.length == 0 || !"0".equals(parts[0])) return null;
            RecipeTreeNode n = p.rootTree;
            for (int i = 1; i < parts.length; i++) {
                int idx;
                try {
                    idx = Integer.parseInt(parts[i]);
                } catch (NumberFormatException ex) {
                    return null;
                }
                if (n.children == null || idx < 0 || idx >= n.children.size()) return null;
                n = n.children.get(idx);
                if (n == null) return null;
            }
            return n;
        }
        if (itemKey != null && !itemKey.isEmpty()) {
            return findNodeByItem(p.rootTree, itemKey);
        }
        return p.rootTree;
    }

    private static RecipeTreeNode findNodeByItem(RecipeTreeNode n, String itemKey) {
        if (n == null) return null;
        if (n.item != null && (itemKey.equals(n.item.canonicalKey()) || n.item.matches(ItemKey.fromCanonicalKey(itemKey)))) {
            return n;
        }
        if (n.children != null) {
            for (RecipeTreeNode c : n.children) {
                RecipeTreeNode found = findNodeByItem(c, itemKey);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static int indexOfIdentity(List<ProductionQueue.QueueEntry> list, ProductionQueue.QueueEntry e) {
        for (int i = 0; i < list.size(); i++) if (list.get(i) == e) return i;
        return -1;
    }

    private static JsonObject entryJson(ProductionQueue.QueueEntry e, int index, boolean selected) {
        JsonObject o = new JsonObject();
        o.addProperty("entryId", e.entryId);
        o.addProperty("index", index);
        // itemKey 字符串建出来的 ItemKey 只有 registryId 当 displayName（如 "minecraft:stone"）。
        // 这里统一用注册表/NEI 解析回本地化名字（"石头"），否则页面上显示的全是注册名。
        ItemKey shown = e.target == null ? null : localizeItem(e.target);
        if (shown != null) o.add("item", itemRef(shown));
        o.addProperty("displayName", shown == null || shown.displayName == null ? "" : shown.displayName);
        o.addProperty("count", e.getCount());
        o.addProperty("selected", selected);
        o.addProperty("manualTree", e.isManualTree());
        o.addProperty("pinnedRecipeOverride", e.getPinnedRecipeOverride());
        o.addProperty("isToolUpgrade", e.isToolUpgrade());
        ProductionPlan lp = e.getLastPlan();
        o.addProperty("hasLastPlan", lp != null && lp.rootTree != null);
        o.addProperty("lastPlanSuccess", lp != null && lp.success);
        boolean running = TaskManager.get().isExecutingEntry(e);
        o.addProperty("running", running);
        o.addProperty("canEdit", !running);
        return o;
    }

    /** 预览/上下文摘要：用于 knownRevision 快速判重与 contextToken（STALE）核对。 */
    private static String revision(CraftingUiApi api, ProductionQueue q, ProductionQueue.QueueEntry entry,
                                   ProductionPlan plan, boolean pending) {
        StringBuilder sb = new StringBuilder();
        sb.append(ClientWarmupManager.currentSessionGeneration()).append('|');
        sb.append(q.getEntries().size()).append('|').append(q.getSelectedIndex()).append('|');
        for (ProductionQueue.QueueEntry e : q.getEntries()) {
            if (e == null) continue;
            sb.append(e.entryId).append(',').append(e.getCount()).append(',').append(e.isManualTree()).append(',')
                    .append(e.getPinnedRecipeOverride()).append(',')
                    .append(q.getEffectivePinnedRecipes(e).hashCode()).append(';');
        }
        sb.append(pending).append('|').append(api.showingPreviousSnapshot()).append('|');
        if (entry != null) {
            sb.append(entry.entryId).append('|').append(System.identityHashCode(entry.getLastPlan())).append('|');
            ProductionPlan preview = api.previewTree(entry);
            sb.append(System.identityHashCode(preview)).append('|');
        }
        if (plan != null) sb.append(System.identityHashCode(plan));
        return Integer.toHexString(sb.toString().hashCode());
    }

    private static String contextToken(ProductionQueue.QueueEntry entry, ProductionPlan displayed) {
        if (entry == null) return null;
        StringBuilder sb = new StringBuilder();
        sb.append(ClientWarmupManager.currentSessionGeneration()).append('|').append(entry.entryId).append('|')
                .append(entry.getCount()).append('|').append(entry.isManualTree()).append('|')
                .append(entry.getPinnedRecipeOverride()).append('|')
                .append(ProductionQueue.get().getEffectivePinnedRecipes(entry).hashCode()).append('|')
                .append(System.identityHashCode(ProductionQueue.get().disabledRecipes())).append('|')
                .append(System.identityHashCode(displayed));
        return Integer.toHexString(sb.toString().hashCode());
    }

    private static ItemKey itemFromArg(JsonObject a, String field) {
        String s = str(a, field, null);
        return s == null || s.isEmpty() ? null : ItemKey.fromCanonicalKey(s);
    }

    private static ItemKey resolveItemArg(JsonObject a) {
        String itemKey = str(a, "itemKey", null);
        if (itemKey != null && !itemKey.isEmpty()) return localizeItem(ItemKey.fromCanonicalKey(itemKey));
        String registryId = str(a, "registryId", null);
        if (registryId != null && !registryId.isEmpty()) {
            return CraftingUiApi.get().resolveExactItem(registryId, num(a, "meta", 0));
        }
        String query = str(a, "query", null);
        if (query != null && !query.isEmpty()) {
            List<CraftingUiApi.ItemSearchResult> results = CraftingUiApi.get().searchItems(query, 4);
            if (results != null && !results.isEmpty()) return results.get(0).key;
        }
        return null;
    }

    /**
     * 把只有 registryId 当名字的 ItemKey 换成带本地化名字的 ItemKey（解析失败原样返回）。
     * 外部页面用 NEI 的 itemKey 字符串下条目时，fromCanonicalKey 不带名字，需要在入口处补上。
     */
    public static ItemKey localizeItem(ItemKey k) {
        if (k == null || k.registryId == null || k.registryId.isEmpty()) return k;
        if (k.displayName != null && !k.displayName.isEmpty() && !k.displayName.equals(k.registryId)) return k;
        try {
            ItemKey exact = CraftingUiApi.get().resolveExactItem(k.registryId, k.meta);
            if (exact != null && k.registryId.equals(exact.registryId) && k.meta == exact.meta) return exact;
        } catch (Throwable ignored) {
        }
        return k;
    }

    // =====================================================================
    //  tiny JSON helpers
    // =====================================================================

    private static JsonObject ok() {
        JsonObject o = new JsonObject();
        o.addProperty("ok", true);
        return o;
    }

    private static JsonObject fail(String code, String message) {
        JsonObject o = new JsonObject();
        o.addProperty("ok", false);
        o.addProperty("error", code == null ? "ERROR" : code);
        o.addProperty("message", message == null ? "" : message);
        return o;
    }

    private static String str(JsonObject a, String key, String def) {
        try {
            JsonElement e = a == null ? null : a.get(key);
            if (e == null || e.isJsonNull()) return def;
            String s = e.getAsString();
            return s != null ? s : def;
        } catch (Throwable t) {
            return def;
        }
    }

    private static String optionalString(JsonObject a, String key) {
        try {
            JsonElement e = a == null ? null : a.get(key);
            if (e == null || e.isJsonNull()) return null;
            String s = e.getAsString();
            return s == null || s.isEmpty() ? null : s;
        } catch (Throwable t) {
            return null;
        }
    }

    private static boolean bool(JsonObject a, String key, boolean def) {
        try {
            JsonElement e = a == null ? null : a.get(key);
            if (e == null || e.isJsonNull()) return def;
            return e.getAsBoolean();
        } catch (Throwable t) {
            return def;
        }
    }

    private static int num(JsonObject a, String key, int def) {
        try {
            JsonElement e = a == null ? null : a.get(key);
            if (e == null || e.isJsonNull()) return def;
            return e.getAsInt();
        } catch (Throwable t) {
            return def;
        }
    }

    private static int clamp(int v, int min, int max) {
        return Math.max(min, Math.min(max, v));
    }
}
