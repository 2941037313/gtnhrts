package com.gtnhrts;

import net.minecraft.client.Minecraft;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.production.execution.TaskManager;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.production.execution.ProductionRecorder;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;
import java.util.LinkedHashMap;
import java.util.function.Supplier;

/** 主线程只复制事实，世界与任务时间线、故障快照和旧 failures.log 在同一后台线程写入。 */
public final class FailureLog {
    private static volatile BlackBox sink;
    private static boolean warned;
    private static final FaultReports reports = new FaultReports(FaultReports::submit,
            () -> java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime()));
    private static boolean announced;
    private static long displayedReport;
    private static String gregtech = "";

    private FailureLog() {}

    static void configure(Path gameDirectory) {
        if (sink != null) return;
        var box = new BlackBox(LogFolder.path(gameDirectory), 4096,
                message -> GtnhRtsMod.LOG.warn(message));
        Runtime.getRuntime().addShutdownHook(new Thread(box::close, "GTNH-RTS diagnostics shutdown"));
        sink = box;
    }

    public static boolean productionEnabled() {
        return sink != null && recorderConfigured();
    }

    static boolean recorderConfigured() {
        return RtsConfig.productionRecorderEnabled
                && !Boolean.getBoolean("gtnhrts.disableProductionRecorder");
    }

    public static boolean production(ProductionRecorder.Event event) {
        BlackBox box = sink;
        return box != null && box.production(event);
    }

    public static void event(String message) {
        if (sink == null) return;
        sink.event(message);
        reports.event(message);
    }

    public static void resetSession() {
        reports.reset();
        if (sink != null) sink.endWorld();
    }

    public static void startSession(int dimension) {
        reports.reset();
        if (sink != null) sink.startWorld(dimension);
    }

    public static boolean available() { return !FaultReports.ENDPOINT.isBlank(); }
    public static long lastReport() { return reports.lastReport(); }

    public static void setReporting(boolean on) {
        RtsConfig.autoReportFailures = on;
        RtsConfig.save();
        reports.enable(on && available() && sink != null);
        displayedReport = 0;
    }

    public static void announceReporting(Minecraft mc) {
        if (announced || sink == null || !available() || mc.thePlayer == null) return;
        announced = true;
        var gt = cpw.mods.fml.common.Loader.instance().getIndexedModList().get("gregtech");
        if (gt != null) gregtech = gt.getVersion();
        if (!RtsConfig.autoReportFailures) return;
        mc.thePlayer.addChatMessage(new net.minecraft.util.ChatComponentText(RtsI18n.zhEn(
                "[GTNH RTS] 自动报错已开启。故障时向模组维护者发送本单操作、游戏坐标、背包和机器槽位。生产故障还会附上脱敏后的本次生产计划与调度记录。点主面板底栏纸飞机可关闭。",
                "[GTNH RTS] Automatic error reports are on. Failures send task actions, game coordinates, inventory and machine slots to the maintainer. Production failures also include the current plan and scheduling history with identifiers redacted. Click the paper plane in the footer to turn this off.")));
        reports.enable(true);
    }

    /** Local chat history keeps the receipt readable after the overlay closes. */
    public static void showReceipt(Minecraft mc) {
        long id = lastReport();
        if (id == 0 || id == displayedReport || !RtsConfig.autoReportFailures || mc.thePlayer == null) return;
        displayedReport = id;
        String message = id > 0
                ? RtsI18n.zhEn("故障报告 #" + id + " 已发送，反馈时提供这个编号即可。",
                        "Error report #" + id + " sent. Include this number in your feedback.")
                : RtsI18n.zhEn("故障报告未送达，已保留本地日志。", "Error report not delivered. Local log retained.");
        mc.thePlayer.addChatMessage(new net.minecraft.util.ChatComponentText("[GTNH RTS] " + message));
    }

    public static void task(String label) {
        reports.reset();
        reports.event(label);
        if (sink != null) sink.task(label);
    }

    private static String snapshot(Minecraft mc) {
        if (mc == null || mc.thePlayer == null) return "";
        var player = mc.thePlayer;
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < Math.min(36, player.inventory.mainInventory.length); i++)
            item(out, "bag", i, player.inventory.mainInventory[i]);
        item(out, "cursor", 0, player.inventory.getItemStack());
        if (player.openContainer != null) for (Object obj : player.openContainer.inventorySlots) {
            if (obj instanceof net.minecraft.inventory.Slot slot)
                item(out, "window", slot.slotNumber, slot.getStack());
        }
        return out.toString();
    }

    private static void item(StringBuilder out, String group, int index, net.minecraft.item.ItemStack stack) {
        if (stack == null || stack.getItem() == null) return;
        out.append(group).append('[').append(index).append("]=")
            .append(net.minecraft.item.Item.itemRegistry.getNameForObject(stack.getItem())).append('@')
            .append(stack.getItemDamage()).append('x').append(stack.stackSize);
        try {
            if (group.equals("bag") && com.gtnhrts.navigation.world.ToolSet1710.hasGtWear(stack)) {
                int uses = com.gtnhrts.navigation.world.ToolSet1710.remainingCraftUses(stack);
                if (uses >= 0) out.append("(craftUses=").append(uses).append(')');
            }
            if (group.equals("bag") && stack.hasTagCompound() && stack.getTagCompound().hasKey("InfiTool")) {
                var stats = stack.getTagCompound().getCompoundTag("InfiTool");
                out.append("(durability=").append(stats.getInteger("TotalDurability") - stats.getInteger("Damage"))
                        .append('/').append(stats.getInteger("TotalDurability"))
                        .append(",broken=").append(stats.getBoolean("Broken"))
                        .append(",level=").append(stats.getInteger("HarvestLevel")).append(')');
            }
            var fluid = ItemKeyAdapter.getContainedFluid(stack.copy());
            if (fluid != null && fluid.getFluid() != null && fluid.amount > 0) {
                out.append('(').append(fluid.getFluid().getName()).append('=').append(fluid.amount).append("L)");
            }
        } catch (RuntimeException | LinkageError ignored) {
            // A broken container implementation must not discard the rest of the inventory.
        }
        out.append(' ');
    }

    public static String describe(Supplier<String> details) {
        try {
            return details.get();
        } catch (RuntimeException | LinkageError error) {
            return "[诊断信息读取失败 " + error + "]";
        }
    }

    public static void record(Minecraft mc, String type, String context, String reason) {
        record(mc, type, context, reason, null);
    }

    public static void record(Minecraft mc, String type, String context, String reason, Throwable error) {
        record(mc, type, context, reason, error, () -> TaskManager.get().failureContext());
    }

    public static void record(Minecraft mc, String type, String context, String reason, Throwable error,
                              Supplier<String> details) {
        if (sink == null) return;
        try {
            var player = mc == null ? null : mc.thePlayer;
            String location = player == null ? "no player" : "dim=" + player.dimension
                    + " player=(" + (int) Math.floor(player.posX) + "," + (int) Math.floor(player.posY)
                    + "," + (int) Math.floor(player.posZ) + ")";
            if (player != null && player.openContainer != null) {
                location += " container=" + player.openContainer.getClass().getSimpleName()
                        + " window=" + player.openContainer.windowId;
            }
            String trace = "";
            if (error != null) {
                StringWriter buffer = new StringWriter();
                error.printStackTrace(new PrintWriter(buffer));
                trace = buffer.toString();
            }
            var fault = new BlackBox.Fault(type, location, context, reason, trace,
                    describe(details), describe(() -> snapshot(mc)));
            sink.fault(fault);
            if (player != null && RtsConfig.autoReportFailures)
                reports.fault(fault, player.getCommandSenderName(), gregtech,
                        () -> productionEnabled() ? TaskManager.get().productionArchive(type) : null);
        } catch (RuntimeException | LinkageError failure) {
            if (!warned) {
                warned = true;
                GtnhRtsMod.LOG.warn("Cannot write GTNH RTS failure log", failure);
            }
        }
    }

    static final class Sink {
        private final Path folder;
        private final long maxBytes;
        private final LinkedHashMap<String, Long> recent = new LinkedHashMap<>();
        private final ArrayDeque<String> history = new ArrayDeque<>();

        synchronized void event(ZonedDateTime time, String message) {
            if (history.size() == 48) history.removeFirst();
            history.addLast(time.format(DateTimeFormatter.ISO_LOCAL_TIME) + " " + line(message));
        }

        synchronized void reset() {
            history.clear();
            recent.clear();
        }

        Sink(Path folder, long maxBytes) {
            this.folder = folder;
            this.maxBytes = maxBytes;
        }

        private static String line(String text) {
            if (text == null || text.isBlank()) return "-";
            return text.replaceAll("§[0-9a-fA-Fk-oK-OrR]", "").replace('\n', ' ').replace('\r', ' ');
        }

        private Path file(int number) {
            return folder.resolve(number == 0 ? "failures.log" : "failures." + number + ".log");
        }

        synchronized void append(ZonedDateTime time, String type, String location, String context,
                                 String reason, String trace) throws IOException {
            append(time, type, location, context, reason, trace, () -> "");
        }

        synchronized void append(ZonedDateTime time, String type, String location, String context,
                                 String reason, String trace, Supplier<String> details) throws IOException {
            String key = line(type) + " " + line(context) + " | " + line(reason);
            long now = time.toInstant().toEpochMilli();
            Long last = recent.get(key);
            if (last != null && now >= last && now - last < 5000) return;
            var entry = new StringBuilder(time.format(DateTimeFormatter.ISO_OFFSET_DATE_TIME))
                    .append(" GTNH-RTS ").append(Tags.VERSION).append(" ").append(line(location))
                    .append(" | ").append(key).append('\n');
            String detail = describe(details);
            if (detail != null && !detail.isBlank()) entry.append("任务 ").append(detail).append('\n');
            if (!history.isEmpty()) {
                entry.append("最近操作（时间从早到晚）\n");
                for (String event : history) entry.append("  ").append(event).append('\n');
            }
            if (!trace.isEmpty()) entry.append(trace).append('\n');
            byte[] bytes = entry.append('\n').toString().getBytes(StandardCharsets.UTF_8);
            Files.createDirectories(folder);
            if (Files.exists(file(0)) && Files.size(file(0)) + bytes.length > maxBytes) {
                for (int i = 3; i > 0; i--) {
                    if (Files.exists(file(i - 1))) Files.move(file(i - 1), file(i), StandardCopyOption.REPLACE_EXISTING);
                }
            }
            Files.write(file(0), bytes, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            recent.put(key, now);
            if (recent.size() > 64) recent.remove(recent.keySet().iterator().next());
        }
    }
}
