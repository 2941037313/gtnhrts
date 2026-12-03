package com.rtsbuilding.rtsbuilding.client.screen.blueprint;

import com.rtsbuilding.rtsbuilding.common.blueprint.io.BlueprintReaders;
import com.rtsbuilding.rtsbuilding.common.blueprint.model.RtsBlueprint;
import com.rtsbuilding.rtsbuilding.network.blueprint.S2CBlueprintStatusPayload;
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
     * Non-blocking ensure: returns immediately when already warm, or triggers background disk traversal
     * on {@link com.gtnhrts.core.ClientWarmupManager} so opening the Blueprint UI never blocks the render thread.
     */
    void ensureLoaded(StatusSink status) {
        if (loaded) {
            return;
        }
        com.gtnhrts.core.ClientWarmupManager.runAsync("warmup:blueprints", new Runnable() {
            @Override
            public void run() {
                BlueprintRotationDefaults.ensureLoaded();
                warmupSync();
            }
        });
    }

    int warmupSync() {
        if (loaded) {
            return entries.size();
        }
        reloadSync(null);
        return entries.size();
    }

    void reload(StatusSink status) {
        reloadSync(status);
    }

    private void reloadSync(StatusSink status) {
        synchronized (loadLock) {
            List<BlueprintEntry> built = new ArrayList<>();
            Path folder = BlueprintPanelFiles.blueprintFolder();
            try {
                Files.createDirectories(folder);
                try (Stream<Path> stream = Files.list(folder)) {
                    stream.filter(Files::isRegularFile)
                            .filter(BlueprintPanelFiles::isBlueprintFile)
                            .sorted(Comparator.comparing(
                                    path -> path.getFileName().toString(),
                                    String.CASE_INSENSITIVE_ORDER))
                            .limit(512)
                            .forEach(path -> addEntryTo(built, path));
                }
            } catch (IOException ex) {
                if (status != null) {
                    status.set(
                            S2CBlueprintStatusPayload.ERROR,
                            "screen.rtsbuilding.blueprints.status.folder_failed",
                            ex.getMessage());
                }
            }
            entries = Collections.unmodifiableList(built);
            loaded = true;
        }
    }

    int size() {
        return entries.size();
    }

    boolean isEmpty() {
        return entries.isEmpty();
    }

    BlueprintEntry get(int index) {
        List<BlueprintEntry> snap = entries;
        return index >= 0 && index < snap.size() ? snap.get(index) : null;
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

    int indexOfFileName(String fileName) {
        if (fileName == null) {
            return -1;
        }
        List<BlueprintEntry> snap = entries;
        for (int i = 0; i < snap.size(); i++) {
            if (snap.get(i).fileName().equals(fileName)) {
                return i;
            }
        }
        return -1;
    }

    void addOrReplace(Path path, RtsBlueprint blueprint) {
        if (path == null || path.getFileName() == null || blueprint == null) {
            return;
        }
        synchronized (loadLock) {
            String fileName = path.getFileName().toString();
            List<BlueprintEntry> next = new ArrayList<>(entries);
            next.removeIf(entry -> entry.fileName().equals(fileName));
            next.add(BlueprintEntry.from(path, fileName, blueprint, ""));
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
