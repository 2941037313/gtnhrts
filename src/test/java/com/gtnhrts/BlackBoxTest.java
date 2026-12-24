package com.gtnhrts;

import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.GZIPInputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class BlackBoxTest {
    @TempDir Path dir;

    private Path only(Path root) throws IOException {
        try (var list = Files.list(root)) {
            var paths = list.toList();
            assertEquals(1, paths.size());
            return paths.get(0);
        }
    }

    @Test void worldAndTaskHaveOrderedLocalArchivesWithCompressedFailureEvidence() throws Exception {
        List<String> warnings = new ArrayList<>();
        try (var box = new BlackBox(dir, 32, warnings::add)) {
            box.startWorld(-1);
            box.event("预览");
            box.task("取物");
            box.event("CLICK_PENDING");
            box.fault(new BlackBox.Fault("仓储", "dim=-1", "window=7", "未收到回执", "", "点取", "bag[10]=iron"));
            box.task(null);
            box.event("操作结束");
        }
        assertTrue(warnings.isEmpty());
        Path task = only(dir.resolve("sessions"));
        var lines = Files.readAllLines(only(dir.resolve("world-sessions")).resolve("timeline.jsonl"));
        assertEquals(8, lines.size());
        for (int i = 0; i < lines.size(); i++)
            assertEquals(i + 1, new JsonParser().parse(lines.get(i)).getAsJsonObject().get("sequence").getAsInt());
        assertEquals(lines.subList(2, 6), Files.readAllLines(task.resolve("timeline.jsonl")));
        assertTrue(Files.readString(task.resolve("summary.md")).contains("未收到回执"));
        assertTrue(Files.readString(dir.resolve("failures.log")).contains("CLICK_PENDING"));
        try (var gz = new GZIPInputStream(Files.newInputStream(only(task.resolve("snapshots"))))) {
            assertTrue(new String(gz.readAllBytes(), StandardCharsets.UTF_8).contains("bag[10]=iron"));
        }
    }

    @Test void repeatedTaskNamesAndReconnectionsHaveSeparateTimelines() throws Exception {
        try (var box = new BlackBox(dir, 32, message -> fail(message))) {
            box.startWorld(0);
            box.task("same");
            box.event("first");
            box.task("same");
            box.event("second");
            box.startWorld(0);
            box.event("reconnected");
        }
        try (var worlds = Files.list(dir.resolve("world-sessions"))) {
            assertEquals(2, worlds.count());
        }
        try (var tasks = Files.list(dir.resolve("sessions"))) {
            var all = tasks.toList();
            assertEquals(2, all.size());
            for (Path task : all) {
                var content = Files.readString(task.resolve("timeline.jsonl"));
                assertTrue(content.contains("first") ^ content.contains("second"));
                assertFalse(content.contains("reconnected"));
            }
        }
    }

    @Test void storageFailureWarnsWithoutThrowingOnGameThread() throws Exception {
        var warnings = new ArrayList<String>();
        try (var box = new BlackBox(Files.createFile(dir.resolve("blocked")), 8, warnings::add)) {
            box.startWorld(1);
            box.event("交易");
        }
        assertFalse(warnings.isEmpty());
    }
}
