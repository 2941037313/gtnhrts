package com.gtnhrts.rts.architect.blueprint.library;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.core.store.DataStore;
import com.gtnhrts.rts.api.module.ModuleId;
import com.gtnhrts.rts.api.module.RtsModuleType;
import com.gtnhrts.rts.architect.ArchitectModule;
import com.gtnhrts.rts.architect.blueprint.format.FormatRegistry;
import com.gtnhrts.rts.architect.build.plan.BuildWorkOrderService;
import com.gtnhrts.rts.architect.projection.ProjectionPreview;
import com.gtnhrts.rts.architect.projection.ProjectionRenderHost;
import com.gtnhrts.rts.architect.projection.ProjectionRenderSource;
import com.gtnhrts.rts.core.module.config.FileSecretStore;
import com.gtnhrts.rts.core.module.config.NioConfigFileOps;
import com.gtnhrts.rts.core.module.registry.ModuleRegistry;
import com.gtnhrts.rts.core.module.registry.OptionalModProbe;
import com.gtnhrts.rts.core.module.registry.RtsContextImpl;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class ArchitectModuleTest {
    @Test void installsLibraryAndOwnsExactlyOneRenderListener(@TempDir Path dir) {
        var fixture = LibraryFixture.open(dir);
        var ops = new NioConfigFileOps(dir);
        var registry = new ModuleRegistry(fixture.sink, OptionalModProbe.ProbeResult::absent, ops,
                new FileSecretStore(ops));
        var services = registry.services();
        var module = new ArchitectModule();
        var core = new ModuleId("core");
        var owner = module.descriptor().id();
        assertTrue(ArchitectModule.class.getAnnotation(RtsModuleType.class).defaultEnabled());
        assertEquals(Set.of(core), module.descriptor().requires());
        var ctx = new RtsContextImpl(owner, services, registry.config(), fixture.sink, registry.extensions());
        var listeners = new AtomicInteger();
        services.register(DataStore.class, fixture.dataStore, core);
        services.register(ProjectionRenderHost.class, context -> {
            assertSame(ctx, context);
            listeners.incrementAndGet();
            return listeners::decrementAndGet;
        }, core);
        module.onLoad(ctx);
        assertEquals(0, listeners.get());
        assertEquals(Set.of(owner), services.ownersOf(FormatRegistry.class));
        assertSame(services.require(ProjectionPreview.class), services.require(ProjectionRenderSource.class));
        assertTrue(services.find(BuildWorkOrderService.class).isEmpty());
        module.onEnable(ctx);
        module.onEnable(ctx);
        assertEquals(1, listeners.get());
        var added = services.require(BlueprintLibraryService.class).add(LibraryFixture.blueprint("a"),
                "test", "description", List.of("alpha"), null, null);
        assertTrue(added.ok(), added.detail());
        module.onDisable(ctx);
        module.onUnload(ctx);
        assertEquals(0, listeners.get());
        assertTrue(fixture.reopen().service.readCurrent(added.value().meta().assetId()).ok());
    }
}
