package com.gtnhrts.features.mining.seedcracker;

import com.gtnhrts.features.mining.seedcracker.SmallOreSearch.Grain;
import com.gtnhrts.features.mining.seedcracker.SmallOreSearch.Layer;
import com.gtnhrts.features.mining.seedcracker.SeedObservations.OilSpringObs;
import com.gtnhrts.features.mining.seedcracker.StoneEvidence.Deposit;
import com.gtnhrts.features.mining.seedcracker.StoneEvidence.Rock;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

class NaturalRecoveryTest {
    // 取自 5.09.54.277 实际客户端收到的方块。删去了大多数小矿和岩石，没有记录生成顺序。
    static final long WORLD = -7219675136706345067L;
    private static final long LOW = WORLD & ((1L << 48) - 1);
    private static final List<Layer> LAYERS = List.of(
            new Layer(35, 32, 60, 180), new Layer(57, 32, 80, 220), new Layer(535, 24, 120, 250),
            new Layer(32, 16, 40, 100), new Layer(36, 24, 80, 210), new Layer(86, 8, 20, 60),
            new Layer(54, 20, 20, 60), new Layer(34, 8, 80, 150), new Layer(526, 4, 10, 50),
            new Layer(500, 2, 5, 15), new Layer(810, 8, 5, 25));
    private static final List<Grain> ORIGIN = List.of(
            new Grain(8, 40, 12, 526), new Grain(8, 44, 19, 32), new Grain(9, 5, 18, 500),
            new Grain(9, 21, 19, 810), new Grain(9, 31, 22, 526), new Grain(10, 61, 18, 35),
            new Grain(12, 13, 17, 810), new Grain(13, 29, 12, 526), new Grain(14, 22, 13, 86),
            new Grain(14, 29, 11, 54), new Grain(14, 32, 22, 54), new Grain(14, 58, 21, 86),
            new Grain(17, 15, 14, 810), new Grain(18, 39, 21, 54), new Grain(19, 37, 20, 54),
            new Grain(21, 12, 23, 810), new Grain(21, 26, 9, 86), new Grain(21, 31, 13, 86),
            new Grain(21, 42, 20, 32), new Grain(21, 51, 18, 32), new Grain(22, 42, 22, 32));
    private static final List<Grain> EAST = List.of(
            new Grain(25, 50, 19, 32), new Grain(28, 20, 14, 810), new Grain(29, 44, 14, 526),
            new Grain(29, 54, 9, 32), new Grain(31, 24, 19, 810), new Grain(32, 7, 16, 500),
            new Grain(35, 57, 18, 86), new Grain(36, 30, 20, 86), new Grain(36, 38, 12, 54),
            new Grain(38, 36, 11, 526), new Grain(38, 49, 9, 54));
    private static final List<Grain> SOUTH_WEST = List.of(
            new Grain(-8, 8, 28, 810), new Grain(-6, 48, 27, 526), new Grain(-3, 20, 26, 810),
            new Grain(0, 47, 31, 32), new Grain(0, 53, 36, 86), new Grain(1, 12, 24, 500),
            new Grain(1, 52, 33, 32), new Grain(2, 56, 38, 54), new Grain(2, 59, 25, 54),
            new Grain(3, 27, 25, 86), new Grain(5, 17, 29, 526));
    private static final List<Rock> ROCKS = List.of(
            new Rock(-46, 12, 38, 32776), new Rock(-46, 28, 70, 0), new Rock(-26, 4, -38, 0),
            new Rock(-30, 48, 62, 8), new Rock(-30, 44, 82, 8), new Rock(2, 44, 14, 32768),
            new Rock(22, 28, -6, 32768), new Rock(30, 56, 50, 0), new Rock(34, 32, -2, 32768),
            new Rock(34, 56, 46, 0), new Rock(46, 44, 78, 8), new Rock(50, 40, 78, 8),
            new Rock(74, 8, -18, 32768), new Rock(82, 24, -46, 8), new Rock(82, 4, -14, 32768),
            new Rock(82, 52, 62, 0));

    private static List<Deposit> deposits() {
        var result = new ArrayList<Deposit>();
        for (int material : new int[]{0, 8, 32768, 32776}) {
            result.add(new Deposit(material, 0, 180, 75, 5, 1));
            result.add(new Deposit(material, 0, 180, 100, 10, 1));
            result.add(new Deposit(material, 0, 180, 200, 10, 1));
            result.add(new Deposit(material, 0, 120, 300, 70, 1));
            result.add(new Deposit(material, 0, 120, 400, 150, 1));
        }
        return result;
    }

    private static List<Grain> area() {
        var grains = new ArrayList<>(ORIGIN);
        grains.addAll(EAST);
        grains.addAll(SOUTH_WEST);
        return grains;
    }

    private static List<Long> candidates(SmallOreSearch search) {
        return search.find(new AtomicBoolean(), new AtomicLong(), new AtomicLong());
    }

    // 独立按该世界的生成规则构造喷口，和上面的实测小矿、岩石组合验证。
    private static final List<OilSpringObs> SPRINGS = List.of(
            new OilSpringObs(-1103, 70, -156, false), new OilSpringObs(-794, 80, 18, true),
            new OilSpringObs(-760, 80, 171, true), new OilSpringObs(240, 70, -60, false),
            new OilSpringObs(299, 70, 105, false));

    static OilSpringEvidence oil(int count) {
        return new OilSpringEvidence(OilSpringEvidence.GTNH, SPRINGS.subList(0, count));
    }

    static SmallOreSearch originOnly() { return new SmallOreSearch(LAYERS, ORIGIN); }
    static StoneEvidence rocks() { return new StoneEvidence(deposits(), ROCKS); }

    @Test void originAndFourSpringsReplaceMissingNeighborsButStillNeedIndependentUpperBits() {
        var search = originOnly();
        assertFalse(search.ready());
        assertFalse(search.ready(oil(3)));
        assertTrue(search.ready(oil(4)));
        assertFalse(new SmallOreSearch(LAYERS, EAST).ready(oil(5)));
        var cancel = new AtomicBoolean();
        var found = search.find(oil(4), cancel, new AtomicLong(), new AtomicLong());
        assertEquals(List.of(LOW), found);
        assertEquals(SeedResolution.Kind.ORE_ONLY, SeedResolution.resolve(found, null, cancel).kind());
        assertEquals(new SeedResolution(SeedResolution.Kind.WORLD, WORLD),
                SeedResolution.resolve(found, rocks(), cancel));
    }

    @Test void oneConfirmedNeighborCanCorroborateThreeOfFourSpringsAfterTerrainChanges() {
        var changed = new ArrayList<>(SPRINGS.subList(0, 4));
        var last = changed.get(3);
        changed.set(3, new OilSpringObs(last.x(), last.y(), last.z(), !last.large()));
        var oil = new OilSpringEvidence(OilSpringEvidence.GTNH, changed);
        assertEquals(3, oil.matches(WORLD));
        assertFalse(oil.test(WORLD));
        var one = new ArrayList<>(ORIGIN);
        one.addAll(EAST);
        assertEquals(List.of(LOW), new SmallOreSearch(LAYERS, one).find(oil,
                new AtomicBoolean(), new AtomicLong(), new AtomicLong()));
    }

    @Test void aNeighborAndASpringCanConfirmWithoutBreakingRecoveryWhenSpringsAreWrong() {
        var one = new ArrayList<>(ORIGIN);
        one.addAll(EAST);
        var search = new SmallOreSearch(LAYERS, one);
        assertTrue(search.ready(oil(1)));
        assertEquals(List.of(LOW), search.find(oil(1), new AtomicBoolean(), new AtomicLong(), new AtomicLong()));
        var different = new OilSpringEvidence(OilSpringEvidence.GTNH, List.of(new OilSpringObs(-216,83,-141,true)));
        assertTrue(search.find(different, new AtomicBoolean(), new AtomicLong(), new AtomicLong()).isEmpty());
        assertEquals(List.of(LOW), new SmallOreSearch(LAYERS, area()).find(different,
                new AtomicBoolean(), new AtomicLong(), new AtomicLong()));
        assertTrue(search.find(oil(1), new AtomicBoolean(true), new AtomicLong(), new AtomicLong()).isEmpty());
    }

    @Test
    void sparseClientBlocksRecoverOneFullSeedWithoutStructuresOrBiomes() {
        var grains = area();
        Collections.shuffle(grains, new Random(91));
        var search = new SmallOreSearch(LAYERS, grains);
        assertTrue(search.ready());
        assertEquals(ORIGIN.size(), search.originCount());
        var low = candidates(search);
        assertEquals(List.of(LOW), low);
        var rocks = new StoneEvidence(deposits(), ROCKS);
        assertTrue(rocks.ready());
        assertFalse(rocks.test(LOW));
        assertEquals(new SeedResolution(SeedResolution.Kind.WORLD, WORLD),
                SeedResolution.resolve(low, rocks, new AtomicBoolean()));
    }

    @Test
    void excessOfOneSmallOreDoesNotDrownOutIndependentPatchesOrReplaceThem() {
        var extra = new ArrayList<Grain>();
        for (int[] start : new int[][]{{8,8}, {24,8}, {-8,24}}) {
            for (int i = 0; i < 25; i++) extra.add(new Grain(start[0] + i % 5, 30, start[1] + i / 5, 86));
        }
        assertFalse(new SmallOreSearch(LAYERS, extra).ready());
        var grains = new ArrayList<>(extra);
        grains.addAll(area());
        var search = new SmallOreSearch(LAYERS, grains);
        assertEquals(ORIGIN.size() + 25, search.originCount());
        var found = candidates(search);
        assertEquals(List.of(LOW), found);
        assertEquals(new SeedResolution(SeedResolution.Kind.WORLD, WORLD),
                SeedResolution.resolve(found, new StoneEvidence(deposits(), ROCKS), new AtomicBoolean()));

        // 只有原点和一个可靠邻区时，第三处的额外小矿不可代替邻区核验。
        grains.removeAll(SOUTH_WEST);
        assertTrue(candidates(new SmallOreSearch(LAYERS, grains)).isEmpty());
    }

    @Test
    void onePatchRepeatedOrIncompleteAndCancelledSurveysDoNotPublishGuesses() {
        var missing = new ArrayList<>(ORIGIN);
        missing.addAll(EAST);
        missing.addAll(EAST);
        missing.addAll(ORIGIN);
        var search = new SmallOreSearch(LAYERS, missing);
        assertFalse(search.ready());
        assertTrue(candidates(search).isEmpty());
        var complete = new SmallOreSearch(LAYERS, area());
        assertTrue(complete.find(new AtomicBoolean(true), new AtomicLong(), new AtomicLong()).isEmpty());
        assertFalse(new StoneEvidence(deposits(), Collections.nCopies(50, ROCKS.get(0))).ready());
    }

    @Test
    void aDifferentGenerationOrderOrWrongNeighborsCannotConfirmTheOrigin() {
        var changed = new ArrayList<>(LAYERS);
        Collections.reverse(changed);
        assertTrue(candidates(new SmallOreSearch(changed, area())).isEmpty());
        var wrong = new ArrayList<>(ORIGIN);
        wrong.addAll(EAST);
        for (Grain sample : SOUTH_WEST) {
            wrong.add(new Grain(sample.x(), sample.y() + 1, sample.z(), sample.material()));
        }
        assertTrue(candidates(new SmallOreSearch(LAYERS, wrong)).isEmpty());
    }

    @Test
    void aFewDisturbedBlocksDoNotDisqualifyRealRockButForeignTerrainDoes() {
        var rocks = new ArrayList<>(ROCKS);
        rocks.set(0, new Rock(-220, 32, -332, 0));
        assertTrue(new StoneEvidence(deposits(), rocks).test(WORLD));
        var foreign = ROCKS.stream().map(r -> new Rock(r.x() + 900, r.y(), r.z(), r.material())).toList();
        assertEquals(SeedResolution.Kind.NO_MATCH, SeedResolution.resolve(List.of(LOW),
                new StoneEvidence(deposits(), foreign), new AtomicBoolean()).kind());
    }
}
