package com.rtsforeman.legacy.ai;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.rtsforeman.legacy.building.construction.AreaBox;
import com.rtsforeman.legacy.building.construction.BuildOrder;
import com.rtsforeman.legacy.building.construction.BuildOrderManager;
import com.rtsforeman.legacy.building.projection.GhostProjection;
import com.rtsforeman.legacy.production.execution.TaskManager;
import com.rtsforeman.legacy.navigation.NavigationEngine;
import com.rtsforeman.legacy.navigation.pathing.PathResult;
import com.rtsforeman.legacy.world.BlockPos3;
import com.rtsforeman.legacy.world.StationRegistry;
import com.rtsforeman.legacy.world.StationType;
import com.rtsforeman.legacy.world.StorageAccessConfig;
import com.rtsforeman.legacy.world.WorldStation;
import net.minecraft.client.Minecraft;
import net.minecraft.block.Block;
import net.minecraft.world.World;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 区域规划器（外部页面俯视地图）的 JSON 工具层。
 *
 * <p>autobuild_map_data：只读，返回工作区矩形、站点/机器、仓储位置、建设订单矩形、玩家位置。
 * autobuild_area_add / autobuild_area_remove：在页面上划区后，直接改 StorageAccessConfig 的工作区
 * （和游戏内原来的区域选择一样，写的是同一份配置）。</p>
 */
final class MapTools {
    private MapTools() {}

    // ------------------------------------------------------------------ map data

    static String data(Minecraft mc) {
        JsonObject out = new JsonObject();
        out.addProperty("ok", true);
        out.addProperty("tool", "autobuild_map_data");
        // 页面每次拉地图数据时也顺手采一次足迹（节流在 sample 里）。
        // 主路径是 MapTrailTracker 的 @SubscribeEvent tick 采样；这行保证热部署 / 监听器未注册时也有历史足迹。
        try {
            MapTrailTracker.get().sample(mc, System.currentTimeMillis());
        } catch (Throwable ignored) {
        }
        StorageAccessConfig cfg = StorageAccessConfig.get();
        try {
            cfg.ensureLoadedCurrent();
        } catch (Throwable ignored) {
        }
        out.add("areas", areas(cfg));

        if (mc != null && mc.thePlayer != null) {
            JsonObject p = new JsonObject();
            p.addProperty("x", (int) Math.floor(mc.thePlayer.posX));
            p.addProperty("y", (int) Math.floor(mc.thePlayer.posY));
            p.addProperty("z", (int) Math.floor(mc.thePlayer.posZ));
            out.add("player", p);
        }
        if (mc != null && mc.theWorld != null && mc.theWorld.provider != null) {
            out.addProperty("dim", mc.theWorld.provider.dimensionId);
        }
        out.add("trail", trailJson());
        out.add("navPath", navPathJson());
        out.add("rows", rowsJson(mc));

        JsonArray stations = new JsonArray();
        Set<BlockPos3> storagePos = new LinkedHashSet<>();
        Map<BlockPos3, String> storageNames = new LinkedHashMap<>();
        Set<BlockPos3> seenStations = new LinkedHashSet<>();
        try {
            // 地图要显示「世界里发现的设备」，不只是当前工作区里被允许使用的站点：
            // getStations() 按公共权限过滤（工作区外 / 被禁用的会被剔除）→ 再用管理用的全量发现列表并进来。
            List<WorldStation> list = StationRegistry.get().getStations();
            java.util.LinkedHashMap<BlockPos3, WorldStation> merged = new java.util.LinkedHashMap<>();
            if (list != null) {
                for (WorldStation s : list) if (s != null && s.pos != null) merged.put(s.pos, s);
            }
            java.util.Set<BlockPos3> permitted = new java.util.HashSet<>(merged.keySet());
            try {
                BlockPos3 feet = null;
                if (mc != null && mc.thePlayer != null) {
                    feet = new BlockPos3((int) Math.floor(mc.thePlayer.posX),
                            (int) Math.floor(mc.thePlayer.posY), (int) Math.floor(mc.thePlayer.posZ));
                }
                List<WorldStation> discovered = StationRegistry.get().getDiscoveredStationsForManagement(feet);
                if (discovered != null) {
                    for (WorldStation s : discovered) {
                        if (s != null && s.pos != null) merged.putIfAbsent(s.pos, s);
                    }
                }
            } catch (Throwable ignored) {
            }
            if (!merged.isEmpty()) {
                for (WorldStation s : merged.values()) {
                    if (s == null || s.pos == null) continue;
                    if (s.pos.y < 0) continue; // 虚拟背包 / AE2 无线等虚拟位置
                    if (WorldStation.isVirtualBackpackPos(s.pos) || WorldStation.isZeroWalkVirtualStorage(s.pos)) continue;
                    JsonObject j = new JsonObject();
                    j.addProperty("x", s.pos.x);
                    j.addProperty("y", s.pos.y);
                    j.addProperty("z", s.pos.z);
                    j.addProperty("name", s.displayName == null ? "" : s.displayName);
                    j.addProperty("machineId", s.machineId == null ? "" : s.machineId);
                    j.addProperty("type", s.type == null ? "" : s.type.name());
                    j.addProperty("tier", s.tier);
                    boolean storage = s.type == StationType.STORAGE;
                    j.addProperty("storage", storage);
                    // 不在当前工作区允许范围内（工作区外 / 禁用 / 超半径）——地图上照样画，但带个标记。
                    j.addProperty("outside", !permitted.contains(s.pos));
                    stations.add(j);
                    seenStations.add(s.pos);
                    if (storage && storagePos.add(s.pos)) {
                        storageNames.put(s.pos, s.displayName == null ? "" : s.displayName);
                    }
                }
            }
        } catch (Throwable t) {
            out.addProperty("stationsError", t.getClass().getSimpleName() + ": " + t.getMessage());
        }
        // 「工作区外」的设备不在站点表里（StationRegistry 只登记/允许工作区内的站点）。
        // 直接把客户端已加载的 GT 机器扫描一遍：已发现列表里没有的也补上，地图照样画。
        try {
            if (mc != null && mc.theWorld != null && mc.theWorld.loadedTileEntityList != null) {
                for (Object entry : mc.theWorld.loadedTileEntityList) {
                    if (!(entry instanceof net.minecraft.tileentity.TileEntity)) continue;
                    net.minecraft.tileentity.TileEntity te = (net.minecraft.tileentity.TileEntity) entry;
                    if (te.isInvalid()) continue;
                    BlockPos3 pos = new BlockPos3(te.xCoord, te.yCoord, te.zCoord);
                    if (pos.y < 0 || seenStations.contains(pos)) continue;
                    try {
                        if (!com.rtsforeman.legacy.world.GtMachineInspector.isGregTechTileEntity(te)) continue;
                        WorldStation ws = com.rtsforeman.legacy.world.GtMachineInspector.inspectTileEntity(mc.theWorld, te, pos);
                        if (ws == null || ws.type == null || ws.type == StationType.STORAGE) continue;
                        JsonObject j = new JsonObject();
                        j.addProperty("x", pos.x);
                        j.addProperty("y", pos.y);
                        j.addProperty("z", pos.z);
                        j.addProperty("name", ws.displayName == null ? "" : ws.displayName);
                        j.addProperty("machineId", ws.machineId == null ? "" : ws.machineId);
                        j.addProperty("type", ws.type.name());
                        j.addProperty("tier", ws.tier);
                        j.addProperty("storage", false);
                        j.addProperty("outside", true);
                        j.addProperty("unregistered", true);
                        stations.add(j);
                        seenStations.add(pos);
                    } catch (Throwable ignored) {
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        try {
            Map<BlockPos3, Map<com.rtsforeman.legacy.production.recipe.ItemKey, Integer>> snap =
                    StationRegistry.get().getStorageContentsSnapshot();
            if (snap != null) {
                for (BlockPos3 p : snap.keySet()) {
                    if (p == null || p.y < 0) continue;
                    if (storagePos.add(p)) storageNames.put(p, "");
                }
            }
        } catch (Throwable ignored) {
        }
        out.add("stations", stations);

        // 工作区外的设备（集水器壁板 / 流体管道 / 锅炉 / 储罐 等）：不是站点，但有 TileEntity 的「设备方块」。
        JsonArray devices = new JsonArray();
        try {
            if (mc != null && mc.theWorld != null && mc.theWorld.loadedTileEntityList != null) {
                Set<BlockPos3> seenDev = new java.util.HashSet<>(seenStations);
                for (Object entry : mc.theWorld.loadedTileEntityList) {
                    if (!(entry instanceof net.minecraft.tileentity.TileEntity)) continue;
                    net.minecraft.tileentity.TileEntity te = (net.minecraft.tileentity.TileEntity) entry;
                    if (te.isInvalid()) continue;
                    BlockPos3 pos = new BlockPos3(te.xCoord, te.yCoord, te.zCoord);
                    if (pos.y < 0 || !seenDev.add(pos)) continue;
                    try {
                        Block b = mc.theWorld.getBlock(pos.x, pos.y, pos.z);
                        if (b == null) continue;
                        JsonObject j = new JsonObject();
                        j.addProperty("x", pos.x);
                        j.addProperty("y", pos.y);
                        j.addProperty("z", pos.z);
                        String id = String.valueOf(net.minecraft.block.Block.blockRegistry.getNameForObject(b));
                        String teName = te.getClass().getSimpleName();
                        // 只收「设备」：GT/RC 的机器、管道、罐，不要把门/告示牌/灵气节点也画成设备。
                        boolean isDevice = id.startsWith("gregtech:") || id.startsWith("Railcraft:")
                                || teName.contains("Pipe") || teName.contains("Tank") || teName.contains("Machine");
                        if (!isDevice) continue;
                        String nm = b.getLocalizedName();
                        j.addProperty("id", id);
                        j.addProperty("name", nm == null ? id : nm);
                        j.addProperty("te", teName);
                        try {
                            j.addProperty("meta", mc.theWorld.getBlockMetadata(pos.x, pos.y, pos.z));
                        } catch (Throwable ignored) {
                        }
                        devices.add(j);
                    } catch (Throwable ignored) {
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        out.add("devices", devices);

        JsonArray storages = new JsonArray();
        for (BlockPos3 p : storagePos) {
            JsonObject j = new JsonObject();
            j.addProperty("x", p.x);
            j.addProperty("y", p.y);
            j.addProperty("z", p.z);
            String n = storageNames.get(p);
            j.addProperty("name", n == null ? "" : n);
            storages.add(j);
        }
        out.add("storages", storages);

        JsonArray orders = new JsonArray();
        try {
            List<BuildOrder> list = BuildOrderManager.get().getOrders();
            if (list != null) {
                for (BuildOrder o : list) {
                    if (o == null || o.box == null) continue;
                    JsonObject j = new JsonObject();
                    j.addProperty("id", o.id);
                    j.addProperty("state", o.getState() == null ? "" : o.getState().name());
                    j.addProperty("kind", o.isRoof() ? "ROOF" : (o.isFlattenOnly() ? "FLATTEN" : "BUILD"));
                    j.addProperty("deviceId", o.deviceId == null ? "" : o.deviceId);
                    j.addProperty("count", o.count);
                    AreaBox b = o.box;
                    j.addProperty("minX", b.minX);
                    j.addProperty("minY", b.minY);
                    j.addProperty("minZ", b.minZ);
                    j.addProperty("maxX", b.maxX);
                    j.addProperty("maxY", b.maxY);
                    j.addProperty("maxZ", b.maxZ);
                    orders.add(j);
                }
            }
        } catch (Throwable ignored) {
        }
        out.add("orders", orders);

        try {
            GhostProjection proj = TaskManager.get().getActiveProjection();
            if (proj != null && proj.pos != null) {
                JsonObject j = new JsonObject();
                j.addProperty("x", proj.pos.x);
                j.addProperty("y", proj.pos.y);
                j.addProperty("z", proj.pos.z);
                j.addProperty("label", proj.groupLabel == null ? "" : proj.groupLabel);
                out.add("projection", j);
            }
        } catch (Throwable ignored) {
        }
        return out.toString();
    }

    private static JsonArray areas(StorageAccessConfig cfg) {
        JsonArray arr = new JsonArray();
        List<StorageAccessConfig.WorkArea> list = cfg.getWorkAreas();
        for (int i = 0; i < list.size(); i++) {
            StorageAccessConfig.WorkArea a = list.get(i);
            if (a == null || a.region() == null) continue;
            var r = a.region();
            JsonObject j = new JsonObject();
            j.addProperty("index", i);
            j.addProperty("label", r.label == null ? "" : r.label);
            j.addProperty("minX", r.minX);
            j.addProperty("minY", r.minY);
            j.addProperty("minZ", r.minZ);
            j.addProperty("maxX", r.maxX);
            j.addProperty("maxY", r.maxY);
            j.addProperty("maxZ", r.maxZ);
            j.addProperty("scope", a.scope() == null ? "" : a.scope().name());
            j.addProperty("enabled", a.enabled());
            j.addProperty("facing", a.facingOrDefault().name());
            try {
                j.addProperty("machineOk", BuildOrderManager.isMachineArea(a));
            } catch (Throwable ignored) {
            }
            arr.add(j);
        }
        return arr;
    }

    // ------------------------------------------------------------------ path / trail

    /** 历史足迹（玩家走过的地方最近 4000 个方块点）。 */
    private static JsonObject trailJson() {
        JsonObject o = new JsonObject();
        MapTrailTracker t = MapTrailTracker.get();
        List<MapTrailTracker.Point> pts = t.snapshot();
        o.addProperty("count", pts.size());
        o.addProperty("max", MapTrailTracker.MAX_POINTS);
        o.addProperty("gapMs", MapTrailTracker.SEGMENT_GAP_MS);
        JsonArray arr = new JsonArray();
        for (MapTrailTracker.Point p : pts) {
            JsonArray a = new JsonArray();
            a.add(new JsonPrimitive(p.x));
            a.add(new JsonPrimitive(p.y));
            a.add(new JsonPrimitive(p.z));
            a.add(new JsonPrimitive(p.t));
            a.add(new JsonPrimitive(p.start ? 1 : 0));
            arr.add(a);
        }
        o.add("points", arr);
        return o;
    }

    /** 当前导航路径（NavigationEngine.getCurrentPath()）：路点列表 + 当前索引 + 目的地。 */
    private static JsonObject navPathJson() {
        JsonObject o = new JsonObject();
        try {
            NavigationEngine nav = NavigationEngine.get();
            o.addProperty("state", nav.getState() == null ? "" : nav.getState().name());
            o.addProperty("busy", nav.isBusy());
            o.addProperty("index", nav.getCurrentPathIndex());
            PathResult path = nav.getCurrentPath();
            JsonArray arr = new JsonArray();
            if (path != null && path.positions != null) {
                for (BlockPos3 p : path.positions) {
                    if (p == null) continue;
                    JsonArray a = new JsonArray();
                    a.add(new JsonPrimitive(p.x));
                    a.add(new JsonPrimitive(p.y));
                    a.add(new JsonPrimitive(p.z));
                    arr.add(a);
                }
            }
            o.add("points", arr);
            BlockPos3 dest = path == null ? null : path.dest();
            if (dest != null) {
                JsonObject g = new JsonObject();
                g.addProperty("x", dest.x);
                g.addProperty("y", dest.y);
                g.addProperty("z", dest.z);
                o.add("goal", g);
            }
        } catch (Throwable t) {
            o.addProperty("error", t.getClass().getSimpleName() + ": " + t.getMessage());
        }
        return o;
    }

    /** 清空历史足迹（只清页面上的轨迹记录，不影响任何游戏状态）。 */
    static String trailClear(JsonObject a) {
        int before = MapTrailTracker.get().size();
        MapTrailTracker.get().clear();
        JsonObject out = ok();
        out.addProperty("cleared", before);
        return out.toString();
    }

    // ------------------------------------------------------------------ area edit

    /**
     * 基准面切片：在 Y 这一层扫一个 X/Z 窗口，返回每格的占用字符。
     * '.' 空气  '#' 固体  '~' 液体  '?' 未加载 / 未知。只读；窗口最大 128×128。
     */
    static String slice(Minecraft mc, JsonObject a) {
        Integer yi = intArg(a, "y");
        Integer x0i = intArg(a, "x0"), z0i = intArg(a, "z0");
        Integer x1i = intArg(a, "x1"), z1i = intArg(a, "z1");
        if (yi == null || x0i == null || z0i == null || x1i == null || z1i == null) {
            return error("缺少整数参数 y / x0 / z0 / x1 / z1");
        }
        if (mc == null || mc.theWorld == null) return error("没有世界（玩家不在游戏中？）");
        int y = yi;
        if (y < 0 || y > 255) return error("y 必须在 0..255");
        int x0 = Math.min(x0i, x1i), x1 = Math.max(x0i, x1i);
        int z0 = Math.min(z0i, z1i), z1 = Math.max(z0i, z1i);
        int cols = x1 - x0 + 1, rows = z1 - z0 + 1;
        if (cols > 128 || rows > 128) return error("切片窗口太大（最多 128×128 格）");
        World w = mc.theWorld;
        JsonArray cells = new JsonArray();
        JsonArray details = new JsonArray();
        for (int z = z0; z <= z1; z++) {
            StringBuilder sb = new StringBuilder(cols);
            for (int x = x0; x <= x1; x++) {
                try {
                    if (!w.getChunkProvider().chunkExists(x >> 4, z >> 4)) {
                        sb.append('?');
                        continue;
                    }
                    Block b = w.getBlock(x, y, z);
                    if (b == null) {
                        sb.append('?');
                    } else if (b.isAir(w, x, y, z)) {
                        sb.append('.');
                    } else if (b.getMaterial() != null && b.getMaterial().isLiquid()) {
                        sb.append('~');
                    } else {
                        sb.append('#');
                        try {
                            JsonObject dj = new JsonObject();
                            dj.addProperty("x", x);
                            dj.addProperty("z", z);
                            dj.addProperty("id", String.valueOf(net.minecraft.block.Block.blockRegistry.getNameForObject(b)));
                            dj.addProperty("meta", w.getBlockMetadata(x, y, z));
                            dj.addProperty("te", w.getTileEntity(x, y, z) == null ? ""
                                    : w.getTileEntity(x, y, z).getClass().getSimpleName());
                            details.add(dj);
                        } catch (Throwable ignored) {
                        }
                    }
                } catch (Throwable t) {
                    sb.append('?');
                }
            }
            cells.add(new JsonPrimitive(sb.toString()));
        }
        JsonObject out = ok();
        out.addProperty("y", y);
        out.addProperty("x0", x0);
        out.addProperty("z0", z0);
        out.addProperty("cols", cols);
        out.addProperty("rows", rows);
        out.add("cells", cells);
        out.add("details", details);
        return out.toString();
    }

    // ------------------------------------------------------------------ area edit

    /**
     * 俯拍图（只读）：每个 X/Z 列从 y1 往下找第一个非空气方块（这一列最高的方块），
     * 返回和 slice 同样格式的 cells + details（details 多一个 y = 命中的高度）。
     * 页面用它当「俯拍图」底图：不是某一层切片，而是从上往下看到的整列。
     */
    static String topdown(Minecraft mc, JsonObject a) {
        Integer x0i = intArg(a, "x0"), z0i = intArg(a, "z0"), x1i = intArg(a, "x1"), z1i = intArg(a, "z1");
        if (x0i == null || z0i == null || x1i == null || z1i == null) {
            return error("缺少整数参数 x0 / z0 / x1 / z1");
        }
        if (mc == null || mc.theWorld == null) return error("没有世界（玩家不在游戏中？）");
        Integer y0i = intArg(a, "y0"), y1i = intArg(a, "y1");
        int yLo = y0i == null ? 0 : Math.max(0, Math.min(255, y0i));
        int yHi = y1i == null ? 255 : Math.max(0, Math.min(255, y1i));
        int x0 = Math.min(x0i, x1i), x1 = Math.max(x0i, x1i);
        int z0 = Math.min(z0i, z1i), z1 = Math.max(z0i, z1i);
        int cols = x1 - x0 + 1, rows = z1 - z0 + 1;
        if (cols > 128 || rows > 128) return error("切片窗口太大（最多 128×128 格）");
        World w = mc.theWorld;
        JsonArray cells = new JsonArray();
        JsonArray details = new JsonArray();
        for (int z = z0; z <= z1; z++) {
            StringBuilder sb = new StringBuilder(cols);
            for (int x = x0; x <= x1; x++) {
                try {
                    if (!w.getChunkProvider().chunkExists(x >> 4, z >> 4)) {
                        sb.append('?');
                        continue;
                    }
                    Block hit = null;
                    int hitY = -1;
                    for (int y = yHi; y >= yLo; y--) {
                        Block b = w.getBlock(x, y, z);
                        if (b != null && !b.isAir(w, x, y, z)) {
                            hit = b;
                            hitY = y;
                            break;
                        }
                    }
                    if (hit == null) {
                        sb.append('.');
                    } else if (hit.getMaterial() != null && hit.getMaterial().isLiquid()) {
                        sb.append('~');
                    } else {
                        sb.append('#');
                        try {
                            JsonObject dj = new JsonObject();
                            dj.addProperty("x", x);
                            dj.addProperty("z", z);
                            dj.addProperty("y", hitY);
                            dj.addProperty("id", String.valueOf(net.minecraft.block.Block.blockRegistry.getNameForObject(hit)));
                            dj.addProperty("meta", w.getBlockMetadata(x, hitY, z));
                            net.minecraft.tileentity.TileEntity te = w.getTileEntity(x, hitY, z);
                            dj.addProperty("te", te == null ? "" : te.getClass().getSimpleName());
                            details.add(dj);
                        } catch (Throwable ignored) {
                        }
                    }
                } catch (Throwable t) {
                    sb.append('?');
                }
            }
            cells.add(new JsonPrimitive(sb.toString()));
        }
        JsonObject out = ok();
        out.addProperty("topdown", true);
        out.addProperty("x0", x0);
        out.addProperty("z0", z0);
        out.addProperty("cols", cols);
        out.addProperty("rows", rows);
        out.add("cells", cells);
        out.add("details", details);
        return out.toString();
    }

    static String areaAdd(JsonObject a) {
        Integer x1 = intArg(a, "x1"), y1 = intArg(a, "y1"), z1 = intArg(a, "z1");
        Integer x2 = intArg(a, "x2"), y2 = intArg(a, "y2"), z2 = intArg(a, "z2");
        if (x1 == null || y1 == null || z1 == null || x2 == null || y2 == null || z2 == null) {
            return error("缺少整数坐标 x1,y1,z1,x2,y2,z2");
        }
        String scopeRaw = str(a, "scope", "BOTH").trim().toUpperCase(Locale.ROOT);
        StorageAccessConfig.AreaScope scope;
        try {
            scope = StorageAccessConfig.AreaScope.valueOf(scopeRaw);
        } catch (IllegalArgumentException e) {
            return error("scope 必须是 MACHINES / STORAGE / BOTH");
        }
        String name = str(a, "name", "");
        net.minecraftforge.common.util.ForgeDirection facing = StorageAccessConfig.WorkArea.DEFAULT_FACING;
        String facingRaw = str(a, "facing", "").trim().toUpperCase(Locale.ROOT);
        if (!facingRaw.isEmpty()) {
            try {
                facing = net.minecraftforge.common.util.ForgeDirection.valueOf(facingRaw);
                if (facing == net.minecraftforge.common.util.ForgeDirection.UNKNOWN) facing = StorageAccessConfig.WorkArea.DEFAULT_FACING;
            } catch (IllegalArgumentException e) {
                return error("facing 必须是 NORTH / SOUTH / EAST / WEST");
            }
        }
        StorageAccessConfig cfg = StorageAccessConfig.get();
        try {
            cfg.ensureLoadedCurrent();
        } catch (Throwable ignored) {
        }
        boolean added = cfg.addWorkArea(name, scope, new BlockPos3(x1, y1, z1), new BlockPos3(x2, y2, z2), facing);
        if (!added) return error("区域没加上：可能和同 scope 的已有区域完全重复，或参数无效");
        JsonObject out = ok();
        out.addProperty("added", true);
        out.add("areas", areas(cfg));
        return out.toString();
    }

    static String areaRemove(JsonObject a) {
        Integer idx = intArg(a, "index");
        if (idx == null) idx = intArg(a, "areaIndex");
        if (idx == null) return error("缺少区域 index");
        StorageAccessConfig cfg = StorageAccessConfig.get();
        try {
            cfg.ensureLoadedCurrent();
        } catch (Throwable ignored) {
        }
        List<StorageAccessConfig.WorkArea> list = cfg.getWorkAreas();
        if (idx < 0 || idx >= list.size()) return error("区域 index 越界: " + idx);
        StorageAccessConfig.WorkArea target = list.get(idx);
        boolean removed = cfg.removeWorkArea(target);
        if (!removed) return error("删除失败: " + idx);
        JsonObject out = ok();
        out.addProperty("removed", true);
        out.add("areas", areas(cfg));
        return out.toString();
    }

    /** 改工作区朝向（机器统一正面方向）。这是工作区属性，不再每张订单指定。 */
    static String areaFacing(JsonObject a) {
        Integer idx = intArg(a, "index");
        if (idx == null) idx = intArg(a, "areaIndex");
        if (idx == null) return error("缺少区域 index");
        String raw = str(a, "facing", "").trim().toUpperCase(Locale.ROOT);
        net.minecraftforge.common.util.ForgeDirection facing;
        try {
            facing = net.minecraftforge.common.util.ForgeDirection.valueOf(raw);
        } catch (IllegalArgumentException e) {
            return error("facing 必须是 NORTH / SOUTH / EAST / WEST");
        }
        if (facing == net.minecraftforge.common.util.ForgeDirection.UNKNOWN) return error("facing 必须是 NORTH / SOUTH / EAST / WEST");
        StorageAccessConfig cfg = StorageAccessConfig.get();
        try {
            cfg.ensureLoadedCurrent();
        } catch (Throwable ignored) {
        }
        List<StorageAccessConfig.WorkArea> list = cfg.getWorkAreas();
        if (idx < 0 || idx >= list.size()) return error("区域 index 越界: " + idx);
        StorageAccessConfig.WorkArea area = list.get(idx);
        boolean ok = cfg.updateWorkArea(area, area.scope(), area.enabled(), facing);
        if (!ok) return error("修改朝向失败: " + idx);
        JsonObject out = ok();
        out.addProperty("facing", facing.name());
        out.add("areas", areas(cfg));
        return out.toString();
    }

    // ------------------------------------------------------------------ helpers

    private static JsonObject ok() {
        JsonObject o = new JsonObject();
        o.addProperty("ok", true);
        return o;
    }

    private static String error(String msg) {
        JsonObject o = new JsonObject();
        o.addProperty("ok", false);
        o.addProperty("error", msg == null ? "" : msg);
        return o.toString();
    }

    /** 已登记工作排的 JSON 数组（和 autobuild_rows_list 同款字段）—— map_data 用它在地图上画设备排。 */
    private static JsonArray rowsJson(Minecraft mc) {
        JsonArray arr = new JsonArray();
        try {
            com.rtsforeman.legacy.building.construction.RowRegistry reg =
                    com.rtsforeman.legacy.building.construction.RowRegistry.forGame();
            if (reg == null || mc == null || mc.theWorld == null) return arr;
            String worldKey = com.rtsforeman.legacy.building.construction.BuildOrderStore.currentWorldKey(mc);
            int dim = mc.theWorld.provider.dimensionId;
            List<com.rtsforeman.legacy.building.construction.RowRegistry.RowRecord> list = reg.list(worldKey, dim);
            for (int i = 0; i < list.size() && i < 200; i++) {
                com.rtsforeman.legacy.building.construction.RowRegistry.RowRecord r = list.get(i);
                if (com.rtsforeman.legacy.building.construction.RowRegistry.STATUS_CANCELLED.equals(r.status)) continue;
                JsonObject j = new JsonObject();
                j.addProperty("id", r.id);
                j.addProperty("areaLabel", r.areaLabel == null ? "" : r.areaLabel);
                j.addProperty("facing", r.facing);
                j.addProperty("machineY", r.machineY);
                j.addProperty("tier", r.tier);
                j.addProperty("deviceId", r.deviceId);
                j.addProperty("machineCount", r.machineCount);
                j.addProperty("status", r.status);
                j.addProperty("policyId", r.policyId == null ? "" : r.policyId);
                j.addProperty("lineDir", r.lineDir == null ? "" : r.lineDir);
                j.addProperty("orderId", r.orderId == null ? "" : r.orderId);
                if (r.supply != null) {
                    JsonArray s = new JsonArray();
                    s.add(new JsonPrimitive(r.supply[0]));
                    s.add(new JsonPrimitive(r.supply[1]));
                    s.add(new JsonPrimitive(r.supply[2]));
                    j.add("supply", s);
                }
                try {
                    j.addProperty("supplyItem", StorageAccessConfig.get().getRowSupplyItem());
                } catch (Throwable ignored) {
                }
                JsonArray ms = new JsonArray();
                for (int[] p : r.machines) {
                    JsonArray c = new JsonArray();
                    c.add(new JsonPrimitive(p[0]));
                    c.add(new JsonPrimitive(p[1]));
                    c.add(new JsonPrimitive(p[2]));
                    ms.add(c);
                }
                j.add("machines", ms);
                JsonArray ls = new JsonArray();
                for (int[] p : r.lines) {
                    JsonArray c = new JsonArray();
                    c.add(new JsonPrimitive(p[0]));
                    c.add(new JsonPrimitive(p[1]));
                    c.add(new JsonPrimitive(p[2]));
                    ls.add(c);
                }
                j.add("lines", ls);
                JsonArray slotArr = new JsonArray();
                for (com.rtsforeman.legacy.building.construction.RowRegistry.Slot sl : r.slots) {
                    JsonObject so = new JsonObject();
                    so.addProperty("index", sl.index);
                    so.addProperty("state", sl.state == null ? "" : sl.state);
                    so.addProperty("deviceId", sl.deviceId == null ? "" : sl.deviceId);
                    String dn = "";
                    try {
                        com.rtsforeman.legacy.building.construction.BuildDevice bd =
                                com.rtsforeman.legacy.building.construction.BuildDeviceCatalog.get().byId(
                                        sl.deviceId == null || sl.deviceId.isEmpty() ? r.deviceId : sl.deviceId);
                        if (bd != null) dn = bd.displayName == null ? "" : bd.displayName;
                    } catch (Throwable ignored) {
                    }
                    so.addProperty("deviceName", dn);
                    String itemReg = "";
                    int itemMeta = 0;
                    try {
                        com.rtsforeman.legacy.building.construction.BuildDevice bd =
                                com.rtsforeman.legacy.building.construction.BuildDeviceCatalog.get().byId(
                                        sl.deviceId == null || sl.deviceId.isEmpty() ? r.deviceId : sl.deviceId);
                        if (bd != null && bd.itemKey != null) {
                            itemReg = bd.itemKey.registryId == null ? "" : bd.itemKey.registryId;
                            itemMeta = bd.itemKey.meta;
                        }
                    } catch (Throwable ignored) {
                    }
                    so.addProperty("itemRegistryId", itemReg);
                    so.addProperty("itemMeta", itemMeta);
                    JsonArray mc2 = new JsonArray();
                    mc2.add(new JsonPrimitive(sl.machine[0])); mc2.add(new JsonPrimitive(sl.machine[1])); mc2.add(new JsonPrimitive(sl.machine[2]));
                    so.add("machine", mc2);
                    JsonArray ln2 = new JsonArray();
                    ln2.add(new JsonPrimitive(sl.line[0])); ln2.add(new JsonPrimitive(sl.line[1])); ln2.add(new JsonPrimitive(sl.line[2]));
                    so.add("line", ln2);
                    slotArr.add(so);
                }
                j.add("slots", slotArr);
                arr.add(j);
            }
        } catch (Throwable ignored) {
        }
        return arr;
    }

    /** 已登记的工作排（SQLite work_rows + work_row_cells；按当前世界/维度）。只读。 */
    static String rowsList(Minecraft mc, JsonObject a) {
        JsonObject out = new JsonObject();
        try {
            com.rtsforeman.legacy.building.construction.RowRegistry reg =
                    com.rtsforeman.legacy.building.construction.RowRegistry.forGame();
            if (reg == null) {
                out.addProperty("ok", false);
                out.addProperty("error", "SQLite 未就绪（RtsDatabase 打不开）");
                return out.toString();
            }
            if (mc == null || mc.theWorld == null) {
                out.addProperty("ok", false);
                out.addProperty("error", "不在世界中");
                return out.toString();
            }
            Integer lim = intArg(a, "limit");
            int limit = lim == null ? 100 : Math.max(1, Math.min(500, lim));
            String worldKey = com.rtsforeman.legacy.building.construction.BuildOrderStore.currentWorldKey(mc);
            int dim = mc.theWorld.provider.dimensionId;
            List<com.rtsforeman.legacy.building.construction.RowRegistry.RowRecord> rows = reg.list(worldKey, dim);
            out.addProperty("ok", true);
            out.addProperty("worldKey", worldKey);
            out.addProperty("dim", dim);
            out.addProperty("total", rows.size());
            out.addProperty("flow", com.rtsforeman.legacy.building.construction.RowBuildFlow.describe(mc));
            JsonArray arr = new JsonArray();
            for (int i = 0; i < rows.size() && i < limit; i++) {
                com.rtsforeman.legacy.building.construction.RowRegistry.RowRecord r = rows.get(i);
                JsonObject j = new JsonObject();
                j.addProperty("id", r.id);
                j.addProperty("areaLabel", r.areaLabel == null ? "" : r.areaLabel);
                j.addProperty("minX", r.areaMinX);
                j.addProperty("minZ", r.areaMinZ);
                j.addProperty("maxX", r.areaMaxX);
                j.addProperty("maxZ", r.areaMaxZ);
                j.addProperty("facing", r.facing);
                j.addProperty("machineY", r.machineY);
                j.addProperty("tier", r.tier);
                j.addProperty("deviceId", r.deviceId);
                j.addProperty("machineCount", r.machineCount);
                j.addProperty("status", r.status);
                j.addProperty("policyId", r.policyId == null ? "" : r.policyId);
                j.addProperty("lineDir", r.lineDir == null ? "" : r.lineDir);
                j.addProperty("orderId", r.orderId == null ? "" : r.orderId);
                j.addProperty("createdAt", r.createdAt);
                j.addProperty("updatedAt", r.updatedAt);
                if (r.supply != null) {
                    JsonArray s = new JsonArray();
                    s.add(new JsonPrimitive(r.supply[0])); s.add(new JsonPrimitive(r.supply[1])); s.add(new JsonPrimitive(r.supply[2]));
                    j.add("supply", s);
                }
                JsonArray ms = new JsonArray();
                for (int[] p : r.machines) { JsonArray c = new JsonArray(); c.add(new JsonPrimitive(p[0])); c.add(new JsonPrimitive(p[1])); c.add(new JsonPrimitive(p[2])); ms.add(c); }
                j.add("machines", ms);
                JsonArray ls = new JsonArray();
                for (int[] p : r.lines) { JsonArray c = new JsonArray(); c.add(new JsonPrimitive(p[0])); c.add(new JsonPrimitive(p[1])); c.add(new JsonPrimitive(p[2])); ls.add(c); }
                j.add("lines", ls);
                JsonArray sl = new JsonArray();
                for (com.rtsforeman.legacy.building.construction.RowRegistry.Slot slot : r.slots) {
                    JsonObject sj = new JsonObject();
                    sj.addProperty("index", slot.index);
                    sj.addProperty("state", slot.state == null ? "" : slot.state);
                    sj.addProperty("orderId", slot.orderId == null ? "" : slot.orderId);
                    sj.addProperty("deviceId", slot.deviceId == null ? "" : slot.deviceId);
                    sj.addProperty("line", slot.line[0] + "," + slot.line[1] + "," + slot.line[2]);
                    sj.addProperty("machine", slot.machine[0] + "," + slot.machine[1] + "," + slot.machine[2]);
                    sl.add(sj);
                }
                j.add("slots", sl);
                arr.add(j);
            }
            out.add("rows", arr);
        } catch (Throwable t) {
            out.addProperty("ok", false);
            out.addProperty("error", t.getClass().getSimpleName() + ": " + t.getMessage());
        }
        return out.toString();
    }

    private static String str(JsonObject o, String key, String def) {
        if (o == null || !o.has(key) || o.get(key).isJsonNull()) return def;
        try {
            JsonElement e = o.get(key);
            return e == null ? def : e.getAsString();
        } catch (Throwable t) {
            return def;
        }
    }

    private static Integer intArg(JsonObject o, String key) {
        if (o == null || !o.has(key) || o.get(key).isJsonNull()) return null;
        try {
            JsonElement e = o.get(key);
            if (e == null || !e.isJsonPrimitive()) return null;
            return e.getAsInt();
        } catch (Throwable t) {
            return null;
        }
    }
}
