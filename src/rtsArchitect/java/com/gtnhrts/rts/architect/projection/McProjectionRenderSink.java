package com.gtnhrts.rts.architect.projection;

import com.gtnhrts.rts.api.blueprint.Face;
import com.gtnhrts.rts.api.diag.*;
import java.util.*;
import net.minecraft.client.renderer.Tessellator;
import net.minecraft.client.renderer.entity.RenderManager;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GLContext;

/**
 * Main-client GL sink. Construction is headless-safe; draw with no GL context is a no-op.
 * All GL state changes are bracketed and any rendering failure is contained and diagnosed once.
 */
public final class McProjectionRenderSink implements ProjectionRenderSink {
    private final DiagnosticSink diagnostics;
    private long diagnosticSeq;
    public McProjectionRenderSink() { this(null); }
    public McProjectionRenderSink(DiagnosticSink diagnostics) { this.diagnostics = diagnostics; }

    @Override
    public void draw(ProjectionRenderBatch batch, ProjectionCamera camera) {
        if (batch == null || camera == null || batch.faces().isEmpty()) return;
        try {
            if (GLContext.getCapabilities() == null) return;
        } catch (RuntimeException | LinkageError | AssertionError noContext) {
            return;
        }
        try {
            render(batch, camera);
        } catch (RuntimeException | LinkageError | AssertionError failure) {
            diagnose(failure);
        }
    }
    private static void render(ProjectionRenderBatch batch, ProjectionCamera camera) {
        GL11.glPushAttrib(GL11.GL_ENABLE_BIT | GL11.GL_COLOR_BUFFER_BIT | GL11.GL_DEPTH_BUFFER_BIT
                | GL11.GL_CURRENT_BIT);
        GL11.glPushMatrix();
        try {
            // The floored eye is for coarse culling only. Match the interpolated entity render origin.
            GL11.glTranslated(-RenderManager.renderPosX, -RenderManager.renderPosY, -RenderManager.renderPosZ);
            GL11.glDisable(GL11.GL_TEXTURE_2D);
            GL11.glDisable(GL11.GL_LIGHTING);
            GL11.glDisable(GL11.GL_CULL_FACE);
            GL11.glDisable(GL11.GL_ALPHA_TEST);
            GL11.glEnable(GL11.GL_BLEND);
            GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
            GL11.glEnable(GL11.GL_DEPTH_TEST);
            GL11.glDepthMask(false);
            Tessellator tessellator = Tessellator.instance;
            for (ProjectionFace face : batch.faces()) {
                if (face == null || face.alpha() <= 0f) continue;
                int argb = face.argb();
                float red = ((argb >> 16) & 0xFF) / 255.0f;
                float green = ((argb >> 8) & 0xFF) / 255.0f;
                float blue = (argb & 0xFF) / 255.0f;
                tessellator.startDrawingQuads();
                tessellator.setColorRGBA_F(red, green, blue, face.alpha());
                addFaceVertices(tessellator, face.target().x(), face.target().y(), face.target().z(), face.face());
                tessellator.draw();
            }
        } finally {
            GL11.glPopMatrix();
            GL11.glPopAttrib();
        }
    }
    private static void addFaceVertices(Tessellator t, double x, double y, double z, Face face) {
        double x1 = x + 1.0, y1 = y + 1.0, z1 = z + 1.0;
        switch (face) {
            case DOWN -> {
                t.addVertex(x, y, z); t.addVertex(x1, y, z); t.addVertex(x1, y, z1); t.addVertex(x, y, z1);
            }
            case UP -> {
                t.addVertex(x, y1, z); t.addVertex(x, y1, z1); t.addVertex(x1, y1, z1); t.addVertex(x1, y1, z);
            }
            case NORTH -> {
                t.addVertex(x, y, z); t.addVertex(x, y1, z); t.addVertex(x1, y1, z); t.addVertex(x1, y, z);
            }
            case SOUTH -> {
                t.addVertex(x, y, z1); t.addVertex(x1, y, z1); t.addVertex(x1, y1, z1); t.addVertex(x, y1, z1);
            }
            case WEST -> {
                t.addVertex(x, y, z); t.addVertex(x, y, z1); t.addVertex(x, y1, z1); t.addVertex(x, y1, z);
            }
            case EAST -> {
                t.addVertex(x1, y, z); t.addVertex(x1, y1, z); t.addVertex(x1, y1, z1); t.addVertex(x1, y, z1);
            }
        }
    }
    private void diagnose(Throwable failure) {
        if (diagnostics == null) return;
        long seq = diagnosticSeq == Long.MAX_VALUE ? Long.MAX_VALUE : ++diagnosticSeq;
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("phase", "gl_draw");
        fields.put("exceptionClass", failure == null ? "" : failure.getClass().getName());
        try {
            diagnostics.emit(new DiagnosticEvent(seq, 0L, ProjectionRenderService.MODULE_ID,
                    ProjectionRenderService.DIAG_REASON_CODE, Severity.WARN, "render_frame", "projection-render",
                    fields, failure == null ? "" : failure.getClass().getName(), ""));
        } catch (RuntimeException | LinkageError | AssertionError ignored) { }
    }
}
