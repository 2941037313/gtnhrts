package com.rtsforeman.legacy.building.topdown.client.screen.blueprint;

import com.rtsforeman.legacy.building.topdown.common.blueprint.io.BlueprintWriters;
import com.rtsforeman.legacy.client.RtsI18n;

import javax.swing.JFileChooser;
import javax.swing.SwingUtilities;
import javax.swing.filechooser.FileNameExtensionFilter;
import java.awt.Desktop;
import java.awt.GraphicsEnvironment;
import java.io.IOException;
import java.io.OutputStream;
import java.lang.reflect.InvocationTargetException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Stream;

import static com.rtsforeman.legacy.building.topdown.client.screen.blueprint.BlueprintPanelFiles.*;
import static com.rtsforeman.legacy.building.topdown.client.screen.blueprint.BlueprintPanelUi.text;
import static com.rtsforeman.legacy.building.topdown.network.blueprint.S2CBlueprintStatusPayload.*;

/**
 * 蓝图库的文件系统边界。内部写入都先规范化并锁在蓝图目录，文件选择器只负责显式导入/导出。
 */
final class BlueprintLibraryFileOperations {
    static final class Result {
        private final boolean reload;
        private final String selectedFileName;
        private final Byte status;
        private final String messageKey;
        private final String detail;

        Result(boolean reload, String selectedFileName, Byte status,
                String messageKey, String detail) {
            this.reload = reload;
            this.selectedFileName = selectedFileName == null ? "" : selectedFileName;
            this.status = status;
            this.messageKey = messageKey == null ? "" : messageKey;
            this.detail = detail == null ? "" : detail;
        }

        boolean reload() { return reload; }
        String selectedFileName() { return selectedFileName; }
        Byte status() { return status; }
        String messageKey() { return messageKey; }
        String detail() { return detail; }

        static Result status(byte status, String key, String detail) {
            return new Result(false, "", status, key, detail);
        }

        static Result reloadAndSelect(byte status, String key, String detail, String selected) {
            return new Result(true, selected, status, key, detail);
        }
    }

    private BlueprintLibraryFileOperations() {}

    static Result openFolder() {
        try {
            Path folder = blueprintFolder();
            Files.createDirectories(folder);
            if (GraphicsEnvironment.isHeadless() || !Desktop.isDesktopSupported()) {
                throw new IOException("Desktop folder opening is unavailable in this environment");
            }
            Desktop.getDesktop().open(folder.toFile());
            return Result.status(INFO, "screen.rtsbuilding.blueprints.status.folder_opened", "");
        } catch (Exception ex) {
            return Result.status(ERROR, "screen.rtsbuilding.blueprints.status.folder_failed", failureDetail(ex));
        }
    }

    static Result importFile() {
        final Path source;
        try {
            source = chooseFile(false, "nbt", null);
        } catch (Exception ex) {
            return Result.status(ERROR, "screen.rtsbuilding.blueprints.status.import_failed", failureDetail(ex));
        }
        if (source == null) return Result.status(INFO, "screen.rtsbuilding.blueprints.status.import_cancelled", "");
        if (!Files.isRegularFile(source) || !isBlueprintFile(source)) {
            return Result.status(ERROR, "screen.rtsbuilding.blueprints.status.invalid_file", "");
        }
        try {
            Files.createDirectories(blueprintFolder());
            String name = source.getFileName().toString();
            Path dest = uniqueBlueprintPath(stripBlueprintExtension(name), blueprintExtension(name, "nbt"), null);
            copyNew(source, dest);
            return Result.reloadAndSelect(SUCCESS, "screen.rtsbuilding.blueprints.status.imported",
                    dest.getFileName().toString(), dest.getFileName().toString());
        } catch (Exception ex) {
            return Result.status(ERROR, "screen.rtsbuilding.blueprints.status.import_failed", failureDetail(ex));
        }
    }

    static Result syncOtherMods() {
        Set<Path> unique = new LinkedHashSet<Path>();
        for (Path path : otherModBlueprintFolders()) {
            Path normalized = path.toAbsolutePath().normalize();
            if (Files.isDirectory(normalized)) unique.add(normalized);
        }
        if (unique.isEmpty()) return Result.status(INFO,
                "screen.rtsbuilding.blueprints.status.create_sync_missing", "");
        int copied = 0, skipped = 0, failed = 0;
        String lastCopied = "";
        try {
            Files.createDirectories(blueprintFolder());
            Map<String, Path> filesByName = new LinkedHashMap<String, Path>();
            for (Path sourceFolder : unique) {
                try (Stream<Path> stream = Files.walk(sourceFolder, 3)) {
                    List<Path> found = new ArrayList<Path>();
                    stream.filter(Files::isRegularFile).filter(BlueprintPanelFiles::isSyncBlueprintFile)
                            .limit(512).forEach(found::add);
                    Collections.sort(found, Comparator.comparing(path -> path.getFileName().toString(),
                            String.CASE_INSENSITIVE_ORDER));
                    for (Path path : found) if (!filesByName.containsKey(path.getFileName().toString()))
                        filesByName.put(path.getFileName().toString(), path);
                } catch (IOException ex) { failed++; }
            }
            for (Map.Entry<String, Path> entry : filesByName.entrySet()) {
                Path dest = resolveInBlueprintFolder(sanitizeImportedFileName(entry.getKey()));
                try { copyNew(entry.getValue(), dest); copied++; lastCopied = dest.getFileName().toString(); }
                catch (FileAlreadyExistsException ex) { skipped++; }
                catch (IOException ex) { failed++; }
            }
            boolean reload = copied > 0;
            if (copied == 0 && skipped == 0 && failed == 0) return Result.status(INFO,
                    "screen.rtsbuilding.blueprints.status.create_sync_empty", "");
            if (failed > 0) return new Result(reload, lastCopied, ERROR,
                    "screen.rtsbuilding.blueprints.status.create_sync_partial", copied + "/" + skipped + "/" + failed);
            return new Result(reload, lastCopied, SUCCESS,
                    "screen.rtsbuilding.blueprints.status.create_sync_done", copied + "/" + skipped);
        } catch (Exception ex) {
            return Result.status(ERROR, "screen.rtsbuilding.blueprints.status.create_sync_failed", failureDetail(ex));
        }
    }

    static Result saveAs(BlueprintEntry entry) {
        if (entry == null || !entry.error().trim().isEmpty()) return Result.status(ERROR,
                "screen.rtsbuilding.blueprints.status.no_selection", "");
        String extension = blueprintExtension(entry.fileName(), entry.format().extension());
        final Path dest;
        try {
            dest = chooseFile(true, extension, uniqueBlueprintPath(stripBlueprintExtension(entry.fileName()), extension, null));
        } catch (Exception ex) {
            return Result.status(ERROR, "screen.rtsbuilding.blueprints.status.export_failed", failureDetail(ex));
        }
        if (dest == null) return Result.status(INFO, "screen.rtsbuilding.blueprints.status.export_cancelled", "");
        Path output = ensureExtension(dest, extension).toAbsolutePath().normalize();
        try {
            Path source = entry.path();
            if (source != null) copyNew(requireLibraryFile(source), output);
            else writeNew(output, temporary -> BlueprintWriters.writeVanillaStructure(entry.blueprint(), temporary));
            return Result.status(SUCCESS, "screen.rtsbuilding.blueprints.status.exported",
                    output.getFileName() == null ? output.toString() : output.getFileName().toString());
        } catch (Exception ex) {
            return Result.status(ERROR, "screen.rtsbuilding.blueprints.status.export_failed", failureDetail(ex));
        }
    }

    static Result rename(BlueprintEntry entry, String requestedName) {
        try {
            Path source = requireLibraryFile(entry == null ? null : entry.path());
            if (!Files.isRegularFile(source, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Missing source file");
            String extension = blueprintExtension(entry.fileName(), entry.format().extension());
            Path dest = uniqueBlueprintPath(stripBlueprintExtension(requestedName), extension, source);
            if (source.equals(dest.toAbsolutePath().normalize())) {
                return new Result(false, entry.fileName(), INFO, "screen.rtsbuilding.blueprints.status.selected", entry.name());
            }
            Files.move(source, dest);
            IOException rotationError = BlueprintRotationDefaults.rename(entry.fileName(), dest.getFileName().toString());
            return rotationError == null
                    ? Result.reloadAndSelect(SUCCESS, "screen.rtsbuilding.blueprints.status.renamed",
                            dest.getFileName().toString(), dest.getFileName().toString())
                    : Result.reloadAndSelect(ERROR, "screen.rtsbuilding.blueprints.status.save_failed",
                            rotationError.getMessage(), dest.getFileName().toString());
        } catch (Exception ex) {
            return Result.status(ERROR, "screen.rtsbuilding.blueprints.status.rename_failed", failureDetail(ex));
        }
    }

    /** 弹窗只保留此次点中的文件。确认时复查，避免刷新、改名或外部覆盖后删错文件。 */
    static final class DeleteRequest {
        final BlueprintEntry entry;
        private final Path source;
        private final BasicFileAttributes original;

        DeleteRequest(BlueprintEntry entry, Path folder) throws IOException {
            this.entry = entry;
            source = requireLibraryFile(entry.path(), folder);
            if (!source.getParent().equals(folder.toAbsolutePath().normalize())
                    || !source.getFileName().toString().equals(entry.fileName()) || !isBlueprintFile(source)) {
                throw new IOException("Invalid blueprint path");
            }
            original = attributes();
        }

        private BasicFileAttributes attributes() throws IOException {
            BasicFileAttributes attrs = Files.readAttributes(source, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (!attrs.isRegularFile()) throw new IOException("Not a regular blueprint file");
            return attrs;
        }

        void deleteIfUnchanged() throws IOException {
            BasicFileAttributes current = attributes();
            if (!Objects.equals(original.fileKey(), current.fileKey())
                    || !original.creationTime().equals(current.creationTime())
                    || !original.lastModifiedTime().equals(current.lastModifiedTime())
                    || original.size() != current.size()) {
                throw new IOException("Blueprint changed: " + entry.fileName());
            }
            Files.delete(source);
        }
    }

    private static Path chooseFile(final boolean save, final String extension, final Path initial) throws Exception {
        if (GraphicsEnvironment.isHeadless()) throw new IOException("File chooser unavailable in headless mode");
        final Path[] result = new Path[1];
        Runnable task = () -> {
            JFileChooser chooser = new JFileChooser(blueprintFolder().toFile());
            if (initial != null) chooser.setSelectedFile(initial.toFile());
            chooser.setDialogTitle(text(save ? "screen.rtsbuilding.blueprints.save_as_title"
                    : "screen.rtsbuilding.blueprints.import_file"));
            chooser.setFileFilter(new FileNameExtensionFilter("Blueprint files",
                    save ? new String[] {extension} : new String[] {"nbt", "schem", "schematic", "litematic", "json"}));
            int answer = save ? chooser.showSaveDialog(null) : chooser.showOpenDialog(null);
            if (answer == JFileChooser.APPROVE_OPTION) result[0] = chooser.getSelectedFile().toPath();
        };
        runOnEdt(task);
        return result[0];
    }

    private static void runOnEdt(Runnable task) throws InvocationTargetException, InterruptedException {
        if (SwingUtilities.isEventDispatchThread()) task.run();
        else SwingUtilities.invokeAndWait(task);
    }

    private static Path requireLibraryFile(Path path) throws IOException {
        return requireLibraryFile(path, blueprintFolder());
    }

    private static Path requireLibraryFile(Path path, Path root) throws IOException {
        if (path == null) throw new IOException("Missing blueprint file");
        Path folder = root.toAbsolutePath().normalize();
        Path normalized = path.toAbsolutePath().normalize();
        if (!normalized.startsWith(folder) || normalized.equals(folder))
            throw new IOException("Blueprint path escapes its directory");
        return normalized;
    }

    private static String sanitizeImportedFileName(String name) {
        String extension = blueprintExtension(name, "nbt");
        return sanitizeFileBase(stripBlueprintExtension(name)) + "." + extension;
    }

    static void copyNew(Path source, Path destination) throws IOException {
        if (source.toAbsolutePath().normalize().equals(destination.toAbsolutePath().normalize())) {
            throw new FileAlreadyExistsException(destination.toString());
        }
        writeNew(destination, temporary -> {
            try (OutputStream output = Files.newOutputStream(temporary)) {
                Files.copy(source, output);
            }
        });
    }

    @FunctionalInterface
    interface TemporaryWriter {
        void write(Path temporary) throws IOException;
    }

    /** 先在目标目录写完临时文件。写入期间若同名文件出现，移动时也必须拒绝覆盖。 */
    static void writeNew(Path destination, TemporaryWriter writer) throws IOException {
        Path target = destination.toAbsolutePath().normalize();
        if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
            throw new FileAlreadyExistsException(target.toString());
        }
        Path parent = target.getParent();
        Files.createDirectories(parent);
        Path temporary = Files.createTempFile(parent, ".blueprint-write-", ".tmp");
        try {
            writer.write(temporary);
            Files.move(temporary, target);
        } finally { Files.deleteIfExists(temporary); }
    }

    private static String failureDetail(Throwable throwable) {
        if (throwable instanceof FileAlreadyExistsException) {
            return RtsI18n.zhEn("目标文件已存在，请换个名称", "File already exists. Choose another name.");
        }
        Throwable cause = throwable == null ? null : throwable.getCause() == null ? throwable : throwable.getCause();
        if (cause == null) return "Unknown error";
        String message = cause.getMessage();
        return message == null || message.trim().isEmpty() ? cause.getClass().getSimpleName() : message;
    }
}
