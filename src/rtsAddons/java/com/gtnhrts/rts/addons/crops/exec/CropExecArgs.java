package com.gtnhrts.rts.addons.crops.exec;

import com.gtnhrts.rts.addons.crops.model.CropSpeciesId;
import com.gtnhrts.rts.api.core.Instruction;
import com.gtnhrts.rts.api.world.WorldPos;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** Strict immutable argument decoding for the five crops execution kinds. No unknown/default keys. */
public record CropExecArgs(
        String kind,
        String fieldId,
        WorldPos origin,
        WorldPos pos,
        int radius,
        String requirementSet,
        String seedToken,
        CropSpeciesId expectedSpecies,
        int parentSlot,
        String collectTo,
        String reason,
        boolean allowShovel) {
    private static final Pattern TOKEN = Pattern.compile("[A-Za-z0-9_.:/-]{1,160}");
    private static final Pattern SEED = Pattern.compile("[A-Za-z0-9_.:;/=+ -]{1,256}");
    public CropExecArgs { }

    public static CropExecArgs parse(Instruction instruction) {
        if (instruction == null) throw new IllegalArgumentException("instruction");
        return parse(instruction.kind(), instruction.args());
    }
    public static CropExecArgs parse(String kind, Map<String, String> raw) {
        if (!CropExecKinds.isKind(kind) || raw == null) throw new IllegalArgumentException("kind");
        Set<String> allowed = switch (kind) {
            case CropExecKinds.BUILD_FIELD -> Set.of("fieldId", "origin", "radius", "requirementSet");
            case CropExecKinds.PLANT -> Set.of("fieldId", "pos", "seedToken", "expectedSpecies");
            case CropExecKinds.HARVEST -> Set.of("fieldId", "pos", "expectedSpecies", "collectTo");
            case CropExecKinds.REPLENISH_PARENT -> Set.of("fieldId", "pos", "seedToken", "expectedSpecies",
                    "parentSlot");
            case CropExecKinds.CLEAR -> Set.of("fieldId", "pos", "reason", "allowShovel", "expectedSpecies");
            default -> Set.of();
        };
        if (!allowed.containsAll(raw.keySet())) throw new IllegalArgumentException("unknown arg");
        Set<String> requiredKeys = switch (kind) {
            case CropExecKinds.BUILD_FIELD -> Set.of("fieldId", "origin", "radius", "requirementSet");
            case CropExecKinds.PLANT -> Set.of("fieldId", "pos", "seedToken", "expectedSpecies");
            case CropExecKinds.HARVEST -> Set.of("fieldId", "pos", "expectedSpecies", "collectTo");
            case CropExecKinds.REPLENISH_PARENT -> Set.of("fieldId", "pos", "seedToken", "expectedSpecies",
                    "parentSlot");
            case CropExecKinds.CLEAR -> Set.of("fieldId", "pos", "reason", "allowShovel");
            default -> Set.of();
        };
        for (String required : requiredKeys) if (!raw.containsKey(required) || raw.get(required) == null
                || raw.get(required).isEmpty()) {
            throw new IllegalArgumentException("missing arg");
        }
        String fieldId = token(raw.get("fieldId"));
        WorldPos origin = raw.containsKey("origin") ? worldPos(raw.get("origin")) : null;
        WorldPos pos = raw.containsKey("pos") ? worldPos(raw.get("pos")) : null;
        int radius = raw.containsKey("radius") ? integer(raw.get("radius"), 1, 3) : 0;
        String requirementSet = raw.containsKey("requirementSet") ? token(raw.get("requirementSet")) : null;
        String seedToken = raw.containsKey("seedToken") ? seed(raw.get("seedToken")) : null;
        CropSpeciesId expected = raw.containsKey("expectedSpecies")
                ? CropSpeciesId.parse(raw.get("expectedSpecies")) : null;
        int parentSlot = raw.containsKey("parentSlot") ? integer(raw.get("parentSlot"), 0, 255) : -1;
        String collectTo = raw.containsKey("collectTo") ? tokenOrPath(raw.get("collectTo")) : null;
        String reason = raw.containsKey("reason") ? token(raw.get("reason")) : null;
        boolean shovel = raw.containsKey("allowShovel") && strictBoolean(raw.get("allowShovel"));
        return new CropExecArgs(kind, fieldId, origin, pos, radius, requirementSet, seedToken, expected,
                parentSlot, collectTo, reason, shovel);
    }
    private static String token(String value) {
        if (value == null || !TOKEN.matcher(value).matches()) throw new IllegalArgumentException("token");
        return value;
    }
    private static String tokenOrPath(String value) {
        if (value == null || value.length() > 160 || !value.matches("[A-Za-z0-9_.:/-]+")) {
            throw new IllegalArgumentException("collectTo");
        }
        return value;
    }
    private static String seed(String value) {
        if (value == null || !SEED.matcher(value).matches()) throw new IllegalArgumentException("seedToken");
        return value;
    }
    private static int integer(String raw, int min, int max) {
        if (raw == null || !raw.matches("-?[0-9]{1,9}")) throw new IllegalArgumentException("integer");
        int value = Integer.parseInt(raw);
        if (value < min || value > max) throw new IllegalArgumentException("integer range");
        return value;
    }
    private static WorldPos worldPos(String raw) {
        String[] parts = raw.split(":", -1);
        if (parts.length != 2) throw new IllegalArgumentException("world pos");
        String[] xyz = parts[1].split(",", -1);
        if (xyz.length != 3) throw new IllegalArgumentException("world pos");
        int dim = integer(parts[0], 0, 1_000_000);
        int x = integer(xyz[0], -30_000_000, 30_000_000);
        int y = integer(xyz[1], 0, 4095);
        int z = integer(xyz[2], -30_000_000, 30_000_000);
        return new WorldPos(dim, new com.gtnhrts.rts.api.world.BlockPos(x, y, z));
    }
    private static boolean strictBoolean(String raw) {
        if ("true".equals(raw)) return true;
        if ("false".equals(raw)) return false;
        throw new IllegalArgumentException("boolean");
    }
}
