package com.gtnhrts.rts.architect.blueprint.format;

import com.gtnhrts.rts.api.blueprint.*;
import com.gtnhrts.rts.archcore.blueprint.model.BlueprintBuilder;
import java.util.*;

final class FormatFixtures {
    private FormatFixtures() { }
    static NbtTag cmp(Object... pairs) {
        LinkedHashMap<String, NbtTag> map = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) map.put((String) pairs[i], (NbtTag) pairs[i + 1]);
        return NbtTag.ofCompound(map);
    }
    static NbtTag ints(int... values) {
        List<NbtTag> list = new ArrayList<>();
        for (int value : values) list.add(NbtTag.ofInt(value));
        return NbtTag.ofList(NbtTag.Type.INT, list);
    }
    static NbtTag compounds(List<NbtTag> values) { return NbtTag.ofList(NbtTag.Type.COMPOUND, values); }
    static byte[] gzip(String rootName, NbtTag root) {
        return ZipSafety.gzip(NbtCodec.encode(rootName, root.asCompound()));
    }
    static Blueprint baseBlueprint() {
        return new BlueprintBuilder().name("demo blueprint").sourceName("demo.schem").sourceHash("fixture-source-hash")
                .size(2, 2, 2).pivot(new GridPos(0, 0, 0))
                .cell(new BlueprintCell(new GridPos(0, 0, 0), "minecraft:stone", 0,
                        Map.of("facing", "north"), Map.of("tier", "3"),
                        Map.of("color", "{\"int\":5}", "channel", "{\"string\":\"red\"}"),
                        List.of(StructureRole.ANY)))
                .cell(new BlueprintCell(new GridPos(1, 0, 0), "minecraft:glass", 1,
                        Map.of(), Map.of(), Map.of(), List.of(StructureRole.ANY)))
                .cell(new BlueprintCell(new GridPos(0, 1, 0), "minecraft:oak_log", 0,
                        Map.of("axis", "y"), Map.of(), Map.of(), List.of(StructureRole.CASING)))
                .build();
    }
    static Blueprint privacyBlueprint() {
        return new BlueprintBuilder().name("privacy").sourceName("privacy.nbt").sourceHash("hash")
                .size(1, 1, 1).pivot(new GridPos(0, 0, 0))
                .cell(new BlueprintCell(new GridPos(0, 0, 0), "minecraft:stone", 0,
                        new LinkedHashMap<>(Map.of("facing", "north", "Items", "secret")),
                        new LinkedHashMap<>(Map.of("tier", "2", "Energy", "999")),
                        new LinkedHashMap<>(Map.of("color", "{\"int\":1}", "Inventory", "secret")),
                        List.of(StructureRole.ANY)))
                .build();
    }
}
