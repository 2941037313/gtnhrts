package com.rtsforeman.legacy.building.construction;

import com.rtsforeman.legacy.building.projection.MultiblockStructureExtractor.BlockSpec;
import com.rtsforeman.legacy.building.projection.MultiblockStructureExtractor.MultiblockBlueprint;
import com.rtsforeman.legacy.client.RtsI18n;
import com.rtsforeman.legacy.world.BlockPos3;
import net.minecraftforge.common.util.ForgeDirection;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;

/**
 * S3：多方块整机选址 / 整机校验（纯 Java，{@link BuildWorldView} 可单测）。
 *
 * <p>与 {@link SiteSelector}/{@link BatchSitePlanner} 只检查锚点一格不同，这里校验的是
 * 「旋转后的整座结构 AABB」：蓝图每个 spec 格必须可放（可替换且非液体）或已与期望方块匹配；
 * AABB 内不属于蓝图的格必须是空气/可替换（内部空腔不能被堵，这同时覆盖整平跳过列的残留）；
 * 全部格子已加载、非受保护、不压玩家；整机与障碍点/保留盒保持 {@code spacing} 间距。</p>
 *
 * <p>选址时按「玩家到控制器的距离」由近到远枚举候选控制器位置（最多 {@code maxCandidates} 个），
 * <b>朝向不再是「试 4 个旋转挑最近」</b>：朝向是显式输入（{@code desiredFacing}，来自订单的
 * {@code facing}）；未指定时每个候选控制器取其「正面朝向玩家」的方向
 * （{@link SiteSelector#facingTowardPlayer}）。指定了朝向就只用那个朝向，放不下就明确失败，
 * 绝不偷偷换旋转。任何一步失败都会计数并给出可直接展示的原因。</p>
 */
public final class MultiblockSitePlanner {
    private MultiblockSitePlanner() {
    }

    public static final int DEFAULT_MAX_CANDIDATES = 2048;

    public enum Reject {
        NO_FIT,
        OUT_OF_BOUNDS,
        UNLOADED,
        PROTECTED,
        PLAYER,
        OCCUPIED,
        INTERIOR_BLOCKED,
        SPACING,
        RESERVED;

        public String label() {
            switch (this) {
                case NO_FIT:
                    return RtsI18n.zhEn("该朝向放不下", "does not fit in this rotation");
                case OUT_OF_BOUNDS:
                    return RtsI18n.zhEn("越出选区/世界高度", "outside the area / world height");
                case UNLOADED:
                    return RtsI18n.zhEn("未加载", "unloaded");
                case PROTECTED:
                    return RtsI18n.zhEn("受保护", "protected");
                case PLAYER:
                    return RtsI18n.zhEn("压玩家", "player");
                case OCCUPIED:
                    return RtsI18n.zhEn("结构格被占", "structure cell occupied");
                case INTERIOR_BLOCKED:
                    return RtsI18n.zhEn("内部/包围盒有障碍", "interior/bounding box blocked");
                case SPACING:
                    return RtsI18n.zhEn("间距不足", "spacing");
                case RESERVED:
                    return RtsI18n.zhEn("与其它多方块订单重叠", "overlaps another multiblock order");
                default:
                    return name();
            }
        }
    }

    /**
     * 结构格「已匹配期望方块」的判定（半成品恢复 / 原生搭建中途的仓室）。默认 {@link #NONE}:
     * 只接受可替换的空格，不做方块身份比对（纯逻辑测试替身不提供方块身份）。
     */
    public interface BlockMatcher {
        boolean matches(int x, int y, int z, BlockSpec spec);

        /** 该格是否已放着非控制器 GT 机器（{@code isOptionalHatch} 格 + ghostReady 时允许）。 */
        default boolean isGtMachine(int x, int y, int z) {
            return false;
        }

        BlockMatcher NONE = new BlockMatcher() {
            @Override
            public boolean matches(int x, int y, int z, BlockSpec spec) {
                return false;
            }
        };
    }

    /** 选址结果：成功时 {@link #site}/{@link #footprint} 非空；失败时 {@link #failureReason} 非空。 */
    public static final class Selection {
        public final BuildOrder.Site site;
        public final AreaBox footprint;
        public final String failureReason;
        public final int candidatesChecked;
        public final int rotationsTried;
        public final Map<Reject, Integer> rejectCounts;

        private Selection(BuildOrder.Site site, AreaBox footprint, String failureReason,
                          int candidatesChecked, int rotationsTried, Map<Reject, Integer> rejectCounts) {
            this.site = site;
            this.footprint = footprint;
            this.failureReason = failureReason == null ? "" : failureReason;
            this.candidatesChecked = candidatesChecked;
            this.rotationsTried = rotationsTried;
            this.rejectCounts = Collections.unmodifiableMap(rejectCounts);
        }

        public boolean success() {
            return site != null;
        }
    }

    /**
     * 朝向决策函数：给定候选控制器坐标返回期望的控制器朝向（水平方向）。
     * 显式指定朝向时返回常量；未指定时返回「控制器正面朝玩家」的方向。
     */
    public interface FacingChooser {
        ForgeDirection facingAt(int x, int y, int z);
    }

    /** 固定朝向（显式 facing 或设备的 FIXED 策略）。 */
    public static FacingChooser fixedFacing(final ForgeDirection facing) {
        return new FacingChooser() {
            @Override
            public ForgeDirection facingAt(int x, int y, int z) {
                return facing;
            }
        };
    }

    /** 默认：每个候选控制器正面朝向玩家（origin=玩家脚），结构向玩家反方向延伸。 */
    public static FacingChooser facingToward(final BlockPos3 origin) {
        return new FacingChooser() {
            @Override
            public ForgeDirection facingAt(int x, int y, int z) {
                return SiteSelector.facingTowardPlayer(new BlockPos3(x, y, z), origin);
            }
        };
    }

    public static Selection plan(AreaBox box, int y0, MultiblockBlueprint bp, BuildDevice device,
                                 BlockPos3 origin, BuildWorldView view, Collection<BlockPos3> obstacles,
                                 Collection<AreaBox> reservedBoxes, int spacing, boolean ghostReady) {
        return plan(box, y0, bp, device, origin, view, obstacles, reservedBoxes, spacing, ghostReady,
                BlockMatcher.NONE, DEFAULT_MAX_CANDIDATES);
    }

    public static Selection plan(AreaBox box, int y0, MultiblockBlueprint bp, BuildDevice device,
                                 BlockPos3 origin, BuildWorldView view, Collection<BlockPos3> obstacles,
                                 Collection<AreaBox> reservedBoxes, int spacing, boolean ghostReady,
                                 BlockMatcher matcher, int maxCandidates) {
        return plan(box, y0, bp, device, origin, view, obstacles, reservedBoxes, spacing, ghostReady,
                matcher, maxCandidates, null);
    }

    /**
     * 完整选址：{@code desiredFacing} 为显式朝向（null/UNKNOWN = 不指定，按「正面朝玩家」逐候选决定）。
     * 显式朝向放不下时不会尝试其它旋转。
     */
    public static Selection plan(AreaBox box, int y0, MultiblockBlueprint bp, BuildDevice device,
                                 BlockPos3 origin, BuildWorldView view, Collection<BlockPos3> obstacles,
                                 Collection<AreaBox> reservedBoxes, int spacing, boolean ghostReady,
                                 BlockMatcher matcher, int maxCandidates, ForgeDirection desiredFacing) {
        Map<Reject, Integer> rejects = new EnumMap<>(Reject.class);
        if (box == null || bp == null || view == null) {
            return failure(RtsI18n.zhEn("选址参数缺失（选区/蓝图/世界视图）",
                    "Missing site selection input (area/blueprint/world view)"), 0, 0, rejects);
        }
        String sizeProblem = MultiblockPlacement.sizeProblem(bp);
        if (sizeProblem != null) return failure(sizeProblem, 0, 0, rejects);

        final int baseY = y0 + 1;
        final int topY = y0 + bp.sizeY;
        if (baseY < 1 || baseY > 255) {
            return failure(RtsI18n.zhEnf("整平高度 y0=%d 无效：结构最低层需在 y=1..255 内",
                    "Invalid flatten height y0=%d: the structure's lowest layer must be within y=1..255", y0),
                    0, 0, rejects);
        }
        if (baseY < box.minY) {
            return failure(RtsI18n.zhEnf("选区高度不足：整平后地表 y0=%d 低于选区底部 minY=%d",
                    "Area is too low: flattened ground y0=%d is below the area's minY=%d",
                    y0, box.minY), 0, 0, rejects);
        }
        if (topY > box.maxY || topY > 255) {
            return failure(RtsI18n.zhEnf("选区高度不足：结构高 %d 格，需 y0+%d ≤ maxY（当前 y0=%d，maxY=%d；请把选区向上扩 %d 格或降低 y0）",
                    "Area not tall enough: the structure is %d blocks high, need y0+%d <= maxY (now y0=%d, maxY=%d; raise the area by %d or lower y0)",
                    bp.sizeY, bp.sizeY, y0, box.maxY, Math.max(0, topY - box.maxY)), 0, 0, rejects);
        }

        final BlockMatcher effectiveMatcher = matcher == null ? BlockMatcher.NONE : matcher;
        final int gap = Math.max(0, spacing);
        final int cap = Math.max(1, maxCandidates);
        final int cy = MultiblockPlacement.controllerY(y0, bp);
        final BlockPos3 anchor = origin != null ? origin
                : new BlockPos3(box.centerX(), baseY, box.centerZ());

        // ---- 朝向：显式输入 > 设备固定策略 > 逐候选取「正面朝玩家」；绝不按距离挑旋转 ----
        final ForgeDirection fixed;
        if (desiredFacing != null && desiredFacing != ForgeDirection.UNKNOWN) {
            if (!MultiblockPlacement.isHorizontal(desiredFacing)) {
                return failure(RtsI18n.zhEn("控制器朝向无效：" + desiredFacing + "（只能是 NORTH/EAST/SOUTH/WEST）",
                        "Invalid controller facing " + desiredFacing + " (must be NORTH/EAST/SOUTH/WEST)"), 0, 0, rejects);
            }
            fixed = desiredFacing;
        } else if (device != null && device.facingPolicy == BuildDevice.FacingPolicy.FIXED) {
            if (!MultiblockPlacement.isHorizontal(device.fixedFacing)) {
                return failure(RtsI18n.zhEn("设备固定朝向无效：" + device.fixedFacing,
                        "Invalid device fixed facing: " + device.fixedFacing), 0, 0, rejects);
            }
            fixed = device.fixedFacing;
        } else {
            fixed = null;
        }
        final FacingChooser chooser = fixed != null ? fixedFacing(fixed) : facingToward(anchor);

        // 候选控制器 XZ 范围：控制器本体是结构的一块，必在选区 XZ 内；固定朝向时可直接收紧。
        int minCx = box.minX, maxCx = box.maxX, minCz = box.minZ, maxCz = box.maxZ;
        if (fixed != null) {
            MultiblockPlacement.Bounds rb = MultiblockPlacement.rotatedBounds(bp,
                    MultiblockPlacement.rotationFor(fixed));
            minCx = box.minX - rb.minDx;
            maxCx = box.maxX - rb.maxDx;
            minCz = box.minZ - rb.minDz;
            maxCz = box.maxZ - rb.maxDz;
            if (minCx > maxCx || minCz > maxCz) {
                count(rejects, Reject.NO_FIT);
                return failure(RtsI18n.zhEnf(
                        "朝向 %s 放不下：旋转后结构占 %d×%d（X×Z），选区仅 %d×%d；请扩大选区、换朝向或不指定朝向（朝玩家）",
                        "Facing %s does not fit: after rotation the structure is %d×%d (X×Z) but the area is only %d×%d; enlarge the area, choose another facing, or omit facing (face the player)",
                        fixed, rb.sizeX(), rb.sizeZ(), box.width(), box.depth()), 0, 1, rejects);
            }
        }

        // 取距离玩家最近的 cap 个候选控制器 XZ（有界最大堆）；同距按 x,z 稳定排序。
        PriorityQueue<Candidate> nearest = new PriorityQueue<>(Collections.reverseOrder());
        for (int x = minCx; x <= maxCx; x++) {
            for (int z = minCz; z <= maxCz; z++) {
                Candidate c = new Candidate(x, z, distanceSq(x, cy, z, anchor));
                if (nearest.size() < cap) {
                    nearest.add(c);
                } else if (c.compareTo(nearest.peek()) < 0) {
                    nearest.poll();
                    nearest.add(c);
                }
            }
        }
        List<Candidate> candidates = new ArrayList<>(nearest);
        candidates.sort(Comparator.naturalOrder());

        int checked = 0;
        final java.util.Set<ForgeDirection> facingsSeen = java.util.EnumSet.noneOf(ForgeDirection.class);
        for (Candidate c : candidates) {
            checked++;
            ForgeDirection facing = chooser.facingAt(c.x, cy, c.z);
            if (facing == null || !MultiblockPlacement.isHorizontal(facing)) facing = ForgeDirection.NORTH;
            facingsSeen.add(facing);
            int rot = MultiblockPlacement.rotationFor(facing);
            BlockPos3 controller = new BlockPos3(c.x, cy, c.z);
            Reject reject = check(box, bp, controller, rot, view, obstacles, reservedBoxes, gap,
                    ghostReady, effectiveMatcher);
            if (reject != null) {
                count(rejects, reject);
                continue;
            }
            AreaBox footprint = MultiblockPlacement.footprint(controller, bp, rot);
            BuildOrder.Site site = new BuildOrder.Site(controller, facing);
            return new Selection(site, footprint, "", checked, facingsSeen.size(), rejects);
        }
        return failure(buildFailure(checked, facingsSeen.size(), rejects), checked, facingsSeen.size(), rejects);
    }

    /**
     * 复核某个已选选址（重试/进入 CONSTRUCTING 前/tick 中）。返回 null 表示整机仍可用，
     * 否则是拒绝原因标签。这里朝向必须符合设备的 {@code FacingPolicy}（FIXED）。
     */
    public static String siteProblem(AreaBox box, int y0, MultiblockBlueprint bp, BuildDevice device,
                                     BuildOrder.Site site, BuildWorldView view,
                                     Collection<BlockPos3> obstacles, Collection<AreaBox> reservedBoxes,
                                     int spacing, boolean ghostReady, BlockMatcher matcher) {
        if (site == null || site.pos == null) return RtsI18n.zhEn("缺少选址", "Missing site");
        if (box == null || bp == null || view == null) {
            return RtsI18n.zhEn("复核参数缺失", "Missing re-check input");
        }
        String sizeProblem = MultiblockPlacement.sizeProblem(bp);
        if (sizeProblem != null) return sizeProblem;
        ForgeDirection facing = site.facing == null ? ForgeDirection.NORTH : site.facing;
        if (!MultiblockPlacement.isHorizontal(facing)) {
            return RtsI18n.zhEn("控制器朝向无效：", "Invalid controller facing: ") + facing;
        }
        int rot = MultiblockPlacement.rotationFor(facing);
        if (site.pos.y != MultiblockPlacement.controllerY(y0, bp)) {
            return RtsI18n.zhEn("控制器高度与蓝图/整平结果不符", "Controller height does not match the blueprint/flatten result");
        }
        Reject reject = check(box, bp, site.pos, rot, view, obstacles, reservedBoxes,
                Math.max(0, spacing), ghostReady, matcher == null ? BlockMatcher.NONE : matcher);
        return reject == null ? null : reject.label();
    }

    public static boolean isUsable(AreaBox box, int y0, MultiblockBlueprint bp, BuildDevice device,
                                   BuildOrder.Site site, BuildWorldView view,
                                   Collection<BlockPos3> obstacles, Collection<AreaBox> reservedBoxes,
                                   int spacing, boolean ghostReady, BlockMatcher matcher) {
        return siteProblem(box, y0, bp, device, site, view, obstacles, reservedBoxes, spacing,
                ghostReady, matcher) == null;
    }

    // ------------------------------------------------------------------

    /** 该候选整机是否通过；返回 null = 可用。 */
    private static Reject check(AreaBox box, MultiblockBlueprint bp, BlockPos3 controller, int rot,
                                BuildWorldView view, Collection<BlockPos3> obstacles,
                                Collection<AreaBox> reservedBoxes, int gap, boolean ghostReady,
                                BlockMatcher matcher) {
        AreaBox fp = MultiblockPlacement.footprint(controller, bp, rot);
        // 1) 整机 AABB（含内部）都在选区内且在世界高度内。
        if (fp.minY < 1 || fp.maxY > 255
                || fp.minX < box.minX || fp.maxX > box.maxX
                || fp.minY < box.minY || fp.maxY > box.maxY
                || fp.minZ < box.minZ || fp.maxZ > box.maxZ) {
            return Reject.OUT_OF_BOUNDS;
        }
        // 2) 逐格：已加载 / 非受保护 / 不压玩家。
        for (int y = fp.minY; y <= fp.maxY; y++) {
            for (int x = fp.minX; x <= fp.maxX; x++) {
                for (int z = fp.minZ; z <= fp.maxZ; z++) {
                    if (!view.isLoaded(x, y, z)) return Reject.UNLOADED;
                    if (view.isProtected(x, y, z)) return Reject.PROTECTED;
                    if (view.isPlayerAt(x, y, z)) return Reject.PLAYER;
                }
            }
        }
        // 3) 蓝图 spec：可替换空格 / 已匹配期望方块 / （可选仓格 + ghostReady）已有 GT 机器。
        Map<Long, BlockSpec> specs = new HashMap<>();
        for (BlockSpec spec : bp.blocks) {
            int[] o = MultiblockPlacement.rotatedOffset(spec, rot);
            specs.put(packKey(o[0], o[1], o[2]), spec);
        }
        for (Map.Entry<Long, BlockSpec> e : specs.entrySet()) {
            long pk = e.getKey();
            int dx = unpack(pk, 0), dy = unpack(pk, 1), dz = unpack(pk, 2);
            int x = controller.x + dx, y = controller.y + dy, z = controller.z + dz;
            if (view.isReplaceable(x, y, z) && !view.isLiquid(x, y, z)) continue;
            BlockSpec spec = e.getValue();
            if (matcher.matches(x, y, z, spec)) continue;
            if (spec.isOptionalHatch && ghostReady && matcher.isGtMachine(x, y, z)) continue;
            return Reject.OCCUPIED;
        }
        // 4) AABB 内但不在蓝图里的格：必须是空气/可替换（内部空腔不能被堵）。
        for (int y = fp.minY; y <= fp.maxY; y++) {
            for (int x = fp.minX; x <= fp.maxX; x++) {
                for (int z = fp.minZ; z <= fp.maxZ; z++) {
                    int dx = x - controller.x, dy = y - controller.y, dz = z - controller.z;
                    if (specs.containsKey(packKey(dx, dy, dz))) continue;
                    if (!(view.isReplaceable(x, y, z) && !view.isLiquid(x, y, z))) {
                        return Reject.INTERIOR_BLOCKED;
                    }
                }
            }
        }
        // 5) 间距：整机 AABB 外扩 spacing 后不得包含任何障碍点（站点/投影/其它订单锚点）。
        if (obstacles != null && !obstacles.isEmpty()) {
            AreaBox expanded = expand(fp, gap);
            for (BlockPos3 o : obstacles) {
                if (o != null && expanded.contains(o)) return Reject.SPACING;
            }
        }
        // 6) 其它多方块订单的保留盒（整机占位）不得重叠。
        if (reservedBoxes != null && !reservedBoxes.isEmpty()) {
            AreaBox expanded = expand(fp, gap);
            for (AreaBox reserved : reservedBoxes) {
                if (reserved != null && intersects(expanded, reserved)) return Reject.RESERVED;
            }
        }
        return null;
    }

    private static double distanceSq(int x, int y, int z, BlockPos3 origin) {
        double dx = (x + 0.5D) - (origin.x + 0.5D);
        double dy = y - origin.y;
        double dz = (z + 0.5D) - (origin.z + 0.5D);
        return dx * dx + dy * dy + dz * dz;
    }

    private static AreaBox expand(AreaBox b, int gap) {
        if (gap <= 0) return b;
        return new AreaBox(b.minX - gap, b.minY - gap, b.minZ - gap,
                b.maxX + gap, b.maxY + gap, b.maxZ + gap);
    }

    private static boolean intersects(AreaBox a, AreaBox b) {
        return a.minX <= b.maxX && a.maxX >= b.minX
                && a.minY <= b.maxY && a.maxY >= b.minY
                && a.minZ <= b.maxZ && a.maxZ >= b.minZ;
    }

    private static void count(Map<Reject, Integer> rejects, Reject reason) {
        rejects.merge(reason, 1, Integer::sum);
    }

    private static Selection failure(String reason, int checked, int facings, Map<Reject, Integer> rejects) {
        return new Selection(null, null, reason, checked, facings, rejects);
    }

    private static String buildFailure(int checked, int facings, Map<Reject, Integer> rejects) {
        StringBuilder sb = new StringBuilder(RtsI18n.zhEn(
                "选区内没有可容纳整座多方块结构的位置", "No position in the area can hold the whole multiblock"));
        sb.append(RtsI18n.zhEn("（已检查 ", " (checked ")).append(checked)
                .append(RtsI18n.zhEn(" 个候选/", " candidates/"))
                .append(facings).append(RtsI18n.zhEn(" 个朝向", " facings"));
        for (Map.Entry<Reject, Integer> e : rejects.entrySet()) {
            if (e.getValue() == null || e.getValue() <= 0) continue;
            sb.append(RtsI18n.zhEn("；", "; ")).append(e.getKey().label()).append(' ').append(e.getValue());
        }
        sb.append(RtsI18n.zhEn("）；请扩大选区（尤其向上）、清空结构内部/周围障碍，或靠近玩家可建造的空地",
                "); enlarge the area (especially upward), clear obstacles inside/around the structure, or move closer to open ground"));
        return sb.toString();
    }

    /** 把相对控制器的偏移（±32 范围内）压成一个 long 作为 spec 索引键。 */
    private static long packKey(int dx, int dy, int dz) {
        return ((long) (dx + 1024) << 42) | ((long) (dy + 1024) << 21) | (long) (dz + 1024);
    }

    private static int unpack(long key, int axis) {
        int shift = 42 - axis * 21;
        return (int) ((key >> shift) & 0x1FFFFFL) - 1024;
    }

    /** 只按「玩家→控制器」的距离 + x,z 稳定排序；朝向不参与候选偏好。 */
    private static final class Candidate implements Comparable<Candidate> {
        final int x, z;
        final double distSq;

        Candidate(int x, int z, double distSq) {
            this.x = x;
            this.z = z;
            this.distSq = distSq;
        }

        @Override
        public int compareTo(Candidate o) {
            int byDist = Double.compare(distSq, o.distSq);
            if (byDist != 0) return byDist;
            int byX = Integer.compare(x, o.x);
            if (byX != 0) return byX;
            return Integer.compare(z, o.z);
        }
    }
}
