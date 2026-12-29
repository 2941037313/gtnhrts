package com.rtsforeman.legacy.craftorder;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.rtsforeman.legacy.GtnhRtsMod;
import net.minecraft.client.Minecraft;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 合成树工单持久化（docs/2026-12-24-craftorder-contract.md §2）。
 *
 * <p>单例 {@link #get()}；内存中是按 id 保序的 {@link CraftOrder} 表，落盘到
 * {@code <mcDataDir>/config/gtnhrts/craft_orders.json}（headless / 无法取 mcDataDir 时退回
 * 当前工作目录下的 {@code config/gtnhrts/craft_orders.json}）。文件形状：
 * {@code {"version":1,"updatedAt":"...","orders":[CraftOrder...]}}；也接受根直接是数组的旧写法。</p>
 *
 * <p>加载容错：文件不存在 → 空表；单条坏数据跳过；整文件坏掉 → 记日志 + 空表（不抛异常、不覆盖原文件）。
 * 所有方法同步（客户端主线程 + 工具线程都可能访问）。</p>
 */
public final class CraftOrderStore {
    private static final CraftOrderStore INSTANCE = new CraftOrderStore();
    private static final String FILE_NAME = "craft_orders.json";

    // Gson caches reflective fields. Keep those adapters within one ledger
    // operation so hot-reloading an order or task cannot leave stale fields.
    private static Gson ledgerGson() {
        return new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    }

    private final Map<String, CraftOrder> orders = new LinkedHashMap<>();
    private boolean loaded;

    private CraftOrderStore() {}

    public static CraftOrderStore get() {
        return INSTANCE;
    }

    /** 所有工单（按创建/加载顺序的新列表；元素仍是内存对象）。 */
    public synchronized List<CraftOrder> list() {
        ensureLoaded();
        return new ArrayList<>(orders.values());
    }

    public synchronized CraftOrder get(String id) {
        ensureLoaded();
        if (id == null) return null;
        return orders.get(id);
    }

    public boolean insert(CraftOrder order) {
        return insertWithError(order) == null;
    }

    /** 成功返回 null。失败原因随本次写入返回，避免被其他工单的保存结果覆盖。 */
    synchronized String insertWithError(CraftOrder order) {
        ensureLoaded();
        if (orders.containsKey(order.id)) return "工单编号重复";
        CraftOrder.normalize(order);
        orders.put(order.id, order);
        String error = saveLocked();
        if (error != null) orders.remove(order.id);
        return error;
    }

    /** 新增或按 id 替换并立即落盘。 */
    public synchronized void put(CraftOrder order) {
        if (order == null || order.id == null || order.id.isEmpty()) return;
        ensureLoaded();
        try {
            CraftOrder.normalize(order);
        } catch (Throwable ignored) {
        }
        orders.put(order.id, order);
        saveLocked();
    }

    /** 移除并立即落盘；返回是否真的删了。 */
    public synchronized boolean remove(String id) {
        if (id == null) return false;
        ensureLoaded();
        CraftOrder removed = orders.remove(id);
        if (removed == null) return false;
        saveLocked();
        return true;
    }

    /** 丢弃内存缓存、从磁盘重新读（丢弃未落盘的变更）。 */
    public synchronized void reload() {
        loaded = false;
        orders.clear();
        ensureLoaded();
    }

    /** 手动保存（一般不需要：put / remove 已自动保存）。 */
    public synchronized boolean save() {
        ensureLoaded();
        return saveLocked() == null;
    }

    /** 工单文件：{@code <mcDataDir>/config/gtnhrts/craft_orders.json}；headless 退回相对路径。 */
    public File file() {
        try {
            Minecraft mc = Minecraft.getMinecraft();
            if (mc != null && mc.mcDataDir != null) {
                return new File(new File(mc.mcDataDir, "config/gtnhrts"), FILE_NAME);
            }
        } catch (Throwable ignored) {
        }
        return new File(new File("config/gtnhrts"), FILE_NAME);
    }

    private void ensureLoaded() {
        if (loaded) return;
        loaded = true;
        orders.clear();
        try {
            File f = file();
            if (f == null || !f.isFile()) return;
            String text = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
            if (text.trim().isEmpty()) return;
            JsonElement root = new JsonParser().parse(text);
            JsonArray arr = null;
            if (root != null && root.isJsonArray()) {
                arr = root.getAsJsonArray();
            } else if (root != null && root.isJsonObject()) {
                JsonObject obj = root.getAsJsonObject();
                JsonElement list = obj.get("orders");
                if (list != null && list.isJsonArray()) arr = list.getAsJsonArray();
            }
            if (arr == null) return;
            Gson gson = ledgerGson();
            for (JsonElement el : arr) {
                if (el == null || !el.isJsonObject()) continue;
                try {
                    CraftOrder o = gson.fromJson(el, CraftOrder.class);
                    if (o == null || o.id == null || o.id.isEmpty()) continue;
                    CraftOrder.normalize(o);
                    CraftOrderTask step = o.executing();
                    if (CraftOrder.STATE_ACTIVE.equals(o.state) && (o.started ||
                            (step != null && CraftOrderTask.STATE_RUNNING.equals(step.state)))) {
                        o.state = CraftOrder.STATE_PAUSED;
                        o.addHistory(step, o.state, "游戏重载，等待手动继续", System.currentTimeMillis());
                    }
                    if (step != null && CraftOrderTask.STATE_RUNNING.equals(step.state)) step.interrupted = true;
                    orders.put(o.id, o);
                } catch (Throwable bad) {
                    logWarn("skipped unreadable order entry in craft_orders.json", bad);
                }
            }
        } catch (Throwable t) {
            logWarn("failed to load craft_orders.json (using empty list)", t);
        }
    }

    /** 成功返回 null，失败返回保存阶段及异常摘要。 */
    private String saveLocked() {
        String stage = "准备工单目录";
        try {
            File f = file();
            File dir = f.getParentFile();
            if (dir != null && !dir.isDirectory() && !dir.mkdirs()) {
                throw new IOException("cannot create directory " + dir);
            }
            stage = "序列化工单";
            Gson gson = ledgerGson();
            JsonObject root = new JsonObject();
            root.addProperty("version", 1);
            root.addProperty("updatedAt", CraftOrder.iso(System.currentTimeMillis()));
            JsonArray arr = new JsonArray();
            for (CraftOrder o : orders.values()) {
                if (o != null) arr.add(gson.toJsonTree(o));
            }
            root.add("orders", arr);
            String text = gson.toJson(root);
            stage = "写入工单临时文件";
            File tmp = new File(dir, f.getName() + ".tmp");
            Files.write(tmp.toPath(), text.getBytes(StandardCharsets.UTF_8));
            stage = "替换工单文件";
            try {
                Files.move(tmp.toPath(), f.toPath(), StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
            } catch (Throwable atomicUnsupported) {
                Files.move(tmp.toPath(), f.toPath(), StandardCopyOption.REPLACE_EXISTING);
            }
            return null;
        } catch (Throwable t) {
            logWarn("failed to save craft_orders.json (" + stage + ")", t);
            return stage + " · " + CraftOrderUtil.brief(t);
        }
    }

    private static void logWarn(String msg, Throwable t) {
        try {
            GtnhRtsMod.LOG.warn("[CraftOrder] {}: {}", msg, CraftOrderUtil.brief(t));
        } catch (Throwable ignored) {
        }
    }
}
