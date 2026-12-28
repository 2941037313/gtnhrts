package com.gtnhrts.forge.render;

import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.diag.*;
import com.gtnhrts.rts.api.module.RtsContext;
import com.gtnhrts.rts.api.module.ServiceRegistry;
import com.gtnhrts.rts.architect.projection.McProjectionRenderSink;
import com.gtnhrts.rts.architect.projection.ProjectionCamera;
import com.gtnhrts.rts.architect.projection.ProjectionPreview;
import com.gtnhrts.rts.architect.projection.ProjectionRenderConfig;
import com.gtnhrts.rts.architect.projection.ProjectionRenderHost;
import com.gtnhrts.rts.architect.projection.ProjectionRenderService;
import com.gtnhrts.rts.architect.projection.ProjectionRenderSource;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import net.minecraft.client.Minecraft;
import net.minecraft.entity.EntityLivingBase;
import net.minecraftforge.client.event.RenderWorldLastEvent;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.world.WorldEvent;

/**
 * The only Forge render-frame bridge. It forwards a camera snapshot to the pure render service;
 * it never constructs or mutates a projection model, executes a build task, or writes a world.
 */
public final class ForgeProjectionRenderBridge implements ProjectionRenderHost.Registration {
    private final RtsContext context;
    private final ProjectionRenderService service;
    private final DiagnosticSink diagnostics;
    private boolean registered;
    private long diagnosticSeq;

    private ForgeProjectionRenderBridge(RtsContext context, ProjectionRenderService service) {
        this.context = context;
        this.service = service;
        this.diagnostics = context.diagnostics();
    }

    /**
     * Idempotently obtains/registers the P088 service and the listener in the supplied module
     * context, then returns the bridge instance whose {@link #uninstall()} releases the listener.
     */
    public static ForgeProjectionRenderBridge install(RtsContext context) {
        Objects.requireNonNull(context, "context");
        ServiceRegistry services = context.services();
        Optional<ForgeProjectionRenderBridge> existing = services.find(ForgeProjectionRenderBridge.class);
        ForgeProjectionRenderBridge bridge;
        if (existing.isPresent()) {
            bridge = existing.get();
        } else {
            ProjectionRenderSource lookupSource = () -> {
                Optional<ProjectionRenderSource> source = services.find(ProjectionRenderSource.class);
                return source.isPresent() ? source.get().currentModel() : Optional.empty();
            };
            ProjectionRenderService renderService = services.find(ProjectionRenderService.class).orElseGet(() -> {
                ProjectionRenderService created = new ProjectionRenderService(lookupSource,
                        new McProjectionRenderSink(context.diagnostics()), ProjectionRenderConfig.defaults(),
                        context.diagnostics());
                services.register(ProjectionRenderService.class, created, context.moduleId());
                return created;
            });
            bridge = new ForgeProjectionRenderBridge(context, renderService);
            services.register(ForgeProjectionRenderBridge.class, bridge, context.moduleId());
        }
        bridge.registerListener();
        return bridge;
    }

    /** Instance-safe teardown; repeated calls are idempotent. */
    @Override
    public void uninstall() {
        if (registered) {
            try {
                MinecraftForge.EVENT_BUS.unregister(this);
            } catch (RuntimeException | LinkageError | AssertionError failure) {
                diagnose("uninstall", failure);
            }
            registered = false;
        }
        service.clear();
    }

    /** Convenience assembly teardown when only the context is retained. */
    public static void uninstall(RtsContext context) {
        if (context == null) return;
        Optional<ForgeProjectionRenderBridge> existing = context.services().find(ForgeProjectionRenderBridge.class);
        if (existing.isPresent()) existing.get().uninstall();
    }

    private void registerListener() {
        if (registered) return;
        try {
            MinecraftForge.EVENT_BUS.register(this);
            registered = true;
        } catch (RuntimeException | LinkageError | AssertionError failure) {
            registered = false;
            diagnose("register", failure);
        }
    }

    @SubscribeEvent
    public void onWorldUnload(WorldEvent.Unload event) {
        if (!registered || event == null || event.world == null || !event.world.isRemote) return;
        context.services().find(ProjectionPreview.class).ifPresent(ProjectionPreview::clear);
        service.clear();
    }

    @SubscribeEvent
    public void onRenderWorldLast(RenderWorldLastEvent event) {
        try {
            if (!registered || event == null) return;
            Minecraft mc = Minecraft.getMinecraft();
            if (mc == null || mc.theWorld == null || mc.thePlayer == null || mc.renderViewEntity == null
                    || mc.gameSettings == null) return;
            EntityLivingBase view = mc.renderViewEntity;
            double partial = event.partialTicks;
            double eyeX = lerp(view.lastTickPosX, view.posX, partial);
            double eyeY = lerp(view.lastTickPosY, view.posY, partial) + view.getEyeHeight();
            double eyeZ = lerp(view.lastTickPosZ, view.posZ, partial);
            float yaw = (float) (view.prevRotationYaw + (view.rotationYaw - view.prevRotationYaw) * partial);
            float pitch = (float) (view.prevRotationPitch + (view.rotationPitch - view.prevRotationPitch) * partial);
            ProjectionCamera camera = new ProjectionCamera(
                    new GridPos((int) Math.floor(eyeX), (int) Math.floor(eyeY), (int) Math.floor(eyeZ)),
                    yaw, pitch, mc.gameSettings.fovSetting, mc.displayWidth, mc.displayHeight);
            service.setDimension(mc.theWorld.provider.dimensionId);
            service.renderFrame(camera, mc.theWorld.getTotalWorldTime());
        } catch (RuntimeException | LinkageError | AssertionError failure) {
            diagnose("render_frame", failure);
        }
    }

    private static double lerp(double previous, double current, double partial) {
        return previous + (current - previous) * partial;
    }

    private void diagnose(String phase, Throwable failure) {
        try {
            long seq = diagnosticSeq == Long.MAX_VALUE ? Long.MAX_VALUE : ++diagnosticSeq;
            Map<String, String> fields = new LinkedHashMap<>();
            fields.put("phase", phase);
            fields.put("exceptionClass", failure == null ? "" : failure.getClass().getName());
            DiagnosticSink sink = diagnostics != null ? diagnostics : context.diagnostics();
            if (sink == null) return;
            sink.emit(new DiagnosticEvent(seq, 0L, ProjectionRenderService.MODULE_ID,
                    ProjectionRenderService.DIAG_REASON_CODE, Severity.WARN, "render_frame", "projection-render",
                    fields, failure == null ? "" : failure.getClass().getName(), ""));
        } catch (RuntimeException | LinkageError | AssertionError ignored) { }
    }
}
