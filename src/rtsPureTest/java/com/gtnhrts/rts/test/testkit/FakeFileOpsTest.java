package com.gtnhrts.rts.test.testkit;

import static org.junit.jupiter.api.Assertions.*;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
final class FakeFileOpsTest {
    @Test void memoryFilesAreNormalizedIsolatedAndFaultInjectable() throws Exception {
        FaultInjector injector = new FaultInjector();
        FakeFileOps ops = new FakeFileOps(injector);
        Path dir = Path.of("mem").resolve("dir").resolve("..").resolve("root");
        Path a = dir.resolve("a.txt");
        ops.createDirectories(dir);
        ops.writeNew(a, "one".getBytes(StandardCharsets.UTF_8));
        assertTrue(ops.exists(a));
        assertTrue(ops.exists(dir));
        assertTrue(ops.exists(a) && ops.isSymbolicLink(a) == false);
        assertEquals(3, ops.size(a));
        assertThrows(IOException.class, () -> ops.writeNew(a, new byte[] {1}));
        assertArrayEquals("one".getBytes(StandardCharsets.UTF_8), ops.readAllBytes(a));
        ops.append(a, "two".getBytes(StandardCharsets.UTF_8));
        assertEquals("onetwo", new String(ops.readAllBytes(a), StandardCharsets.UTF_8));
        Path b = dir.resolve("b.txt");
        ops.writeNew(b, "B".getBytes(StandardCharsets.UTF_8));
        ops.moveAtomic(b, a);
        assertEquals("B", new String(ops.readAllBytes(a), StandardCharsets.UTF_8));
        assertFalse(ops.exists(b));
        Path normalizedA = a.toAbsolutePath().normalize();
        assertEquals(List.of(normalizedA), ops.list(dir));
        assertEquals(1, ops.list(dir.resolve(".")).size());
        FakeFileOps.Snapshot snapshot = ops.snapshot();
        ops.delete(a);
        assertFalse(ops.exists(a));
        ops.restore(snapshot);
        assertEquals("B", new String(ops.readAllBytes(a), StandardCharsets.UTF_8));
        injector.failNext("store.writeNew", 1);
        Path c = dir.resolve("c.txt");
        assertThrows(IOException.class, () -> ops.writeNew(c, new byte[] {3}));
        assertFalse(ops.exists(c));
        assertTrue(ops.calls().getOrDefault("store.writeNew", 0L) >= 2);
        injector.failNext("log.append", 1);
        assertThrows(IOException.class, () -> ops.append(a, "x".getBytes(StandardCharsets.UTF_8)));
        assertEquals("B", new String(ops.readAllBytes(a), StandardCharsets.UTF_8));
        ops.writeNew(b, "log".getBytes(StandardCharsets.UTF_8));
        ops.writeNew(c, "exists".getBytes(StandardCharsets.UTF_8));
        assertThrows(IOException.class, () -> ops.move(b, c));
        ops.delete(b);
        ops.delete(c);
        assertFalse(ops.exists(b));
        ops.deleteDir(dir);
        assertFalse(ops.exists(a));
        ops.clear();
        assertFalse(ops.exists(dir));
    }
}
