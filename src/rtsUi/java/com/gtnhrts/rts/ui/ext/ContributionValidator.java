package com.gtnhrts.rts.ui.ext;

import com.gtnhrts.rts.api.ext.Contribution;
import com.gtnhrts.rts.api.ext.ExtensionPoint;
import com.gtnhrts.rts.api.module.*;
import com.gtnhrts.rts.api.ui.OverlayKind;
import com.gtnhrts.rts.ui.core.runtime.PageRegistry;
import java.util.*;

/** Pure owner/namespace/state/shape validation; rejection is a value, never an exception to callers. */
public final class ContributionValidator {
    public static final String REJECT_CODE = "RTS-MOD-010";
    public static final String REJECT_KEY = "rts.ui.ext.contribution.rejected";
    private static final String MODULE = "[a-z0-9][a-z0-9_-]*";
    private static final String SEGMENT = "[a-z][a-z0-9_-]*";
    private static final String ID = SEGMENT + "(?:\\." + SEGMENT + ")*";
    private ContributionValidator() { }
    /** Returns null when valid, otherwise a stable non-sensitive reason token. */
    public static String validate(Contribution<?> contribution, ExtensionPoint<?> expected, ModuleId caller, ModuleState state) {
        if (contribution == null || expected == null) return "missing";
        if (!expected.id().equals(contribution.point().id()) || !expected.type().equals(contribution.point().type())) return "pointMismatch";
        if (contribution.owner() == null || contribution.owner().value() == null) return "ownerMissing";
        String owner = contribution.owner().value();
        if (!owner.matches(MODULE)) return "ownerMalformed";
        if (caller != null && !caller.equals(contribution.owner())) return "ownerMismatch";
        if (state != ModuleState.ENABLED) return "moduleState:" + state;
        String prefix = "rts." + owner + ".";
        Object value = contribution.value();
        if (expected == UiExtensionPoints.PAGE) {
            if (!(value instanceof UiPageContribution page)) return "typeMismatch";
            String id = page.page().value();
            if (!id.startsWith(prefix) || !PageRegistry.isValidPageId(id) || !page.owner().equals(contribution.owner())
                    || page.titleKey().isBlank() || page.order() < 0) return "pageNamespaceOrShape";
            if (!id.substring(prefix.length()).matches(ID)) return "pageNamespaceOrShape";
            return page.factory() == null ? "factoryMissing" : null;
        }
        if (expected == UiExtensionPoints.PANEL) {
            if (!(value instanceof UiPanelContribution panel)) return "typeMismatch";
            String id = panel.id().value();
            if (!id.startsWith(prefix) || !id.substring(prefix.length()).matches(ID)
                    || !panel.owner().equals(contribution.owner()) || panel.titleKey().isBlank() || panel.order() < 0
                    || !PageRegistry.isValidPageId(panel.hostPage().value())) return "panelNamespaceOrShape";
            return panel.factory() == null ? "factoryMissing" : null;
        }
        if (expected == UiExtensionPoints.OVERLAY) {
            if (!(value instanceof UiOverlayContribution overlay)) return "typeMismatch";
            String id = overlay.id();
            if (!id.startsWith(prefix) || !id.substring(prefix.length()).matches(ID) || !overlay.owner().equals(contribution.owner())
                    || overlay.kind() == null || !Double.isFinite(overlay.zOrder()) || overlay.zOrder() < 0.0d
                    || overlay.zOrder() > 2000.0d || overlay.factory() == null) return "overlayNamespaceOrShape";
            if (overlay.passThrough() && overlay.kind() != OverlayKind.HUD) return "passThroughOnlyHud";
            if ((overlay.kind() == OverlayKind.POPUP && overlay.zOrder() < 900.0d)
                    || (overlay.kind() == OverlayKind.SCREEN_MODAL && overlay.zOrder() < 1000.0d)) return "modalSlotMisaligned";
            return null;
        }
        if (expected == UiExtensionPoints.COMMAND) {
            if (!(value instanceof UiCommandContribution command)) return "typeMismatch";
            String type = command.type();
            if (!type.startsWith(prefix) || !type.substring(prefix.length()).matches(ID) || !command.owner().equals(contribution.owner())
                    || !type.matches("[a-z][a-z0-9_-]*(?:\\.[a-z][a-z0-9_-]*)+")
                    || !command.labelKey().matches("[a-z][a-zA-Z0-9._-]{0,127}")) return "commandNamespaceOrShape";
            if (command.argKeys().size() > 32) return "commandArgWhitelist";
            Set<String> seen = new HashSet<>();
            for (String key : command.argKeys()) {
                if (key == null || !key.matches("[a-z][a-zA-Z0-9_]{0,63}") || key.equalsIgnoreCase("confirmToken")
                        || key.equalsIgnoreCase("handler") || !seen.add(key)) return "commandArgWhitelist";
            }
            return null;
        }
        return "unknownPoint";
    }
}
