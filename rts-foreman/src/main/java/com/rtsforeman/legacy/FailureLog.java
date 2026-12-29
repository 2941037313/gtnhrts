package com.rtsforeman.legacy;

import net.minecraft.client.Minecraft;
import com.rtsforeman.legacy.production.execution.TaskManager;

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

/** 只在游戏操作失败时写本地诊断，不依赖整合包的 Log4j 级别或 HUD 的文字长度。 */
public final class FailureLog {
    private static Sink sink;
    private static boolean warned;

    private FailureLog() {}

    static void configure(Path gameDirectory) {
        sink = new Sink(gameDirectory.resolve("logs").resolve("gtnhrts"), 8 * 1024 * 1024);
    }

    public static void event(String message) {
        if (sink != null) sink.event(ZonedDateTime.now(), message);
    }

    public static void resetSession() {
        if (sink != null) sink.reset();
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
            sink.append(ZonedDateTime.now(), type, location, context, reason, trace, details);
        } catch (IOException | RuntimeException | LinkageError failure) {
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
