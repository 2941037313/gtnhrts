package com.gtnhrts.interaction;

import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.world.BlockPos3;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 交互底座架构防线与契约单元测试：
 * 保证目录 {@code interaction/} 永远不反向依赖生产调度、任务管理或 UI 界面。
 */
class InteractionBoundaryTest {
    private static final Pattern IMPORT_PATTERN =
            Pattern.compile("^\\s*import\\s+(?:static\\s+)?([A-Za-z0-9_.$]+)\\s*;", Pattern.MULTILINE);

    private static final List<String> FORBIDDEN_PREFIXES = List.of(
            "com.gtnhrts.production.execution.",
            "com.gtnhrts.production.lines.",
            "com.gtnhrts.production.scheduling.",
            "com.gtnhrts.ui.",
            "com.gtnhrts.building.topdown.client.screen."
    );

    private static final List<String> ALLOWED_RECIPE_VALUE_TYPES = List.of(
            "com.gtnhrts.production.recipe.ItemKey",
            "com.gtnhrts.production.recipe.ItemKeyAdapter",
            "com.gtnhrts.production.recipe.RecipeStep"
    );

    @AfterEach
    void resetHost() {
        InteractionHost.reset();
    }

    @Test
    void interactionPackageMustNotDependOnProductionExecutionSchedulingOrUi() throws IOException {
        Path root = Paths.get("src/main/java/com/gtnhrts/interaction");
        assertTrue(Files.isDirectory(root), "interaction source directory must exist");

        List<String> violations = new ArrayList<>();
        List<Path> javaFiles;
        try (var stream = Files.walk(root)) {
            javaFiles = stream.filter(p -> p.toString().endsWith(".java")).sorted().toList();
        }
        assertFalse(javaFiles.isEmpty(), "interaction directory must contain Java files");

        for (Path file : javaFiles) {
            String content = Files.readString(file, StandardCharsets.UTF_8);
            Matcher matcher = IMPORT_PATTERN.matcher(content);
            while (matcher.find()) {
                String imported = matcher.group(1);
                for (String forbidden : FORBIDDEN_PREFIXES) {
                    if (imported.startsWith(forbidden)) {
                        violations.add(file + " imports forbidden " + imported);
                    }
                }
                if (imported.startsWith("com.gtnhrts.production.recipe.")) {
                    boolean allowed = ALLOWED_RECIPE_VALUE_TYPES.stream()
                            .anyMatch(prefix -> imported.equals(prefix) || imported.startsWith(prefix + "."));
                    if (!allowed) {
                        violations.add(file + " imports planner/recipe logic " + imported);
                    }
                }
            }
        }
        assertTrue(violations.isEmpty(), "Architecture boundary violations:\n" + String.join("\n", violations));
    }

    @Test
    void interactionResultIsImmutableAndAggregatesPhysicalTransfers() {
        ItemKey iron = ItemKey.of("minecraft:iron_ingot");
        ItemKey log = ItemKey.of("minecraft:log");
        BlockPos3 chest = new BlockPos3(10, 64, -5);

        InteractionResult ok = InteractionResult.success(chest)
                .took(iron, 16)
                .took(iron, 8)
                .put(log, 2)
                .drainedFluid("water", 1000)
                .crafted(4)
                .build();

        assertTrue(ok.isOk());
        assertNull(ok.failure());
        assertEquals(chest, ok.targetPos());
        assertEquals(24, ok.itemsTakenFromTarget().get(iron));
        assertEquals(2, ok.itemsPutIntoTarget().get(log));
        assertEquals(1000, ok.fluidsDrainedMb().get("water"));
        assertEquals(4, ok.craftedItems());
        assertTrue(ok.hasAnyPhysicalTransfer());
        assertThrows(UnsupportedOperationException.class, () -> ok.itemsTakenFromTarget().put(iron, 1));

        InteractionResult failed = InteractionResult.fail(
                        InteractionFailure.RECEIPT_UNCERTAIN, chest, "window changed")
                .took(iron, 4)
                .build();

        assertFalse(failed.isOk());
        assertEquals(InteractionFailure.RECEIPT_UNCERTAIN, failed.failure());
        assertFalse(failed.failure().retryable());
        assertTrue(failed.failure().requiresManualCheck());
        assertEquals("window changed", failed.detail());
        assertEquals(4, failed.itemsTakenFromTarget().get(iron));
        assertTrue(failed.hasAnyPhysicalTransfer());
    }

    @Test
    void failureClassificationDistinguishesRetryableAndManualCheckCases() {
        assertTrue(InteractionFailure.OPEN_TIMEOUT.retryable());
        assertFalse(InteractionFailure.OPEN_TIMEOUT.requiresManualCheck());

        assertFalse(InteractionFailure.RECEIPT_UNCERTAIN.retryable());
        assertTrue(InteractionFailure.RECEIPT_UNCERTAIN.requiresManualCheck());

        assertFalse(InteractionFailure.PICKUP_MISSING.retryable());
        assertTrue(InteractionFailure.PICKUP_MISSING.requiresManualCheck());

        assertFalse(InteractionFailure.STOCK_SHORT.retryable());
        assertFalse(InteractionFailure.STOCK_SHORT.requiresManualCheck());
    }

    @Test
    void interactionHostDefaultsToSafeNoopAndSupportsRebinding() {
        InteractionHost.reset();
        assertSame(InteractionHost.NOOP, InteractionHost.current());
        assertFalse(InteractionHost.current().isAutoControlActive());
        assertFalse(InteractionHost.current().isContainerAutomationActive());

        InteractionHost custom = new InteractionHost() {
            @Override
            public boolean isAutoControlActive() { return true; }
        };
        InteractionHost.bind(custom);
        assertSame(custom, InteractionHost.current());
        assertTrue(InteractionHost.current().isAutoControlActive());

        InteractionHost.bind(null);
        assertSame(InteractionHost.NOOP, InteractionHost.current());
    }
}
