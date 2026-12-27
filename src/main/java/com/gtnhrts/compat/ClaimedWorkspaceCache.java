package com.gtnhrts.compat;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StationType;
import com.gtnhrts.world.StorageCacheStore;
import com.gtnhrts.world.WorkChunks;
import com.gtnhrts.world.WorkChunks.Cell;
import com.gtnhrts.world.WorldStation;

import java.io.*;
import java.nio.file.*;
import java.util.*;

/** 上次看见的领地和设备，仅供展示、预估。不会向工作范围注册设备、存取权限或端口。 */
final class ClaimedWorkspaceCache {
    private static final int FORMAT = 0x52545302;
    private static final int LIMIT = 16_384;

    private record Device(BlockPos3 pos, StationType type, String id, String name, int tier, int meta,
                          int circuit, int heat, boolean cleanroom, List<String> recipes) {
        WorldStation display() {
            return new WorldStation(pos, type, id, name, tier, meta, circuit, heat, cleanroom,
                    recipes, List.of(), List.of(), List.of(), List.of());
        }
    }

    private final Path file;
    private final Set<Cell> cells = new HashSet<>();
    private final Map<BlockPos3, Device> devices = new HashMap<>();

    ClaimedWorkspaceCache(Path game, String world, int dimension, UUID player) {
        file = game.resolve("config/gtnhrts/workspace_cache").resolve(player.toString())
                .resolve(StorageCacheStore.sanitizeWorldKeyComponent(world) + "_d" + dimension + ".dat");
        if (!Files.isRegularFile(file)) return;
        try (var in = new DataInputStream(new BufferedInputStream(Files.newInputStream(file)))) {
            if (in.readInt() != FORMAT || Files.size(file) > 8_388_608) throw new IOException("Invalid workspace cache");
            for (int i = count(in); i > 0; i--) {
                var cell = new Cell(in.readInt(), in.readInt());
                if (!cell.valid()) throw new IOException("Invalid chunk");
                cells.add(cell);
            }
            for (int i = count(in); i > 0; i--) {
                var pos = new BlockPos3(in.readInt(), in.readInt(), in.readInt());
                if (!cells.contains(Cell.at(pos)) || pos.y < 0 || pos.y > 255) throw new IOException("Invalid device");
                var type = StationType.valueOf(in.readUTF());
                String id = in.readUTF(), name = in.readUTF();
                int tier = in.readInt(), meta = in.readInt(), circuit = in.readInt(), heat = in.readInt();
                boolean cleanroom = in.readBoolean();
                var recipes = new ArrayList<String>();
                for (int n = count(in); n > 0; n--) recipes.add(in.readUTF());
                devices.put(pos, new Device(pos, type, id, name, tier, meta, circuit, heat, cleanroom, recipes));
            }
        } catch (IOException | IllegalArgumentException ex) {
            cells.clear();
            devices.clear();
            GtnhRtsMod.LOG.warn("Ignoring an unreadable workspace cache", ex);
        }
    }

    private static int count(DataInputStream in) throws IOException {
        int count = in.readInt();
        if (count < 0 || count > LIMIT) throw new IOException("Invalid workspace cache size");
        return count;
    }

    /** 仅清理答复覆盖范围中已失效的区块。出门或切换视距不会抹去家里的记录。 */
    void confirm(ClaimSync.Snapshot reply) {
        var view = reply.window;
        boolean changed = cells.removeIf(c -> view.contains(view.dimension(), c.x(), c.z()) && !reply.cells.contains(c));
        if (changed) devices.keySet().removeIf(p -> !cells.contains(Cell.at(p)));
        if (cells.size() + reply.cells.size() > LIMIT && !cells.containsAll(reply.cells)) {
            cells.retainAll(reply.cells);
            devices.keySet().removeIf(p -> !cells.contains(Cell.at(p)));
            changed = true;
        }
        if (cells.addAll(reply.cells) || changed) save();
    }

    /** 只替换本次完整扫描过的区块。未加载、断线和未收到领地答复均不会清空历史记录。 */
    void scanned(WorkChunks area, Collection<WorldStation> found) {
        if (!area.usesClaims() || area.size() == 0) return;
        var next = new HashMap<>(devices);
        next.keySet().removeIf(pos -> area.contains(null, pos));
        for (var station : found) {
            if (station == null || station.naturalWater || station.type == StationType.PRODUCTION_LINE
                    || !area.contains(null, station.pos) || !cells.contains(Cell.at(station.pos))) continue;
            if (next.size() >= LIMIT) break;
            next.put(station.pos, new Device(station.pos, station.type, Objects.toString(station.machineId, ""),
                    Objects.toString(station.displayName, ""), station.tier, station.metaTileId,
                    station.configuredCircuit, station.heatCapacity, station.insideCleanroom, station.extraMachineIds));
        }
        if (devices.equals(next)) return;
        devices.clear();
        devices.putAll(next);
        save();
    }

    Set<Cell> visibleCells(ClaimSync.Window view) {
        Set<Cell> result = new HashSet<>();
        for (Cell cell : cells) if (view.contains(view.dimension(), cell.x(), cell.z())) result.add(cell);
        return result;
    }

    WorldStation displayAt(BlockPos3 pos) {
        Device d = devices.get(pos);
        return d == null ? null : d.display();
    }

    List<WorldStation> display(ClaimSync.Window view) {
        return devices.values().stream().filter(d -> view.contains(view.dimension(), d.pos.x >> 4, d.pos.z >> 4))
                .map(Device::display).toList();
    }

    private void save() {
        var tmp = file.resolveSibling(file.getFileName() + ".tmp");
        try {
            Files.createDirectories(file.getParent());
            try (var out = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(tmp)))) {
                out.writeInt(FORMAT);
                out.writeInt(cells.size());
                for (Cell cell : cells) {
                    out.writeInt(cell.x());
                    out.writeInt(cell.z());
                }
                out.writeInt(devices.size());
                for (Device d : devices.values()) {
                    out.writeInt(d.pos.x);
                    out.writeInt(d.pos.y);
                    out.writeInt(d.pos.z);
                    out.writeUTF(d.type.name());
                    out.writeUTF(d.id);
                    out.writeUTF(d.name);
                    out.writeInt(d.tier);
                    out.writeInt(d.meta);
                    out.writeInt(d.circuit);
                    out.writeInt(d.heat);
                    out.writeBoolean(d.cleanroom);
                    out.writeInt(d.recipes.size());
                    for (String recipe : d.recipes) out.writeUTF(recipe);
                }
            }
            try {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException unsupported) {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException ex) {
            GtnhRtsMod.LOG.warn("Could not update the workspace display cache", ex);
        }
    }
}
