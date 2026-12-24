package com.gtnhrts.rts.automation.world.fakes;

import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.api.world.ViewScope;
import com.gtnhrts.rts.automation.world.Box;
import com.gtnhrts.rts.automation.world.RawBlock;
import com.gtnhrts.rts.automation.world.RawEntity;
import com.gtnhrts.rts.automation.world.RawPlayer;
import com.gtnhrts.rts.automation.world.RawTile;
import com.gtnhrts.rts.automation.world.WorldReadSource;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** Deterministic in-memory read source and spy for P029 contract/bounds/revision/collision tests. */
public final class FakeWorldReadSource implements WorldReadSource {

    private Optional<String> identity = Optional.of("test:world");
    private int dimension;
    private Optional<RawPlayer> player = Optional.empty();
    private final Set<Long> loadedChunks = new HashSet<>();
    private final Map<BlockPos, RawBlock> blocks = new LinkedHashMap<>();
    private final Set<BlockPos> failingBlocks = new HashSet<>();
    private final Map<BlockPos, List<Box>> collisions = new LinkedHashMap<>();
    private final Map<BlockPos, List<Box>> selections = new LinkedHashMap<>();
    private final List<RawTile> tiles = new ArrayList<>();
    private final List<RawEntity> entities = new ArrayList<>();
    private RawBlock defaultBlock;
    private int readBlockCalls;
    private int chunkLoadedCalls;
    private int tileReadCalls;
    private int entityReadCalls;
    private final List<BlockPos> readPositions = new ArrayList<>();

    public FakeWorldReadSource identity(String value) {
        this.identity = Optional.ofNullable(value);
        return this;
    }

    public FakeWorldReadSource dimension(int value) {
        this.dimension = value;
        return this;
    }

    public FakeWorldReadSource player(RawPlayer value) {
        this.player = Optional.ofNullable(value);
        return this;
    }

    public FakeWorldReadSource defaultBlock(RawBlock value) {
        this.defaultBlock = value;
        return this;
    }

    public FakeWorldReadSource putBlock(int x, int y, int z, RawBlock value) {
        blocks.put(new BlockPos(x, y, z), value);
        return this;
    }

    public FakeWorldReadSource failBlock(int x, int y, int z, boolean fail) {
        BlockPos pos = new BlockPos(x, y, z);
        if (fail) {
            failingBlocks.add(pos);
        } else {
            failingBlocks.remove(pos);
        }
        return this;
    }

    public FakeWorldReadSource loadChunk(int chunkX, int chunkZ) {
        loadedChunks.add(chunkKey(chunkX, chunkZ));
        return this;
    }

    public FakeWorldReadSource setCollision(int x, int y, int z, List<Box> boxes) {
        collisions.put(new BlockPos(x, y, z), List.copyOf(boxes));
        return this;
    }

    public FakeWorldReadSource setSelection(int x, int y, int z, List<Box> boxes) {
        selections.put(new BlockPos(x, y, z), List.copyOf(boxes));
        return this;
    }

    public FakeWorldReadSource addTile(RawTile value) {
        tiles.add(value);
        return this;
    }

    public FakeWorldReadSource setTiles(List<RawTile> values) {
        tiles.clear();
        tiles.addAll(values);
        return this;
    }

    public FakeWorldReadSource addEntity(RawEntity value) {
        entities.add(value);
        return this;
    }

    public FakeWorldReadSource setEntities(List<RawEntity> values) {
        entities.clear();
        entities.addAll(values);
        return this;
    }

    public FakeWorldReadSource resetCounters() {
        readBlockCalls = 0;
        chunkLoadedCalls = 0;
        tileReadCalls = 0;
        entityReadCalls = 0;
        readPositions.clear();
        return this;
    }

    public int readBlockCalls() {
        return readBlockCalls;
    }

    public int chunkLoadedCalls() {
        return chunkLoadedCalls;
    }

    public int tileReadCalls() {
        return tileReadCalls;
    }

    public int entityReadCalls() {
        return entityReadCalls;
    }

    public List<BlockPos> readPositions() {
        return List.copyOf(readPositions);
    }

    @Override
    public Optional<String> worldIdentity() {
        return identity;
    }

    @Override
    public int dimension() {
        return dimension;
    }

    @Override
    public boolean chunkLoaded(int chunkX, int chunkZ) {
        chunkLoadedCalls++;
        return loadedChunks.contains(chunkKey(chunkX, chunkZ));
    }

    @Override
    public Optional<RawPlayer> readPlayer() {
        return player;
    }

    @Override
    public RawBlock readBlock(int x, int y, int z) {
        readBlockCalls++;
        BlockPos pos = new BlockPos(x, y, z);
        readPositions.add(pos);
        if (failingBlocks.contains(pos)) {
            throw new IllegalStateException("injected block read failure at " + x + "," + y + "," + z);
        }
        RawBlock block = blocks.get(pos);
        if (block == null) {
            block = defaultBlock;
        }
        if (block == null) {
            throw new IllegalStateException("no fake block at " + x + "," + y + "," + z);
        }
        return block;
    }

    @Override
    public List<RawTile> readTiles(ViewScope scope) {
        tileReadCalls++;
        return List.copyOf(tiles);
    }

    @Override
    public List<RawEntity> readEntities(ViewScope scope) {
        entityReadCalls++;
        return List.copyOf(entities);
    }

    @Override
    public List<Box> collisionBoxes(int x, int y, int z) {
        return collisions.getOrDefault(new BlockPos(x, y, z), List.of());
    }

    @Override
    public List<Box> selectionBoxes(int x, int y, int z) {
        return selections.getOrDefault(new BlockPos(x, y, z), List.of());
    }

    private static long chunkKey(int chunkX, int chunkZ) {
        return ((long) chunkX << 32) ^ (chunkZ & 0xFFFFFFFFL);
    }
}
