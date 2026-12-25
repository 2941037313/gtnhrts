package com.gtnhrts.compat;

import com.gtnhrts.world.WorkChunks;
import com.gtnhrts.world.WorkChunks.Cell;

import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.Set;

/** ServerUtilities 的领地答复只有各队的区块，没有请求编号或查询范围。 */
final class ClaimSync {
    record Window(int dimension, int x, int z, int radius) {
        boolean covers(int minX, int maxX, int minZ, int maxZ) {
            return minX == x - radius && maxX == x + radius && minZ == z - radius && maxZ == z + radius;
        }
    }

    static final class Snapshot {
        final WorkChunks source;
        final Window window;
        final Set<Cell> cells = new HashSet<>();

        Snapshot(WorkChunks source, Window window) {
            this.source = source;
            this.window = window;
        }

        void include(boolean member, int dimension, int x, int z) {
            if (!member || dimension != window.dimension()
                    || Math.abs((long) x - window.x()) > window.radius()
                    || Math.abs((long) z - window.z()) > window.radius()) return;
            Cell cell = new Cell(x, z);
            if (cell.valid()) cells.add(cell);
        }
    }

    private record Request(Snapshot snapshot, long time) {}
    private final ArrayDeque<Request> pending = new ArrayDeque<>();
    private Snapshot requesting;

    void start(WorkChunks source, Window window) {
        requesting = new Snapshot(source, window);
    }

    void end() { requesting = null; }

    boolean requested(int minX, int maxX, int minZ, int maxZ, long now) {
        boolean ours = requesting != null && requesting.window.covers(minX, maxX, minZ, maxZ);
        // 禁用领地显示的服务器不会回包，不能无限积累请求。
        while (!pending.isEmpty() && (now - pending.peek().time() > 30_000 || pending.size() >= 64)) pending.remove();
        pending.add(new Request(ours ? requesting : null, now));
        return ours;
    }

    Snapshot receive(long now) {
        Request request = pending.poll();
        return request == null || now - request.time() > 30_000 ? null : request.snapshot();
    }

    void reset() {
        pending.clear();
        end();
    }
}
