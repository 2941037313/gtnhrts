package com.gtnhrts.rts.automation.recipe.vanilla;

import com.gtnhrts.rts.api.plan.PlanSeverity;
import com.gtnhrts.rts.api.recipe.RecipeSource;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

public final class VanillaRecipeReader {
    private static final List<String> SOURCE_IDS = List.of(
            VanillaRecipeDiagnostics.VANILLA_CRAFTING, VanillaRecipeDiagnostics.VANILLA_FURNACE,
            VanillaRecipeDiagnostics.IC2, VanillaRecipeDiagnostics.CUSTOM_WORKBENCH);
    private final VanillaRecipeScanner scanner;

    public VanillaRecipeReader(VanillaRecipeScanner scanner) {
        this.scanner = Objects.requireNonNull(scanner, "scanner");
    }

    public VanillaRecipeReadResult readAll(RecipeReadContext ctx) {
        Objects.requireNonNull(ctx, "ctx");
        return VanillaRecipeMapper.map(ctx, scanner.scan(ctx));
    }

    public VanillaRecipeReadResult readProvider(String sourceId, RecipeReadContext ctx) {
        Objects.requireNonNull(ctx, "ctx");
        checkSource(sourceId);
        VanillaRecipeSnapshot snapshot = scanner.scan(ctx);
        return VanillaRecipeMapper.map(ctx, forProvider(snapshot, sourceId, ctx));
    }

    public List<RecipeSource> sources(RecipeReadContext ctx) {
        Objects.requireNonNull(ctx, "ctx");
        VanillaRecipeSnapshot snapshot = scanner.scan(ctx);
        List<RecipeSource> sources = new ArrayList<>();
        for (String id : SOURCE_IDS) {
            sources.add(new VanillaRecipeSource(this, id, ctx.revision(),
                    available(snapshot, id), ctx));
        }
        return List.copyOf(sources);
    }

    private static VanillaRecipeSnapshot forProvider(VanillaRecipeSnapshot snapshot, String sourceId,
            RecipeReadContext ctx) {
        List<VanillaScanIssue> issues = new ArrayList<>();
        for (VanillaScanIssue issue : snapshot.issues()) {
            Object provider = issue.args().get("provider");
            if (sourceId.equals(provider)) issues.add(issue);
        }
        if (VanillaRecipeDiagnostics.IC2.equals(sourceId) && !available(snapshot, sourceId)) {
            boolean present = issues.stream().anyMatch(i -> i.messageKey().endsWith(".provider_unavailable"));
            if (!present) issues.add(VanillaRecipeDiagnostics.issue(PlanSeverity.INFO,
                    "provider_unavailable", sourceId, java.util.Map.of("sample", "ic2")));
        }
        boolean ic2Available = available(snapshot, sourceId);
        return switch (sourceId) {
            case VanillaRecipeDiagnostics.VANILLA_CRAFTING -> new VanillaRecipeSnapshot(snapshot.observedAtTick(),
                    snapshot.crafting(), List.of(), List.of(), List.of(), List.of(), issues);
            case VanillaRecipeDiagnostics.VANILLA_FURNACE -> new VanillaRecipeSnapshot(snapshot.observedAtTick(),
                    List.of(), List.of(), snapshot.furnace(), snapshot.furnaceFuels(), List.of(), issues);
            case VanillaRecipeDiagnostics.IC2 -> new VanillaRecipeSnapshot(snapshot.observedAtTick(),
                    List.of(), List.of(), List.of(), List.of(),
                    ic2Available ? snapshot.ic2() : List.of(), issues);
            case VanillaRecipeDiagnostics.CUSTOM_WORKBENCH -> new VanillaRecipeSnapshot(snapshot.observedAtTick(),
                    List.of(), snapshot.custom(), List.of(), List.of(), List.of(), issues);
            default -> throw new IllegalArgumentException("unsupported recipe sourceId: " + sourceId);
        };
    }

    private static boolean available(VanillaRecipeSnapshot snapshot, String sourceId) {
        if (!VanillaRecipeDiagnostics.IC2.equals(sourceId)) return true;
        for (VanillaScanIssue issue : snapshot.issues()) {
            if (sourceId.equals(issue.args().get("provider"))
                    && issue.messageKey().endsWith(".provider_unavailable")) return false;
        }
        return true;
    }

    private static void checkSource(String sourceId) {
        if (sourceId == null || !SOURCE_IDS.contains(sourceId)) {
            throw new IllegalArgumentException("unsupported recipe sourceId: " + sourceId);
        }
    }
}
