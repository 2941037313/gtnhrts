package com.gtnhrts;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.ZonedDateTime;

import static org.junit.jupiter.api.Assertions.*;

class FailureLogTest {
    @TempDir Path root;
    private final ZonedDateTime start = ZonedDateTime.parse("2026-12-21T21:39:46+08:00");

    @Test void footerOpensTheRecorderDirectoryOffThreadEvenWithoutReporting() throws Exception {
        var events = new java.util.ArrayList<String>();
        Runnable open = () -> events.add("folder");
        var buttons = LogFolder.clicks(() -> events.add("toggle"), open);
        buttons.accept(0);
        buttons.accept(1);
        buttons.accept(2);
        LogFolder.clicks(null, open).accept(0);
        LogFolder.clicks(null, open).accept(1);
        assertEquals(java.util.List.of("toggle", "folder", "folder"), events);
        var caller = Thread.currentThread();
        var game = root.resolve("中文 实例");
        var expected = game.resolve("logs/gtnhrts");
        assertEquals(expected, LogFolder.open(game, folder -> {
            assertNotSame(caller, Thread.currentThread());
            assertTrue(Files.isDirectory(folder));
        }).get());
        assertThrows(java.util.concurrent.ExecutionException.class, () ->
                LogFolder.open(game, folder -> { throw new java.io.IOException(); }).get());
    }

    @Test void fullMessageIsReadableEvenWhenHudIsShortened() throws Exception {
        Path folder = root.resolve("logs/gtnhrts");
        var sink = new FailureLog.Sink(folder, 65536);
        assertFalse(Files.exists(folder));
        String reason = "熔融聚乙烯 " + "检查余液".repeat(80) + " 144 L";
        sink.append(start, "合成执行", "dim=0", "stage=3 target=(1,2,3)", "§c" + reason, "");
        String contents = Files.readString(folder.resolve("failures.log"));
        assertTrue(contents.contains(reason));
        assertTrue(contents.contains("dim=0"));
        assertTrue(contents.contains("stage=3 target=(1,2,3)"));
        assertFalse(contents.contains("§c"));
    }

    @Test void avoidsRepeatedFailuresButKeepsDifferentGoalsAndLaterRetries() throws Exception {
        var sink = new FailureLog.Sink(root, 65536);
        for (int t : new int[]{0, 1, 2, 5}) {
            sink.append(start.plusSeconds(t), "寻路", "dim=0", "goal=1", "No path", "");
        }
        sink.append(start.plusSeconds(6), "寻路", "dim=0", "goal=2", "No path", "");
        assertEquals(3, Files.readAllLines(root.resolve("failures.log")).stream()
                .filter(line -> line.contains("No path")).count());
    }

    @Test void recordsOnlyRecentActionsAndOnlyOnFailure() throws Exception {
        var sink = new FailureLog.Sink(root, 65536);
        for (int i = 0; i < 50; i++) sink.event(start.plusSeconds(i), "操作#" + i + "号");
        assertFalse(Files.exists(root.resolve("failures.log")));
        sink.append(start.plusMinutes(1), "寻路", "dim=-1", "from=(1,2,3) to=(4,5,6)", "受阻", "",
                () -> "挖矿\n目标矿脉");
        String record = Files.readString(root.resolve("failures.log"));
        assertTrue(record.contains("挖矿\n目标矿脉"));
        assertTrue(record.contains("from=(1,2,3) to=(4,5,6)"));
        assertFalse(record.contains("操作#1号"));
        assertTrue(record.indexOf("操作#2号") > 0);
        assertTrue(record.indexOf("操作#49号") > record.indexOf("操作#2号"));
        sink.reset();
        sink.append(start.plusMinutes(1), "寻路", "dim=-1", "from=(1,2,3) to=(4,5,6)", "受阻", "",
                () -> "自动合成");
        String next = Files.readString(root.resolve("failures.log")).substring(record.length());
        assertTrue(next.contains("自动合成"));
        assertFalse(next.contains("操作#"));
    }

    @Test void diagnosticFailureDoesNotHideTheOriginalExceptionOrRunForDuplicates() throws Exception {
        var sink = new FailureLog.Sink(root, 65536);
        sink.append(start, "合成", "dim=0", "order=1", "缺少材料", "trace",
                () -> { throw new IllegalStateException("missing context"); });
        sink.append(start, "合成", "dim=0", "order=1", "缺少材料", "trace",
                () -> fail("重复记录不应再次展开配方树"));
        String text = Files.readString(root.resolve("failures.log"));
        assertTrue(text.contains("缺少材料"));
        assertTrue(text.contains("missing context"));
        assertTrue(text.contains("trace"));
    }

    @Test void rotatesFilesAndKeepsTheExceptionTrace() throws Exception {
        var sink = new FailureLog.Sink(root, 1);
        for (int n = 0; n < 7; n++) {
            sink.append(start.plusSeconds(n), "寻路", "dim=0", "goal=" + n, "error", "stack " + n + "\n");
        }
        try (var files = Files.list(root)) {
            assertEquals(4, files.count());
        }
        assertTrue(Files.readString(root.resolve("failures.log")).contains("stack 6"));
        assertTrue(Files.readString(root.resolve("failures.3.log")).contains("stack 3"));
    }

    @Test void storageDepositDiagnosticDetailIncludesModeContextItemsAndOpenState() {
        var deposit = new com.gtnhrts.production.execution.actions.StorageDepositAction(
                new com.gtnhrts.world.BlockPos3(46, 128, 14), java.util.Collections.emptySet(), 6)
                .withDiagnosticContext("触发=杂物腾槽 空槽=2/6 候选=[铁锭×64[槽10]]");
        String detail = deposit.diagnosticDetail();
        assertTrue(detail.contains("chest=(46, 128, 14)"));
        assertTrue(detail.contains("模式=背包溢出腾槽"));
        assertTrue(detail.contains("已存=[]"));
        assertTrue(detail.contains("尝试=[]"));
        assertTrue(detail.contains("被拒=[]"));
        assertTrue(detail.contains("无空间=[]"));
        assertTrue(detail.contains("触发=杂物腾槽 空槽=2/6 候选=[铁锭×64[槽10]]"));
        assertTrue(detail.contains("打开 "));
    }
}
