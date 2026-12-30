package com.gtnhrts.world;

import com.gtnhrts.production.recipe.ItemKey;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Set;

/** 只给出回访地点。正数为背包送出，负数为背包实收，零只有位置线索，均不是当前存量。 */
final class MaterialLocations {
    record Place(BlockPos3 pos, ItemKey item, String machine) {}
    private final LinkedHashMap<Place, Integer> recent = new LinkedHashMap<>();

    // 和普通搬运历史分开。只在有已投、未收批次时，才值得在原料充足时主动核实。
    private record Pending(long since, boolean machine, Set<BlockPos3> boxes) {
        boolean recent(long now) {
            return now >= since && now - since <= 86_400_000L;
        }
    }
    private final LinkedHashMap<Place, Pending> pending = new LinkedHashMap<>();

    boolean output(WorldStation station, ItemKey item, Set<BlockPos3> boxes, boolean outstanding) {
        var place = new Place(station.pos, item, identity(station));
        if (!outstanding) return pending.remove(place) != null;
        var old = pending.get(place);
        long now = System.currentTimeMillis();
        if (old != null && old.recent(now) && old.machine && old.boxes.equals(boxes)) return false;
        note(place.pos, item, place.machine, 0);
        pending.put(place, new Pending(now, true, new LinkedHashSet<>(boxes)));
        return true;
    }

    Set<BlockPos3> pending(Set<ItemKey> items, Set<BlockPos3> occupied, boolean machines) {
        var result = new LinkedHashSet<BlockPos3>();
        long now = System.currentTimeMillis();
        pending.forEach((place, hint) -> {
            if (occupied.contains(place.pos) || !items.contains(place.item) || !hint.recent(now)) return;
            if (!machines) result.addAll(hint.boxes);
            else if (hint.machine) result.add(place.pos);
        });
        result.removeAll(occupied);
        return result;
    }

    boolean pending(WorldStation station, ItemKey item) {
        var hint = pending.get(new Place(station.pos, item, identity(station)));
        return hint != null && hint.machine && hint.recent(System.currentTimeMillis());
    }

    boolean inspected(BlockPos3 pos, ItemKey item) {
        boolean changed = false;
        var iterator = pending.entrySet().iterator();
        while (iterator.hasNext()) {
            var entry = iterator.next();
            var place = entry.getKey();
            var hint = entry.getValue();
            if (place.pos.equals(pos) && (item == null || place.item.equals(item))) {
                if (hint.boxes.isEmpty()) iterator.remove();
                else entry.setValue(new Pending(hint.since, false, hint.boxes));
            } else if (item == null && hint.boxes.remove(pos)) {
                if (!hint.machine && hint.boxes.isEmpty()) iterator.remove();
            } else continue;
            changed = true;
        }
        return changed;
    }

    static String identity(WorldStation station) {
        return station.type.name() + "/" + station.machineId + "/" + station.metaTileId;
    }

    boolean note(BlockPos3 pos, ItemKey item, String machine, int amount) {
        if (pos == null || item == null || WorldStation.isVirtualBackpackPos(pos)) return false;
        var place = new Place(pos, item, machine);
        if (amount == 0 && recent.containsKey(place)) return false;
        recent.remove(place);
        recent.put(place, amount);
        if (recent.size() > 4096) {
            var oldest = recent.keySet().iterator().next();
            recent.remove(oldest);
            pending.remove(oldest);
        }
        return true;
    }

    Set<BlockPos3> storage(Set<ItemKey> items) {
        Set<BlockPos3> result = new LinkedHashSet<>();
        recent.forEach((place, amount) -> {
            if (!place.machine.isEmpty() || result.contains(place.pos)) return;
            for (var item : items) if (place.item.matches(item)) {
                result.add(place.pos);
                break;
            }
        });
        return result;
    }

    Set<ItemKey> wanted(WorldStation station, Set<ItemKey> items) {
        var result = new LinkedHashSet<ItemKey>();
        String id = identity(station);
        for (var item : items) {
            Integer moved = recent.get(new Place(station.pos, item, id));
            if (moved != null) result.add(item);
        }
        return result;
    }

    boolean loaded(WorldStation station, Set<ItemKey> items) {
        String id = identity(station);
        for (var item : items)
            if (recent.getOrDefault(new Place(station.pos, item, id), 0) > 0) return true;
        return false;
    }

    void save(NBTTagCompound root) {
        var list = new NBTTagList();
        recent.forEach((place, amount) -> {
            var tag = new NBTTagCompound();
            tag.setInteger("x", place.pos.x);
            tag.setInteger("y", place.pos.y);
            tag.setInteger("z", place.pos.z);
            tag.setString("item", place.item.canonicalKey());
            tag.setString("machine", place.machine);
            tag.setInteger("moved", amount);
            var hint = pending.get(place);
            if (hint != null) {
                tag.setLong("pendingSince", hint.since);
                tag.setBoolean("checkMachine", hint.machine);
                var boxes = new NBTTagList();
                for (var box : hint.boxes) {
                    var p = new NBTTagCompound();
                    p.setInteger("x", box.x);
                    p.setInteger("y", box.y);
                    p.setInteger("z", box.z);
                    boxes.appendTag(p);
                }
                tag.setTag("boxes", boxes);
            }
            list.appendTag(tag);
        });
        root.setTag("locations", list);
    }

    void load(NBTTagCompound root) {
        var list = root.getTagList("locations", 10);
        for (int i = 0; i < list.tagCount(); i++) {
            var tag = list.getCompoundTagAt(i);
            var place = new Place(new BlockPos3(tag.getInteger("x"), tag.getInteger("y"), tag.getInteger("z")),
                    ItemKey.fromCanonicalKey(tag.getString("item")), tag.getString("machine"));
            if (!note(place.pos, place.item, place.machine, tag.getInteger("moved")) || !tag.hasKey("pendingSince")) continue;
            var boxes = new LinkedHashSet<BlockPos3>();
            var saved = tag.getTagList("boxes", 10);
            for (int j = 0; j < saved.tagCount(); j++) {
                var p = saved.getCompoundTagAt(j);
                boxes.add(new BlockPos3(p.getInteger("x"), p.getInteger("y"), p.getInteger("z")));
            }
            pending.put(place, new Pending(tag.getLong("pendingSince"), tag.getBoolean("checkMachine"), boxes));
        }
    }
}
