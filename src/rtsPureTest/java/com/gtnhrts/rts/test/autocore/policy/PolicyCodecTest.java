package com.gtnhrts.rts.test.autocore.policy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.data.DataCodecException;
import com.gtnhrts.rts.api.data.DecodeContext;
import com.gtnhrts.rts.api.data.EncodeContext;
import com.gtnhrts.rts.api.data.Json;
import com.gtnhrts.rts.autocore.policy.AccessMode;
import com.gtnhrts.rts.autocore.policy.ListMode;
import com.gtnhrts.rts.autocore.policy.MachineRule;
import com.gtnhrts.rts.autocore.policy.PolicyBox;
import com.gtnhrts.rts.autocore.policy.PolicyCodec;
import com.gtnhrts.rts.autocore.policy.PolicyCodes;
import com.gtnhrts.rts.autocore.policy.PolicyMigration;
import com.gtnhrts.rts.autocore.policy.PolicyRegion;
import com.gtnhrts.rts.autocore.policy.PolicyRules;
import com.gtnhrts.rts.autocore.policy.PolicySettings;
import com.gtnhrts.rts.autocore.policy.RegionKind;
import com.gtnhrts.rts.autocore.policy.StorageRule;
import com.gtnhrts.rts.autocore.policy.TargetMask;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

final class PolicyCodecTest {
    private final PolicyCodec codec = new PolicyCodec();

    private static PolicyRules fixture() {
        return new PolicyRules(
                List.of(new PolicyRegion("zeta", RegionKind.PASSIVE_LINE, -1, new PolicyBox(-5, 60, -5, 5, 70, 5),
                                TargetMask.MACHINE, ListMode.NONE, true),
                        new PolicyRegion("alpha", RegionKind.WORKSPACE, 0, new PolicyBox(0, 60, 0, 16, 80, 16),
                                TargetMask.BOTH, ListMode.NONE, true),
                        new PolicyRegion("area", RegionKind.AREA_LIST, 0, new PolicyBox(-2, 0, -2, 2, 255, 2),
                                TargetMask.STORAGE, ListMode.WHITELIST, false)),
                List.of(new StorageRule("chest:iron", 0, ListMode.WHITELIST, AccessMode.FETCH_ONLY),
                        new StorageRule("space:station", -1, ListMode.BLACKLIST, AccessMode.NONE)),
                List.of(new MachineRule("furnace:a", 0, ListMode.WHITELIST),
                        new MachineRule("mixer:b", 0, ListMode.BLACKLIST)),
                List.of(new PolicySettings(0, true, false, "LINKED"),
                        new PolicySettings(-1, false, true, "UNLINKED")));
    }

    @Test
    void roundTripsAllRuleKindsDeterministicallyAndCanonicallyOrdered() {
        PolicyRules rules = fixture();
        assertEquals(List.of("alpha", "area", "zeta"), rules.regions().stream().map(PolicyRegion::id).toList());
        assertEquals(List.of("space:station", "chest:iron"),
                rules.storageRules().stream().map(StorageRule::storageKey).toList());
        assertEquals(List.of("furnace:a", "mixer:b"),
                rules.machineRules().stream().map(MachineRule::machineKey).toList());
        Json encoded = codec.encode(new EncodeContext("storage-rules", "scope:opaque"), rules);
        Json again = codec.encode(new EncodeContext("storage-rules", "scope:opaque"), fixture());
        assertEquals(encoded, again);
        assertEquals(1, codec.dataVersion());
        Json.Obj root = (Json.Obj) encoded;
        assertEquals(java.util.Set.of("regions", "storageRules", "machineRules", "settings"), root.fields().keySet());
        assertEquals(rules, codec.decode(new DecodeContext("storage-rules", "scope:opaque"), encoded));
        assertThrows(DataCodecException.class, () -> codec.encode(null, null));
    }

    @Test
    void unknownMissingWrongTypeAndUnknownEnumFieldsAreRejectedWithStablePath() {
        Json.Obj base = (Json.Obj) codec.encode(new EncodeContext("storage-rules", "s"), fixture());
        Map<String, Json> extra = new LinkedHashMap<>(base.fields());
        extra.put("futureField", new Json.Bool(true));
        DataCodecException unknown = assertThrows(DataCodecException.class,
                () -> codec.decode(new DecodeContext("storage-rules", "s"), new Json.Obj(extra)));
        assertEquals("$.futureField", unknown.fieldPath());

        Map<String, Json> missing = new LinkedHashMap<>(base.fields());
        missing.remove("storageRules");
        DataCodecException missingField = assertThrows(DataCodecException.class,
                () -> codec.decode(new DecodeContext("storage-rules", "s"), new Json.Obj(missing)));
        assertEquals("$.storageRules", missingField.fieldPath());

        Map<String, Json> badType = new LinkedHashMap<>(base.fields());
        badType.put("regions", new Json.Str("not-an-array"));
        DataCodecException type = assertThrows(DataCodecException.class,
                () -> codec.decode(new DecodeContext("storage-rules", "s"), new Json.Obj(badType)));
        assertEquals("$.regions", type.fieldPath());

        Map<String, Json> region = new LinkedHashMap<>(((Json.Obj) ((Json.Arr) base.fields().get("regions"))
                .items().get(0)).fields());
        region.put("kind", new Json.Str("FUTURE_KIND"));
        List<Json> regions = new ArrayList<>(((Json.Arr) base.fields().get("regions")).items());
        regions.set(0, new Json.Obj(region));
        Map<String, Json> badEnum = new LinkedHashMap<>(base.fields());
        badEnum.put("regions", new Json.Arr(regions));
        DataCodecException enumError = assertThrows(DataCodecException.class,
                () -> codec.decode(new DecodeContext("storage-rules", "s"), new Json.Obj(badEnum)));
        assertEquals("$.regions[0].kind", enumError.fieldPath());

        Map<String, Json> outOfRange = new LinkedHashMap<>(region);
        outOfRange.put("kind", new Json.Str("WORKSPACE"));
        outOfRange.put("minX", new Json.Num(new BigDecimal("9999999999")));
        regions.set(0, new Json.Obj(outOfRange));
        Map<String, Json> badRange = new LinkedHashMap<>(base.fields());
        badRange.put("regions", new Json.Arr(regions));
        assertThrows(DataCodecException.class,
                () -> codec.decode(new DecodeContext("storage-rules", "s"), new Json.Obj(badRange)));
    }

    @Test
    void duplicateIdsKeysDimensionsAreRejectedByModelInvariants() {
        PolicyBox box = new PolicyBox(0, 0, 0, 1, 1, 1);
        PolicyRegion region = new PolicyRegion("dup", RegionKind.WORKSPACE, 0, box, TargetMask.BOTH,
                ListMode.NONE, true);
        assertThrows(IllegalArgumentException.class, () -> new PolicyRules(List.of(region, region),
                List.of(), List.of(), List.of()));
        StorageRule storage = new StorageRule("chest:a", 0, ListMode.WHITELIST, AccessMode.FULL);
        assertThrows(IllegalArgumentException.class, () -> new PolicyRules(List.of(), List.of(storage, storage),
                List.of(), List.of()));
        MachineRule machine = new MachineRule("furnace:a", 0, ListMode.BLACKLIST);
        assertThrows(IllegalArgumentException.class, () -> new PolicyRules(List.of(), List.of(),
                List.of(machine, machine), List.of()));
        PolicySettings setting = PolicySettings.defaults(0);
        assertThrows(IllegalArgumentException.class, () -> new PolicyRules(List.of(), List.of(), List.of(),
                List.of(setting, setting)));
        assertThrows(IllegalArgumentException.class, () -> new PolicyBox(2, 0, 0, 1, 1, 1));
        assertThrows(IllegalArgumentException.class, () -> new PolicyBox(-30000001, 0, 0, 1, 1, 1));
        assertThrows(IllegalArgumentException.class, () -> new PolicyRegion("Bad Id", RegionKind.WORKSPACE,
                0, box, TargetMask.BOTH, ListMode.NONE, true));
        assertThrows(IllegalArgumentException.class, () -> new PolicyRegion("p", RegionKind.PASSIVE_PROTECTION,
                0, box, TargetMask.BOTH, ListMode.WHITELIST, true));
        assertThrows(IllegalArgumentException.class, () -> new StorageRule("bad key", 0, ListMode.WHITELIST,
                AccessMode.FULL));
        assertThrows(IllegalArgumentException.class, () -> new MachineRule("furnace:a", 1000, ListMode.NONE));
        assertThrows(IllegalArgumentException.class, () -> new PolicySettings(0, false, false, "GUESS"));
        assertThrows(IllegalArgumentException.class, () -> new PolicyRules(List.of(), null, List.of(), List.of()));
    }

    @Test
    void migrationAcceptsOnlyCurrentV1AndQuarantinesNewerVersions() {
        PolicyMigration migration = new PolicyMigration();
        PolicyRules rules = fixture();
        Json payload = codec.encode(new EncodeContext("storage-rules", "s"), rules);
        assertEquals(1, PolicyMigration.CURRENT_DATA_VERSION);
        assertEquals(payload, migration.migrate(1, payload));
        assertEquals(rules, migration.decode(1, new DecodeContext("storage-rules", "s"), payload));
        PolicyMigration.VersionException tooNew = assertThrows(PolicyMigration.VersionException.class,
                () -> migration.migrate(2, payload));
        assertEquals(PolicyCodes.DATA_TOO_NEW, tooNew.code());
        assertThrows(PolicyMigration.VersionException.class, () -> migration.decode(3,
                new DecodeContext("storage-rules", "s"), payload));
        assertEquals("RTS-DATA-001", assertThrows(PolicyMigration.VersionException.class,
                () -> migration.migrate(0, payload)).code());
        assertThrows(DataCodecException.class, () -> migration.migrate(1, null));
        assertNotEquals(1, 2);
        assertTrue(tooNew.getMessage().startsWith("RTS-DATA-"));
    }
}
