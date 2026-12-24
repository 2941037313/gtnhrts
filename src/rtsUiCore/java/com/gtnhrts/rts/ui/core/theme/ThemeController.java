package com.gtnhrts.rts.ui.core.theme;

import com.gtnhrts.rts.api.ui.ThemeTokens;
import java.util.Objects;

/**
 * Stateful-by-instance theme switch coordinator. It only swaps token snapshots and increments
 * its own revision; it never persists preferences or touches pages/drafts/business state.
 */
public final class ThemeController {

    private final ThemeRegistry registry;
    private ThemeTokens active;
    private long revision;

    public ThemeController(ThemeRegistry registry) {
        this.registry = Objects.requireNonNull(registry, "registry");
        this.active = DefaultThemes.defaultTokens();
        this.revision = 1L;
    }

    public ThemeController() {
        this(new ThemeRegistry());
    }

    public ThemeTokens active() {
        return active;
    }

    public long revision() {
        return revision;
    }

    public ThemeRegistry registry() {
        return registry;
    }

    public ThemeResolution resolve(String id) {
        return registry.resolve(id);
    }

    public ThemeSwitchResult switchTo(String id) {
        Objects.requireNonNull(id, "id");
        ThemeResolution resolution = registry.resolve(id);
        ThemeTokens fallback = DefaultThemes.defaultTokens();
        if (!resolution.accepted()) {
            if (!active.id().equals(fallback.id()) || !active.equals(fallback)) {
                active = fallback;
                revision++;
            }
            return new ThemeSwitchResult(false, ThemeResolver.ERROR_CODE,
                    resolution.messageKey(), active, revision);
        }
        ThemeTokens resolved = resolution.tokens();
        boolean sameActive = active.id().equals(resolved.id()) && active.equals(resolved);
        if (!sameActive) {
            active = resolved;
            revision++;
        }
        return new ThemeSwitchResult(true, resolution.code(), resolution.messageKey(), active, revision);
    }
}
