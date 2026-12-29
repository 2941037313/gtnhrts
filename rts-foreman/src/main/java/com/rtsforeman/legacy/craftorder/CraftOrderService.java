package com.rtsforeman.legacy.craftorder;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.rtsforeman.legacy.GtnhRtsMod;
import com.rtsforeman.legacy.api.ui.SimulationUiApi;
import com.rtsforeman.legacy.building.construction.BuildOrderManager;
import com.rtsforeman.legacy.building.construction.BuildOrderStore;
import com.rtsforeman.legacy.external.RtsCraftTreeAdapter;
import com.rtsforeman.legacy.production.execution.TaskManager;
import com.rtsforeman.legacy.production.recipe.FeasibilitySimulator;
import com.rtsforeman.legacy.production.recipe.ItemKey;
import com.rtsforeman.legacy.production.recipe.ProductionQueue;
import com.rtsforeman.legacy.workflow.WorkflowGate;
import net.minecraft.client.Minecraft;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * 合成树工单服务（docs/2026-12-24-craftorder-contract.md §2 / §3）。
 *
 * <p>对 AutoBuildTools（lead 接线）友好的入口：</p>
 * <ul>
 *   <li>{@code autobuild_craftorder_create {entryId?}} → {@link #createFromSnapshotJson(String)}</li>
 *   <li>{@code autobuild_craftorder_status {}} → {@link #statusJson()}</li>
 *   <li>{@code autobuild_craftorder_cancel {id}} → {@link #cancelJson(String)}</li>
 *   <li>（可选）{@code autobuild_craftorder_retry {id}} → {@link #retryJson(String)}</li>
 * </ul>
 *
 * <p>实例方法 {@link #createFromSnapshot(String)} / {@link #create(JsonObject, String, String, int)} /
 * {@link #cancel(String)} / {@link #retry(String)} 返回 {@code JsonObject}：
 * 成功 {@code {ok:true, order:{...}, message}}，失败 {@code {ok:false, error:"..."}}。</p>
 *
 * <p>下单只做两件事：把当前仿真 witness 压成有编号的缓存任务列表并持久化；把工单置为 ACTIVE。
 * 真正的串行执行由同包的 {@link CraftOrderRuntime} 完成（受 {@link WorkflowGate} 门控）。</p>
 */
public final class CraftOrderService {
    private static final CraftOrderService INSTANCE = new CraftOrderService();
    private static final int WITNESS_SERIALIZE_MAX_NODES = 8000;

    private CraftOrderService() {}

    public static CraftOrderService get() {
        return INSTANCE;
    }

    // =====================================================================
    //  静态工具入口（AutoBuildTools 一行调用；返回 JSON 字符串）
    // =====================================================================

    /** autobuild_craftorder_status：{@code {"ok":true,"orders":[...],...}}。 */
    public static String statusJson() {
        try {
            return get().statusObject().toString();
        } catch (Throwable t) {
            JsonObject out = new JsonObject();
            out.addProperty("ok", false);
            out.addProperty("error", "读取合成树工单状态失败: " + CraftOrderUtil.brief(t));
            out.add("orders", new JsonArray());
            return out.toString();
        }
    }

    /** 同 {@link #statusJson()}（契约里的 snapshotJson 名字）。 */
    public static String snapshotJson() {
        return statusJson();
    }

    /** autobuild_craftorder_create {entryId?}：用当前 SimulationUiApi 快照的 witness 建单。 */
    public static String createFromSnapshotJson(String entryId) {
        try {
            return get().createFromSnapshot(entryId).toString();
        } catch (Throwable t) {
            return fail("创建合成树工单失败: " + CraftOrderUtil.brief(t)).toString();
        }
    }

    /** 直接用调用方给的 witness JSON 建单（lead 若已拿到 witness 可直接调）。 */
    public static String createJson(JsonObject witnessJson, String targetItemKey, String targetItemName, int count) {
        try {
            return get().create(witnessJson, targetItemKey, targetItemName, count).toString();
        } catch (Throwable t) {
            return fail("创建合成树工单失败: " + CraftOrderUtil.brief(t)).toString();
        }
    }

    /** autobuild_craftorder_cancel {id}。 */
    public static String cancelJson(String id) {
        try {
            return get().cancel(id).toString();
        } catch (Throwable t) {
            return fail("取消合成树工单失败: " + CraftOrderUtil.brief(t)).toString();
        }
    }

    /** autobuild_craftorder_retry {id}（可选工具）：把当前任务重置为 PENDING、工单回到 ACTIVE。 */
    public static String retryJson(String id) {
        try {
            return get().retry(id).toString();
        } catch (Throwable t) {
            return fail("重试合成树工单失败: " + CraftOrderUtil.brief(t)).toString();
        }
    }

    /** autobuild_craftorder_pause {id}：暂停（ACTIVE → PAUSED）。 */
    public static String pauseJson(String id) {
        try {
            return get().pause(id).toString();
        } catch (Throwable t) {
            return fail("暂停合成树工单失败: " + CraftOrderUtil.brief(t)).toString();
        }
    }

    /** autobuild_craftorder_resume {id}：继续（PAUSED → ACTIVE）。 */
    public static String resumeJson(String id) {
        try {
            return get().resume(id).toString();
        } catch (Throwable t) {
            return fail("继续合成树工单失败: " + CraftOrderUtil.brief(t)).toString();
        }
    }

    /** autobuild_craftorder_delete {id}：删除工单记录（ACTIVE 需先暂停/取消）。 */
    public static String deleteJson(String id) {
        try {
            return get().delete(id).toString();
        } catch (Throwable t) {
            return fail("删除合成树工单失败: " + CraftOrderUtil.brief(t)).toString();
        }
    }

    // =====================================================================
    //  建单
    // =====================================================================

    /**
     * 用最近一次仿真（{@link SimulationUiApi#getSnapshot()}）的 witness 建单并保存。
     *
     * @param entryId 可选（null/空白 = 用快照自己的 target/count）；给定时校验队列条目的目标/数量与仿真一致。
     * @return {ok:true, order:{...}, message} 或 {ok:false, error}
     */
    public JsonObject createFromSnapshot(String entryId) {
        return createFromSnapshot(entryId, new JsonObject());
    }

    public JsonObject createFromSnapshot(String entryId, JsonObject args) {
        return createFromSnapshot(entryId,args,null);
    }

    private JsonObject createFromSnapshot(String entryId, JsonObject args, String expected) {
        try {
            SimulationUiApi.Snapshot snap = SimulationUiApi.get().getSnapshot();
            var session=SimulationUiApi.get().session();
            boolean joint=args.has("serial") || args.has("revision");
            if (joint && (session==null || !args.has("serial") || !args.has("revision")))
                return fail("所选仿真版本已失效");
            if (!joint && session!=null) return fail("请选择明确的仿真版本");
            if (snap == null || !joint && snap.state != SimulationUiApi.State.READY) {
                return fail("仿真结果尚未就绪（state=" + (snap == null ? "null" : snap.state)
                        + "）；请先运行 autobuild_tree_simulate 并等待 READY。");
            }
            var frozen=joint?session.freeze(args,entryId):null;
            FeasibilitySimulator.SimulationResult result = joint?frozen.result():snap.result;
            if (result == null) return fail("仿真快照没有 result，不能建单。");
            if (result.status != FeasibilitySimulator.Status.FEASIBLE) {
                return fail("仿真结果不是 FEASIBLE（当前 " + result.status + "）："
                        + (result.summary == null ? "" : result.summary));
            }
            if (result.witness == null) {
                return fail("仿真结果没有 witness 树（可能不是 FEASIBLE），不能建单。");
            }

            String entryKey = entryId == null ? "" : entryId.trim();
            ProductionQueue.QueueEntry entry = null;
            if (!entryKey.isEmpty()) {
                entry = ProductionQueue.get().findByEntryId(entryKey);
                if (entry == null) {
                    return fail("找不到队列条目 entryId=" + entryKey + "（可能已被移除）；请重新选择队列条目再仿真。");
                }
            }

            String targetKey = snap.target == null ? "" : snap.target.canonicalKey();
            String targetName = "";
            if (snap.target != null) {
                targetName = snap.target.displayName == null ? "" : snap.target.displayName;
                try {
                    ItemKey localized = RtsCraftTreeAdapter.localizeItem(snap.target);
                    if (localized != null && localized.displayName != null && !localized.displayName.isEmpty()) {
                        targetName = localized.displayName;
                    }
                } catch (Throwable ignored) {
                }
            }
            int count = snap.count;

            if (entry != null) {
                String entryItemKey = entry.target == null ? "" : entry.target.canonicalKey();
                if (targetKey.isEmpty() && !entryItemKey.isEmpty()) {
                    targetKey = entryItemKey;
                    targetName = entry.target.displayName == null ? entryItemKey : entry.target.displayName;
                } else if (!targetKey.isEmpty() && !entryItemKey.isEmpty() && !targetKey.equals(entryItemKey)) {
                    return fail("仿真目标（" + targetKey + "）与队列条目 " + entryKey + "（" + entryItemKey
                            + "）不一致；请先对这条队列条目重新仿真。");
                }
                if (count <= 0) {
                    count = entry.getCount();
                } else if (entry.getCount() != count) {
                    return fail("仿真数量（" + count + "）与队列条目 " + entryKey + " 的数量（" + entry.getCount()
                            + "）不一致；请重新仿真后再建单。");
                }
            }
            if (targetKey.isEmpty()) return fail("没有目标物品（仿真快照为空且未提供有效 entryId）。");
            if (count <= 0) return fail("目标数量非法: " + count);

            boolean topUp = args.has("mode") && "TOP_UP".equals(args.get("mode").getAsString());
            if (topUp == result.craftGoal)
                return fail("数量模式已改变，请按当前模式重新仿真");
            boolean allow = !args.has("allowMachines") || args.get("allowMachines").getAsBoolean();
            var policy = com.rtsforeman.legacy.production.recipe.ToolPolicy.from(args,entry);
            if (joint && (!policy.pins.equals(result.toolPolicy.pins)
                    || !policy.preferred.equals(result.toolPolicy.preferred)))
                return fail("锁定或偏好配方已变化，请重新仿真");
            policy.bindSimulation(result.toolPolicy, result.witness);
            args.add("policy",new com.google.gson.Gson().toJsonTree(policy));
            MesPlan plan = new MesPlan(allow,policy);
            if (joint) plan.frozen(frozen,count);
            else plan.produce(ItemKey.fromCanonicalKey(targetKey), targetName, count, topUp);
            JsonObject response=submit(plan.steps, targetKey, targetName, count, "CRAFT", topUp, allow, args, expected);
            if (joint && response.has("order") && !args.get("preview").getAsBoolean()) session.stop();
            return response;
        } catch (Throwable t) {
            return fail("从仿真快照建单失败: " + CraftOrderUtil.brief(t));
        }
    }

    /** 契约里 createFromSimulation(entryId) 的别名。 */
    public JsonObject createFromSimulation(String entryId) {
        return createFromSnapshot(entryId);
    }

    /**
     * 直接把 witness JSON 展平成编号任务列表并建单。
     *
     * @param witnessJson     witness 根节点（{@code RtsCraftTreeAdapter.treeNodeJson} 输出）
     * @param targetItemKey   目标 canonical key；空则取 witness 根 item.key
     * @param targetItemName  目标展示名；空则取 witness 根 item.displayName
     * @param count           目标数量；<=0 则取 witness 根 required（再不行 1）
     * @return {ok:true, order:{...}, message} 或 {ok:false, error}
     */
    public JsonObject create(JsonObject witnessJson, String targetItemKey, String targetItemName, int count) {
        try {
            if (witnessJson == null) return fail("缺少 witness JSON 对象。");
            List<CraftOrderTask> tasks;
            try {
                tasks = CraftOrderPlanner.flatten(witnessJson, targetItemKey, targetItemName, count);
            } catch (Throwable t) {
                return fail("展平 witness 失败: " + CraftOrderUtil.brief(t));
            }
            if (tasks == null) tasks = new ArrayList<>();
            if (tasks.isEmpty()) {
                return fail("witness 里没有可执行的 CRAFT/PLACE 任务（目标可能已由库存满足，或只剩采集叶）。");
            }

            JsonObject rootItem = CraftOrderUtil.obj(witnessJson, "item");
            String key = targetItemKey == null ? "" : targetItemKey.trim();
            String name = targetItemName == null ? "" : targetItemName.trim();
            if (key.isEmpty() && rootItem != null) key = CraftOrderUtil.str(rootItem, "key", "");
            if (name.isEmpty() && rootItem != null) name = CraftOrderUtil.str(rootItem, "displayName", "");
            if (name.isEmpty()) name = key;
            if (key.isEmpty()) return fail("缺少目标物品 key（witness 根节点也没有 item.key）。");

            int total = count;
            if (total <= 0) total = CraftOrderUtil.integer(witnessJson, "required", 0);
            if (total <= 0) total = 1;

            return submit(tasks,key,name,total,"CRAFT",false,true,new JsonObject(),null);
        } catch (Throwable t) {
            return fail("创建合成工单失败 " + CraftOrderUtil.brief(t));
        }
    }

    private record Preview(String signature, String goals) {}
    private final java.util.Map<String,Preview> previews = new java.util.LinkedHashMap<>();

    // Ignore route changes, but require a new confirmation when a step goal or work area changes.
    private static String goals(JsonObject order) {
        JsonArray values = new JsonArray();
        for (var step : order.getAsJsonArray("tasks")) {
            JsonObject o = step.getAsJsonObject();
            JsonArray fields = new JsonArray();
            for (String key : new String[]{"kind","itemKey","deviceId","machineId","minTier","count","areaIdentity"})
                fields.add(o.get(key));
            values.add(fields);
        }
        return values.toString();
    }

    public synchronized JsonObject request(JsonObject args) {
        String source = CraftOrderUtil.str(args,"source","");
        boolean preview = args.has("preview") && args.get("preview").getAsBoolean();
        String id = preview ? UUID.randomUUID().toString() : CraftOrderUtil.str(args,"submissionId","");
        args.remove("submissionId");
        args.remove("preview");
        Minecraft mc = Minecraft.getMinecraft();
        if (mc.theWorld == null) return fail("世界未就绪");
        String signature = currentWorldKey() + "/" + mc.theWorld.provider.dimensionId + "/" + args
                + ("CRAFT".equals(source) ? "/" + SimulationUiApi.get().getSnapshot().serial : "");
        Preview prior = preview ? null : previews.remove(id);
        if (!preview && (prior == null || !signature.equals(prior.signature()))) return fail("预览过期或参数已变化，请重新预览");
        args.addProperty("preview",preview);
        JsonObject out;
        String expected = preview ? null : prior.goals();
        if ("BUILD".equals(source)) out = createBuild(args,expected);
        else if ("CRAFT".equals(source)) out = createFromSnapshot(CraftOrderUtil.str(args,"entryId",""),args,expected);
        else return fail("未知工单来源");
        if (preview && out.has("order")) {
            if (previews.size() >= 64) previews.remove(previews.keySet().iterator().next());
            previews.put(id,new Preview(signature,goals(out.getAsJsonObject("order"))));
            out.addProperty("submissionId",id);
        }
        return out;
    }

    public JsonObject createBuild(JsonObject options) {
        return createBuild(options,null);
    }

    private JsonObject createBuild(JsonObject options,String expected) {
        try {
            boolean allow = !options.has("allowMachines") || options.get("allowMachines").getAsBoolean();
            MesPlan plan = new MesPlan(allow,com.rtsforeman.legacy.production.recipe.ToolPolicy.from(options,null));
            plan.build(options, "", 0, true);
            CraftOrderTask goal = plan.steps.get(plan.steps.size()-1);
            return submit(plan.steps,goal.itemKey,goal.itemName,goal.count,"BUILD",false,allow,options,expected);
        } catch (Exception ex) {
            return fail("建设仿真失败 " + CraftOrderUtil.brief(ex));
        }
    }

    private JsonObject submit(List<CraftOrderTask> tasks, String key, String name, int total,
                              String source, boolean topUp, boolean allow, JsonObject args, String expected) {
        try {
            long now = System.currentTimeMillis();
            CraftOrder order = new CraftOrder();
            order.source = source;
            order.allowMachines = allow;
            order.toolPolicy = com.rtsforeman.legacy.production.recipe.ToolPolicy.from(args,null);
            order.quantityMode = topUp ? "TOP_UP" : "PRODUCE";
            order.id = UUID.randomUUID().toString();
            order.title = ("BUILD".equals(source) ? "建设 " : topUp ? "补足 " : "合成 ") + name + " ×" + total;
            order.targetItemKey = key;
            order.targetName = name;
            order.targetCount = total;
            order.tasks = tasks;
            order.history = new ArrayList<>();
            order.lastError = "";
            order.createdAt = CraftOrder.iso(now);
            order.updatedAt = order.createdAt;
            order.worldKey = currentWorldKey();
            if (Minecraft.getMinecraft().theWorld == null || "unknown".equals(order.worldKey))
                return fail("世界未就绪");
            order.dimension = Minecraft.getMinecraft().theWorld.provider.dimensionId;

            CraftOrderTask first = null;
            for (CraftOrderTask t : tasks) {
                if (t != null && CraftOrderTask.STATE_PENDING.equals(t.state)) {
                    first = t;
                    break;
                }
            }
            if (first == null) {
                order.state = CraftOrder.STATE_DONE;
                order.pointerTaskId = "-1";
            } else {
                order.state = CraftOrder.STATE_ACTIVE;
                order.pointerTaskId = String.valueOf(first.seq);
            }

            JsonObject out = ok();
            boolean preview = args.has("preview") && args.get("preview").getAsBoolean();
            JsonObject data = orderJson(order);
            if (expected != null && !expected.equals(goals(data)))
                return fail("现场变化导致工单步骤或工作区改变，请重新确认");
            if (!preview) {
                String error = CraftOrderStore.get().insertWithError(order);
                if (error != null) return fail("保存工单失败，未下单 · " + error);
            }
            out.addProperty("preview",preview);
            out.add("order", data);
            out.addProperty("message", (preview ? "预览 " : "已下单 ") + order.title + "，共 " + tasks.size()
                    + " 个任务" + (first == null ? "" : "（执行从 [" + first.seq + "] 开始）"));
            if (!preview) try {
                GtnhRtsMod.LOG.info("[CraftOrder] created {} ({} x{}) with {} task(s), pointer={}",
                        order.id, key, total, tasks.size(), order.pointerTaskId);
            } catch (Throwable ignored) {
            }
            return out;
        } catch (Throwable t) {
            return fail("创建合成树工单失败: " + CraftOrderUtil.brief(t));
        }
    }

    // =====================================================================
    //  取消 / 重试
    // =====================================================================

    /** 取消工单：停掉当前任务对应的 ProductionQueue entry / BuildOrder，任务置 SKIPPED，工单 CANCELLED。 */
    public JsonObject cancel(String id) {
        try {
            if (id == null || id.trim().isEmpty()) return fail("缺少工单 id。");
            String oid = id.trim();
            CraftOrderStore store = CraftOrderStore.get();
            CraftOrder order = store.get(oid);
            if (order == null || !inWorld(order)) return fail("当前世界找不到工单: " + oid);
            if (CraftOrder.STATE_DONE.equals(order.state)) return fail("工单已完成，无法取消: " + oid);
            if (CraftOrder.STATE_CANCELLED.equals(order.state)) {
                JsonObject out = ok();
                out.add("order", orderJson(order));
                out.addProperty("message", "工单已是 CANCELLED。");
                return out;
            }

            long now = System.currentTimeMillis();
            CraftOrderTask cur = order.executing();
            boolean skippedCurrent = false;
            if (cur != null && (CraftOrderTask.STATE_RUNNING.equals(cur.state)
                    || CraftOrderTask.STATE_PENDING.equals(cur.state)
                    || CraftOrderTask.STATE_BLOCKED.equals(cur.state)
                    || CraftOrderTask.STATE_FAILED.equals(cur.state))) {
                if (cur.refId != null) stopUnderlying(cur);
                cur.state = CraftOrderTask.STATE_SKIPPED;
                cur.detail = "工单已取消";
                cur.refId = null;
                cur.stateSinceMs = 0L;
                cur.ghostWaitSinceMs = 0L;
                skippedCurrent = true;
            }
            order.state = CraftOrder.STATE_CANCELLED;
            order.lastError = "已取消";
            order.updatedAt = CraftOrder.iso(now);
            if (cur != null && skippedCurrent) {
                order.addHistory(cur, CraftOrder.STATE_CANCELLED, "工单已取消", now);
            }
            store.put(order);
            JsonObject out = ok();
            out.add("order", orderJson(order));
            out.addProperty("message", "工单已取消" + (cur == null ? "" : "（当前任务 [" + cur.seq + "] 已置 SKIPPED）"));
            return out;
        } catch (Throwable t) {
            return fail("取消合成树工单失败: " + CraftOrderUtil.brief(t));
        }
    }

    /**
     * 重试工单：把当前任务（BLOCKED / FAILED / RUNNING / SKIPPED / PENDING）重置为 PENDING，
     * 工单回到 ACTIVE，指针指回这条任务（不重排编号、不改已完成任务）。
     */
    public JsonObject retry(String id) {
        try {
            if (id == null || id.trim().isEmpty()) return fail("缺少工单 id。");
            String oid = id.trim();
            CraftOrderStore store = CraftOrderStore.get();
            CraftOrder order = store.get(oid);
            if (order == null || !inWorld(order)) return fail("当前世界找不到工单: " + oid);
            if (!CraftOrder.STATE_FAILED.equals(order.state) && !CraftOrder.STATE_BLOCKED.equals(order.state))
                return fail("只有阻塞或失败的工单可以重试");

            long now = System.currentTimeMillis();
            CraftOrderTask cur = order.executing();
            if (cur == null || CraftOrderTask.STATE_DONE.equals(cur.state)) {
                cur = order.firstUnfinished();
            }
            if (cur == null) return fail("工单里没有可重试的任务: " + oid);

            if (cur.awaitingSpace) {
                order.blockedSnapshot = 0;
                order.recheckAt = 1;
                store.put(order);
                return ok();
            }
            cur.repairAttempts = 0;
            cur.retries = 0;
            order.retryAt = 0;
            order.recheckAt = 0;
            cur.state = CraftOrderTask.STATE_PENDING;
            cur.detail = "";
            if (!CraftOrderTask.KIND_PLACE.equals(cur.kind)) cur.refId = null;
            cur.stateSinceMs = 0L;
            cur.ghostWaitSinceMs = 0L;
            order.state = CraftOrder.STATE_ACTIVE;
            order.lastError = "";
            if (order.temporary.isEmpty()) order.pointerTaskId = String.valueOf(cur.seq);
            order.updatedAt = CraftOrder.iso(now);
            order.addHistory(cur, CraftOrderTask.STATE_PENDING, "重试工单（指针重置到 [" + cur.seq + "]）", now);
            store.put(order);

            JsonObject out = ok();
            out.add("order", orderJson(order));
            out.addProperty("message", "工单已重置为 ACTIVE，将从 [" + cur.seq + "] 重新预检执行。");
            return out;
        } catch (Throwable t) {
            return fail("重试合成树工单失败: " + CraftOrderUtil.brief(t));
        }
    }

    /** 暂停工单：ACTIVE → PAUSED。运行时只推进 ACTIVE，暂停后不会再开始新任务。 */
    public JsonObject pause(String id) {
        try {
            if (id == null || id.trim().isEmpty()) return fail("缺少工单 id。");
            String oid = id.trim();
            CraftOrderStore store = CraftOrderStore.get();
            CraftOrder order = store.get(oid);
            if (order == null || !inWorld(order)) return fail("当前世界找不到工单: " + oid);
            if (!CraftOrder.STATE_ACTIVE.equals(order.state)) {
                return fail("只有 ACTIVE 的工单能暂停（当前 " + order.state + "）。");
            }
            long now = System.currentTimeMillis();
            CraftOrderTask current = order.executing();
            if (current != null && CraftOrderTask.STATE_RUNNING.equals(current.state)
                    && CraftOrderTask.KIND_CRAFT.equals(current.kind) && current.refId != null) {
                var entry = ProductionQueue.get().findByEntryId(current.refId);
                if (entry != null && TaskManager.get().isExecutingEntry(entry)) {
                    if (!TaskManager.get().pauseActiveJob()) {
                        TaskManager.get().discardProductionEntry(current.refId);
                        current.refId = null;
                        current.state = CraftOrderTask.STATE_PENDING;
                    }
                }
            }
            order.state = CraftOrder.STATE_PAUSED;
            order.addHistory(current,order.state,"人工暂停",now);
            order.updatedAt = CraftOrder.iso(now);
            store.put(order);
            JsonObject out = ok();
            out.add("order", orderJson(order));
            out.addProperty("message", "工单已暂停（PAUSED）；点「继续」恢复。");
            return out;
        } catch (Throwable t) {
            return fail("暂停合成树工单失败: " + CraftOrderUtil.brief(t));
        }
    }

    /** 继续已暂停的工单：PAUSED → ACTIVE（正在 RUNNING 的任务重置计时，暂停期间不算超时）。 */
    public JsonObject resume(String id) {
        try {
            if (id == null || id.trim().isEmpty()) return fail("缺少工单 id。");
            String oid = id.trim();
            CraftOrderStore store = CraftOrderStore.get();
            CraftOrder order = store.get(oid);
            if (order == null || !inWorld(order)) return fail("当前世界找不到工单: " + oid);
            if (!CraftOrder.STATE_PAUSED.equals(order.state)) {
                return fail("只有 PAUSED 的工单能继续（当前 " + order.state + "）。");
            }
            long now = System.currentTimeMillis();
            order.state = CraftOrder.STATE_ACTIVE;
            CraftOrderTask cur = order.executing();
            if (cur != null && CraftOrderTask.STATE_RUNNING.equals(cur.state)) {
                cur.stateSinceMs = now;
                if (CraftOrderTask.KIND_CRAFT.equals(cur.kind)) {
                    var entry = cur.refId == null ? null : ProductionQueue.get().findByEntryId(cur.refId);
                    if (entry != null && TaskManager.get().isExecutingEntry(entry)) {
                        if (!TaskManager.get().resumeInterruptedJob()) {
                            order.state = CraftOrder.STATE_PAUSED;
                            return fail("执行器无法安全恢复");
                        }
                    } else if (cur.interrupted) {
                        if (entry != null) TaskManager.get().discardProductionEntry(cur.refId);
                        cur.refId = null;
                        cur.state = CraftOrderTask.STATE_PENDING;
                    }
                }
                cur.interrupted = false;
            }
            order.addHistory(cur,order.state,"人工继续",now);
            order.updatedAt = CraftOrder.iso(now);
            store.put(order);
            JsonObject out = ok();
            out.add("order", orderJson(order));
            out.addProperty("message", "工单已继续（ACTIVE）。");
            return out;
        } catch (Throwable t) {
            return fail("继续合成树工单失败: " + CraftOrderUtil.brief(t));
        }
    }

    /** 删除工单记录。ACTIVE 的工单要先暂停或取消；PAUSED 且当前任务在 RUNNING 时顺手停掉底层任务。 */
    public JsonObject delete(String id) {
        try {
            if (id == null || id.trim().isEmpty()) return fail("缺少工单 id。");
            String oid = id.trim();
            CraftOrderStore store = CraftOrderStore.get();
            CraftOrder order = store.get(oid);
            if (order == null || !inWorld(order)) return fail("当前世界找不到工单: " + oid);
            if (!CraftOrder.STATE_DONE.equals(order.state) && !CraftOrder.STATE_CANCELLED.equals(order.state))
                return fail("仅允许删除已完成或已取消的工单");
            boolean removed = store.remove(oid);
            JsonObject out = ok();
            out.addProperty("deleted", removed);
            out.addProperty("id", oid);
            out.addProperty("message", removed ? "工单已删除。" : "工单不存在或已被删除。");
            return out;
        } catch (Throwable t) {
            return fail("删除合成树工单失败: " + CraftOrderUtil.brief(t));
        }
    }

    /** 取消当前任务真正在跑的东西：CRAFT → discardProductionEntry；PLACE → cancelOrder。 */
    private void stopUnderlying(CraftOrderTask task) {
        if (task == null) return;
        String ref = task.refId;
        if (ref == null || ref.isEmpty()) return;
        try {
            if (CraftOrderTask.KIND_CRAFT.equals(task.kind)) {
                TaskManager.get().discardProductionEntry(ref);
            } else if (CraftOrderTask.KIND_PLACE.equals(task.kind)) {
                BuildOrderManager.get().cancelOrder(ref);
            }
        } catch (Throwable t) {
            try {
                GtnhRtsMod.LOG.warn("[CraftOrder] could not cancel underlying {} {}: {}",
                        task.kind, ref, CraftOrderUtil.brief(t));
            } catch (Throwable ignored) {
            }
        }
    }

    // =====================================================================
    //  查询 JSON
    // =====================================================================

    /** 当前所有工单的 JSON 数组（按存储顺序）。 */
    public JsonArray snapshot() {
        JsonArray arr = new JsonArray();
        try {
            List<CraftOrder> all = CraftOrderStore.get().list();
            for (CraftOrder order : all) {
                if (order == null || !inWorld(order)) continue;
                try {
                    arr.add(orderJson(order));
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable t) {
            try {
                GtnhRtsMod.LOG.warn("[CraftOrder] snapshot failed: {}", CraftOrderUtil.brief(t));
            } catch (Throwable ignored) {
            }
        }
        return arr;
    }

    /** statusJson 的对象版：{@code {ok:true, orders:[...], count, now, gateAllowed}}。 */
    public JsonObject taskPlan(String id,int seq) {
        CraftOrder o = CraftOrderStore.get().get(id);
        if (o == null || !inWorld(o)) return fail("当前世界找不到工单");
        for (CraftOrderTask t : o.tasks) if (t.seq == seq && t.cachedPlan != null) {
            JsonObject out = ok();
            out.addProperty("revision", t.planRevision);
            out.add("plan",new com.google.gson.JsonParser().parse(t.cachedPlan));
            return out;
        }
        return fail("该单步没有缓存方案");
    }

    public JsonObject statusObject() {
        JsonObject out = new JsonObject();
        out.addProperty("ok", true);
        JsonArray arr = snapshot();
        out.add("orders", arr);
        out.addProperty("count", arr.size());
        out.addProperty("now", CraftOrder.iso(System.currentTimeMillis()));
        try {
            out.addProperty("gateAllowed", WorkflowGate.get().allows(System.currentTimeMillis()));
        } catch (Throwable ignored) {
        }
        return out;
    }

    // =====================================================================
    //  JSON builders
    // =====================================================================

    /** 工单 → 契约 JSON（含 pointer(int) + pointerTaskId(string) + total/done 便利字段）。 */
    public static JsonObject orderJson(CraftOrder order) {
        JsonObject o = new JsonObject();
        if (order == null) return o;
        int pointer = order.pointerSeq();
        List<CraftOrderTask> tasks = order.tasks == null ? new ArrayList<>() : order.tasks;
        int done = 0;
        JsonArray taskArr = new JsonArray();
        for (CraftOrderTask t : tasks) {
            if (t == null) continue;
            taskArr.add(taskJson(t));
            if (CraftOrderTask.STATE_DONE.equals(t.state) || CraftOrderTask.STATE_SKIPPED.equals(t.state)) done++;
        }
        JsonArray histArr = new JsonArray();
        if (order.history != null) {
            for (CraftOrderHistory h : order.history) {
                if (h != null) histArr.add(historyJson(h));
            }
        }
        o.addProperty("id", CraftOrderUtil.nz(order.id));
        o.addProperty("title", CraftOrderUtil.nz(order.title));
        o.addProperty("targetItemKey", CraftOrderUtil.nz(order.targetItemKey));
        o.addProperty("targetName", CraftOrderUtil.nz(order.targetName));
        o.addProperty("targetCount", order.targetCount);
        o.addProperty("source", order.source);
        o.addProperty("phase", order.phase());
        o.addProperty("quantityMode", order.quantityMode);
        o.addProperty("allowMachines", order.allowMachines);
        o.addProperty("retryAt", order.retryAt);
        JsonArray temporary = new JsonArray();
        for (CraftOrderTask extra : order.temporary) temporary.add(taskJson(extra));
        o.add("temporary", temporary);
        o.addProperty("state", CraftOrderUtil.nz(order.state));
        o.addProperty("pointer", pointer);
        o.addProperty("pointerTaskId", CraftOrderUtil.nz(order.pointerTaskId));
        o.addProperty("total", taskArr.size());
        o.addProperty("done", done);
        o.addProperty("lastError", CraftOrderUtil.nz(order.lastError));
        o.addProperty("createdAt", CraftOrderUtil.nz(order.createdAt));
        o.addProperty("updatedAt", CraftOrderUtil.nz(order.updatedAt));
        o.addProperty("worldKey", CraftOrderUtil.nz(order.worldKey));
        o.add("tasks", taskArr);
        o.add("history", histArr);
        return o;
    }

    public static JsonObject taskJson(CraftOrderTask t) {
        JsonObject o = new JsonObject();
        if (t == null) return o;
        o.addProperty("seq", t.seq);
        o.addProperty("kind", CraftOrderUtil.nz(t.kind));
        o.addProperty("title", CraftOrderUtil.nz(t.title));
        o.addProperty("itemKey", CraftOrderUtil.nz(t.itemKey));
        o.addProperty("itemName", CraftOrderUtil.nz(t.itemName));
        o.addProperty("count", t.count);
        o.addProperty("produced", t.produced);
        o.addProperty("repair", t.repair);
        o.addProperty("retries", t.retries);
        o.addProperty("planRevision", t.planRevision);
        o.addProperty("expectedOutput", t.expectedOutput);
        if (CraftOrderTask.KIND_PLACE.equals(t.kind)) o.addProperty("layoutPlan",t.cachedPlan);
        o.addProperty("refId", t.refId);
        o.addProperty("machineId", CraftOrderUtil.nz(t.machineId));
        o.addProperty("machineName", CraftOrderUtil.nz(t.machineName));
        o.addProperty("minTier", t.minTier);
        o.addProperty("deviceId", CraftOrderUtil.nz(t.deviceId));
        o.addProperty("areaIdentity", CraftOrderUtil.nz(t.areaIdentity));
        o.addProperty("state", CraftOrderUtil.nz(t.state));
        o.addProperty("detail", CraftOrderUtil.nz(t.detail));
        o.addProperty("repaired", t.repaired);
        o.addProperty("origin", CraftOrderUtil.nz(t.origin));
        o.addProperty("createdAt", CraftOrderUtil.nz(t.createdAt));
        return o;
    }

    public static JsonObject historyJson(CraftOrderHistory h) {
        JsonObject o = new JsonObject();
        if (h == null) return o;
        o.addProperty("seq", h.seq);
        o.addProperty("kind", CraftOrderUtil.nz(h.kind));
        o.addProperty("title", CraftOrderUtil.nz(h.title));
        o.addProperty("state", CraftOrderUtil.nz(h.state));
        o.addProperty("detail", CraftOrderUtil.nz(h.detail));
        o.addProperty("at", CraftOrderUtil.nz(h.at));
        return o;
    }

    // =====================================================================
    //  helpers
    // =====================================================================

    private static JsonObject ok() {
        JsonObject o = new JsonObject();
        o.addProperty("ok", true);
        return o;
    }

    private static JsonObject fail(String message) {
        JsonObject o = new JsonObject();
        o.addProperty("ok", false);
        o.addProperty("error", message == null || message.isEmpty() ? "error" : message);
        return o;
    }

    static boolean inWorld(CraftOrder o) {
        Minecraft mc = Minecraft.getMinecraft();
        return mc.theWorld != null && (o.dimension == null || o.dimension == mc.theWorld.provider.dimensionId)
                && o.worldKey != null && !o.worldKey.isEmpty() && !"unknown".equals(o.worldKey)
                && o.worldKey.equals(currentWorldKey());
    }

    private static String currentWorldKey() {
        try {
            Minecraft mc = Minecraft.getMinecraft();
            if (mc != null) {
                String key = BuildOrderStore.currentWorldKey(mc);
                if (key != null && !key.isEmpty()) return key;
            }
        } catch (Throwable ignored) {
        }
        return "unknown";
    }
}
