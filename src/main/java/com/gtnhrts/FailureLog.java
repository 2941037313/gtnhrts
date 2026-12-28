package com.gtnhrts;

import net.minecraft.client.Minecraft;
import com.gtnhrts.production.execution.TaskManager;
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

    private FailureLog() {}

    static void configure(Path gameDirectory) {
        if (sink != null) return;
        var box = new BlackBox(gameDirectory.resolve("logs").resolve("gtnhrts"), 4096,
                message -> GtnhRtsMod.LOG.warn(message));
        Runtime.getRuntime().addShutdownHook(new Thread(box::close, "GTNH-RTS diagnostics shutdown"));
        sink = box;
    }

    public static boolean productionEnabled() {
        return sink != null && RtsConfig.productionRecorderEnabled
                && !Boolean.getBoolean("gtnhrts.disableProductionRecorder");
    }

    public static boolean production(ProductionRecorder.Event event) {
        BlackBox box = sink;
        return box != null && box.production(event);
    }

    public static void event(String message) {
        if (sink != null) sink.event(message);
    }

    public static void resetSession() {
        if (sink != null) sink.endWorld();
    }

    public static void startSession(int dimension) {
        if (sink != null) sink.startWorld(dimension);
    }

    public static void task(String label) {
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
            .append(stack.getItemDamage()).append('x').append(stack.stackSize).append(' ');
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
            sink.fault(new BlackBox.Fault(type, location, context, reason, trace,
                    describe(details), describe(() -> snapshot(mc))));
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
