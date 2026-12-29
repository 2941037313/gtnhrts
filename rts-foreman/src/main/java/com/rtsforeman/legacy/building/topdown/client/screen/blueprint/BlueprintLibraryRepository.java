package com.rtsforeman.legacy.building.topdown.client.screen.blueprint;

import com.rtsforeman.legacy.building.topdown.common.blueprint.io.BlueprintReaders;
import com.rtsforeman.legacy.building.topdown.common.blueprint.model.RtsBlueprint;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Collections;
import java.util.List;
import java.util.stream.Stream;

/**
 * 管理本地蓝图库的扫描、解析、排序与文件名索引。
 *
 * <p>本类不拥有面板选中项、滚动位置、旋转、弹窗、捕获或放置状态；
 * 这些玩家可见的工作流仍由 {@link BlueprintPanel} 统一控制。把磁盘仓储职责
 * 留在这里，可避免渲染/输入面板再次直接依赖文件扫描与蓝图解析细节。</p>
 */
final class BlueprintLibraryRepository {
    private static final Comparator<BlueprintEntry> ENTRY_ORDER =
            Comparator.comparing(BlueprintEntry::fileName, String.CASE_INSENSITIVE_ORDER);

    private final Object loadLock = new Object();
    private volatile List<BlueprintEntry> entries = Collections.emptyList();
    private volatile boolean loaded;

    boolean isLoaded() {
        return loaded;
    }

    /**
     * 非阻塞预热检查：若已预热则立即返回，否则通过 {@link com.rtsforeman.legacy.client.lifecycle.ClientWarmupManager}
     * 触发后台磁盘扫描，确保打开蓝图 UI 时绝不阻塞渲染线程。
     */
    void ensureLoaded() {
        if (loaded) {
            return;
        }
        com.rtsforeman.legacy.client.lifecycle.ClientWarmupManager.runAsync("warmup:blueprints", new Runnable() {
            @Override
            public void run() {
                BlueprintRotationDefaults.ensureLoaded();
                warmupSync();
            }
        });
    }

    int warmupSync() {
        List<BlueprintEntry> before = entries;
        if (!loaded) {
            try {
                publish(before, scan());
            } catch (IOException | RuntimeException ex) {
                // 初次读取失败后仍可手动刷新，避免每帧都重新提交同一个失败任务。
                synchronized (loadLock) {
                    if (before == entries) loaded = true;
                }
                com.rtsforeman.legacy.GtnhRtsMod.LOG.warn("Could not read the blueprint library", ex);
            }
        }
        return entries.size();
    }

    // 磁盘读取和 NBT 解析不持锁。扫描时，玩家仍可查看上一次成功加载的列表。
    static List<BlueprintEntry> scan() throws IOException {
        BlueprintRotationDefaults.ensureLoaded();
        List<BlueprintEntry> built = new ArrayList<>();
        Path folder = BlueprintPanelFiles.blueprintFolder();
        Files.createDirectories(folder);
        try (Stream<Path> stream = Files.list(folder)) {
            stream.filter(path -> Files.isRegularFile(path, java.nio.file.LinkOption.NOFOLLOW_LINKS))
                    .filter(BlueprintPanelFiles::isBlueprintFile)
                    .sorted(Comparator.comparing(path -> path.getFileName().toString(),
                            String.CASE_INSENSITIVE_ORDER))
                    .limit(512)
                    .forEach(path -> addEntryTo(built, path));
        }
        return built;
    }

    /** 保存、删除和首次预热都可能先完成。过期扫描结果不能让新蓝图消失或旧文件复活。 */
    boolean publish(List<BlueprintEntry> expected, List<BlueprintEntry> scanned) {
        synchronized (loadLock) {
            if (entries != expected) return false;
            entries = Collections.unmodifiableList(new ArrayList<>(scanned));
            loaded = true;
            return true;
        }
    }

    int size() {
        return entries.size();
    }

    boolean isEmpty() {
        return entries.isEmpty();
    }

    List<BlueprintEntry> copyEntries() {
        return entries;
    }

    boolean contains(BlueprintEntry entry) {
        return entries.contains(entry);
    }

    int indexOf(BlueprintEntry entry) {
        return entries.indexOf(entry);
    }

    BlueprintEntry findByFileName(String fileName) {
        if (fileName == null) {
            return null;
        }
        for (BlueprintEntry entry : entries) {
            if (entry.fileName().equals(fileName)) {
                return entry;
            }
        }
        return null;
    }

    // 删除单个文件后直接替换快照，避免在游戏线程重新解析整个蓝图库。
    void remove(BlueprintEntry entry) {
        synchronized (loadLock) {
            List<BlueprintEntry> next = new ArrayList<>(entries);
            if (next.remove(entry)) entries = Collections.unmodifiableList(next);
        }
    }

    void addOrReplace(Path path, RtsBlueprint blueprint) {
        if (path == null || path.getFileName() == null || blueprint == null) {
            return;
        }
        String fileName = path.getFileName().toString();
        BlueprintEntry captured = BlueprintEntry.from(path, fileName, blueprint, "");
        synchronized (loadLock) {
            List<BlueprintEntry> next = new ArrayList<>(entries);
            next.removeIf(entry -> entry.fileName().equals(fileName));
            next.add(captured);
            next.sort(ENTRY_ORDER);
            entries = Collections.unmodifiableList(next);
            loaded = true;
        }
    }

    private static void addEntryTo(List<BlueprintEntry> target, Path path) {
        String fileName = path.getFileName().toString();
        try {
            byte[] data = Files.readAllBytes(path);
            RtsBlueprint blueprint = BlueprintReaders.parse(data, fileName);
            target.add(BlueprintEntry.from(path, fileName, blueprint, ""));
        } catch (Exception ex) {
            target.add(BlueprintEntry.error(path, fileName, ex.getMessage()));
        }
    }

    @FunctionalInterface
    interface StatusSink {
        void set(byte status, String messageKey, String detail);
    }
}
