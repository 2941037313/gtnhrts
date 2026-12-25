package com.gtnhrts.rts.architect.blueprint.capture;

import com.gtnhrts.rts.archcore.blueprint.model.BlueprintCaptureSpec;
import com.gtnhrts.rts.archcore.blueprint.model.BlueprintKeys;
import com.gtnhrts.rts.api.blueprint.Face;
import com.gtnhrts.rts.api.blueprint.GridPos;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;

/**
 * Captures supported covers per real face (never rotates/merges faces). Per-face cover id/tier and
 * allow-listed cover config are encoded deterministically under P079's existing geometric key
 * {@code cover_faces} in the cell's geometry ({@code props}, as required by the actual P079
 * validator; geometric keys are not valid in {@code config}):
 * <pre>FACE=coverId@tier{k=v,...};...</pre>
 * Entries are ordered by Face declaration order and config keys alphabetically. Unsupported or
 * unreadable cover fields are dropped with RTS-BLD-014 (face/key name only, no values). No cover
 * container/energy/network data is read; no cover config keys outside P079 are introduced.
 */
public final class CoverCapture {

    public static final String COVER_FACES_KEY = "cover_faces";
    private static final Pattern COVER_ID = Pattern.compile("[A-Za-z0-9_./:-]{1,128}");
    private static final Pattern CONFIG_TOKEN = Pattern.compile("[A-Za-z0-9_./:+-]{1,64}");
    private static final Set<String> COVER_CONFIG_KEYS;

    static {
        LinkedHashSet<String> keys = new LinkedHashSet<>(List.of(
                "color", "signal", "display", "activity", "mode", "enabled", "autoInput", "autoOutput",
                "inputMode", "outputMode", "circuit", "voltageTier", "parallel", "overclock", "maintenance",
                "recipe", "tierHint", "energyMode", "channel", "sideMode", "output_face", "ae_facing"));
        for (String key : keys) {
            if (!(BlueprintKeys.isConfig(key) || BlueprintKeys.isAllowedBeField(key))) {
                throw new IllegalStateException("cover config key not in P079 allow-list: " + key);
            }
        }
        COVER_CONFIG_KEYS = Collections.unmodifiableSet(keys);
    }

    public enum Status {
        PRESENT,
        ABSENT,
        UNSUPPORTED,
        UNREADABLE
    }

    public record CoverReading(String coverId, int tier, Map<String, String> config) {

        public CoverReading {
            Objects.requireNonNull(coverId, "coverId");
            if (!COVER_ID.matcher(coverId).matches()) {
                throw new IllegalArgumentException("invalid coverId token");
            }
            if (tier < 0 || tier > 1_000_000) {
                throw new IllegalArgumentException("cover tier must be in [0, 1000000]");
            }
            Objects.requireNonNull(config, "config");
            TreeMap<String, String> copy = new TreeMap<>();
            for (Map.Entry<String, String> entry : config.entrySet()) {
                String key = Objects.requireNonNull(entry.getKey(), "cover config key");
                String value = Objects.requireNonNull(entry.getValue(), "cover config value");
                if (key.isEmpty() || key.length() > 64 || value.length() > 128
                        || key.chars().anyMatch(c -> c < 0x20 || c == 0x7f)
                        || value.chars().anyMatch(c -> c < 0x20 || c == 0x7f)) {
                    throw new IllegalArgumentException("invalid cover config entry");
                }
                copy.put(key, value);
            }
            config = Collections.unmodifiableMap(copy);
        }
    }

    public record Probe(Status status, CoverReading reading, String reason) {

        public Probe {
            Objects.requireNonNull(status, "status");
            Objects.requireNonNull(reason, "reason");
            if (status == Status.PRESENT && reading == null) {
                throw new IllegalArgumentException("PRESENT needs a reading");
            }
            if (status != Status.PRESENT && reading != null) {
                throw new IllegalArgumentException("only PRESENT carries a reading");
            }
        }

        public static Probe absent() {
            return new Probe(Status.ABSENT, null, "");
        }

        public static Probe present(CoverReading reading) {
            return new Probe(Status.PRESENT, Objects.requireNonNull(reading, "reading"), "");
        }

        public static Probe unsupported(String reason) {
            return new Probe(Status.UNSUPPORTED, null, token(reason));
        }

        public static Probe unreadable(String reason) {
            return new Probe(Status.UNREADABLE, null, token(reason));
        }

        private static String token(String reason) {
            Objects.requireNonNull(reason, "reason");
            return reason.isEmpty() || reason.length() > 64 || reason.chars().anyMatch(c -> c < 0x21 || c > 0x7e)
                    ? "unsupportedCover" : reason;
        }
    }

    public record Result(Map<String, String> props) {

        public Result {
            Objects.requireNonNull(props, "props");
            props = Collections.unmodifiableMap(new TreeMap<>(props));
        }

        public boolean hasCovers() {
            return !props.isEmpty();
        }
    }

    private CoverCapture() {
    }

    public static Result capture(Map<Face, Probe> probes, GridPos local, CaptureIssueCollector collector) {
        Objects.requireNonNull(probes, "probes");
        Objects.requireNonNull(collector, "collector");
        List<String> entries = new ArrayList<>();
        for (Face face : Face.values()) {
            Probe probe = probes.get(face);
            if (probe == null || probe.status() == Status.ABSENT) {
                continue;
            }
            if (probe.status() == Status.UNSUPPORTED || probe.status() == Status.UNREADABLE) {
                collector.warning(CaptureIssueCollector.CODE_UNREADABLE, local,
                        "cover " + face.name() + " " + probe.reason());
                continue;
            }
            CoverReading reading = probe.reading();
            List<String> pairs = new ArrayList<>();
            for (Map.Entry<String, String> entry : reading.config().entrySet()) {
                String key = entry.getKey();
                String value = entry.getValue();
                boolean allowedKey = COVER_CONFIG_KEYS.contains(key)
                        && (BlueprintKeys.isConfig(key) || BlueprintKeys.isAllowedBeField(key));
                if (!allowedKey || !CONFIG_TOKEN.matcher(value).matches()) {
                    collector.warning(CaptureIssueCollector.CODE_UNREADABLE, local,
                            "cover " + face.name() + " config " + safeKey(key));
                    continue;
                }
                pairs.add(key + "=" + value);
            }
            StringBuilder entry = new StringBuilder();
            entry.append(face.name()).append('=').append(reading.coverId()).append('@').append(reading.tier());
            if (!pairs.isEmpty()) {
                entry.append('{').append(String.join(",", pairs)).append('}');
            }
            entries.add(entry.toString());
        }
        if (entries.isEmpty()) {
            return new Result(Map.of());
        }
        return new Result(Map.of(COVER_FACES_KEY, String.join(";", entries)));
    }

    public static Set<String> allowedConfigKeys() {
        return COVER_CONFIG_KEYS;
    }

    private static String safeKey(String key) {
        if (key == null) {
            return "<null>";
        }
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < Math.min(key.length(), 48); i++) {
            char c = key.charAt(i);
            out.append(c < 0x21 || c > 0x7e ? '_' : c);
        }
        return out.toString();
    }
}
