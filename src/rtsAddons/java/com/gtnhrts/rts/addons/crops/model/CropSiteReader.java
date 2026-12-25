package com.gtnhrts.rts.addons.crops.model;

import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.api.world.BlockView;
import com.gtnhrts.rts.api.world.Observation;
import com.gtnhrts.rts.api.world.WorldPos;
import com.gtnhrts.rts.api.world.WorldSnapshot;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Bounded read-only extraction of soil, water and light facts for one crop position. Nothing is
 * loaded or mutated; missing/unloaded entries are UNKNOWN and never treated as air, dry soil or
 * darkness. Water is counted only inside the supplied requirement's explicit bounded window.
 */
public final class CropSiteReader {

    private final CropLightProbe lightProbe;

    /** A null probe is allowed and means every light fact is unavailable (UNKNOWN). */
    public CropSiteReader(CropLightProbe lightProbe) {
        this.lightProbe = lightProbe;
    }

    public static CropSiteReader withoutLightProbe() {
        return new CropSiteReader(null);
    }

    public CropSite read(WorldSnapshot snapshot, WorldPos position, CropRequirement requirement) {
        Objects.requireNonNull(snapshot, "snapshot");
        Objects.requireNonNull(position, "position");
        Objects.requireNonNull(requirement, "requirement");
        return readIndexed(snapshot, indexOf(snapshot), position, requirement);
    }

    static Map<BlockPos, BlockView> indexOf(WorldSnapshot snapshot) {
        Map<BlockPos, BlockView> index = new HashMap<>();
        for (BlockView block : snapshot.blocks()) {
            if (block != null) {
                index.putIfAbsent(block.pos(), block);
            }
        }
        return index;
    }

    CropSite readIndexed(WorldSnapshot snapshot, Map<BlockPos, BlockView> index, WorldPos position,
            CropRequirement requirement) {
        if (snapshot.dimension() != position.dimension()) {
            return new CropSite(position, snapshot.revision(), snapshot.tick(), false,
                    CropSite.SoilFact.unknown(), CropSite.WaterFact.unknown(), CropSite.LightFact.unknown());
        }
        BlockView soilBlock = index.get(position.pos());
        boolean soilLoaded = soilBlock != null && soilBlock.loaded();
        CropSite.SoilFact soil;
        if (!soilLoaded) {
            soil = CropSite.SoilFact.unknown();
        } else {
            String blockId = soilBlock.blockId();
            if (blockId == null || blockId.isEmpty()) {
                soil = CropSite.SoilFact.unknown();
            } else {
                soil = CropSite.SoilFact.loaded(blockId, parseMoisture(soilBlock.stateKey()));
            }
        }

        CropSite.WaterFact water = readWater(index, position, requirement.water());
        CropSite.LightFact light = readLight(snapshot, position, soilLoaded);
        return new CropSite(position, snapshot.revision(), snapshot.tick(), true, soil, water, light);
    }

    private static Integer parseMoisture(String stateKey) {
        if (stateKey == null || stateKey.length() != 2 || stateKey.charAt(0) != 'm') {
            return null;
        }
        char digit = stateKey.charAt(1);
        if (digit < '0' || digit > '7') {
            return null;
        }
        return digit - '0';
    }

    private static CropSite.WaterFact readWater(Map<BlockPos, BlockView> index, WorldPos position,
            CropRequirement.Water requirement) {
        int radius = requirement.horizontalRadius();
        int allowedSources = 0;
        boolean coverageComplete = true;
        int baseX = position.pos().x();
        int baseY = position.pos().y();
        int baseZ = position.pos().z();
        for (int dx = -radius; dx <= radius; dx++) {
            for (int dz = -radius; dz <= radius; dz++) {
                for (int dy = requirement.minDy(); dy <= requirement.maxDy(); dy++) {
                    BlockView view = index.get(new BlockPos(baseX + dx, baseY + dy, baseZ + dz));
                    if (view == null || !view.loaded()) {
                        coverageComplete = false;
                    } else if (requirement.allowedBlockIds().contains(view.blockId())) {
                        allowedSources++;
                    }
                }
            }
        }
        return new CropSite.WaterFact(allowedSources, coverageComplete);
    }

    private CropSite.LightFact readLight(WorldSnapshot snapshot, WorldPos position, boolean soilLoaded) {
        if (lightProbe == null || !soilLoaded) {
            return CropSite.LightFact.unknown();
        }
        try {
            Optional<CropLightProbe.Sample> sample = lightProbe.sample(snapshot, position);
            if (sample == null || sample.isEmpty()) {
                return CropSite.LightFact.unknown();
            }
            CropLightProbe.Sample value = sample.get();
            return CropSite.LightFact.observed(value.blockLight(), value.skyLight());
        } catch (RuntimeException failure) {
            return CropSite.LightFact.unknown();
        }
    }

    /** Exposed for callers that want to inspect observation metadata without reading blocks. */
    public static boolean actionableObservation(WorldSnapshot snapshot) {
        Objects.requireNonNull(snapshot, "snapshot");
        Observation observation = snapshot.observation();
        return observation.confidence() == com.gtnhrts.rts.api.world.Confidence.CONFIRMED
                || observation.confidence() == com.gtnhrts.rts.api.world.Confidence.OBSERVED;
    }
}
