package com.gtnhrts.rts.addons.crops.model.fakes;

import com.gtnhrts.rts.addons.crops.model.CropField;
import com.gtnhrts.rts.addons.crops.model.CropRequirement;
import com.gtnhrts.rts.addons.crops.model.CropRequirement.LightChannel;
import com.gtnhrts.rts.addons.crops.model.CropSpecies;
import com.gtnhrts.rts.addons.crops.model.CropSpeciesId;
import com.gtnhrts.rts.addons.crops.model.CropStats;
import com.gtnhrts.rts.addons.crops.model.CropTier;
import com.gtnhrts.rts.addons.crops.model.FieldCell;
import com.gtnhrts.rts.addons.crops.model.FieldPriority;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.api.world.BlockFace;
import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.api.world.BlockView;
import com.gtnhrts.rts.api.world.Confidence;
import com.gtnhrts.rts.api.world.Observation;
import com.gtnhrts.rts.api.world.PlayerView;
import com.gtnhrts.rts.api.world.WorldPos;
import com.gtnhrts.rts.api.world.WorldSnapshot;
import java.util.Collection;
import java.util.List;
import java.util.Set;

/** Shared deterministic fixtures for P121 tests; no production behavior lives here. */
public final class CropTestFixtures {

    public static final String SOURCE = "test";
    public static final String VERSION = "v1";
    public static final String FARMLAND = "minecraft:farmland";
    public static final String WATER = "minecraft:water";
    public static final String STONE = "minecraft:stone";

    private CropTestFixtures() {
    }

    public static CropSpeciesId sp(String name) {
        return CropSpeciesId.of("test", name);
    }

    public static ItemKey key(String itemId) {
        return ItemKey.of(itemId, 0, "");
    }

    public static CropRequirement requirement(int minMoisture, int minLight, LightChannel channel) {
        return new CropRequirement(
                CropRequirement.Soil.of(Set.of(FARMLAND), minMoisture),
                CropRequirement.Water.of(Set.of(WATER), 4, 0, 1),
                CropRequirement.Light.of(minLight, channel));
    }

    public static CropRequirement simpleRequirement() {
        return requirement(0, 9, LightChannel.ANY);
    }

    public static CropSpecies species(String name, CropRequirement requirement) {
        return species(name, requirement, SOURCE, VERSION);
    }

    public static CropSpecies species(String name, CropRequirement requirement, String sourceId, String version) {
        return new CropSpecies(sp(name), "rts.crops.model.species." + name, CropTier.first(), CropStats.ZERO,
                List.of(key("test:seed_" + name)), List.of(key("test:product_" + name)), requirement,
                sourceId, version);
    }

    public static BlockView block(BlockPos pos, String blockId, boolean loaded, String stateKey) {
        return new BlockView(pos, blockId, stateKey, loaded, true, true, false, true, true, Set.of(),
                new Observation(1L, 1L, "test", Confidence.OBSERVED));
    }

    public static BlockView stone(BlockPos pos) {
        return block(pos, STONE, true, "");
    }

    public static BlockView farmland(BlockPos pos, Integer moisture) {
        return block(pos, FARMLAND, true, moisture == null ? "unknown" : "m" + moisture);
    }

    public static BlockView water(BlockPos pos) {
        return block(pos, WATER, true, "0");
    }

    public static WorldSnapshot snapshot(int dimension, long revision, long tick, Confidence confidence,
            Collection<BlockView> blocks) {
        WorldPos origin = new WorldPos(dimension, new BlockPos(0, 64, 0));
        return new WorldSnapshot(revision, dimension, tick,
                new Observation(tick, revision, "test", confidence),
                new PlayerView(origin, origin, BlockFace.NORTH, true, false, 0L), List.copyOf(blocks), List.of());
    }

    public static CropField field(String id, int dimension, BlockPos origin, int priority, boolean disabled,
            FieldCell... cells) {
        return new CropField(id, dimension, origin, FieldPriority.of(priority), disabled, List.of(cells));
    }

    public static FieldCell crop(int x, int z, CropSpeciesId species) {
        return FieldCell.crop(x, z, species);
    }

    public static FieldCell waterCell(int x, int z) {
        return FieldCell.water(x, z);
    }
}
