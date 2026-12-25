package com.gtnhrts.rts.architect.blueprint.capture;

import com.gtnhrts.rts.archcore.blueprint.model.BlueprintCaptureSpec;
import com.gtnhrts.rts.api.blueprint.Face;
import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.api.world.BlockView;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/**
 * Read-only capture port for block metadata, block-state properties, raw candidate BE/machine
 * fields, per-face covers and structural roles. P029's WorldSnapshot has no BE/NBT view, so the MC
 * integration (P147) supplies one neutral {@link BlockObservation} per loaded cell; this package
 * never reads a World/TileEntity/NBT handle directly. Raw fields are projected only through the
 * P079 allow-list and privacy boundary; forbidden fields are dropped without being logged.
 */
public final class BlockEntityCapture {

    @FunctionalInterface
    public interface ReadSource {
        /**
         * Called only for cells already proven loaded in the snapshot. Must not force-load chunks,
         * write NBT/world or expose container/energy/network contents; return null to fail capture.
         */
        BlockObservation read(BlockPos worldPos, BlockView block);
    }

    /**
     * Neutral observation. {@code knownBlock=false} keeps the raw blockId as missing (011).
     * {@code readable=false} still carries real block meta/properties but no trusted BE/machine/
     * cover/role data (014). {@code typeId} empty means no tile; P054 lookup then uses block/state.
     */
    public record BlockObservation(
            boolean knownBlock,
            boolean readable,
            int meta,
            Map<String, String> properties,
            String typeId,
            Map<String, String> rawFields,
            Map<Face, CoverCapture.Probe> covers,
            CaptureAnchorResolver.RoleProbe role) {

        public BlockObservation {
            if (meta < 0 || meta > 65_535) {
                throw new IllegalArgumentException("block meta must be in [0, 65535]");
            }
            properties = textMap(properties, "properties", 256, 128);
            typeId = Objects.requireNonNull(typeId, "typeId");
            if (typeId.length() > 256 || typeId.chars().anyMatch(c -> c < 0x20 || c == 0x7f)) {
                throw new IllegalArgumentException("invalid typeId");
            }
            rawFields = textMap(rawFields, "rawFields", 128, 65_536);
            Objects.requireNonNull(covers, "covers");
            Map<Face, CoverCapture.Probe> coverCopy = new LinkedHashMap<>();
            for (Map.Entry<Face, CoverCapture.Probe> entry : covers.entrySet()) {
                coverCopy.put(Objects.requireNonNull(entry.getKey(), "cover face"),
                        Objects.requireNonNull(entry.getValue(), "cover probe"));
            }
            covers = Collections.unmodifiableMap(coverCopy);
            Objects.requireNonNull(role, "role");
        }

        public static BlockObservation plain(int meta, Map<String, String> properties, String typeId) {
            return new BlockObservation(true, true, meta, properties, typeId, Map.of(), Map.of(),
                    CaptureAnchorResolver.RoleProbe.none());
        }

        public static BlockObservation unreadable(int meta, Map<String, String> properties, String typeId) {
            return new BlockObservation(true, false, meta, properties, typeId, Map.of(), Map.of(),
                    CaptureAnchorResolver.RoleProbe.unreadable());
        }

        private static Map<String, String> textMap(Map<String, String> input, String name, int maxKey,
                int maxValue) {
            Objects.requireNonNull(input, name);
            TreeMap<String, String> copy = new TreeMap<>();
            for (Map.Entry<String, String> entry : input.entrySet()) {
                String key = Objects.requireNonNull(entry.getKey(), name + " key");
                String value = Objects.requireNonNull(entry.getValue(), name + " value");
                if (key.isEmpty() || key.length() > maxKey || value.length() > maxValue
                        || key.chars().anyMatch(c -> c < 0x20 || c == 0x7f)
                        || value.chars().anyMatch(c -> c == 0x7f)) {
                    throw new IllegalArgumentException("invalid " + name + " entry");
                }
                copy.put(key, value);
            }
            return Collections.unmodifiableMap(copy);
        }
    }

    /** Sanitized projection for one known block; unknown blocks are handled by BlueprintCapture. */
    public record Projection(boolean knownBlock, boolean readable, int meta, Map<String, String> props,
            Map<String, String> config, Map<String, String> beFields, int privacyFieldsDropped) {

        public Projection {
            Objects.requireNonNull(props, "props");
            Objects.requireNonNull(config, "config");
            Objects.requireNonNull(beFields, "beFields");
            props = Collections.unmodifiableMap(new TreeMap<>(props));
            config = Collections.unmodifiableMap(new TreeMap<>(config));
            beFields = Collections.unmodifiableMap(new TreeMap<>(beFields));
            if (privacyFieldsDropped < 0) {
                throw new IllegalArgumentException("privacyFieldsDropped must be >= 0");
            }
        }
    }

    private BlockEntityCapture() {
    }

    /**
     * Projects candidate raw fields of a known block through {@link CapturePrivacyFilter}. If the
     * read view is unreadable, nothing from rawFields is inspected and 014 is recorded; raw block
     * identity/meta remain. Block-state orientation keys are stripped here so only the actual
     * block-state properties can supply facing (BlueprintCapture adds that observation).
     */
    public static Projection project(BlockView block, BlockObservation observation, BlueprintCaptureSpec spec,
            GridPos local, CaptureIssueCollector collector) {
        Objects.requireNonNull(block, "block");
        Objects.requireNonNull(observation, "observation");
        Objects.requireNonNull(spec, "spec");
        Objects.requireNonNull(local, "local");
        Objects.requireNonNull(collector, "collector");
        if (!observation.knownBlock()) {
            return new Projection(false, observation.readable(), observation.meta(), Map.of(), Map.of(), Map.of(), 0);
        }
        if (!observation.readable()) {
            collector.warning(CaptureIssueCollector.CODE_UNREADABLE, local, "block entity unreadable");
            return new Projection(true, false, observation.meta(), Map.of(), Map.of(), Map.of(), 0);
        }
        CapturePrivacyFilter.FilterResult filtered = CapturePrivacyFilter.filter(block.blockId(),
                observation.rawFields(), spec, local, collector);
        TreeMap<String, String> props = new TreeMap<>(filtered.props());
        props.remove("facing");
        props.remove("frontfacing");
        props.remove("upwards_facing");
        return new Projection(true, true, observation.meta(), props, filtered.config(), filtered.beFields(),
                filtered.privacyFieldsDropped());
    }
}
