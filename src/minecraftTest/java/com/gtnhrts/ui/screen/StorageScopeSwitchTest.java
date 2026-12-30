package com.gtnhrts.ui.screen;

import com.gtnhrts.ui.core.settings.SettingsId;
import com.gtnhrts.ui.core.settings.SettingsSectionId;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Properties;
import java.util.function.Predicate;

import static com.gtnhrts.ui.core.settings.SettingsId.ONLY_LISTED_STORAGE;
import static com.gtnhrts.ui.core.settings.SettingsId.PREFERRED_FLUID_CONTAINER;
import static com.gtnhrts.ui.screen.StorageScopeSwitch.Result.*;
import static org.junit.jupiter.api.Assertions.*;

class StorageScopeSwitchTest {
    private static final Predicate<Boolean> NO_WRITE = ignored -> fail("Unexpected storage policy change");
    private final Object world = new Object();
    private final StorageScopeSwitch restricted = new StorageScopeSwitch(world, "sp_base#d0", true, false);

    @Test void directEnableButRequireExplicitConfirmationBeforeBroadening() {
        var ordinary = new StorageScopeSwitch(world, restricted.worldId(), false, false);
        assertEquals(ENABLED, ordinary.change(ordinary, true, false, value -> value));
        assertEquals(CONFIRM, restricted.change(restricted, false, false, NO_WRITE));
        assertEquals(DISABLED, restricted.change(restricted, false, true, value -> !value));
        assertEquals(FAILED, restricted.change(restricted, false, true, value -> false));
        assertEquals(FAILED, ordinary.change(ordinary, true, false, value -> false));
        assertEquals(STALE, restricted.change(ordinary, false, true, NO_WRITE));
    }

    @Test void confirmationCannotBeReusedAcrossSessionsDimensionsOrTasks() {
        var rejoined = new StorageScopeSwitch(new Object(), restricted.worldId(), true, false);
        var teleported = new StorageScopeSwitch(world, "sp_base#d1", true, false);
        var switched = new StorageScopeSwitch(world, "sp_other#d0", true, false);
        var busy = new StorageScopeSwitch(world, restricted.worldId(), true, true);
        assertEquals(UNAVAILABLE, restricted.change(StorageScopeSwitch.UNAVAILABLE, false, true, NO_WRITE));
        assertEquals(STALE, restricted.change(rejoined, false, true, NO_WRITE));
        assertEquals(STALE, restricted.change(teleported, false, true, NO_WRITE));
        assertEquals(STALE, restricted.change(switched, false, true, NO_WRITE));
        assertEquals(BUSY, restricted.change(busy, false, true, NO_WRITE));
        assertEquals(BUSY, busy.change(restricted, false, true, NO_WRITE));
        var unrestrictedBusy = new StorageScopeSwitch(world, restricted.worldId(), false, true);
        assertEquals(BUSY, unrestrictedBusy.change(unrestrictedBusy, true, false, NO_WRITE));
    }

    @Test void firstStorageSettingIsSearchableAndOutsideGroupReset() throws IOException {
        assertEquals(ONLY_LISTED_STORAGE, Arrays.stream(SettingsId.values())
                .filter(id -> id.section == SettingsSectionId.HELPERS).findFirst().orElseThrow());
        assertFalse(ONLY_LISTED_STORAGE.supportsDefaultReset());
        assertTrue(SettingsId.RETURN_BORROWED_TOOLS.supportsDefaultReset());
        for (var lang : new String[]{"zh_CN", "en_US"}) {
            var labels = new Properties();
            try (var stream = getClass().getResourceAsStream("/assets/gtnhrts/lang/" + lang + ".lang")) {
                assertNotNull(stream);
                labels.load(new InputStreamReader(stream, StandardCharsets.UTF_8));
            }
            var label = labels.getProperty(ONLY_LISTED_STORAGE.labelKey);
            var hint = labels.getProperty(ONLY_LISTED_STORAGE.hintKey);
            assertNotNull(label);
            assertNotNull(hint);
            assertTrue(SettingsRows.matchesQuery(ONLY_LISTED_STORAGE, "", "", label, hint,
                    lang.equals("zh_CN") ? "指定仓储" : "designated storage"));
            assertTrue(SettingsRows.matchesQuery(PREFERRED_FLUID_CONTAINER, "", "",
                    labels.getProperty(PREFERRED_FLUID_CONTAINER.labelKey),
                    labels.getProperty(PREFERRED_FLUID_CONTAINER.hintKey),
                    lang.equals("zh_CN") ? "储罐优先级" : "tank priority"));
        }
    }
}
