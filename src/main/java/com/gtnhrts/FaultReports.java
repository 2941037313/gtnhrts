package com.gtnhrts;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParser;
import com.gtnhrts.production.execution.ProductionRecorder.Archive;

import javax.net.ssl.HttpsURLConnection;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/** Sends bounded, current-task diagnostics. Never opens a log file or reads game objects off-thread. */
final class FaultReports {
    static final String ENDPOINT = "https://reports.ninchan.asia/v1/reports";
    static final int MAX_BYTES = 48 * 1024;
    private static final Gson JSON = new GsonBuilder().disableHtmlEscaping().create();
    private static final Set<String> TYPES = Set.of("合成规划", "合成执行", "合成异常", "合成连续重试", "合成暂停",
            "存仓卡顿", "存仓重复空转", "等待排液容器", "物品操作待核对", "无法确认光标来源", "点击异常",
            "寻路", "回收", "检查库存", "取物", "存仓", "装填", "管道连接", "拆除", "使用物品",
            "多方块建造", "投影建造", "区域拆除", "挖矿", "挖矿异常", "养蜂", "作物杂交");
    static final Pattern EXCLUDED = Pattern.compile(
            "(?i)https?://|[/\\\\]{2}|[a-z]:\\\\|/(?:home|users|var|tmp|mnt|opt)/|"
            + "token|password|api[_ -]?key|secret|authorization|cookie|bearer\\s|sessionid|"
            + "server(?:ip|address)?\\s*[=:]|chat\\s*[=:]|\\bNBT\\b|\\{(?:[^}]*:)|"
            + "\\S{1,64}@\\S{1,150}\\.[a-z]{2,}\\b|(?:\\d{1,3}\\.){3}\\d{1,3}\\b|\\b[0-9a-f]{0,4}::[0-9a-f]+\\b|"
            + "(?:[0-9a-f]{1,4}:){3,}|\\.(?:net|com|org|cn|io|cc|gg|xyz|me|dev|top|local)\\b");
    static final Pattern IDENTIFIER = Pattern.compile(
            "(?i)[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}|[0-9a-f]{32,}");
    private static final Pattern FRAME = Pattern.compile("\\s*at com\\.gtnhrts\\.[\\w$<>.]+\\([\\w$.]+(?::\\d+)?\\)");
    private static final Pattern SLOT = Pattern.compile(
            "(?:bag|cursor|window)\\[\\d+]=[\\w.:-]+@-?\\d+x-?\\d+(?:\\([\\w.:-]+=\\d+L\\))?");
    private final ArrayDeque<String> actions = new ArrayDeque<>();
    private final Map<String, Long> seen = new LinkedHashMap<>();
    private final ArrayDeque<Long> recent = new ArrayDeque<>();
    private final ThreadPoolExecutor worker = new ThreadPoolExecutor(0, 1, 30, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(4), job -> {
                Thread thread = new Thread(job, "GTNH-RTS fault reports");
                thread.setDaemon(true);
                return thread;
            }, new ThreadPoolExecutor.DiscardPolicy());
    private final Sender sender;
    private final LongSupplier clock;
    private long start;
    private volatile long generation;
    private volatile boolean enabled;
    private volatile long lastReport;

    interface Sender { long send(byte[] body) throws IOException; }

    FaultReports(Sender sender, LongSupplier clock) {
        this.sender = sender;
        this.clock = clock;
    }

    synchronized void enable(boolean value) {
        if (enabled == value) return;
        enabled = value;
        generation++;
        worker.getQueue().clear();
        reset();
        lastReport = 0;
    }

    synchronized void reset() {
        actions.clear();
        start = clock.getAsLong();
    }

    synchronized void event(String line) {
        if (!enabled || line == null || line.isBlank()) return;
        if (actions.size() == 48) actions.removeFirst();
        actions.addLast("+" + (clock.getAsLong() - start) + "ms " + head(line, 640));
    }

    long lastReport() { return lastReport; }

    void fault(BlackBox.Fault fault, String player, String gtVersion) {
        fault(fault, player, gtVersion, () -> null);
    }

    synchronized void fault(BlackBox.Fault fault, String player, String gtVersion, Supplier<Archive> source) {
        if (!enabled || !TYPES.contains(fault.type())) return;
        // Keep safety notices in the local history. Never suppress a transfer under review or an exception.
        if (fault.trace().isBlank() && (fault.type().equals("取物") || fault.type().equals("拆除")
                || fault.type().equals("区域拆除") || fault.type().equals("挖矿"))
                && fault.reason() != null && (fault.reason().contains("已拦截防误拆周围方块")
                || fault.reason().contains("blocked to protect adjacent blocks")
                || fault.reason().contains("左键有秒破抽屉的风险")
                || fault.reason().contains("Left-click could break the drawer instantly"))) return;
        long now = clock.getAsLong();
        while (!recent.isEmpty() && now - recent.peekFirst() >= 60_000) recent.removeFirst();
        if (recent.size() >= 6) return;
        seen.values().removeIf(time -> now - time >= 600_000);
        String key = fault.type() + "|" + head(fault.reason(), 256) + "|" + head(fault.context(), 48);
        if (seen.putIfAbsent(key, now) != null) return;
        recent.addLast(now);
        String events = String.join("\n", actions);
        // Resolve the job now. Only detached values cross the executor boundary.
        Archive archive = capture(source);
        long active = generation;
        worker.execute(() -> {
            if (active != generation) return;
            long result;
            try {
                byte[] body = encode(fault, player, gtVersion, events, archive);
                if (active != generation) return;
                result = sender.send(body);
            } catch (RuntimeException | IOException | LinkageError ignored) {
                // Local diagnostics remain available. Never recurse into the failure handler.
                result = -1;
            }
            synchronized (this) {
                if (active == generation) lastReport = result;
            }
        });
    }

    private static Archive capture(Supplier<Archive> source) {
        try {
            return source.get();
        } catch (RuntimeException | LinkageError ignored) {
            return null;
        }
    }

    private static String head(String text, int limit) {
        if (text == null) return "";
        if (text.length() <= limit) return text;
        if (Character.isHighSurrogate(text.charAt(limit - 1))) --limit;
        return text.substring(0, limit);
    }

    private static String clean(String text, String player, int limit) {
        StringBuilder out = new StringBuilder();
        for (String line : head(text, 36_000).split("\\R")) {
            if (EXCLUDED.matcher(line).find()) continue;
            if (player != null && !player.isEmpty()) line = line.replace(player, "[player]");
            line = IDENTIFIER.matcher(line).replaceAll("[id]");
            if (!out.isEmpty()) out.append('\n');
            out.append(line);
            if (out.length() >= limit) break;
        }
        return head(out.toString(), limit);
    }

    // An excluded line is never copied, even in part. Only emit fixed diagnostic categories.
    static String category(String reason) {
        if (reason == null) return "";
        // “未确认属于本批”限定的是 GT 上次的提示，不能据此推断物品点击未成交。
        if (reason.contains("已检查输出，未见新产物") || reason.contains("Output checked, no new product"))
            return "机器输出未收齐";
        if (reason.contains("光标")) return "光标归位未确认";
        if (reason.contains("重同步") || reason.contains("服务器纠正")) return "服务器纠正了物品转移";
        if (reason.contains("窗口") || reason.contains("关窗") || reason.contains("界面关闭")) return "交互窗口变化";
        if (reason.contains("余液") || reason.contains("供液")) return "机器供液或余液待核对";
        if (reason.contains("电路")) return "机器电路未同步";
        if (reason.contains("回执") || reason.contains("未确认")) return "物品转移未确认";
        if (reason.contains("控制器") || reason.contains("空访")) return "控制器状态待核对";
        if (reason.contains("输出") || reason.contains("收货")) return "机器输出未收齐";
        if (reason.contains("寻路") || reason.contains("无法到达")) return "目标不可达";
        if (reason.contains("空位") || reason.contains("腾位")) return "背包空间不足";
        if (reason.contains("缺料") || reason.contains("原料")) return "取料未完成";
        return "";
    }

    static byte[] encode(BlackBox.Fault f, String player, String gtVersion, String events) {
        return encode(f, player, gtVersion, events, null);
    }

    static byte[] encode(BlackBox.Fault f, String player, String gtVersion, String events, Archive archive) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("schema", 1);
        data.put("version", head(Tags.VERSION, 64));
        data.put("gregtech", head(gtVersion, 64));
        data.put("type", f.type());
        String reason = clean(f.reason(), player, 768);
        if (f.reason() != null && EXCLUDED.matcher(f.reason()).find()) {
            String category = category(f.reason());
            if (!category.isEmpty()) reason = head(category + "\n" + reason, 768);
        }
        if (reason.isBlank() && "合成执行".equals(f.type()) && f.context() != null) {
            // 仅从固定的动作类型生成分类，杜绝把被过滤的原始报错或玩家输入带回来。
            String context = f.context();
            if (context.contains("action=MultiblockProcessAction")) reason = "多方块加工中断";
            else if (context.contains("action=MachineProcessAction")) reason = "单机加工中断";
            else if (context.contains("action=ProductionLineAction")) reason = "产线收发中断";
            else if (context.contains("action=StorageFetchAction")) reason = "仓储取料中断";
        }
        data.put("reason", reason.isBlank() ? f.type() : reason);
        data.put("location", clean(f.location(), player, 256));
        data.put("context", clean(f.context(), player, 1024));
        StringBuilder trace = new StringBuilder();
        for (String line : head(f.trace(), 24_000).split("\\R")) {
            if (FRAME.matcher(line).matches()) trace.append(line.strip()).append('\n');
            if (trace.length() >= 2400) break;
        }
        data.put("trace", head(trace.toString(), 2400));
        StringBuilder inventory = new StringBuilder();
        for (String slot : head(f.snapshot(), 16_000).split(" ")) {
            if (SLOT.matcher(slot).matches()) inventory.append(slot).append('\n');
            if (inventory.length() >= 12000) break;
        }
        data.put("inventory", head(inventory.toString(), 12000));
        data.put("details", clean(f.details(), player, 12000));
        String history = clean(events, player, 36_000);
        data.put("events", history.substring(Math.max(0, history.length() - 12000)));
        byte[] body = JSON.toJson(data).getBytes(StandardCharsets.UTF_8);
        // Preserve the most recent events and the bag/cursor before trimming window slots.
        for (int cap = 6000; body.length > MAX_BYTES && cap >= 750; cap /= 2) {
            data.put("events", history.substring(Math.max(0, history.length() - cap)));
            data.put("details", head((String) data.get("details"), cap));
            if (cap <= 1500) data.put("inventory", head(inventory.toString(), 6000));
            body = JSON.toJson(data).getBytes(StandardCharsets.UTF_8);
        }
        if (body.length > MAX_BYTES) throw new IllegalArgumentException("Report too large");
        if (archive != null) {
            try {
                String encoded = ReportArchive.encode(archive, player);
                if (encoded != null) {
                    data.put("schema", 2);
                    data.put("archive", encoded);
                    return JSON.toJson(data).getBytes(StandardCharsets.UTF_8);
                }
            } catch (IOException | RuntimeException | LinkageError ignored) {
                // The already encoded schema 1 report remains deliverable.
            }
        }
        return body;
    }

    static long submit(byte[] body) throws IOException {
        var conn = (HttpsURLConnection) URI.create(ENDPOINT).toURL().openConnection();
        try {
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(4500);
            conn.setReadTimeout(6500);
            conn.setUseCaches(false);
            conn.setRequestMethod("POST");
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            conn.setRequestProperty("User-Agent", "GTNH-RTS");
            conn.setDoOutput(true);
            conn.setFixedLengthStreamingMode(body.length);
            try (var out = conn.getOutputStream()) { out.write(body); }
            if (conn.getResponseCode() != 201) return -1;
            try (var input = conn.getInputStream()) {
                String reply = new String(input.readNBytes(128), StandardCharsets.UTF_8);
                long id = new JsonParser().parse(reply).getAsJsonObject().get("id").getAsLong();
                return id > 0 ? id : -1;
            }
        } finally {
            conn.disconnect();
        }
    }
}
