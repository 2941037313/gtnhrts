package com.rtsforeman.legacy.ai;

import com.google.gson.*;
import com.rtsforeman.legacy.building.construction.*;
import com.rtsforeman.legacy.building.projection.ProjectionManager;
import com.rtsforeman.legacy.world.*;
import net.minecraft.client.Minecraft;
import java.util.*;

/** One order's layout scratch space. Registry.list returns detached records. */
public final class MesRows {
    private List<RowRegistry.RowRecord> rows;
    private final Map<String,Integer> materials = new LinkedHashMap<>();
    private final Set<String> charged = new HashSet<>();
    private final List<int[]> cells = new ArrayList<>();

    List<RowRegistry.RowRecord> snapshot(List<RowRegistry.RowRecord> current) {
        if (rows == null) rows = new ArrayList<>(current);
        return rows;
    }

    public Map<String,Integer> plan(JsonObject args) {
        materials.clear();
        cells.clear();
        JsonObject out = new JsonParser().parse(AutoBuildTools.rowBuild(Minecraft.getMinecraft(), args, this)).getAsJsonObject();
        if (!out.get("ok").getAsBoolean()) throw new IllegalArgumentException(out.get("error").getAsString());
        return new LinkedHashMap<>(materials);
    }

    public String layout() { return new Gson().toJson(cells); }

    public static JsonObject submit(JsonObject args) {
        return new JsonParser().parse(AutoBuildTools.submit(Minecraft.getMinecraft(), args)).getAsJsonObject();
    }

    private void add(String key) {
        if (key == null || key.isEmpty()) throw new IllegalArgumentException("请先配置工作排供能、管线和支撑物品");
        materials.merge(key, 1, Integer::sum);
    }

    private static int[] xyz(BlockPos3 p) { return new int[]{p.x,p.y,p.z}; }

    void reserve(Minecraft mc, BuildWorldView view, StorageAccessConfig.WorkArea area, String facing,
                 int y, BuildDevice d, RowLayoutPolicy policy, List<RowRegistry.Slot> picked,
                 List<RowLayoutPlanner.Row> fresh, List<Integer> takes) {
        for (int i = 0; i < fresh.size(); i++) {
            RowLayoutPlanner.Row row = fresh.get(i);
            RowRegistry.RowRecord r = new RowRegistry.RowRecord();
            r.id = "preview-" + rows.size();
            r.areaMinX = area.region().minX;
            r.areaMaxX = area.region().maxX;
            r.areaMinZ = area.region().minZ;
            r.areaMaxZ = area.region().maxZ;
            r.deviceId = d.id;
            r.policyId = policy.id();
            r.facing = facing;
            r.machineY = y;
            r.tier = d.tier;
            if (row.supply != null) r.supply = xyz(row.supply);
            for (int k = 0; k < row.machines.size(); k++) {
                RowRegistry.Slot s = new RowRegistry.Slot();
                s.state = RowRegistry.SLOT_FREE;
                s.index = k;
                s.machine = xyz(row.machines.get(k));
                s.line = row.lines.isEmpty() ? s.machine : xyz(row.lines.get(k));
                r.slots.add(s);
                r.machines.add(s.machine);
                if (!row.lines.isEmpty()) r.lines.add(s.line);
                if (k < takes.get(i)) picked.add(s);
            }
            rows.add(r);
        }
        StorageAccessConfig cfg = StorageAccessConfig.get();
        for (RowRegistry.Slot slot : picked) {
            slot.state = RowRegistry.SLOT_RESERVED;
            cells.add(slot.machine);
            if (!policy.usesRowSupply()) continue;
            for (RowRegistry.RowRecord r : rows) {
                if (!r.slots.contains(slot) || r.supply == null || !charged.add(r.id)) continue;
                int[] p = r.supply;
                if (view.isReplaceable(p[0],p[1],p[2])) {
                    add(cfg.getRowSupplyItem());
                    if (!ProjectionManager.hasAdjacentSupport(mc.theWorld, new BlockPos3(p[0],p[1],p[2])))
                        add(cfg.getRowSupportItem());
                }
            }
            int[] line = slot.line;
            if (view.isReplaceable(line[0],line[1],line[2])) add(cfg.getRowCableItem());
        }
    }
}
