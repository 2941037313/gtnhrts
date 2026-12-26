package com.gtnhrts.ui.core.settings;

import java.util.Locale;

/** Order in the settings rail. Original identifiers stay stable for saved preferences. */
public enum SettingsSectionId {
    DISPLAY, ANIMATION, HUD, CRAFT, MOVEMENT, CONTROLS, HELPERS, SOUND, KEYS, AI, SERVER, ABOUT;

    public final String titleKey = "gtnhrts.settings.group." + name().toLowerCase(Locale.ROOT);
}
