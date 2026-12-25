package com.gtnhrts.rts.ui.page.settings;

import com.gtnhrts.rts.api.config.ConfigService;
import com.gtnhrts.rts.api.config.ConfigSnapshot;
import com.gtnhrts.rts.api.config.ConfigUpdate;
import java.util.Map;

final class MockSupport {
    private MockSupport() { }
    static final class FakeConfig implements ConfigService {
        int writes, reloads;
        public ConfigSnapshot snapshot() { return new ConfigSnapshot(1L, Map.of("rts.ai.token", ConfigEditorModelTest.RAW_SECRET, "rts.ui.font.scale", 1.0d)); }
        public <T> T value(String key, Class<T> type) { throw new AssertionError(); }
        public boolean secretConfigured(String key) { return true; }
        public ConfigUpdate set(String key, Object value) { writes++; throw new AssertionError(); }
        public void reload() { reloads++; throw new AssertionError(); }
    }
}
