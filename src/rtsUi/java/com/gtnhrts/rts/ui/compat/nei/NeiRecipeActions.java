package com.gtnhrts.rts.ui.compat.nei;

import com.gtnhrts.rts.api.diag.Severity;
import com.gtnhrts.rts.api.ui.UiResult;
import com.gtnhrts.rts.ui.page.recipe.RecipeActions;
import com.gtnhrts.rts.ui.page.recipe.RecipePage;
import com.gtnhrts.rts.ui.page.recipe.RecipeSearchInput;
import com.gtnhrts.rts.ui.page.recipe.RecipeTabs;
import java.util.Map;
import java.util.Objects;
import java.util.function.LongSupplier;

/**
 * NEI recipe-page and selected-entry actions. Every successful path ends in a P110 recipe page
 * view change or a P110 {@link RecipeActions} PLAYER_UI command; nothing here starts a task,
 * reserves stock, confirms an order or retries a failed submission.
 */
public final class NeiRecipeActions {
    public static final long MAX_QUANTITY = 1_000_000L;
    public static final String BUTTON_ID = "r2.nei.recipe";
    public static final String BUTTON_LABEL_KEY = "rts.ui.nei.button.recipe";
    public static final String CODE_REJECTED = "RTS-UI-003";
    public static final String CODE_PENDING_OR_TIMEOUT = "RTS-UI-008";
    public static final String MSG_UNAVAILABLE = "rts.ui.nei.status.unavailable";
    public static final String MSG_INCOMPATIBLE = "rts.ui.nei.status.incompatible";
    public static final String MSG_FAILED = "rts.ui.nei.status.failed";
    public static final String MSG_INVALID_SELECTION = "rts.ui.nei.action.invalidSelection";
    public static final String MSG_UNVERIFIABLE = "rts.ui.nei.action.unverifiable";
    public static final String MSG_INVALID_ENTRY = "rts.ui.nei.action.invalidEntry";
    public static final String MSG_INVALID_QUANTITY = "rts.ui.nei.action.invalidQuantity";
    public static final String MSG_PENDING = "rts.ui.nei.action.pending";
    public static final String MSG_REJECTED = "rts.ui.nei.action.rejected";
    public static final String MSG_ACTION_FAILED = "rts.ui.nei.action.failed";

    /**
     * Value object for a NEI recipe-page selection. Keys are opaque R2 identities; no display text
     * is an identity. {@code quantity} is the user's requested multiplier and stays unvalidated
     * here so that {@link #onRecipe(Selection)} can reject illegal numbers explicitly.
     */
    public record Selection(String handlerId, int recipeIndex, String recipeKey, String nodeKey,
            String resultKey, String resultName, NeiEntry.Kind resultKind, long quantity) {
        public Selection {
            handlerId = handlerId == null ? "" : handlerId;
            recipeKey = recipeKey == null ? "" : recipeKey;
            nodeKey = nodeKey == null ? "" : nodeKey;
            resultKey = resultKey == null ? "" : resultKey;
            resultName = resultName == null ? "" : resultName;
        }

        public boolean structurallyValid() {
            return !handlerId.isBlank() && handlerId.length() <= 256
                    && recipeIndex >= 0 && !recipeKey.isBlank() && recipeKey.length() <= 512
                    && !nodeKey.isBlank() && nodeKey.length() <= 512
                    && !resultKey.isBlank() && resultKey.length() <= 512
                    && (resultKind == NeiEntry.Kind.ITEM || resultKind == NeiEntry.Kind.FLUID
                            || resultKind == NeiEntry.Kind.RECIPE);
        }

        public boolean quantityValid() {
            return quantity >= 1L && quantity <= MAX_QUANTITY;
        }
    }

    /** Result of the host's P110/P064-backed verification of one NEI recipe selection. */
    public record Verification(boolean verified, String nodeKey, String reasonCode) {
        public Verification {
            nodeKey = nodeKey == null ? "" : nodeKey;
            reasonCode = reasonCode == null ? "" : reasonCode;
        }

        public static Verification verified(String nodeKey) {
            return new Verification(true, nodeKey, "");
        }

        public static Verification unverified(String reasonCode) {
            return new Verification(false, "", reasonCode);
        }
    }

    /**
     * Host port that verifies a NEI selection against R2's recipe catalog and resolves its tree
     * node key. Returning null/false is a safe "cannot verify", never an invitation to fabricate a
     * recipe or run without a key.
     */
    @FunctionalInterface
    public interface RecipeVerifier {
        Verification verify(Selection selection);
    }

    /** NEI-side button model; {@code visible=false} means no entry is drawn at all. */
    public record RegionButton(String id, String labelKey, boolean visible, boolean enabled, String reasonKey) {
        public RegionButton {
            id = id == null ? "" : id;
            labelKey = labelKey == null ? "" : labelKey;
            reasonKey = reasonKey == null ? "" : reasonKey;
        }
    }

    private final NeiBridge bridge;
    private final RecipeVerifier verifier;
    private final RecipePage page;
    private final LongSupplier tick;

    public NeiRecipeActions(NeiBridge bridge, RecipeVerifier verifier, RecipePage page, LongSupplier tick) {
        this.bridge = Objects.requireNonNull(bridge, "bridge");
        this.verifier = verifier;
        this.page = page;
        this.tick = Objects.requireNonNull(tick, "tick");
    }

    private String unavailableMessageKey() {
        return switch (bridge.state()) {
            case INCOMPATIBLE -> MSG_INCOMPATIBLE;
            case FAILED -> MSG_FAILED;
            default -> MSG_UNAVAILABLE;
        };
    }

    private NeiActionResult unavailable() {
        return NeiActionResult.incompatible(NeiBridge.CODE_NEI_UNAVAILABLE, unavailableMessageKey());
    }

    /**
     * Entry button state for the current NEI recipe page. Hidden when NEI is absent/incompatible,
     * the page is not showing, or P110 is unwired; disabled when the current recipe cannot be
     * structurally validated or verified by R2.
     */
    public RegionButton recipeButton(boolean neiRecipePageOpen, Selection selection) {
        if (!bridge.available()) {
            return new RegionButton(BUTTON_ID, BUTTON_LABEL_KEY, false, false, unavailableMessageKey());
        }
        if (!neiRecipePageOpen || page == null) {
            return new RegionButton(BUTTON_ID, BUTTON_LABEL_KEY, false, false, MSG_UNAVAILABLE);
        }
        if (selection == null || !selection.structurallyValid()) {
            return new RegionButton(BUTTON_ID, BUTTON_LABEL_KEY, true, false, MSG_INVALID_SELECTION);
        }
        if (!selection.quantityValid()) {
            return new RegionButton(BUTTON_ID, BUTTON_LABEL_KEY, true, false, MSG_INVALID_QUANTITY);
        }
        Verification verification = verify(selection);
        if (verification == null || !verification.verified()) {
            return new RegionButton(BUTTON_ID, BUTTON_LABEL_KEY, true, false, MSG_UNVERIFIABLE);
        }
        return new RegionButton(BUTTON_ID, BUTTON_LABEL_KEY, true, true, "");
    }

    /**
     * Handles an R/select-number request from a NEI recipe page. Only a structurally valid and
     * R2-verified recipe reaches P110's whitelisted {@code recipe.select} command.
     */
    public NeiActionResult onRecipe(Selection selection) {
        if (!bridge.available()) {
            return unavailable();
        }
        if (selection == null || !selection.structurallyValid()) {
            return NeiActionResult.incompatible(CODE_REJECTED, MSG_INVALID_SELECTION);
        }
        if (!selection.quantityValid()) {
            return NeiActionResult.incompatible(CODE_REJECTED, MSG_INVALID_QUANTITY);
        }
        Verification verification = verify(selection);
        if (verification == null || !verification.verified()) {
            return NeiActionResult.incompatible("", MSG_UNVERIFIABLE);
        }
        if (page == null) {
            return NeiActionResult.error(CODE_PENDING_OR_TIMEOUT, MSG_ACTION_FAILED, "");
        }
        String nodeKey = verification.nodeKey().isBlank() ? selection.nodeKey() : verification.nodeKey();
        try {
            RecipeActions.Outcome outcome = page.actions().selectNode(page.state(), nodeKey,
                    selection.recipeKey(), "");
            return fromOutcome(outcome);
        } catch (RuntimeException failure) {
            return failed("nei.recipe", "select-threw", "");
        }
    }

    /**
     * Handles an item/fluid entry selected from NEI. With an R2 recipe key, an item is offered to
     * P110's {@code recipe.pick} command (preview/confirmation remain P110's job); otherwise the
     * entry opens/prefills the R2 recipe search view with its key. Never auto-orders.
     */
    public NeiActionResult onEntry(NeiEntry entry) {
        if (!bridge.available()) {
            return unavailable();
        }
        if (entry == null || (entry.kind() != NeiEntry.Kind.ITEM && entry.kind() != NeiEntry.Kind.FLUID)) {
            return NeiActionResult.incompatible(CODE_REJECTED, MSG_INVALID_ENTRY);
        }
        if (entry.quantity() < 0L || entry.quantity() > MAX_QUANTITY) {
            return NeiActionResult.incompatible(CODE_REJECTED, MSG_INVALID_QUANTITY);
        }
        if (page == null) {
            return NeiActionResult.error(CODE_PENDING_OR_TIMEOUT, MSG_ACTION_FAILED, "");
        }
        try {
            if (entry.kind() == NeiEntry.Kind.ITEM && !entry.recipeKey().isBlank()) {
                return fromOutcome(page.actions().pickManual(page.state(), entry.key(), entry.recipeKey()));
            }
            page.selectTab(RecipeTabs.SEARCH);
            long now = Math.max(0L, tick.getAsLong());
            page.searchView().applyDraft(entry.key(), now, page.state());
            page.tick(now + RecipeSearchInput.DEBOUNCE_TICKS);
            if (page.state().activeTab() != RecipeTabs.SEARCH) {
                return NeiActionResult.error(CODE_PENDING_OR_TIMEOUT, MSG_ACTION_FAILED, "");
            }
            return NeiActionResult.opened("");
        } catch (RuntimeException failure) {
            return failed("nei.entry", failure.getClass().getSimpleName(), "");
        }
    }

    /**
     * Sink that maps explicit favourite imports onto P110's {@code recipe.favorite} add command.
     * It reports only command acceptance, never optimistic favourite state.
     */
    public NeiFavorites.ImportSink favoriteImportSink() {
        return entry -> {
            if (page == null || entry == null) {
                return false;
            }
            try {
                RecipeActions.Outcome outcome = page.actions().favorite(page.state(), true,
                        entry.kind().wire(), entry.key());
                return outcome != null && outcome.submitted();
            } catch (RuntimeException failure) {
                bridge.report("RTS-UI-006", Severity.WARN, "nei.favorite",
                        Map.of("detail", "favorite-command-failed"));
                return false;
            }
        };
    }

    private Verification verify(Selection selection) {
        if (verifier == null) {
            return null;
        }
        try {
            return verifier.verify(selection);
        } catch (RuntimeException failure) {
            bridge.report("RTS-UI-006", Severity.WARN, "nei.verify",
                    Map.of("detail", "verifier-failed"));
            return null;
        }
    }

    private NeiActionResult fromOutcome(RecipeActions.Outcome outcome) {
        if (outcome == null) {
            return NeiActionResult.error(CODE_PENDING_OR_TIMEOUT, MSG_PENDING, "");
        }
        if (outcome.submitted()) {
            return NeiActionResult.opened(outcome.requestId());
        }
        if (outcome.awaitingVerification() || outcome.awaitingConfirmation()) {
            return NeiActionResult.error(CODE_PENDING_OR_TIMEOUT, MSG_PENDING, outcome.requestId());
        }
        String code = outcome.code() == null || outcome.code().isBlank() ? CODE_REJECTED : outcome.code();
        return NeiActionResult.error(code, MSG_REJECTED, outcome.requestId());
    }

    private NeiActionResult failed(String operation, String detail, String requestId) {
        bridge.report("RTS-UI-006", Severity.WARN, operation,
                detail == null || detail.isBlank() ? Map.of() : Map.of("detail", detail));
        return NeiActionResult.error(CODE_PENDING_OR_TIMEOUT, MSG_ACTION_FAILED, requestId);
    }
}
