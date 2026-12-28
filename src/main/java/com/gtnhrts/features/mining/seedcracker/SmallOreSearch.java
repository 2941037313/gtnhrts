package com.gtnhrts.features.mining.seedcracker;

import com.gtnhrts.features.mining.math.PureXstr;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongPredicate;

/**
 * 主世界普通小矿。GT 在 Forge 区块起点加 8，故原点这一批分布在四个区块交界的 [8,23]²。
 * 只把未被挖走、替换的方块当作正面证据。邻区独立重放，不能仅凭原点一批确定矿脉种子。
 */
final class SmallOreSearch {
    record Layer(int material, int amount, int minY, int maxY) {
        int least() { return Math.max(1, amount / 2); }
        int most() { return Math.max(1, amount / 2 + (amount - 1) / 2); }
        int height() { return Math.max(1, maxY - minY); }
    }

    record Grain(int x, int y, int z, int material) {}
    private record Group(Layer layer, int first, int last, List<Grain> points) {}
    private static final int MAX_TURNS = 1536;
    private static final int MIN_CENTER = 10;
    private static final int MIN_NEIGHBOR = 6;
    private final List<Layer> layers;
    private final Patch center = new Patch(0, 0);
    private final List<Patch> neighbors = new ArrayList<>();
    private final List<Group> groups = new ArrayList<>();

    SmallOreSearch(List<Layer> layers, List<Grain> samples) {
        this.layers = layers;
        Map<Integer, Patch> patches = new HashMap<>();
        Map<Integer, List<Grain>> byMaterial = new HashMap<>();
        Map<Integer, Integer> limits = new HashMap<>();
        int min = 0, max = 0;
        for (var layer : layers) {
            if (layer.amount <= 0 || layer.amount > 128 || layer.maxY <= layer.minY || layer.material < 0) return;
            byMaterial.put(layer.material, new ArrayList<>());
            limits.merge(layer.material, layer.most(), Integer::sum);
            max += 1 + layer.most() * 3;
            if (max > MAX_TURNS) return;
        }
        for (Grain point : samples) {
            int cx = (point.x - 8) >> 4, cz = (point.z - 8) >> 4;
            if (cx < -1 || cx > 1 || cz < -1 || cz > 1 || point.y < 1 || point.y >= 128
                    || !byMaterial.containsKey(point.material)) continue;
            if (cx == 0 && cz == 0) {
                if (center.add(point, limits.get(point.material))) byMaterial.get(point.material).add(point);
            } else {
                patches.computeIfAbsent((cx + 1) * 3 + cz + 1, ignored -> new Patch(cx, cz))
                        .add(point, limits.get(point.material));
            }
        }
        patches.values().stream().filter(p -> p.comparable >= MIN_NEIGHBOR)
                .sorted(Comparator.comparingInt((Patch p) -> -p.comparable)).limit(4).forEach(neighbors::add);
        max = 0;
        for (var layer : layers) {
            var points = byMaterial.get(layer.material);
            // 从同一层连续三次散布推定原点的布矿序列。优先用常见的金、银、红石小矿。
            if (points.size() >= 3 && points.size() <= 24 && layer.most() >= 3
                    && (layer.height() & 3) == 0) {
                groups.add(new Group(layer, min + 1, max + 1 + 3 * (layer.most() - 3), points));
            }
            min += 1 + layer.least() * 3;
            max += 1 + layer.most() * 3;
        }
        groups.sort(Comparator.comparingInt(g -> Math.abs(g.points.size() - 6)));
    }

    int originCount() { return center.total; }
    boolean ready() { return ready(OilSpringEvidence.EMPTY); }

    boolean hasOrigin() { return center.comparable >= MIN_CENTER && !groups.isEmpty(); }

    int oilNeeded() {
        if (neighbors.size() >= 2) return 0;
        return neighbors.isEmpty() ? OilSpringEvidence.WITHOUT_NEIGHBORS : 1;
    }

    boolean ready(OilSpringEvidence oil) { return hasOrigin() && oil.size() >= oilNeeded(); }

    private static final class Patch {
        final int x, z;
        // 扫描结果会随新区块刷新，按实测高度分配，避免每次为九片稀疏区域建九个完整体素表。
        private final int[][] at = new int[128][];
        private final Map<Integer, Integer> counts = new HashMap<>();
        int total, comparable;
        Patch(int x, int z) { this.x = x; this.z = z; }

        boolean add(Grain g, int limit) {
            int i = (((g.x - 8) & 15) << 4) | ((g.z - 8) & 15);
            if (at[g.y] == null) at[g.y] = new int[256];
            if (at[g.y][i] != 0) return false;
            at[g.y][i] = g.material + 1;
            total++;
            // 大矿脉附近可能额外出现同种小矿。保留每个坐标供重放命中，只有普通散布可能
            // 生成的数量参与比例核验。按各区域、各矿种独立累计，不能按扫描顺序截掉后来的真矿。
            if (counts.merge(g.material, 1, Integer::sum) <= limit) comparable++;
            return true;
        }

        boolean matches(int value, List<Layer> layers, int minimum) {
            // WorldgenGTOreSmallPieces.executeWorldgen 的顺序。跳过的空气、洞穴仍占一次散布。
            PureXstr rng = new PureXstr(value);
            int matches = 0, kinds = 0;
            for (var layer : layers) {
                int count = Math.max(1, layer.amount / 2 + rng.nextInt(layer.amount) / 2);
                boolean seen = false;
                for (int j = 0; j < count; j++) {
                    int x = rng.nextInt(16), y = layer.minY + rng.nextInt(layer.height()), z = rng.nextInt(16);
                    if (y > 0 && y < 128 && at[y] != null && at[y][(x << 4) | z] == layer.material + 1) {
                        if (!seen) kinds++;
                        seen = true;
                        matches++;
                    }
                }
            }
            return matches >= minimum && matches * 3 >= comparable * 2 && kinds >= 3;
        }
    }

    /** 使用 1.7.10 GameRegistry 的位移优先级和 nextLong 的有符号低半部。 */
    private boolean confirms(long low, Random forge, int required) {
        if (required == 0) return true;
        forge.setSeed(low);
        long xStep = forge.nextLong() >> 3, zStep = forge.nextLong() >> 3;
        int matches = 0;
        for (int i = 0; i < neighbors.size(); i++) {
            var patch = neighbors.get(i);
            forge.setSeed((xStep * patch.x + zStep * patch.z) ^ low);
            if (patch.matches(Math.abs(forge.nextInt()) + 1, layers, MIN_NEIGHBOR)) {
                if (++matches == required) return true;
            }
            if (neighbors.size() - i - 1 + matches < required) return false;
        }
        return false;
    }

    List<Long> find(AtomicBoolean cancelled, AtomicLong checked, AtomicLong total) {
        return find(OilSpringEvidence.EMPTY, cancelled, checked, total);
    }

    List<Long> find(OilSpringEvidence oil, AtomicBoolean cancelled, AtomicLong checked, AtomicLong total) {
        if (!ready(oil) || cancelled.get()) return List.of();
        var layout = new Scatter(layers, center);
        long attempts = 0;
        for (var group : groups) {
            int n = group.points.size();
            attempts += (long) ((group.last - group.first) / 3 + 1) * n * (n-1) * (n-2);
        }
        checked.set(0);
        total.set(attempts + (ready() && oil.size() > 0 ? 262144 : 131072));
        int value = layout.find(groups, cancelled, checked);
        if (value == 0 || cancelled.get()) return List.of();
        checked.set(attempts);
        if (ready()) {
            // 保留原有的两邻区核验。仅当有多个结果时由油池区分，单个被改过的喷口不能抹去唯一解。
            var filter = oil.size() > 0 ? oil.new Filter() : null;
            var found = checkLowBits(value, 2, filter, cancelled, checked);
            if (cancelled.get()) return List.of();
            if (filter == null) return found;
            var confirmed = filter.result(found);
            if (!confirmed.isEmpty()) return confirmed;
        }
        // 原点能重放、邻区缺失或被开采。仍需独立核验高位或足够的大矿脉，绝不只凭油池发布。
        if (oil.size() < OilSpringEvidence.WITHOUT_NEIGHBORS) {
            return checkLowBits(value, 1, oil, cancelled, checked);
        }
        if (neighbors.isEmpty()) return checkLowBits(value, 0, oil, cancelled, checked);
        var forge = new Random(0);
        LongPredicate neighbor = low -> confirms(low, forge, 1);
        return checkLowBits(value, 0, low -> oil.test(low, neighbor), cancelled, checked);
    }

    private List<Long> checkLowBits(int value, int required, LongPredicate oil, AtomicBoolean cancelled, AtomicLong checked) {
        // 在 (0,0) Forge 直接用世界种子初始化 java.util.Random。GT 只取第一次 nextInt 的绝对值。
        var result = new ArrayList<Long>();
        var forge = new Random(0);
        for (int sign : new int[]{1,-1}) {
            long top = (long) (sign * (value - 1)) << 16;
            for (int lower = 0; lower < 65536; lower++) {
                if ((lower & 255) == 0) {
                    if (cancelled.get()) return List.of();
                    checked.addAndGet(256);
                }
                long low = ((((top | lower) - 11) * 0xDFE05BCB1365L) ^ 0x5DEECE66DL) & ((1L << 48) - 1);
                if (confirms(low, forge, required) && (oil == null || oil.test(low))) {
                    result.add(low);
                    if (result.size() > (oil == null ? 1 : SeedResolution.MAX_CANDIDATES)) return result;
                }
            }
            if (top == 0 || (int) (top >> 16) == Integer.MIN_VALUE) break;
        }
        return result;
    }

    /**
     * 对照 GT XSTR 的坐标选择。每个 X/Z 在 16 格内，Y 的范围也常为 4 或 8 的倍数。
     * 对给定坐标 k，余数取绝对值之前的低位为 k 或 -k，由该步的符号位决定。
     * 将三块小矿的坐标条件逐行合并，只有满足全部条件的布矿序列才实际重放。
     */
    private static final class Scatter {
        final List<Layer> layers;
        final Patch center;
        final int[][] rolls = new int[MAX_TURNS][5];
        final int[] rows = new int[31];
        final int[] pivots = new int[31];
        int rank;

        Scatter(List<Layer> layers, Patch center) {
            this.layers = layers;
            this.center = center;
            for (int bit = 0; bit < 31; bit++) {
                var rng = new PureXstr(1 << bit);
                for (int[] roll : rolls) {
                    int draw = rng.nextInt();
                    for (int i = 0; i < 4; i++) if ((draw & (1 << i)) != 0) roll[i] |= 1 << bit;
                    if (draw < 0) roll[4] |= 1 << bit;
                }
            }
        }

        int find(List<Group> groups, AtomicBoolean cancelled, AtomicLong checked) {
            // Math.abs(int) + 1 有两个溢出值，不属于通常的 31 位正数。
            if (center.matches(Integer.MIN_VALUE, layers, MIN_CENTER)) return Integer.MIN_VALUE;
            if (center.matches(Integer.MIN_VALUE+1, layers, MIN_CENTER)) return Integer.MIN_VALUE+1;
            for (var g : groups) {
                for (int start = g.first; start <= g.last; start += 3) {
                    if (cancelled.get()) return 0;
                    for (var a : g.points) {
                        reset(0);
                        if (!put(a, g.layer, start)) continue;
                        int first = rank;
                        for (var b : g.points) {
                            if (a == b) continue;
                            reset(first);
                            if (!put(b, g.layer, start+3)) continue;
                            int second = rank;
                            for (var c : g.points) {
                                if (a == c || b == c) continue;
                                reset(second);
                                if (!put(c, g.layer, start+6) || rank < 25) continue;
                                int candidate = replay(30, 0);
                                if (candidate != 0) return candidate;
                            }
                        }
                    }
                    int n = g.points.size();
                    checked.addAndGet((long) n * (n-1) * (n-2));
                }
            }
            return 0;
        }

        private void reset(int to) {
            while (rank > to) rows[pivots[--rank]] = 0;
        }

        private boolean put(Grain point, Layer layer, int step) {
            int bits = Math.min(4, Integer.numberOfTrailingZeros(layer.height()));
            return match(rolls[step], point.x-8, 4) && match(rolls[step+1], point.y-layer.minY, bits)
                    && match(rolls[step+2], point.z-8, 4);
        }

        private boolean match(int[] roll, int coord, int bits) {
            for (int bit = 0; bit < bits; bit++) {
                int row = roll[bit];
                if (((coord ^ -coord) & (1 << bit)) != 0) row ^= roll[4];
                if ((coord & (1 << bit)) != 0) row |= Integer.MIN_VALUE;
                while ((row & Integer.MAX_VALUE) != 0) {
                    int pivot = Integer.numberOfTrailingZeros(row);
                    if (rows[pivot] == 0) {
                        rows[pivot] = row;
                        pivots[rank++] = pivot;
                        break;
                    }
                    row ^= rows[pivot];
                }
                if (row == Integer.MIN_VALUE) return false;
            }
            return true;
        }

        private int replay(int bit, int value) {
            for (; bit >= 0; bit--) {
                int row = rows[bit];
                if (row == 0) {
                    int found = replay(bit-1, value);
                    if (found != 0) return found;
                    value |= 1 << bit;
                } else if (((Integer.bitCount(row & value) ^ (row >>> 31)) & 1) != 0) {
                    value |= 1 << bit;
                }
            }
            return value != 0 && center.matches(value, layers, MIN_CENTER) ? value : 0;
        }
    }
}
