package com.gtnhrts.rts.ui.core.theme;

import com.gtnhrts.rts.api.ui.ThemeTokens;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/** Built-ins plus validated custom definitions; duplicate/custom id collisions keep the old entry. */
public final class ThemeRegistry {

    private static final String CUSTOM_ID_PATTERN = "[a-z0-9][a-z0-9._-]{0,63}";

    private final LinkedHashMap<String, ThemeDefinition> definitions = new LinkedHashMap<>();

    public ThemeRegistry() {
        definitions.put(DefaultThemes.DEFAULT_ID, DefaultThemes.defaultDefinition());
        definitions.put(DefaultThemes.LIGHT_ID, DefaultThemes.lightDefinition());
    }

    public boolean register(ThemeDefinition definition) {
        Objects.requireNonNull(definition, "definition");
        String id = definition.id();
        if (!isValidCustomId(id) || definitions.containsKey(id)) {
            return false;
        }
        definitions.put(id, definition);
        return true;
    }

    public boolean unregister(String id) {
        Objects.requireNonNull(id, "id");
        if (DefaultThemes.isBuiltIn(id)) {
            return false;
        }
        return definitions.remove(id) != null;
    }

    public Optional<ThemeDefinition> get(String id) {
        Objects.requireNonNull(id, "id");
        return Optional.ofNullable(definitions.get(id));
    }

    public List<String> ids() {
        return List.copyOf(definitions.keySet());
    }

    public boolean contains(String id) {
        Objects.requireNonNull(id, "id");
        return definitions.containsKey(id);
    }

    public static boolean isValidCustomId(String id) {
        return id != null && id.matches(CUSTOM_ID_PATTERN) && !DefaultThemes.isBuiltIn(id);
    }

    public ThemeResolution resolve(String id) {
        Objects.requireNonNull(id, "id");
        ThemeDefinition definition = definitions.get(id);
        if (definition == null) {
            return new ThemeResolution(
                    DefaultThemes.defaultTokens(), false, ThemeResolver.ERROR_CODE,
                    ThemeResolver.FALLBACK_MESSAGE_KEY, List.of());
        }
        return ThemeResolver.resolve(DefaultThemes.defaultTokens(), definition);
    }
}
