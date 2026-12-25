package com.gtnhrts.rts.test.autocore.storage.registry;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.storage.Confidence;
import com.gtnhrts.rts.api.storage.Source;
import com.gtnhrts.rts.api.storage.StorageId;
import com.gtnhrts.rts.api.storage.StorageRef;
import com.gtnhrts.rts.autocore.storage.registry.ProviderDescriptorRegistry;
import com.gtnhrts.rts.autocore.storage.registry.StorageAccessDecision;
import com.gtnhrts.rts.autocore.storage.registry.StorageAccessEvaluator;
import com.gtnhrts.rts.autocore.storage.registry.StorageAccessMode;
import com.gtnhrts.rts.autocore.storage.registry.StorageAccessVeto;
import com.gtnhrts.rts.autocore.storage.registry.StorageCapability;
import com.gtnhrts.rts.autocore.storage.registry.StorageCategory;
import com.gtnhrts.rts.autocore.storage.registry.StorageCatalogEntry;
import com.gtnhrts.rts.autocore.storage.registry.StorageIntent;
import com.gtnhrts.rts.autocore.storage.registry.StorageProviderDescriptor;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

final class StorageAccessEvaluatorTest {

    private static final StorageId ID = new StorageId("st1:0123456789abcdef0123456789abcdef");
    private static final StorageRef REF = new StorageRef(ID, "vanilla.chest");
    private static final EnumSet<StorageCapability> RW_CAPS = EnumSet.of(StorageCapability.READ,
            StorageCapability.WITHDRAW, StorageCapability.DEPOSIT);

    private static StorageCatalogEntry entry(String provider, StorageCategory category, StorageAccessMode access,
            Set<StorageCapability> caps, boolean registered, boolean networkKnown) {
        return new StorageCatalogEntry(new StorageRef(ID, provider), ID, category,
                CatalogAssemblerTest.POS, List.of(CatalogAssemblerTest.POS), Source.CONTAINER, Confidence.OBSERVED,
                access, caps, registered, networkKnown, null, null, 100L, 5L);
    }

    private static ProviderDescriptorRegistry registry() {
        ProviderDescriptorRegistry registry = new ProviderDescriptorRegistry();
        registry.register(CatalogAssemblerTest.descriptor("vanilla.chest", StorageCategory.CONTAINER,
                StorageAccessMode.READ_WRITE, RW_CAPS, Set.of("minecraft:chest"), Set.of(), false, false, 10), "core");
        registry.register(CatalogAssemblerTest.descriptor("ae2.terminal", StorageCategory.AE2_TERMINAL,
                StorageAccessMode.READ_WRITE, EnumSet.allOf(StorageCapability.class), Set.of(),
                Set.of("ae2.tile"), true, true, 10), "core");
        registry.register(CatalogAssemblerTest.descriptor("readonly.drawer", StorageCategory.CONTAINER,
                StorageAccessMode.READ_ONLY, EnumSet.of(StorageCapability.READ), Set.of(),
                Set.of("drawers.tile"), false, false, 1), "core");
        return registry;
    }

    @Test
    void registeredWritableCapabilitiesAllowReadWithdrawDepositButNotExecuteHere() {
        StorageAccessEvaluator evaluator = new StorageAccessEvaluator();
        StorageCatalogEntry entry = entry("vanilla.chest", StorageCategory.CONTAINER,
                StorageAccessMode.READ_WRITE, RW_CAPS, true, true);
        ProviderDescriptorRegistry descriptors = registry();
        for (StorageIntent intent : StorageIntent.values()) {
            StorageAccessDecision decision = evaluator.evaluate(entry, intent, descriptors, List.of(), 20L);
            assertTrue(decision.allowed(), intent.name());
            assertEquals(StorageAccessMode.READ_WRITE, decision.effectiveMode());
            assertEquals("", decision.reasonCode());
            assertTrue(StorageAccessDecision.allow(StorageAccessMode.READ_ONLY).allowed());
        }
        assertEquals(StorageCapability.WITHDRAW, StorageIntent.WITHDRAW.requiredCapability());
        assertEquals(StorageCapability.DEPOSIT, StorageIntent.DEPOSIT.requiredCapability());
        assertTrue(StorageIntent.WITHDRAW.isWrite());
        assertTrue(StorageIntent.WITHDRAW.writes());
        assertFalse(StorageIntent.READ.isWrite());
    }

    @Test
    void unregisteredProviderIsDeniedForEveryIntentWith003() {
        StorageAccessEvaluator evaluator = new StorageAccessEvaluator();
        ProviderDescriptorRegistry descriptors = registry();
        StorageCatalogEntry unregistered = entry("missing.provider", StorageCategory.CONTAINER,
                StorageAccessMode.READ_WRITE, RW_CAPS, true, true);
        for (StorageIntent intent : StorageIntent.values()) {
            StorageAccessDecision denied = evaluator.evaluate(unregistered, intent, descriptors, List.of(), 1L);
            assertFalse(denied.allowed());
            assertEquals("RTS-RES-003", denied.reasonCode());
            assertEquals(StorageAccessMode.DENIED, denied.effectiveMode());
        }
        StorageCatalogEntry flagFalse = entry("vanilla.chest", StorageCategory.CONTAINER,
                StorageAccessMode.READ_WRITE, RW_CAPS, false, true);
        assertFalse(evaluator.evaluate(flagFalse, StorageIntent.READ, descriptors, List.of(), 1L).allowed());
        descriptors.unregister("vanilla.chest");
        StorageCatalogEntry staleFlag = entry("vanilla.chest", StorageCategory.CONTAINER,
                StorageAccessMode.READ_WRITE, RW_CAPS, true, true);
        StorageAccessDecision missing = evaluator.evaluate(staleFlag, StorageIntent.READ, descriptors, List.of(), 1L);
        assertEquals("RTS-RES-003", missing.reasonCode());
        assertFalse(missing.allowed());
    }

    @Test
    void readOnlyDeniedAndUnknownStoresRejectWrites() {
        StorageAccessEvaluator evaluator = new StorageAccessEvaluator();
        ProviderDescriptorRegistry descriptors = registry();
        StorageCatalogEntry readonly = entry("vanilla.chest", StorageCategory.CONTAINER,
                StorageAccessMode.READ_ONLY, RW_CAPS, true, true);
        assertTrue(evaluator.evaluate(readonly, StorageIntent.READ, descriptors, List.of(), 1L).allowed());
        StorageAccessDecision deniedWrite = evaluator.evaluate(readonly, StorageIntent.WITHDRAW, descriptors, List.of(), 1L);
        assertFalse(deniedWrite.allowed());
        assertEquals("RTS-RES-003", deniedWrite.reasonCode());
        assertEquals(StorageAccessMode.READ_ONLY, deniedWrite.effectiveMode());
        StorageCatalogEntry providerReadOnly = entry("readonly.drawer", StorageCategory.CONTAINER,
                StorageAccessMode.READ_WRITE, EnumSet.of(StorageCapability.READ, StorageCapability.WITHDRAW), true, true);
        StorageAccessDecision deniedByDescriptor = evaluator.evaluate(providerReadOnly, StorageIntent.WITHDRAW, descriptors, List.of(), 1L);
        assertFalse(deniedByDescriptor.allowed());
        assertEquals(StorageAccessMode.READ_ONLY, deniedByDescriptor.effectiveMode());
        StorageCatalogEntry unknown = entry("unknown", StorageCategory.UNKNOWN, StorageAccessMode.READ_WRITE,
                EnumSet.allOf(StorageCapability.class), true, true);
        for (StorageIntent intent : StorageIntent.values()) {
            assertFalse(evaluator.evaluate(unknown, intent, descriptors, List.of(), 1L).allowed());
        }
        StorageCatalogEntry deniedMode = entry("vanilla.chest", StorageCategory.CONTAINER,
                StorageAccessMode.DENIED, RW_CAPS, true, true);
        StorageAccessDecision denied = evaluator.evaluate(deniedMode, StorageIntent.READ, descriptors, List.of(), 1L);
        assertFalse(denied.allowed());
        assertEquals(StorageAccessMode.DENIED, denied.effectiveMode());
    }

    @Test
    void writesRequireWithdrawDepositAndReadCapabilitiesOnBothEntryAndDescriptor() {
        StorageAccessEvaluator evaluator = new StorageAccessEvaluator();
        ProviderDescriptorRegistry descriptors = registry();
        StorageCatalogEntry noWithdraw = entry("vanilla.chest", StorageCategory.CONTAINER,
                StorageAccessMode.READ_WRITE, EnumSet.of(StorageCapability.READ, StorageCapability.DEPOSIT), true, true);
        StorageAccessDecision denied = evaluator.evaluate(noWithdraw, StorageIntent.WITHDRAW, descriptors, List.of(), 1L);
        assertFalse(denied.allowed());
        assertEquals("RTS-RES-003", denied.reasonCode());
        assertEquals(StorageAccessMode.READ_ONLY, denied.effectiveMode());
        assertTrue(evaluator.evaluate(noWithdraw, StorageIntent.DEPOSIT, descriptors, List.of(), 1L).allowed());
        StorageCatalogEntry noRead = entry("vanilla.chest", StorageCategory.CONTAINER,
                StorageAccessMode.READ_WRITE, EnumSet.of(StorageCapability.WITHDRAW, StorageCapability.DEPOSIT), true, true);
        assertFalse(evaluator.evaluate(noRead, StorageIntent.READ, descriptors, List.of(), 1L).allowed());
    }

    @Test
    void networkScopedUnknownIdentityRejectsWritesWith013ButKeepsReadOnlyRead() {
        StorageAccessEvaluator evaluator = new StorageAccessEvaluator();
        ProviderDescriptorRegistry descriptors = registry();
        StorageCatalogEntry networkUnknown = entry("ae2.terminal", StorageCategory.AE2_TERMINAL,
                StorageAccessMode.READ_ONLY, EnumSet.of(StorageCapability.READ, StorageCapability.WITHDRAW), true, false);
        StorageAccessDecision write = evaluator.evaluate(networkUnknown, StorageIntent.WITHDRAW, descriptors, List.of(), 1L);
        assertFalse(write.allowed());
        assertEquals("RTS-RES-013", write.reasonCode());
        assertEquals(StorageAccessMode.READ_ONLY, write.effectiveMode());
        StorageAccessDecision read = evaluator.evaluate(networkUnknown, StorageIntent.READ, descriptors, List.of(), 1L);
        assertTrue(read.allowed());
        assertEquals(StorageAccessMode.READ_ONLY, read.effectiveMode());
        StorageCatalogEntry networkKnown = entry("ae2.terminal", StorageCategory.AE2_TERMINAL,
                StorageAccessMode.READ_WRITE, EnumSet.allOf(StorageCapability.class), true, true);
        assertTrue(evaluator.evaluate(networkKnown, StorageIntent.WITHDRAW, descriptors, List.of(), 1L).allowed());
        assertFalse(StorageAccessMode.DENIED.min(StorageAccessMode.READ_ONLY) == StorageAccessMode.READ_WRITE);
        assertEquals(StorageAccessMode.READ_ONLY, StorageAccessMode.READ_WRITE.min(StorageAccessMode.READ_ONLY));
    }

    @Test
    void vetoesMayOnlyKeepOrDowngradeAndFirstNonEmptyDecisionWins() {
        List<DiagnosticEvent> events = new ArrayList<>();
        StorageAccessEvaluator evaluator = new StorageAccessEvaluator(events::add);
        ProviderDescriptorRegistry descriptors = registry();
        StorageCatalogEntry writable = entry("vanilla.chest", StorageCategory.CONTAINER,
                StorageAccessMode.READ_WRITE, RW_CAPS, true, true);
        AtomicInteger calls = new AtomicInteger();
        StorageAccessVeto empty = (e, i, t) -> { calls.incrementAndGet(); return Optional.empty(); };
        StorageAccessVeto protect = (e, i, t) -> Optional.of(StorageAccessDecision.deny(
                StorageAccessMode.READ_ONLY, "RTS-RES-003", "rts.core.storage.protected"));
        StorageAccessDecision denied = evaluator.evaluate(writable, StorageIntent.WITHDRAW, descriptors,
                List.of(empty, protect, empty), 25L);
        assertFalse(denied.allowed());
        assertEquals(StorageAccessMode.READ_ONLY, denied.effectiveMode());
        assertEquals("rts.core.storage.protected", denied.messageKey());
        assertEquals(1, calls.get(), "later vetoes are not consulted after first decision");

        StorageAccessVeto grantUpgrade = (e, i, t) -> Optional.of(
                StorageAccessDecision.allow(StorageAccessMode.READ_WRITE));
        StorageCatalogEntry readonly = entry("vanilla.chest", StorageCategory.CONTAINER,
                StorageAccessMode.READ_ONLY, RW_CAPS, true, true);
        StorageAccessDecision stillReadOnly = evaluator.evaluate(readonly, StorageIntent.READ, descriptors,
                List.of(grantUpgrade), 1L);
        assertTrue(stillReadOnly.allowed());
        assertEquals(StorageAccessMode.READ_ONLY, stillReadOnly.effectiveMode(), "veto cannot upgrade read-only");
        assertFalse(evaluator.evaluate(readonly, StorageIntent.WITHDRAW, descriptors, List.of(grantUpgrade), 1L).allowed());

        StorageAccessVeto allowReadOnly = (e, i, t) -> Optional.of(
                StorageAccessDecision.allow(StorageAccessMode.READ_ONLY));
        StorageAccessDecision downgradedWrite = evaluator.evaluate(writable, StorageIntent.DEPOSIT, descriptors,
                List.of(allowReadOnly), 1L);
        assertFalse(downgradedWrite.allowed());
        assertEquals(StorageAccessMode.READ_ONLY, downgradedWrite.effectiveMode());
        assertEquals("RTS-RES-003", downgradedWrite.reasonCode());
        assertTrue(evaluator.evaluate(writable, StorageIntent.READ, descriptors, List.of(allowReadOnly), 1L).allowed());
    }

    @Test
    void throwingOrMalformedVetoFailsClosedWithSanitizedDiagnostic() {
        List<DiagnosticEvent> events = new ArrayList<>();
        StorageAccessEvaluator evaluator = new StorageAccessEvaluator(events::add);
        ProviderDescriptorRegistry descriptors = registry();
        StorageCatalogEntry writable = entry("vanilla.chest", StorageCategory.CONTAINER,
                StorageAccessMode.READ_WRITE, RW_CAPS, true, true);
        AtomicInteger laterCalls = new AtomicInteger();
        StorageAccessVeto thrown = (e, i, t) -> {
            throw new IllegalStateException("raw-secret-veto-message");
        };
        StorageAccessDecision result = evaluator.evaluate(writable, StorageIntent.WITHDRAW, descriptors,
                List.of(thrown, (e, i, t) -> { laterCalls.incrementAndGet(); return Optional.empty(); }), 42L);
        assertFalse(result.allowed());
        assertEquals(StorageAccessMode.DENIED, result.effectiveMode());
        assertEquals("RTS-RES-003", result.reasonCode());
        assertEquals(0, laterCalls.get());
        assertEquals(1, events.size());
        assertEquals("RTS-RES-003", events.get(0).reasonCode());
        assertEquals("vetoFailed", events.get(0).fields().get("reason"));
        assertTrue(events.get(0).fields().values().stream().noneMatch(value -> value.contains("raw-secret")));
        events.clear();
        StorageAccessDecision nullReturn = evaluator.evaluate(writable, StorageIntent.READ, descriptors,
                List.of((e, i, t) -> null), 42L);
        assertFalse(nullReturn.allowed());
        assertEquals(StorageAccessMode.DENIED, nullReturn.effectiveMode());
        assertEquals(1, events.size());
        assertEquals("vetoReturnedNull", events.get(0).fields().get("reason"));
        assertThrows(IllegalArgumentException.class, () -> evaluator.evaluate(writable, StorageIntent.READ,
                descriptors, List.of(), -1L));
        assertThrows(NullPointerException.class, () -> evaluator.evaluate(writable, null,
                descriptors, List.of(), 1L));
    }
}
