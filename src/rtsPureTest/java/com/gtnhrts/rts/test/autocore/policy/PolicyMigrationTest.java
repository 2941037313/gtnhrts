package com.gtnhrts.rts.test.autocore.policy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.autocore.policy.AccessMode;
import com.gtnhrts.rts.autocore.policy.LegacyPolicyMapper;
import com.gtnhrts.rts.autocore.policy.LegacyPolicyResult;
import com.gtnhrts.rts.autocore.policy.ListMode;
import com.gtnhrts.rts.autocore.policy.PolicyCodes;
import com.gtnhrts.rts.autocore.policy.PolicySettings;
import com.gtnhrts.rts.autocore.policy.RegionKind;
import com.gtnhrts.rts.autocore.policy.StorageRule;
import com.gtnhrts.rts.autocore.policy.TargetMask;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

final class PolicyMigrationTest {

    @Test
    void missingMachineModeDefaultsLinkedAndRowsMapWithoutTouchingSource() {
        Map<String, String> rows = new HashMap<>();
        rows.put("storage_filter.whitelist", "chest:iron, drawer:oak");
        rows.put("storage_filter.blacklist", "chest:void");
        rows.put("storage_filter.noFetch", "true");
        rows.put("storage_filter.noDeposit", "false");
        rows.put("machine.whitelist", "furnace:a");
        rows.put("blacklist.machines", "mixer:b");
        rows.put("workspace.base", "0,60,0,16,80,16");
        rows.put("blacklist.area.keepout", "-4,60,-4,-1,80,-1");
        Map<String, String> before = new HashMap<>(rows);
        LegacyPolicyResult result = new LegacyPolicyMapper().map(0, rows);
        assertEquals(before, rows);
        assertFalse(result.hasUnmapped());
        assertTrue(result.issues().isEmpty());
        PolicySettings settings = result.rules().settings().get(0);
        assertEquals("LINKED", settings.legacyMachineMode());
        assertFalse(settings.allowAe2Wireless());
        assertFalse(settings.allowLpRequestTable());
        List<StorageRule> storage = result.rules().storageRules();
        assertEquals(3, storage.size());
        StorageRule allow = storage.stream().filter(r -> r.storageKey().equals("chest:iron")).findFirst().orElseThrow();
        assertEquals(ListMode.WHITELIST, allow.listMode());
        assertEquals(AccessMode.DEPOSIT_ONLY, allow.accessMode(), "noFetch=true means deposit only");
        StorageRule drawer = storage.stream().filter(r -> r.storageKey().equals("drawer:oak")).findFirst().orElseThrow();
        assertEquals(AccessMode.DEPOSIT_ONLY, drawer.accessMode());
        StorageRule deny = storage.stream().filter(r -> r.storageKey().equals("chest:void")).findFirst().orElseThrow();
        assertEquals(ListMode.BLACKLIST, deny.listMode());
        assertEquals("furnace:a", result.rules().machineRules().stream()
                .filter(r -> r.listMode() == ListMode.WHITELIST).findFirst().orElseThrow().machineKey());
        assertEquals("mixer:b", result.rules().machineRules().stream()
                .filter(r -> r.listMode() == ListMode.BLACKLIST).findFirst().orElseThrow().machineKey());
        assertEquals(2, result.rules().regions().size());
        assertEquals(RegionKind.WORKSPACE, result.rules().regions().stream()
                .filter(r -> r.id().equals("base")).findFirst().orElseThrow().kind());
        assertEquals(TargetMask.BOTH, result.rules().regions().stream()
                .filter(r -> r.id().equals("keepout")).findFirst().orElseThrow().targetMask());
    }

    @Test
    void noFetchAndNoDepositBothSetNoneAndAbsentWhitelistUsesWildcard() {
        LegacyPolicyResult result = new LegacyPolicyMapper().map(-1, Map.of(
                "storage_filter.noFetch", "true", "storage_filter.noDeposit", "TRUE"));
        assertTrue(result.issues().isEmpty());
        StorageRule rule = result.rules().storageRules().get(0);
        assertEquals("*", rule.storageKey());
        assertEquals(ListMode.WHITELIST, rule.listMode());
        assertEquals(AccessMode.NONE, rule.accessMode());
        assertEquals(-1, rule.dimension());
    }

    @Test
    void unknownModeKeysBadEntriesAndGtPortsAreReportedNotGuessed() {
        Map<String, String> rows = new HashMap<>();
        rows.put("machineMode", "MAGIC_MODE");
        rows.put("storage_filter.whitelist", "chest:ok,,bad");
        rows.put("workspace.bad-bounds", "1,2,3");
        rows.put("workspace.BadId", "0,0,0,1,1,1");
        rows.put("unknown.setting", "secret-value");
        rows.put("gtPorts.hatch", "west");
        rows.put("storage_filter.noFetch", "perhaps");
        LegacyPolicyResult result = new LegacyPolicyMapper().map(0, rows);
        assertTrue(result.hasUnmapped());
        assertEquals("LINKED", result.rules().settings().get(0).legacyMachineMode());
        assertTrue(result.rules().storageRules().isEmpty());
        assertTrue(result.rules().regions().isEmpty());
        List<String> keys = result.issues().stream().map(i -> i.sourceKey()).toList();
        assertTrue(keys.contains("machineMode"));
        assertTrue(keys.contains("storage_filter.whitelist"));
        assertTrue(keys.contains("workspace.bad-bounds"));
        assertTrue(keys.contains("unknown.setting"));
        assertTrue(keys.contains("gtPorts.hatch"));
        assertTrue(keys.contains("storage_filter.noFetch"));
        assertFalse(keys.stream().anyMatch(k -> k.startsWith("gtPorts") && !k.equals("gtPorts.hatch")));
        assertTrue(result.issues().stream().allMatch(i -> i.code().equals(PolicyCodes.UNMAPPED_LEGACY)));
        assertTrue(result.issues().stream().allMatch(i -> i.messageKey().equals(PolicyCodes.UNMAPPED_LEGACY_MESSAGE_KEY)));
        assertTrue(result.issues().stream().allMatch(i -> !i.toString().contains("secret-value")));
        assertEquals(keys.stream().sorted().toList(), keys);
    }

    @Test
    void explicitMachineModeIsPreservedAndUnmappedDoesNotAutoEnableAnything() {
        LegacyPolicyResult result = new LegacyPolicyMapper().map(2, Map.of("machineMode", "UNLINKED"));
        assertEquals("UNLINKED", result.rules().settings().get(0).legacyMachineMode());
        assertTrue(result.rules().regions().isEmpty());
        assertTrue(result.rules().storageRules().isEmpty());
        assertTrue(result.rules().machineRules().isEmpty());
        assertTrue(result.issues().isEmpty());
        assertNotNull(result.rules());
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> new LegacyPolicyMapper().map(0, null));
    }
}
