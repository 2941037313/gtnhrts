package com.gtnhrts.rts.ui.ext;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.ext.*;
import com.gtnhrts.rts.api.module.*;
import com.gtnhrts.rts.api.ui.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

final class UiExtensionRegistryTest {
    static final class FakeRegistry implements ExtensionRegistry {
        final List<Contribution<?>> all = new ArrayList<>();
        @Override public <T> void contribute(Contribution<T> c) { all.add(c); }
        @Override @SuppressWarnings("unchecked")
        public <T> List<Contribution<T>> contributions(ExtensionPoint<T> point) {
            List<Contribution<T>> out = new ArrayList<>();
            for (Contribution<?> c : all) if (c.point().id().equals(point.id()) && point.type().isInstance(c.value())) out.add((Contribution<T>) c);
            return out;
        }
    }
    static final class Fixture {
        final ModuleId mod = new ModuleId("mod"), other = new ModuleId("other");
        final FakeRegistry registry = new FakeRegistry();
        final Map<ModuleId, ModuleState> states = new HashMap<>();
        final Set<ModuleId> allowed = new HashSet<>();
        final List<DiagnosticEvent> events = new ArrayList<>();
        UiExtensionHost host;
        Fixture(ModuleId caller) {
            states.put(mod, ModuleState.ENABLED); states.put(other, ModuleState.ENABLED);
            allowed.add(mod); allowed.add(other);
            rebuild(caller);
        }
        void rebuild(ModuleId caller) {
            host = UiExtensionHost.attach(registry, caller, states::get, allowed::contains, events::add);
        }
        <T> void add(ExtensionPoint<T> point, ModuleId owner, T value, int priority) {
            registry.contribute(new Contribution<>(point, owner, value, priority));
        }
        UiPageContribution page(ModuleId owner, String suffix, int order, int priority, UiPageContribution.PageFactory factory) {
            return new UiPageContribution(new PageId("rts." + owner.value() + "." + suffix), owner, "rts.ui.ext.title", order, priority, factory);
        }
        UiPanelContribution panel(ModuleId owner, String suffix, int order, int priority) {
            return new UiPanelContribution(new UiPanelContribution.UiPanelId("rts." + owner.value() + "." + suffix), owner,
                    new PageId("home"), "rts.ui.ext.title", order, priority, ctx -> new UiPanelContribution.PanelSurface() { });
        }
        UiOverlayContribution overlay(ModuleId owner, String suffix, OverlayKind kind, double z, boolean pass, Map<String, Object> data) {
            return new UiOverlayContribution("rts." + owner.value() + "." + suffix, owner, kind, z, pass, () -> data);
        }
        UiCommandContribution command(ModuleId owner, String suffix, List<String> args, boolean danger, boolean confirm) {
            return new UiCommandContribution("rts." + owner.value() + "." + suffix, owner, "rts.ui.ext.title", args, danger, confirm);
        }
        long diagnostics(String code) { return events.stream().filter(e -> e.reasonCode().equals(code)).count(); }
    }

    @Test
    void validContributionsOfAllFourPointsAreIndexedAndSortedDeterministically() {
        Fixture f = new Fixture(new ModuleId("mod"));
        AtomicInteger factoryCalls = new AtomicInteger();
        UiPageContribution.PageFactory pageFactory = ctx -> { factoryCalls.incrementAndGet(); return new UiPageContribution.PageSurface() { }; };
        // Arrival order deliberately differs from priority/order/id order.
        f.add(UiExtensionPoints.PAGE, f.mod, f.page(f.mod, "zeta", 2, 5, pageFactory), 5);
        f.add(UiExtensionPoints.PAGE, f.mod, f.page(f.mod, "alpha", 1, 9, pageFactory), 9);
        f.add(UiExtensionPoints.PAGE, f.mod, f.page(f.mod, "beta", 0, 5, pageFactory), 5);
        f.add(UiExtensionPoints.PANEL, f.mod, f.panel(f.mod, "side", 3, 2), 2);
        f.add(UiExtensionPoints.OVERLAY, f.mod, f.overlay(f.mod, "hud", OverlayKind.HUD, 100.0d, true, Map.of("titleKey", "rts.ui.ext.title")), 2);
        f.add(UiExtensionPoints.COMMAND, f.mod, f.command(f.mod, "run", List.of("target", "mode"), false, true), 2);
        f.rebuild(f.mod);
        assertEquals(List.of("rts.mod.alpha", "rts.mod.beta", "rts.mod.zeta"),
                f.host.pages().stream().map(c -> c.value().page().value()).toList());
        assertEquals(1, f.host.panels().size());
        assertEquals(1, f.host.overlays().size());
        assertEquals("rts.mod.run", f.host.commands().get(0).value().type());
        assertEquals(0, factoryCalls.get(), "factories are never called just by registry indexing");
        assertThrows(UnsupportedOperationException.class, () -> f.host.pages().add(f.host.pages().get(0)));
        assertThrows(UnsupportedOperationException.class, () -> f.host.commands().get(0).value().argKeys().add("x"));
    }
    @Test
    void duplicateSameKeyRejectsLaterContributionAndFirstImplementationRemains() {
        Fixture f = new Fixture(new ModuleId("mod"));
        AtomicInteger first = new AtomicInteger(), second = new AtomicInteger();
        UiPageContribution firstPage = f.page(f.mod, "page", 0, 4, ctx -> { first.incrementAndGet(); return new UiPageContribution.PageSurface() { }; });
        UiPageContribution secondPage = f.page(f.mod, "page", 5, 7, ctx -> { second.incrementAndGet(); return new UiPageContribution.PageSurface() { }; });
        f.add(UiExtensionPoints.PAGE, f.mod, firstPage, 4);
        f.add(UiExtensionPoints.PAGE, f.mod, secondPage, 7);
        f.rebuild(f.mod);
        assertEquals(1, f.host.pages().size());
        assertEquals(4, f.host.pages().get(0).priority());
        assertEquals(0, f.host.pages().get(0).value().order());
        assertEquals("rts.mod.page", f.host.pages().get(0).value().page().value());
        assertTrue(f.diagnostics("RTS-MOD-010") >= 1);
        assertTrue(f.events.stream().anyMatch(e -> "duplicateOrConflict".equals(e.fields().get("reason"))));
    }
    @Test
    void nonEnabledModuleStatesAndUnauthorizedOwnersNeverEnterIndex() {
        Fixture f = new Fixture(null);
        for (ModuleState state : List.of(ModuleState.DISABLED, ModuleState.UNAVAILABLE, ModuleState.FAILED, ModuleState.LOADING, ModuleState.DISCOVERED, ModuleState.STOPPING)) {
            ModuleId id = new ModuleId("m" + state.name().toLowerCase(Locale.ROOT));
            f.states.put(id, state); f.allowed.add(id);
            f.add(UiExtensionPoints.PAGE, id, f.page(id, "page", 0, 1, ctx -> { throw new AssertionError("factory must not run"); }), 1);
        }
        f.allowed.remove(f.other);
        f.add(UiExtensionPoints.PAGE, f.other, f.page(f.other, "page", 0, 1, ctx -> { throw new AssertionError("factory must not run"); }), 1);
        f.rebuild(null);
        assertTrue(f.host.pages().isEmpty());
        assertEquals(7, f.diagnostics("RTS-MOD-010"));
        assertTrue(f.events.stream().allMatch(e -> e.fields().containsKey("reason") && !e.fields().containsKey("stack")
                && !e.fields().containsKey("token")));
    }
    @Test
    void commandDescriptionsRejectBadShapeAndContainNoHandlerOrTokenFields() {
        Fixture f = new Fixture(new ModuleId("mod"));
        f.add(UiExtensionPoints.COMMAND, f.mod, f.command(f.mod, "good", List.of("target", "mode"), true, true), 1);
        f.add(UiExtensionPoints.COMMAND, f.mod, f.command(f.mod, "confirmToken", List.of("confirmToken"), false, false), 1);
        f.add(UiExtensionPoints.COMMAND, f.mod, f.command(f.mod, "dupeArgs", List.of("a", "a"), false, false), 1);
        f.add(UiExtensionPoints.COMMAND, f.mod, new UiCommandContribution("other.action", f.mod, "rts.ui.ext.title", List.of(), false, false), 1);
        f.rebuild(f.mod);
        assertEquals(List.of("rts.mod.good"), f.host.commands().stream().map(c -> c.value().type()).toList());
        ModuleCommandHost commands = new ModuleCommandHost(f.host);
        assertEquals(1, commands.descriptors().size());
        assertTrue(commands.requiresConfirmation("rts.mod.good"));
        assertFalse(commands.requiresConfirmation("rts.mod.unknown"));
        assertTrue(Arrays.stream(UiCommandContribution.class.getDeclaredFields()).noneMatch(field ->
                field.getName().toLowerCase(Locale.ROOT).contains("handler") || field.getName().toLowerCase(Locale.ROOT).contains("token")));
        assertTrue(Arrays.stream(ModuleCommandHost.class.getMethods()).noneMatch(m -> m.getName().equals("execute") || m.getName().equals("handle")));
        assertEquals(3, f.diagnostics("RTS-MOD-010"));
    }
}
