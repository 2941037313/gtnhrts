package com.gtnhrts.production.scheduling;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 调度层架构边界守卫：
 * 强制 {@code com.gtnhrts.production.scheduling} 目录下的所有源码保持 100% 纯 Java 无副作用决策模型，
 * 严禁引入 Minecraft / Forge 运行时类、UI 界面类、导航控制类、容器交互类或执行动作类。
 */
class SchedulingBoundaryTest {
    private static final Path SCHEDULING_ROOT = Paths.get("src/main/java/com/gtnhrts/production/scheduling");
    private static final Pattern IMPORT_PATTERN = Pattern.compile("^\\s*import\\s+(?:static\\s+)?([a-zA-Z0-9_.*]+)\\s*;", Pattern.MULTILINE);

    private static final List<String> FORBIDDEN_PREFIXES = List.of(
            "net.minecraft.",
            "net.minecraftforge.",
            "cpw.mods.",
            "com.gtnhrts.interaction.",
            "com.gtnhrts.navigation.",
            "com.gtnhrts.ui.",
            "com.gtnhrts.api.",
            "com.gtnhrts.ai.",
            "com.gtnhrts.features.",
            "com.gtnhrts.building.",
            "com.gtnhrts.compat.",
            "com.gtnhrts.production.execution."
    );

    @Test
    void schedulingPackageMustRemainPureJavaWithZeroMinecraftOrExecutionDependencies() throws IOException {
        assertTrue(Files.isDirectory(SCHEDULING_ROOT), "Missing scheduling root: " + SCHEDULING_ROOT);
        List<Path> files;
        try (Stream<Path> walk = Files.walk(SCHEDULING_ROOT)) {
            files = walk.filter(p -> p.toString().endsWith(".java")).sorted().toList();
        }
        assertFalse(files.isEmpty(), "Expected Java files under " + SCHEDULING_ROOT);

        List<String> violations = new ArrayList<>();
        for (Path file : files) {
            String src = Files.readString(file);
            Matcher matcher = IMPORT_PATTERN.matcher(src);
            while (matcher.find()) {
                String imp = matcher.group(1);
                for (String forbidden : FORBIDDEN_PREFIXES) {
                    if (imp.startsWith(forbidden)) {
                        violations.add(file + " -> forbidden import: " + imp);
                    }
                }
            }
        }
        assertTrue(violations.isEmpty(),
                "Scheduling package violated pure-decision boundary:\n" + String.join("\n", violations));
    }
}
