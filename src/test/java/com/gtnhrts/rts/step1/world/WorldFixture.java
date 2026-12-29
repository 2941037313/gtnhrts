package com.gtnhrts.rts.step1.world;

import com.gtnhrts.rts.api.world.BlockFace;
import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.api.world.ViewScope;
import com.gtnhrts.rts.api.world.WorldPos;
import com.gtnhrts.rts.automation.step1.world.Step1WorldDiscovery;
import com.gtnhrts.rts.automation.step1.world.Step1WorldService;
import com.gtnhrts.rts.automation.storage.registry.StorageDiscoveryService;
import com.gtnhrts.rts.automation.world.BlockStateKeys;
import com.gtnhrts.rts.automation.world.Box;
import com.gtnhrts.rts.automation.world.RawBlock;
import com.gtnhrts.rts.automation.world.RawEntity;
import com.gtnhrts.rts.automation.world.RawPlayer;
import com.gtnhrts.rts.automation.world.RawTile;
import com.gtnhrts.rts.automation.world.WorldQueryImpl;
import com.gtnhrts.rts.automation.world.WorldQueryPolicy;
import com.gtnhrts.rts.automation.world.WorldRevisionTracker;
import com.gtnhrts.rts.automation.world.WorldTileEntityQuery;
import com.gtnhrts.rts.automation.world.WorldTileEntityQueryImpl;
import com.gtnhrts.rts.automation.world.fakes.FakeWorldReadSource;
import com.gtnhrts.rts.automation.world.fakes.RecordingSink;
import com.gtnhrts.rts.core.runtime.Ticker;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Shared in-memory world for W2 tests: real {@link WorldQueryImpl}/{@link WorldTileEntityQueryImpl}
 * over the existing P029 fake read source, real {@link StorageDiscoveryService} and the real
 * {@link Step1WorldService}. Ground is stone at y=64; the player stands at (0,65,0); the world is
 * fully loaded and flat inside +/-16 so a scan around the origin can be complete.
 */
final class WorldFixture {

    static final int GROUND_Y = 64;
    static final int FEET_Y = 65;
    static final String IDENTITY = "w2-test:world|0|4242";

    static final RawBlock AIR = new RawBlock("minecraft:air", "m0", true, false, false, false, true, true,
            Set.of(BlockStateKeys.TAG_AIR, BlockStateKeys.TAG_REPLACEABLE));
    static final RawBlock STONE = new RawBlock("minecraft:stone", "m0", false, true, true, true, false, false,
            Set.of());

    final FakeWorldReadSource source = new FakeWorldReadSource();
    final RecordingSink sink = new RecordingSink();
    final AtomicLong tick = new AtomicLong(1L);
    final WorldRevisionTracker tracker = new WorldRevisionTracker();
    final WorldQueryImpl world;
    final WorldTileEntityQuery tiles;
    final StorageDiscoveryService discovery;
    final Step1WorldService service;
    final Ticker ticker;

    WorldFixture() {
        this(Step1WorldService.DEFAULT_RADIUS);
    }

    WorldFixture(int radius) {
        this(radius, true);
    }

    WorldFixture(int radius, boolean allChunksLoaded) {
        source.identity(IDENTITY).dimension(0).defaultBlock(AIR)
                .player(playerAt(0, FEET_Y, 0));
        if (allChunksLoaded) {
            for (int chunkX = -1; chunkX <= 1; chunkX++) {
                for (int chunkZ = -1; chunkZ <= 1; chunkZ++) {
                    source.loadChunk(chunkX, chunkZ);
                }
            }
        } else {
            source.loadChunk(0, 0);
        }
        for (int x = -16; x <= 16; x++) {
            for (int z = -16; z <= 16; z++) {
                source.putBlock(x, GROUND_Y, z, STONE);
            }
        }
        ticker = tick::get;
        world = new WorldQueryImpl(source, tracker, WorldQueryPolicy.standard(), List.of(), sink, tick::get);
        tiles = new WorldTileEntityQueryImpl(source, tracker, WorldQueryPolicy.standard(), sink);
        discovery = Step1WorldDiscovery.newDiscovery(world, tiles,
                Step1WorldDiscovery.stableScopeKeys(source), sink);
        service = new Step1WorldService(world, source, discovery, ticker, sink, radius);
    }

    static RawPlayer playerAt(int x, int y, int z) {
        return new RawPlayer(new WorldPos(0, new BlockPos(x, y + 1, z)),
                new WorldPos(0, new BlockPos(x, y, z)), BlockFace.NORTH, true, false, 0L);
    }

    static RawBlock solid(String blockId, boolean blocksSight) {
        return new RawBlock(blockId, "m0", false, true, blocksSight, true, false, false, Set.of());
    }

    static RawBlock chest() {
        return solid("minecraft:chest", false);
    }

    static RawBlock trappedChest() {
        return solid("minecraft:trapped_chest", false);
    }

    static RawBlock hopper() {
        return solid("minecraft:hopper", false);
    }

    static RawBlock furnace() {
        return solid("minecraft:furnace", true);
    }

    static RawBlock craftingTable() {
        return solid("minecraft:crafting_table", false);
    }

    /**
     * Places a target block with geometry close to vanilla: full-cube selection (click box) for
     * every target; collision height 0.875 for chests (so a chest top is not an integer standing
     * support) and 0.625 for hoppers; furnace/crafting table are full cubes.
     */
    WorldFixture target(int x, int y, int z, RawBlock block) {
        source.putBlock(x, y, z, block);
        double height = switch (block.blockId()) {
            case "minecraft:chest", "minecraft:trapped_chest" -> 0.875d;
            case "minecraft:hopper" -> 0.625d;
            default -> 1.0d;
        };
        source.setCollision(x, y, z, List.of(new Box(x + 0.0625d, y, z + 0.0625d,
                x + 0.9375d, y + height, z + 0.9375d)));
        source.setSelection(x, y, z, List.of(new Box(x, y, z, x + 1, y + 1, z + 1)));
        return this;
    }

    WorldFixture chest(int x, int z) {
        return target(x, FEET_Y, z, chest());
    }

    WorldFixture table(int x, int z) {
        return target(x, FEET_Y, z, craftingTable());
    }

    WorldFixture furnace(int x, int z) {
        return target(x, FEET_Y, z, furnace());
    }

    WorldFixture wall(int x, int y, int z) {
        source.putBlock(x, y, z, STONE);
        return this;
    }

    WorldFixture tile(int x, int y, int z, String blockId, String typeId, boolean inventoryLike) {
        source.addTile(new RawTile(new BlockPos(x, y, z), blockId, typeId, inventoryLike));
        return this;
    }

    WorldFixture entityAt(int x, int y, int z, String typeId, boolean player) {
        source.addEntity(new RawEntity(new WorldPos(0, new BlockPos(x, y, z)),
                new Box(x + 0.2, y, z + 0.2, x + 0.8, y + 1.8, z + 0.8), typeId, player));
        return this;
    }

    WorldFixture loadChunk(int chunkX, int chunkZ) {
        source.loadChunk(chunkX, chunkZ);
        return this;
    }

    WorldFixture removeBlock(int x, int y, int z) {
        source.putBlock(x, y, z, AIR);
        return this;
    }

    WorldPos feet() {
        return new WorldPos(0, new BlockPos(0, FEET_Y, 0));
    }

    long revision() {
        return world.revision();
    }

    /** One external snapshot over the same scope, used to bump the world revision deterministically. */
    WorldFixture observeSameScope() {
        world.snapshot(new ViewScope(0, feet(), service.radius()));
        return this;
    }
}
