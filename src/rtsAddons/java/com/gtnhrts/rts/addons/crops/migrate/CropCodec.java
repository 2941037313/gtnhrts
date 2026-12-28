package com.gtnhrts.rts.addons.crops.migrate;
import com.gtnhrts.rts.core.migrate.legacy.LegacyQueueCodec;
import java.util.*;
/** Strict read-only decoder for legacy crop-zone configuration/history. Never resolves seed inventory. */
public final class CropCodec {
    public record Zone(String fieldId, String origin, String size, String priority, boolean modAvailable,
            List<String> speciesHints, String sourceHash) {
        public Zone {
            Objects.requireNonNull(fieldId, "fieldId"); Objects.requireNonNull(origin, "origin");
            speciesHints = List.copyOf(speciesHints);
        }
    }
    private CropCodec() { }
    public static List<Map<String,String>> parse(String json) { return LegacyQueueCodec.parse(json); }
    public static Zone zone(Map<String,String> raw, String hash) {
        String id = raw.getOrDefault("fieldId", raw.getOrDefault("id", raw.getOrDefault("name", "legacy-field")));
        String origin = raw.getOrDefault("origin", raw.getOrDefault("min", "0,64,0"));
        String size = raw.getOrDefault("size", raw.getOrDefault("radius", "7x7"));
        String priority = raw.getOrDefault("priority", "10");
        boolean modAvailable = !Boolean.parseBoolean(raw.getOrDefault("missingMod", "false"))
                && !Boolean.parseBoolean(raw.getOrDefault("modMissing", "false"))
                && !"false".equalsIgnoreCase(raw.getOrDefault("cropsnh", "true"));
        List<String> hints = new ArrayList<>();
        String species = raw.getOrDefault("species", raw.getOrDefault("crop", ""));
        for (String s : species.split("[,;]")) if (!s.isBlank()) hints.add(s.trim());
        return new Zone(id.replaceAll("[^A-Za-z0-9_.-]", "_"), origin.replaceAll("[^A-Za-z0-9_,.:-]", "_"),
                size.replaceAll("[^A-Za-z0-9_x]", "_"), priority.replaceAll("[^0-9-]", ""), modAvailable, hints, hash);
    }
}
