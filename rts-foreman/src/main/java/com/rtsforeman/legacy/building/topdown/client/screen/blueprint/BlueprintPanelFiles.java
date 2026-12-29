package com.rtsforeman.legacy.building.topdown.client.screen.blueprint;

import cpw.mods.fml.common.Loader;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * 客户端蓝图面板的文件系统辅助层。
 *
 * <p>蓝图 UI 需要处理文件名、扩展名以及实例本地目录，但面板本身不应感知加载器特定的路径 API。
 * 本类作为加载器路径边界封装，使不同加载器分支只需替换各自的路径导入（如 {@code FMLPaths}）即可保持相同接口。</p>
 */
final class BlueprintPanelFiles {
    private BlueprintPanelFiles() {
    }

    /**
     * 返回当前游戏实例下归属 RTSBuilding 的蓝图目录。
     */
    static Path blueprintFolder() {
        Path config = Loader.instance().getConfigDir().toPath().toAbsolutePath().normalize();
        Path gameDir = config.getParent();
        if (gameDir == null) gameDir = config;
        return gameDir.resolve("rtsbuilding-blueprints").normalize();
    }

    /**
     * 返回常见第三方模组的蓝图目录，用于单向同步/复制到 RTSBuilding 自身的蓝图目录中。
     */
    static List<Path> otherModBlueprintFolders() {
        Path gameDir = blueprintFolder().getParent();
        return Arrays.asList(
                gameDir.resolve("schematics"),
                gameDir.resolve("buildinggadgets"),
                gameDir.resolve("buildinggadgets").resolve("templates"),
                gameDir.resolve("buildinggadgets").resolve("blueprints"),
                gameDir.resolve("buildinggadgets2"),
                gameDir.resolve("buildinggadgets2").resolve("templates"),
                gameDir.resolve("buildinggadgets2").resolve("blueprints"),
                gameDir.resolve("building_gadgets"),
                gameDir.resolve("building_gadgets").resolve("templates"),
                gameDir.resolve("building_gadgets").resolve("blueprints"),
                gameDir.resolve("templates").resolve("buildinggadgets"),
                gameDir.resolve("templates").resolve("buildinggadgets2"),
                gameDir.resolve("blueprints").resolve("buildinggadgets"),
                gameDir.resolve("blueprints").resolve("buildinggadgets2"));
    }

    /**
     * 返回与蓝图同目录存储的本地默认旋转角度元数据文件。
     */
    static Path defaultsPath() {
        return blueprintFolder().resolve(".rtsbuilding-rotation-defaults.properties");
    }

    /**
     * 当用户省略扩展名时，为所选路径补全扩展名。
     */
    static Path ensureExtension(Path path, String extension) {
        if (path == null || extension == null || extension.trim().isEmpty()) {
            return path;
        }
        String name = path.getFileName() == null ? "" : path.getFileName().toString();
        if (name.toLowerCase(Locale.ROOT).endsWith("." + extension.toLowerCase(Locale.ROOT))) {
            return path;
        }
        Path parent = path.getParent();
        Path renamed = Paths.get(name + "." + extension);
        return parent == null ? renamed : parent.resolve(renamed);
    }

    /**
     * 移除任意受支持的蓝图文件扩展名，保留基础显示名称。
     */
    static String stripBlueprintExtension(String fileName) {
        String clean = fileName == null || fileName.trim().isEmpty() ? "blueprint" : fileName;
        String lower = clean.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".schematic")) {
            return clean.substring(0, clean.length() - ".schematic".length());
        }
        if (lower.endsWith(".schem")) {
            return clean.substring(0, clean.length() - ".schem".length());
        }
        if (lower.endsWith(".litematic")) {
            return clean.substring(0, clean.length() - ".litematic".length());
        }
        if (lower.endsWith(".json")) {
            return clean.substring(0, clean.length() - ".json".length());
        }
        if (lower.endsWith(".nbt")) {
            return clean.substring(0, clean.length() - ".nbt".length());
        }
        return clean;
    }

    /**
     * 从文件名中提取受支持的蓝图扩展名；若无匹配则使用回退扩展名。
     */
    static String blueprintExtension(String fileName, String fallback) {
        String lower = fileName == null ? "" : fileName.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".schematic")) {
            return "schematic";
        }
        if (lower.endsWith(".schem")) {
            return "schem";
        }
        if (lower.endsWith(".litematic")) {
            return "litematic";
        }
        if (lower.endsWith(".json")) {
            return "json";
        }
        if (lower.endsWith(".nbt")) {
            return "nbt";
        }
        return fallback == null || fallback.trim().isEmpty() ? "nbt" : fallback;
    }

    /**
     * 在蓝图目录内生成不重名的原版结构文件名。
     */
    static String uniqueNbtFileName(String base) {
        String clean = sanitizeFileBase(base);
        String candidate = clean + ".nbt";
        int suffix = 2;
        while (Files.exists(resolveInBlueprintFolder(candidate))) {
            candidate = clean + "_" + suffix + ".nbt";
            suffix++;
        }
        return candidate;
    }

    /**
     * 生成不重名的目标路径，同时允许已有文件在重命名/另存为操作中保留原名。
     */
    static Path uniqueBlueprintPath(String base, String extension, Path currentPath) {
        String clean = sanitizeFileBase(base);
        String safeExtension = extension == null || extension.trim().isEmpty() ? "nbt" : extension;
        Path folder = blueprintFolder();
        Path current = currentPath == null ? null : currentPath.toAbsolutePath().normalize();
        Path candidate = resolveInBlueprintFolder(clean + "." + safeExtension);
        int suffix = 2;
        while (Files.exists(candidate)
                && (current == null || !candidate.toAbsolutePath().normalize().equals(current))) {
            candidate = resolveInBlueprintFolder(clean + "_" + suffix + "." + safeExtension);
            suffix++;
        }
        return candidate;
    }

    /**
     * 仅移除新捕获蓝图所使用的原版 NBT 扩展名。
     */
    static String stripNbtExtension(String fileName) {
        String name = fileName == null ? "blueprint" : fileName;
        return name.toLowerCase(Locale.ROOT).endsWith(".nbt")
                ? name.substring(0, name.length() - 4)
                : name;
    }

    /**
     * 将面向用户的蓝图名称转换为安全的文件名主体。
     *
     * <p>由于本项目拥有大量中文玩家群体，此处特意保留中文字符；
     * 在 Windows/macOS/Linux 文件系统下不安全或不便处理的字符会被替换为下划线。</p>
     */
    static String sanitizeFileBase(String raw) {
        String clean = raw == null ? "blueprint" : raw.trim();
        if (clean.toLowerCase(Locale.ROOT).endsWith(".nbt")) {
            clean = clean.substring(0, clean.length() - 4);
        }
        clean = clean.replaceAll("[\\\\/:*?\"<>|]+", "_").replaceAll("\\s+", "_");
        clean = clean.replaceAll("[^A-Za-z0-9._\\-\\u4e00-\\u9fff]+", "_");
        clean = clean.replaceAll("_+", "_");
        clean = clean.replaceAll("^\\.+", "").replaceAll("\\.+$", "");
        if (clean.trim().isEmpty() || clean.replaceAll("[._-]", "").isEmpty()
                || clean.equals(".") || clean.equals("..")) {
            clean = "blueprint";
        }
        if (clean.matches("(?i)^(CON|PRN|AUX|NUL|COM[1-9]|LPT[1-9])(?:\\..*)?$")) {
            clean = "_" + clean;
        }
        return clean.length() > 80 ? clean.substring(0, 80) : clean;
    }

    /**
     * 判断文件是否属于 RTSBuilding 可读取的蓝图格式。
     */
    static boolean isBlueprintFile(Path path) {
        String lower = path.getFileName().toString().toLowerCase(Locale.ROOT);
        return lower.endsWith(".nbt") || lower.endsWith(".schem") || lower.endsWith(".schematic")
                || lower.endsWith(".litematic") || lower.endsWith(".json");
    }

    /**
     * 过滤从其他模组目录扫描到的文件。JSON 文件仅在符合 Building Gadgets 模板特征时才会被接受，
     * 防止普通配置文件被误复制到玩家的 RTS 蓝图列表中。
     */
    static boolean isSyncBlueprintFile(Path path) {
        if (!isBlueprintFile(path)) {
            return false;
        }
        String lower = path.getFileName().toString().toLowerCase(Locale.ROOT);
        if (!lower.endsWith(".json")) {
            return true;
        }
        try {
            String text = new String(Files.readAllBytes(path), StandardCharsets.UTF_8);
            return text.contains("\"statePosArrayList\"")
                    || (text.contains("\"header\"") && text.contains("\"body\""));
        } catch (Exception ex) {
            return false;
        }
    }

    /** 把受玩家输入影响的目标文件严格锁在模组蓝图目录内。 */
    static Path resolveInBlueprintFolder(String fileName) {
        Path folder = blueprintFolder().toAbsolutePath().normalize();
        Path resolved = folder.resolve(fileName == null ? "" : fileName).normalize();
        if (!resolved.startsWith(folder) || resolved.equals(folder)) {
            throw new IllegalArgumentException("Blueprint path escapes its directory");
        }
        return resolved;
    }
}
