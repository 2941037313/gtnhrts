package com.gtnhrts.world;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.Properties;

/** 首次写入新版属性时原样备份旧文件。先在同一目录完整落盘，再替换当前文件。 */
public final class WorkspaceFiles {
    private WorkspaceFiles() {}

    public static void store(File file, Properties data, String label) throws IOException {
        var target = file.toPath().toAbsolutePath();
        var dir = Files.createDirectories(target.getParent());
        var backup = target.resolveSibling(target.getFileName() + ".pre-workspace.bak");
        if (Files.isRegularFile(target) && !Files.exists(backup)) {
            Properties old = new Properties();
            try (var in = Files.newBufferedReader(target, StandardCharsets.UTF_8)) { old.load(in); }
            if (!old.containsKey("workspaceVersion")) Files.copy(target, backup);
        }
        data.setProperty("workspaceVersion", "2");
        var temp = Files.createTempFile(dir, ".workspace-", ".tmp");
        try {
            try (var out = Files.newBufferedWriter(temp, StandardCharsets.UTF_8)) { data.store(out, label); }
            try {
                Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException unavailable) {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temp);
        }
    }
}
