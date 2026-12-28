package com.gtnhrts.rts.addons.bees.driver;

import com.gtnhrts.rts.addons.bees.model.BeeSourcePolicy;
import com.gtnhrts.rts.addons.bees.model.BeeSpeciesId;
import com.gtnhrts.rts.addons.bees.model.BeeUnitKind;
import com.gtnhrts.rts.api.core.TaskSpec;
import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.api.world.WorldPos;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Strict parser for bees.run TaskSpec.params. Unknown keys/defaulted empties are rejected (201). */
public record BeeDriverParams(BeeTaskKinds.Mode mode, List<HiveTarget> hives, BeeSpeciesId targetSpecies,
        BeeUnitKind targetKind, String productKey, int count, int maxRounds, int maxWaitTicks,
        int keepLastPrincess, int keepLastDrone, boolean allowUseLastSource) {
    private static final Set<String> KEYS = Set.of(BeeTaskKinds.MODE, BeeTaskKinds.HIVES,
            BeeTaskKinds.TARGET_SPECIES, BeeTaskKinds.TARGET_KIND, BeeTaskKinds.PRODUCT_KEY, BeeTaskKinds.COUNT,
            BeeTaskKinds.MAX_ROUNDS, BeeTaskKinds.MAX_WAIT_TICKS, BeeTaskKinds.KEEP_LAST_PRINCESS,
            BeeTaskKinds.KEEP_LAST_DRONE, BeeTaskKinds.ALLOW_USE_LAST_SOURCE);
    private static final Pattern HIVE_ID = Pattern.compile("[A-Za-z0-9_.-]{1,32}");
    private static final Pattern HIVE_ENTRY = Pattern.compile(
            "([A-Za-z0-9_.-]{1,32})@(-?[0-9]+):(-?[0-9]+),(-?[0-9]+),(-?[0-9]+)");

    public record HiveTarget(String id, WorldPos pos) implements Comparable<HiveTarget> {
        public HiveTarget {
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(pos, "pos");
            if (!HIVE_ID.matcher(id).matches()) throw new IllegalArgumentException("invalid hive id");
            if (pos.dimension() < 0 || pos.pos().y() < 0 || pos.pos().y() > 4095)
                throw new IllegalArgumentException("invalid hive position");
        }

        @Override public int compareTo(HiveTarget other) {
            int cmp = Integer.compare(pos.dimension(), other.pos.dimension());
            if (cmp != 0) return cmp;
            cmp = Integer.compare(pos.pos().x(), other.pos.pos().x());
            if (cmp != 0) return cmp;
            cmp = Integer.compare(pos.pos().y(), other.pos.pos().y());
            if (cmp != 0) return cmp;
            cmp = Integer.compare(pos.pos().z(), other.pos.pos().z());
            return cmp != 0 ? cmp : id.compareTo(other.id);
        }
    }

    public BeeDriverParams {
        Objects.requireNonNull(mode, "mode");
        Objects.requireNonNull(hives, "hives");
        if (hives.isEmpty() || hives.size() > 32) throw new IllegalArgumentException("hives must contain 1..32 targets");
        List<HiveTarget> sorted = new ArrayList<>(hives);
        sorted.sort(Comparator.naturalOrder());
        Set<String> ids = new LinkedHashSet<>(), positions = new LinkedHashSet<>();
        for (HiveTarget target : sorted) {
            Objects.requireNonNull(target, "hive target");
            if (!ids.add(target.id())) throw new IllegalArgumentException("duplicate hive id");
            if (!positions.add(target.pos().dimension() + ":" + target.pos().pos().x() + ","
                    + target.pos().pos().y() + "," + target.pos().pos().z()))
                throw new IllegalArgumentException("duplicate hive position");
        }
        hives = Collections.unmodifiableList(sorted);
        if (count < 1 || count > 1_000_000) throw new IllegalArgumentException("count out of range");
        if (maxRounds < 1 || maxRounds > 1_000_000) throw new IllegalArgumentException("maxRounds out of range");
        if (maxWaitTicks < 1 || maxWaitTicks > 72_000_000) throw new IllegalArgumentException("maxWaitTicks out of range");
        if (keepLastPrincess < 0 || keepLastPrincess > 1024 || keepLastDrone < 0 || keepLastDrone > 1024)
            throw new IllegalArgumentException("keepLast bounds out of range");
        if (targetKind == null) targetKind = BeeUnitKind.QUEEN;
        if (targetSpecies != null && !targetSpecies.equals(BeeSpeciesId.parse(targetSpecies.canonical())))
            throw new IllegalArgumentException("invalid targetSpecies");
        if (productKey == null) productKey = "";
        switch (mode) {
            case BREED -> {
                if (targetSpecies == null) throw new IllegalArgumentException("BREED requires targetSpecies");
                if (!productKey.isEmpty()) throw new IllegalArgumentException("BREED does not accept productKey");
            }
            case COLLECT -> {
                if (!validProductKey(productKey))
                    throw new IllegalArgumentException("COLLECT requires a canonical productKey");
                if (targetSpecies != null) throw new IllegalArgumentException("COLLECT does not accept targetSpecies");
                if (targetKind != BeeUnitKind.QUEEN) throw new IllegalArgumentException("COLLECT does not accept targetKind");
            }
            case CHECK -> {
                if (targetSpecies != null || !productKey.isEmpty() || targetKind != BeeUnitKind.QUEEN)
                    throw new IllegalArgumentException("CHECK is read-only and accepts no species/product target");
            }
        }
    }

    public static BeeDriverParams parse(TaskSpec spec) {
        Objects.requireNonNull(spec, "spec");
        if (!BeeTaskKinds.KIND.equals(spec.kind().id())) throw new IllegalArgumentException("not a bees.run task");
        return parse(spec.params());
    }

    public static BeeDriverParams parse(Map<String, String> raw) {
        Objects.requireNonNull(raw, "params");
        for (String key : raw.keySet()) if (key == null || !KEYS.contains(key)) throw new IllegalArgumentException("unknown parameter");
        require(raw, BeeTaskKinds.MODE);
        require(raw, BeeTaskKinds.HIVES);
        BeeTaskKinds.Mode mode;
        try { mode = BeeTaskKinds.Mode.valueOf(raw.get(BeeTaskKinds.MODE)); }
        catch (RuntimeException invalid) { throw new IllegalArgumentException("invalid mode"); }
        List<HiveTarget> targets = parseHives(raw.get(BeeTaskKinds.HIVES));
        BeeSpeciesId species = raw.containsKey(BeeTaskKinds.TARGET_SPECIES)
                ? parseSpecies(raw.get(BeeTaskKinds.TARGET_SPECIES)) : null;
        BeeUnitKind kind = raw.containsKey(BeeTaskKinds.TARGET_KIND)
                ? parseKind(raw.get(BeeTaskKinds.TARGET_KIND)) : BeeUnitKind.QUEEN;
        String productKey = raw.getOrDefault(BeeTaskKinds.PRODUCT_KEY, "");
        int count = integer(raw, BeeTaskKinds.COUNT, 1);
        int maxRounds = integer(raw, BeeTaskKinds.MAX_ROUNDS, 4);
        int maxWait = integer(raw, BeeTaskKinds.MAX_WAIT_TICKS, 2400);
        int keepPrincess = integer(raw, BeeTaskKinds.KEEP_LAST_PRINCESS, 1);
        int keepDrone = integer(raw, BeeTaskKinds.KEEP_LAST_DRONE, 1);
        boolean allowLast = bool(raw, BeeTaskKinds.ALLOW_USE_LAST_SOURCE, false);
        return new BeeDriverParams(mode, targets, species, kind, productKey, count, maxRounds, maxWait,
                keepPrincess, keepDrone, allowLast);
    }

    public BeeSourcePolicy sourcePolicy() { return new BeeSourcePolicy(keepLastPrincess, keepLastDrone, 1, true); }

    public BeeWaitPolicy waitPolicy() { return BeeWaitPolicy.forDriver(maxWaitTicks); }

    public Map<String, String> canonicalParams() {
        java.util.LinkedHashMap<String, String> out = new java.util.LinkedHashMap<>();
        out.put(BeeTaskKinds.MODE, mode.name());
        List<String> hiveParts = new ArrayList<>();
        for (HiveTarget target : hives) hiveParts.add(target.id() + "@" + target.pos().dimension() + ":"
                + target.pos().pos().x() + "," + target.pos().pos().y() + "," + target.pos().pos().z());
        out.put(BeeTaskKinds.HIVES, String.join(",", hiveParts));
        if (targetSpecies != null) out.put(BeeTaskKinds.TARGET_SPECIES, targetSpecies.canonical());
        out.put(BeeTaskKinds.TARGET_KIND, targetKind.name());
        if (!productKey.isEmpty()) out.put(BeeTaskKinds.PRODUCT_KEY, productKey);
        out.put(BeeTaskKinds.COUNT, Integer.toString(count));
        out.put(BeeTaskKinds.MAX_ROUNDS, Integer.toString(maxRounds));
        out.put(BeeTaskKinds.MAX_WAIT_TICKS, Integer.toString(maxWaitTicks));
        out.put(BeeTaskKinds.KEEP_LAST_PRINCESS, Integer.toString(keepLastPrincess));
        out.put(BeeTaskKinds.KEEP_LAST_DRONE, Integer.toString(keepLastDrone));
        out.put(BeeTaskKinds.ALLOW_USE_LAST_SOURCE, Boolean.toString(allowUseLastSource));
        return Collections.unmodifiableMap(out);
    }

    private static List<HiveTarget> parseHives(String text) {
        if (text == null || text.isBlank() || text.length() > 2048) throw new IllegalArgumentException("invalid hives");
        List<HiveTarget> out = new ArrayList<>();
        Matcher matcher = HIVE_ENTRY.matcher(text);
        int end = 0;
        while (matcher.find()) {
            if (matcher.start() != end) throw new IllegalArgumentException("invalid hive target");
            String id = matcher.group(1);
            int dim = parseBounded(matcher.group(2), 0, Integer.MAX_VALUE);
            WorldPos pos = new WorldPos(dim, new BlockPos(
                    parseBounded(matcher.group(3), Integer.MIN_VALUE, Integer.MAX_VALUE),
                    parseBounded(matcher.group(4), 0, 4095),
                    parseBounded(matcher.group(5), Integer.MIN_VALUE, Integer.MAX_VALUE)));
            out.add(new HiveTarget(id, pos));
            end = matcher.end();
            if (end < text.length()) {
                if (text.charAt(end) != ',') throw new IllegalArgumentException("invalid hive separator");
                end++;
                if (end == text.length()) throw new IllegalArgumentException("trailing hive separator");
            }
        }
        if (end != text.length() || out.isEmpty()) throw new IllegalArgumentException("invalid hive list");
        return out;
    }

    private static BeeSpeciesId parseSpecies(String text) {
        try { return BeeSpeciesId.parse(text); }
        catch (RuntimeException invalid) { throw new IllegalArgumentException("invalid targetSpecies"); }
    }

    private static BeeUnitKind parseKind(String text) {
        try { return BeeUnitKind.valueOf(text); }
        catch (RuntimeException invalid) { throw new IllegalArgumentException("invalid targetKind"); }
    }

    private static void require(Map<String, String> raw, String key) {
        String value = raw.get(key);
        if (value == null || value.isBlank()) throw new IllegalArgumentException("missing " + key);
    }

    private static boolean validProductKey(String value) {
        if (value.isEmpty() || value.length() > 512) return false;
        for (int i = 0; i < value.length(); i++) if (value.charAt(i) < 0x20 || value.charAt(i) == 0x7f) return false;
        return true;
    }

    private static int integer(Map<String, String> raw, String key, int fallback) {
        String value = raw.get(key);
        if (value == null) return fallback;
        try { return Integer.parseInt(value); }
        catch (NumberFormatException invalid) { throw new IllegalArgumentException("invalid " + key); }
    }

    private static int parseBounded(String text, int min, int max) {
        try {
            int value = Integer.parseInt(text);
            if (value < min || value > max) throw new IllegalArgumentException("integer out of range");
            return value;
        } catch (NumberFormatException invalid) { throw new IllegalArgumentException("invalid integer"); }
    }

    private static boolean bool(Map<String, String> raw, String key, boolean fallback) {
        String value = raw.get(key);
        if (value == null) return fallback;
        if ("true".equals(value)) return true;
        if ("false".equals(value)) return false;
        throw new IllegalArgumentException("invalid " + key);
    }
}
