package com.rtsforeman.legacy.building.topdown.client.screen.blueprint;

import com.rtsforeman.legacy.building.topdown.network.blueprint.S2CBlueprintStatusPayload;

import java.io.IOException;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import com.rtsforeman.legacy.building.topdown.platform.thread.client.ClientThreadCompat;
import com.rtsforeman.legacy.building.topdown.client.screen.blueprint.BlueprintLibraryFileOperations.Result;

/**
 * 蓝图库工作区的唯一可变 owner：负责仓储、选择、搜索、滚动和文件任务结果落地。
 *
 * <p>它不拥有捕获、旋转、虚影、弹窗或 Minecraft 绘制。选择变化通过回调交给这些工作区，
 * 从而避免 {@link BlueprintPanel} 再保存一套仓储索引和文件操作顺序。</p>
 */
final class BlueprintLibrarySession {
    private final BlueprintLibraryRepository repository = new BlueprintLibraryRepository();
    private final BlueprintLibraryRepository.StatusSink status;
    private final Consumer<BlueprintEntry> selectionChanged;
    // 文件选择器可能等待玩家很久，不能占用游戏线程或公用预热线程。
    private static final ExecutorService FILES = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "gtnhrts-blueprint-files");
        thread.setDaemon(true);
        return thread;
    });
    private boolean busy;
    private BlueprintEntry selected;
    private int scrollRows;
    private String query = "";
    private boolean searchFocused;

    BlueprintLibrarySession(BlueprintLibraryRepository.StatusSink status,
            Consumer<BlueprintEntry> selectionChanged) {
        this.status = status;
        this.selectionChanged = selectionChanged;
    }

    void ensureLoaded() {
        repository.ensureLoaded();
    }

    int warmupSync() {
        BlueprintRotationDefaults.ensureLoaded();
        return repository.warmupSync();
    }

    boolean isLoading() {
        return busy || !repository.isLoaded();
    }

    void reload(Runnable finished) {
        runFileOperation(() -> new Result(true, "",
                S2CBlueprintStatusPayload.INFO, "screen.rtsbuilding.blueprints.status.reloaded", ""), finished);
    }

    private boolean rejectWhileBusy() {
        if (!busy) return false;
        status.set(S2CBlueprintStatusPayload.INFO, "screen.rtsbuilding.blueprints.status.library_busy", "");
        return true;
    }

    void runFileOperation(Supplier<Result> work, Runnable finished) {
        if (rejectWhileBusy()) {
            if (finished != null) finished.run();
            return;
        }
        busy = true;
        status.set(S2CBlueprintStatusPayload.INFO, "screen.rtsbuilding.blueprints.status.library_busy", "");
        BlueprintEntry atStart = selected;
        FILES.execute(() -> {
            try {
                Result result = work.get();
                if (result.reload()) scanAfter(result, atStart, finished);
                else ClientThreadCompat.schedule(() -> finish(result, atStart, finished));
            } catch (RuntimeException ex) {
                reportFailure(ex, finished);
            }
        });
    }

    private void scanAfter(Result result, BlueprintEntry atStart, Runnable finished) {
        List<BlueprintEntry> before = repository.copyEntries();
        try {
            List<BlueprintEntry> scanned = BlueprintLibraryRepository.scan();
            ClientThreadCompat.schedule(() -> {
                if (!repository.publish(before, scanned)) {
                    // 只重读目录，绝不重复导入、重命名或其他写操作。
                    FILES.execute(() -> scanAfter(result, atStart, finished));
                    return;
                }
                finish(result, atStart, finished);
            });
        } catch (IOException | RuntimeException ex) {
            reportFailure(ex, finished);
        }
    }

    private void reportFailure(Exception ex, Runnable finished) {
        Result error = Result.status(S2CBlueprintStatusPayload.ERROR,
                "screen.rtsbuilding.blueprints.status.folder_failed", ex.toString());
        ClientThreadCompat.schedule(() -> finish(error, selected, finished));
    }

    private void finish(Result result, BlueprintEntry atStart, Runnable finished) {
        busy = false;
        // 等待期间若玩家已切换蓝图，保留最新选择。列表重新排序也不会误选相邻文件。
        String target = selected == null ? "" : selected.fileName();
        if (atStart == selected && !result.selectedFileName().isEmpty()) target = result.selectedFileName();
        BlueprintEntry next = repository.findByFileName(target);
        changeSelection(next != null && next.error().isEmpty() && next.blockCount() > 0 ? next : null);
        if (result.status() != null && !result.messageKey().isEmpty()) {
            status.set(result.status(), result.messageKey(), result.detail());
        }
        if (next != null && !next.error().isEmpty()) {
            status.set(S2CBlueprintStatusPayload.ERROR,
                    "screen.rtsbuilding.blueprints.status.parse_failed", next.error());
        }
        if (finished != null) finished.run();
    }

    int size() {
        ensureLoaded();
        return repository.size();
    }

    List<BlueprintEntry> entries() {
        ensureLoaded();
        return repository.copyEntries();
    }

    BlueprintEntry selectedEntry() {
        return selected;
    }

    int selectedIndex() {
        return repository.indexOf(selected);
    }

    String query() {
        return query;
    }

    boolean searchFocused() {
        return searchFocused;
    }

    int scrollRows() {
        return scrollRows;
    }

    void setSearchFocused(boolean focused) {
        searchFocused = focused;
    }

    void applyViewState(String query, boolean focused, int scrollRows) {
        String value = query == null ? "" : query;
        this.query = value.substring(0, Math.min(96, value.length()));
        this.searchFocused = focused;
        this.scrollRows = Math.max(0, scrollRows);
    }

    void selectRelative(int delta) {
        ensureLoaded();
        if (repository.isEmpty() || delta == 0) {
            return;
        }
        List<BlueprintEntry> snapshot = repository.copyEntries();
        int start = snapshot.indexOf(selected);
        if (start < 0 && delta < 0) start = 0;
        for (int step = 1; step <= snapshot.size(); step++) {
            int index = Math.floorMod(start + Integer.signum(delta) * step, snapshot.size());
            BlueprintEntry entry = snapshot.get(index);
            if (entry.error().trim().isEmpty() && entry.blockCount() > 0) {
                select(entry);
                return;
            }
        }
    }

    boolean canSelect(BlueprintEntry entry) {
        if (entry == null || !repository.contains(entry)) {
            status.set(S2CBlueprintStatusPayload.ERROR, "screen.rtsbuilding.blueprints.status.no_selection", "");
            return false;
        }
        if (!entry.error().trim().isEmpty() || entry.blockCount() == 0) {
            status.set(S2CBlueprintStatusPayload.ERROR, entry.error().trim().isEmpty()
                    ? "screen.rtsbuilding.blueprints.status.empty"
                    : "screen.rtsbuilding.blueprints.status.parse_failed", entry.error());
            return false;
        }
        return true;
    }

    boolean selectByFileName(String fileName) {
        BlueprintEntry entry = entryByFileName(fileName);
        if (!canSelect(entry)) return false;
        select(entry);
        return true;
    }

    boolean saveAs(String fileName) {
        BlueprintEntry entry = entryByFileName(fileName);
        if (entry == null || !entry.error().trim().isEmpty()) {
            return false;
        }
        runFileOperation(() -> BlueprintLibraryFileOperations.saveAs(entry), null);
        return true;
    }

    BlueprintLibraryFileOperations.DeleteRequest prepareDelete(BlueprintEntry entry) {
        if (rejectWhileBusy()) return null;
        if (entry == null || !repository.contains(entry)) {
            status.set(S2CBlueprintStatusPayload.ERROR, "screen.rtsbuilding.blueprints.status.no_selection", "");
            return null;
        }
        try {
            return new BlueprintLibraryFileOperations.DeleteRequest(entry, BlueprintPanelFiles.blueprintFolder());
        } catch (IOException | SecurityException ex) {
            status.set(S2CBlueprintStatusPayload.ERROR, "screen.rtsbuilding.blueprints.status.delete_failed", ex.getMessage());
            return null;
        }
    }

    void confirmDelete(BlueprintLibraryFileOperations.DeleteRequest request) {
        if (rejectWhileBusy()) return;
        if (request == null || !repository.contains(request.entry)) {
            status.set(S2CBlueprintStatusPayload.ERROR, "screen.rtsbuilding.blueprints.status.no_selection", "");
            return;
        }
        try {
            request.deleteIfUnchanged();
        } catch (IOException | SecurityException ex) {
            status.set(S2CBlueprintStatusPayload.ERROR, "screen.rtsbuilding.blueprints.status.delete_failed", ex.getMessage());
            return;
        }
        repository.remove(request.entry);
        if (selected == request.entry) clearSelection();

        IOException rotationError = BlueprintRotationDefaults.remove(request.entry.fileName());
        if (rotationError == null) {
            status.set(S2CBlueprintStatusPayload.SUCCESS,
                    "screen.rtsbuilding.blueprints.status.deleted", request.entry.name());
        } else {
            status.set(S2CBlueprintStatusPayload.ERROR,
                    "screen.rtsbuilding.blueprints.status.save_failed", rotationError.getMessage());
        }
    }

    BlueprintEntry entryByFileName(String fileName) {
        ensureLoaded();
        return repository.findByFileName(fileName);
    }

    boolean contains(BlueprintEntry entry) {
        return repository.contains(entry);
    }

    void rename(BlueprintEntry entry, String requestedName) {
        if (entry == null || !repository.contains(entry)) {
            status.set(S2CBlueprintStatusPayload.ERROR,
                    "screen.rtsbuilding.blueprints.status.no_selection", "");
            return;
        }
        runFileOperation(() -> BlueprintLibraryFileOperations.rename(entry, requestedName), null);
    }

    BlueprintCaptureSaveCoordinator.Completion pollCaptureSave(
            BlueprintCaptureController capture) {
        BlueprintCaptureSaveCoordinator.Completion completion =
                BlueprintCaptureSaveCoordinator.poll(capture, repository);
        if (completion != null && !completion.selectedFileName().trim().isEmpty()) {
            changeSelection(repository.findByFileName(completion.selectedFileName()));
        }
        return completion;
    }

    void clearSelection() {
        changeSelection(null);
    }

    private void changeSelection(BlueprintEntry entry) {
        if (selected == entry) return;
        selected = entry;
        selectionChanged.accept(entry);
    }

    private void select(BlueprintEntry entry) {
        changeSelection(entry);
        status.set(S2CBlueprintStatusPayload.INFO,
                "screen.rtsbuilding.blueprints.status.selected", entry.name());
    }
}
