package com.gtnhrts.compat;

import com.gtnhrts.world.WorkChunks;
import com.gtnhrts.world.WorkChunks.Cell;

import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.Set;
import java.util.function.Predicate;

/** ServerUtilities 的领地答复只有各队的区块，没有请求编号或查询范围。 */
final class ClaimSync {
    static final long MAX_AGE_MS = 10_000;
    private static final long REFRESH_MS = 5_000;
    private static final long MIN_INTERVAL_MS = 2_000;

    record Window(int dimension, int x, int z, int radius) {
        boolean covers(int minX, int maxX, int minZ, int maxZ) {
            return minX == x - radius && maxX == x + radius && minZ == z - radius && maxZ == z + radius;
        }

        boolean contains(int dimension, int x, int z) {
            return dimension == this.dimension && Math.abs((long) x - this.x) <= radius
                    && Math.abs((long) z - this.z) <= radius;
        }
    }

    static final class Snapshot {
        final WorkChunks source;
        final Window window;
        final Set<Cell> cells = new HashSet<>();
        private final Set<Cell> loaded = new HashSet<>();
        private boolean checked;
        private long requestedAt;

        Snapshot(WorkChunks source, Window window) {
            this.source = source;
            this.window = window;
        }

        void include(boolean member, int dimension, int x, int z) {
            if (!member || !window.contains(dimension, x, z)) return;
            Cell cell = new Cell(x, z);
            if (cell.valid()) cells.add(cell);
        }

        boolean expired(long now) {
            return now - requestedAt >= MAX_AGE_MS;
        }

        /** 服务器的强加载标记不能代替客户端的区块加载状态。首次或实际可用集合变化时才发布。 */
        Set<Cell> changedCells(Window current, Predicate<Cell> isLoaded) {
            boolean changed = !checked;
            checked = true;
            for (Cell cell : cells) {
                boolean available = current.contains(window.dimension, cell.x(), cell.z()) && isLoaded.test(cell);
                changed |= available ? loaded.add(cell) : loaded.remove(cell);
            }
            return changed ? Set.copyOf(loaded) : null;
        }
    }

    private record Request(Snapshot snapshot, long time) {}
    private final ArrayDeque<Request> pending = new ArrayDeque<>();
    private Snapshot requesting;
    private Window lastWindow;
    private long lastRequest;
    private boolean refreshSoon;
    // 超时后没有请求编号可用。普通领地图查询会原样回显起点，且与范围查询共用服务端队列。
    // 取世界边界之外的区块作为标记，避免被原生地图请求占用。该查询只读认领表，不加载区块。
    static final int MARKER_X = 2_000_000;
    private int markerId;
    private long markerTime;
    private boolean recovering, markerSent;

    boolean due(Window view, long now) {
        expire(now);
        if (recovering || requesting != null) return false;
        for (var request : pending) if (request.snapshot != null) return false;
        long interval = refreshSoon || !view.equals(lastWindow) ? MIN_INTERVAL_MS : REFRESH_MS;
        return lastWindow == null || now - lastRequest >= interval;
    }

    void start(WorkChunks source, Window window) {
        requesting = new Snapshot(source, window);
    }

    void end() { requesting = null; }

    boolean requested(int minX, int maxX, int minZ, int maxZ, long now) {
        expire(now);
        if (pending.size() >= 64) loseOrder();
        // 标记发出前的答复会由服务端按序发完。其后新发的地图查询仍须占位。
        if (recovering && !markerSent) return false;
        boolean ours = !recovering && requesting != null && requesting.window.covers(minX, maxX, minZ, maxZ);
        pending.add(new Request(ours ? requesting : null, now));
        if (ours) {
            requesting.requestedAt = lastRequest = now;
            lastWindow = requesting.window;
            refreshSoon = false;
        }
        return ours;
    }

    private void expire(long now) {
        if (!pending.isEmpty() && now - pending.peek().time >= MAX_AGE_MS) loseOrder();
    }

    private void loseOrder() {
        pending.clear();
        recovering = refreshSoon = true;
        markerSent = false;
    }

    boolean waitingForMarker() { return recovering; }

    /** 每次等待最多发一次查询，服务端不答复时不累积请求。 */
    int nextMarker(long now) {
        if (!recovering || markerSent && now - markerTime < MAX_AGE_MS) return 0;
        pending.clear();
        markerSent = true;
        markerTime = now;
        markerId = markerId == Integer.MAX_VALUE ? 1 : markerId + 1;
        return markerId;
    }

    boolean confirmMarker(int x, int z) {
        if (x != MARKER_X || z < 1 || z > markerId) return false;
        // 迟到的旧标记也不能转给地图。标记本身绝不授予权限。
        if (recovering && markerSent && z == markerId) {
            recovering = markerSent = false;
        }
        return true;
    }

    Snapshot receive(long now) {
        if (recovering) return null;
        Request request = pending.poll();
        return request == null || now - request.time() >= MAX_AGE_MS ? null : request.snapshot();
    }

    /** 保留在途请求的顺序，避免更改领地前的答复被误当成下一次扫描。 */
    void invalidate() {
        for (int i = pending.size(); i > 0; i--) {
            Request request = pending.remove();
            pending.add(new Request(null, request.time));
        }
        refreshSoon = true;
        end();
    }

    void reset() {
        // 重生、传送时网络连接可以继续使用。即使区块坐标相同，也不能拿旧答复授权新世界。
        // 只保留在途顺序和超时时间，不保留旧世界的范围对象。
        invalidate();
        lastWindow = null;
    }
}
