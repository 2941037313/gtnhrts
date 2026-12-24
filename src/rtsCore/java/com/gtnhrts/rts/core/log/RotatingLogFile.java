package com.gtnhrts.rts.core.log;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

/** Bounded daily numbered log stream with UTC dates, forced appends and failure counters. Never throws. */
public final class RotatingLogFile {
    public static final long DEFAULT_MAX_BYTES = 8L * 1024L * 1024L;
    public static final int DEFAULT_MAX_FILES = 4;
    public static final int MAX_LINE_BYTES = 16 * 1024;
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("yyyyMMdd").withZone(ZoneOffset.UTC);
    private final Path dir;
    private final String prefix;
    private final Clock clock;
    private final LogFileOps ops;
    private final long maxBytes;
    private final int maxFiles;
    private String day;
    private int index;
    private long currentSize;
    private long writeFailures;
    private long droppedLines;

    public RotatingLogFile(Path dir, String prefix, Clock clock, LogFileOps ops) {
        this(dir, prefix, clock, ops, DEFAULT_MAX_BYTES, DEFAULT_MAX_FILES);
    }

    public RotatingLogFile(Path dir, String prefix, Clock clock, LogFileOps ops, long maxBytes, int maxFiles) {
        this.dir = dir;
        this.prefix = prefix;
        this.clock = clock;
        this.ops = ops;
        this.maxBytes = Math.max(1L, Math.min(maxBytes, DEFAULT_MAX_BYTES));
        this.maxFiles = Math.max(1, Math.min(maxFiles, DEFAULT_MAX_FILES));
    }

    private String today() {
        return DAY.format(ZonedDateTime.now(clock.withZone(ZoneOffset.UTC)));
    }

    private Path path(String date, int number) {
        return dir.resolve(prefix + "-" + date + "-" + number + ".jsonl");
    }

    public synchronized void append(String line) {
        if (line == null) {
            droppedLines++;
            return;
        }
        byte[] bytes = (line + "\n").getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_LINE_BYTES) {
            droppedLines++;
            return;
        }
        try {
            String date = today();
            if (day == null || !day.equals(date)) {
                day = date;
                index = 1;
                currentSize = ops.exists(path(day, index)) ? ops.size(path(day, index)) : 0L;
                while (ops.exists(path(day, index)) && currentSize >= maxBytes) {
                    index++;
                    currentSize = ops.exists(path(day, index)) ? ops.size(path(day, index)) : 0L;
                }
            }
            if (currentSize > 0 && currentSize + bytes.length > maxBytes) {
                index++;
                while (ops.exists(path(day, index)) && ops.size(path(day, index)) > 0) {
                    index++;
                }
                currentSize = 0L;
            }
            ops.createDirectories(dir);
            ops.append(path(day, index), bytes);
            currentSize += bytes.length;
            prune();
        } catch (IOException | RuntimeException failure) {
            writeFailures++;
        }
    }

    private void prune() {
        try {
            List<Path> matching = new ArrayList<>();
            for (Path p : ops.list(dir)) {
                String name = p.getFileName().toString();
                if (name.startsWith(prefix + "-") && name.endsWith(".jsonl")) {
                    matching.add(p);
                }
            }
            matching.sort((a, b) -> a.getFileName().toString().compareTo(b.getFileName().toString()));
            while (matching.size() > maxFiles) {
                ops.delete(matching.remove(0));
            }
        } catch (IOException | RuntimeException failure) {
            writeFailures++;
        }
    }

    public synchronized List<Path> files() {
        try {
            List<Path> result = new ArrayList<>();
            for (Path p : ops.list(dir)) {
                String name = p.getFileName().toString();
                if (name.startsWith(prefix + "-") && name.endsWith(".jsonl")) {
                    result.add(p);
                }
            }
            result.sort((a, b) -> a.getFileName().toString().compareTo(b.getFileName().toString()));
            return List.copyOf(result);
        } catch (IOException | RuntimeException failure) {
            return List.of();
        }
    }
    public synchronized long writeFailures() { return writeFailures; }
    public synchronized long droppedLines() { return droppedLines; }
}
