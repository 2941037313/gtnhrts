package com.gtnhrts;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.gtnhrts.production.execution.ProductionRecorder;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryNotEmptyException;
import java.nio.file.Files;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import java.util.zip.GZIPOutputStream;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** Flow-style local world and task timelines. Only values cross the writer boundary. */
final class BlackBox implements AutoCloseable {
    record Fault(String type, String location, String context, String reason, String trace, String details, String snapshot) {}
    private interface Pending {}
    private record Production(ProductionRecorder.Event value) implements Pending {}
    private record Entry(long seq, ZonedDateTime time, String world, String task, String kind, String message, Fault fault) implements Pending {}
    private record Line(long sequence, String time, String world, String task, String kind, String message) {}
    private static final DateTimeFormatter NAME = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmssSSS");
    private static final Gson JSON = new GsonBuilder().disableHtmlEscaping().create();
    private final ArrayBlockingQueue<Pending> inbox;
    private final AtomicLong lost = new AtomicLong();
    private final Path root;
    private final FailureLog.Sink legacy;
    private final Consumer<String> warn;
    private final Thread worker;
    private volatile boolean closing;
    private long seq;
    private String world, task, label;
    private boolean warned;

    BlackBox(Path root, int capacity, Consumer<String> warn) {
        this.root = root;
        this.legacy = new FailureLog.Sink(root, 8 * 1024 * 1024);
        this.warn = warn;
        inbox = new ArrayBlockingQueue<>(capacity);
        worker = new Thread(this::drain, "GTNH-RTS local diagnostics");
        worker.setDaemon(true);
        worker.start();
    }

    private String id() { return NAME.format(ZonedDateTime.now()) + "_" + UUID.randomUUID(); }

    synchronized void startWorld(int dimension) {
        endWorld();
        world = id();
        offer("WORLD_OPEN", "dim=" + dimension, null);
    }

    synchronized void task(String next) {
        if (world == null) return;
        if (task != null) offer("TASK_CLOSE", label, null);
        task = next == null ? null : id();
        label = next;
        if (task != null) offer("TASK_OPEN", label, null);
    }

    synchronized void endWorld() {
        if (world == null) return;
        task(null);
        offer("WORLD_CLOSE", "结束世界会话", null);
        world = null;
    }

    synchronized void event(String text) { offer("TRACE", text, null); }
    synchronized void fault(Fault value) { offer("FAULT", value.type + " " + value.reason, value); }

    // Separate sequence space. A production event must not create a gap in timeline.jsonl.
    synchronized boolean production(ProductionRecorder.Event value) {
        if (closing) return false;
        if (inbox.offer(new Production(value))) return true;
        gap();
        return false;
    }

    private void offer(String kind, String message, Fault fault) {
        if (closing) return;
        if (!inbox.offer(new Entry(++seq, ZonedDateTime.now(), world, task, kind, message, fault))) gap();
    }

    private void gap() {
        if (lost.incrementAndGet() == 1) warn.accept("本地诊断记录有缺口，请检查队列或磁盘。");
    }

    private void drain() {
        while (!closing || !inbox.isEmpty()) {
            try {
                Pending e = inbox.poll(150, TimeUnit.MILLISECONDS);
                if (e != null) {
                    long missing = lost.getAndSet(0);
                    if (missing > 0) writeGap(missing);
                    if (e instanceof Production event) writeProduction(event.value());
                    else write((Entry) e);
                }
            } catch (InterruptedException stop) {
                Thread.currentThread().interrupt();
                break;
            } catch (IOException | RuntimeException failure) {
                gap();
                if (!warned) {
                    warned = true;
                    warn.accept("无法写入 RTS 黑匣子 " + failure.getClass().getSimpleName());
                }
            }
        }
        long missing = lost.getAndSet(0);
        if (missing > 0) try { writeGap(missing); }
        catch (IOException error) { warn.accept("诊断结束时仍有 " + missing + " 条未写入"); }
    }

    private void writeProduction(ProductionRecorder.Event event) throws IOException {
        Files.createDirectories(root);
        if (!plainDirectory(root)) throw new IOException("Unsafe diagnostics directory");
        Path production = directory(root, "production");
        Path order = production.resolve(event.order().toString());
        Path dir = order.resolve(event.run().toString());
        if (event.file() == ProductionRecorder.File.METADATA) {
            directory(production, event.order().toString());
            directory(order, event.run().toString());
        } else if (!plainDirectory(order) || !plainDirectory(dir)
                || !Files.isRegularFile(dir.resolve("metadata.json"), NOFOLLOW_LINKS)) {
            // A parked order may resume after its run has rotated out. Never recreate an orphan.
            return;
        }
        if (event.file() == ProductionRecorder.File.CHECKPOINT) directory(dir, "checkpoints");
        Path path = dir.resolve(event.file().path(event.sequence()));
        if (path.toString().endsWith(".jsonl")) {
            Files.writeString(path, JSON.toJson(event) + "\n", StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND, NOFOLLOW_LINKS);
            return;
        }
        try (var stream = Files.newOutputStream(path, StandardOpenOption.CREATE_NEW, NOFOLLOW_LINKS);
             var writer = new java.io.OutputStreamWriter(path.toString().endsWith(".gz")
                     ? new GZIPOutputStream(stream) : stream, StandardCharsets.UTF_8)) {
            JSON.toJson(event, writer);
        }
        if (event.file() == ProductionRecorder.File.METADATA) pruneProduction(production, dir);
    }

    private static Path directory(Path parent, String name) throws IOException {
        Path path = parent.resolve(name);
        if (Files.notExists(path, NOFOLLOW_LINKS)) Files.createDirectory(path);
        if (!plainDirectory(path)) throw new IOException("Unsafe production directory");
        return path;
    }

    private static boolean plainDirectory(Path path) throws IOException {
        if (!Files.isDirectory(path, NOFOLLOW_LINKS)) return false;
        // Windows junctions may be reported as both directories and reparse points.
        return !Files.readAttributes(path, BasicFileAttributes.class, NOFOLLOW_LINKS).isOther();
    }

    private static final Pattern UUID_NAME = Pattern.compile("[a-f0-9]{8}-(?:[a-f0-9]{4}-){3}[a-f0-9]{12}");
    private record Run(Path dir, FileTime opened) {}

    private static boolean generatedDirectory(Path path) throws IOException {
        return UUID_NAME.matcher(path.getFileName().toString()).matches() && plainDirectory(path);
    }

    private static void pruneProduction(Path production, Path current) throws IOException {
        var previous = new ArrayList<Run>();
        try (var orders = Files.list(production)) {
            for (Path order : orders.toList()) {
                if (!generatedDirectory(order)) continue;
                try (var runs = Files.list(order)) {
                    for (Path run : runs.toList()) {
                        if (run.equals(current) || !generatedDirectory(run)) continue;
                        Path marker = run.resolve("metadata.json");
                        if (isProductionMarker(marker, order, run))
                            previous.add(new Run(run, Files.getLastModifiedTime(marker, NOFOLLOW_LINKS)));
                    }
                }
            }
        }
        previous.sort(Comparator.comparing(Run::opened).reversed());
        for (int i = 19; i < previous.size(); i++) {
            Path run = previous.get(i).dir();
            if (!plainDirectory(run.getParent()) || !plainDirectory(run)) continue;
            Path checkpoints = run.resolve("checkpoints");
            if (plainDirectory(checkpoints)) {
                try (var files = Files.list(checkpoints)) {
                    for (Path file : files.toList()) {
                        if (file.getFileName().toString().matches("[0-9]+[.]json[.]gz")) removeFile(file);
                    }
                }
                removeEmpty(checkpoints);
            }
            for (var file : ProductionRecorder.File.values()) {
                if (file != ProductionRecorder.File.CHECKPOINT && file != ProductionRecorder.File.METADATA)
                    removeFile(run.resolve(file.path(0)));
            }
            removeFile(run.resolve("metadata.json"));
            removeEmpty(run);
            removeEmpty(run.getParent());
        }
    }

    private static boolean isProductionMarker(Path marker, Path order, Path run) throws IOException {
        if (!Files.isRegularFile(marker, NOFOLLOW_LINKS)) return false;
        // The writer starts every metadata event with its two UUIDs. Ignore unrelated UUID folders.
        String prefix = "{\"order\":\"" + order.getFileName() + "\",\"run\":\"" + run.getFileName() + "\"";
        try (var input = Files.newInputStream(marker, NOFOLLOW_LINKS)) {
            return prefix.equals(new String(input.readNBytes(prefix.length()), StandardCharsets.US_ASCII));
        }
    }

    private static void removeFile(Path path) throws IOException {
        if (Files.isRegularFile(path, NOFOLLOW_LINKS)) Files.deleteIfExists(path);
    }

    private static void removeEmpty(Path path) throws IOException {
        try {
            if (plainDirectory(path)) Files.deleteIfExists(path);
        } catch (DirectoryNotEmptyException keepUserFiles) {
            // A foreign file, link or another run still belongs here.
        }
    }

    private void writeGap(long count) throws IOException {
        append(root.resolve("gaps.log"), ZonedDateTime.now() + " missing=" + count);
    }

    private void write(Entry e) throws IOException {
        if ("WORLD_OPEN".equals(e.kind)) legacy.reset();
        if (e.fault != null) {
            Fault f = e.fault;
            legacy.append(e.time, f.type, f.location, f.context, f.reason, f.trace, f::details);
        } else legacy.event(e.time, e.message);
        if (e.world == null) return;
        String json = JSON.toJson(new Line(e.seq, e.time.toString(), e.world, e.task, e.kind, e.message));
        Path dir = root.resolve("world-sessions").resolve(e.world);
        append(dir.resolve("timeline.jsonl"), json);
        if (e.task != null) {
            dir = root.resolve("sessions").resolve(e.task);
            append(dir.resolve("timeline.jsonl"), json);
            if ("TASK_OPEN".equals(e.kind)) append(dir.resolve("summary.md"), "# " + e.message + "\n世界会话 " + e.world);
            if ("TASK_CLOSE".equals(e.kind)) append(dir.resolve("summary.md"), "记录结束 " + e.time);
        }
        if (e.fault != null) {
            append(dir.resolve("summary.md"), "- " + e.time + " " + e.message + " " + e.fault.location);
            Path snapshot = dir.resolve("snapshots").resolve(e.seq + ".json.gz");
            Files.createDirectories(snapshot.getParent());
            try (GZIPOutputStream zip = new GZIPOutputStream(Files.newOutputStream(snapshot))) {
                zip.write(JSON.toJson(e.fault).getBytes(StandardCharsets.UTF_8));
            }
        }
        if ("WORLD_OPEN".equals(e.kind) || "TASK_OPEN".equals(e.kind)) prune(dir);
    }

    private static void append(Path path, String value) throws IOException {
        Files.createDirectories(path.getParent());
        Files.writeString(path, value + "\n", StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
    }

    /** Only touch this writer's generated files. Never follow links into other user directories. */
    private void prune(Path current) throws IOException {
        try (var paths = Files.list(current.getParent())) {
            for (Path old : paths.filter(p -> !p.equals(current) && p.getFileName().toString()
                    .matches("[0-9]{8}_[0-9]{9}_[0-9a-f-]{36}"))
                    .filter(p -> Files.isDirectory(p, java.nio.file.LinkOption.NOFOLLOW_LINKS))
                    .sorted(Comparator.reverseOrder()).skip(19).toList()) {
                Path snapshots = old.resolve("snapshots");
                if (Files.isDirectory(snapshots, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                    try (var files = Files.list(snapshots)) {
                        for (Path file : files.filter(p -> p.getFileName().toString().matches("[0-9]+[.]json[.]gz")).toList())
                            Files.deleteIfExists(file);
                    }
                    Files.deleteIfExists(snapshots);
                }
                Files.deleteIfExists(old.resolve("timeline.jsonl"));
                Files.deleteIfExists(old.resolve("summary.md"));
                Files.deleteIfExists(old);
            }
        }
    }

    @Override public void close() {
        synchronized (this) {
            if (closing) return;
            endWorld();
            closing = true;
        }
        try { worker.join(3000); }
        catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
        if (worker.isAlive()) warn.accept("黑匣子未完全写入，仍有 " + inbox.size() + " 条待处理");
    }
}
