package com.gtnhrts.rts.ui.host;

import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.api.diag.Severity;
import com.gtnhrts.rts.api.ui.Rect;
import com.gtnhrts.rts.ui.core.theme.ThemeKeys;
import com.gtnhrts.rts.ui.kit.canvas.DrawList;
import com.gtnhrts.rts.ui.kit.canvas.DrawOp;
import com.gtnhrts.rts.ui.kit.layout.Viewport;
import com.gtnhrts.rts.ui.kit.theme.ThemeStyle;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.FontRenderer;
import org.lwjgl.opengl.GL11;

/**
 * DrawList consumer for the real Minecraft 1.7.10/Forge OpenGL context. Virtual coordinates are
 * scaled once from Minecraft GUI units; scissor bounds use the same HostViewport transform.
 * This class is compile-verified only (no display in r2Test); actual GL/font/DPI behaviour is P147.
 */
public final class McDrawRenderer {
    private final DiagnosticSink diagnostics;
    private final Set<String> reportedIcons = new HashSet<>();
    public McDrawRenderer(DiagnosticSink diagnostics) { this.diagnostics = Objects.requireNonNull(diagnostics, "diagnostics"); }
    /** Call from the client render thread inside the screen's GUI-scaled matrix. Returns false on a caught render failure. */
    public boolean render(DrawList list, ThemeStyle theme, HostViewport hostViewport, FontRenderer font, double guiScale) {
        if (list == null || theme == null || hostViewport == null || font == null) return false;
        try {
            Viewport viewport = hostViewport.viewport();
            double scale = viewport.pixelsPerUiUnit() / (guiScale > 0.0d && Double.isFinite(guiScale) ? guiScale : 1.0d);
            GL11.glPushAttrib(GL11.GL_ENABLE_BIT | GL11.GL_SCISSOR_BIT | GL11.GL_CURRENT_BIT | GL11.GL_LINE_BIT);
            GL11.glPushMatrix();
            try {
                GL11.glEnable(GL11.GL_BLEND);
                GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
                GL11.glScalef((float) scale, (float) scale, 1.0f);
                for (DrawOp op : list.ops()) drawOp(op, theme, viewport, hostViewport, font);
                GL11.glDisable(GL11.GL_SCISSOR_TEST);
                GL11.glColor4f(1.0f, 1.0f, 1.0f, 1.0f);
                return true;
            } finally {
                GL11.glDisable(GL11.GL_SCISSOR_TEST);
                GL11.glPopMatrix();
                GL11.glPopAttrib();
            }
        } catch (RuntimeException failure) {
            diag("RTS-UI-001", "rts.ui.host.renderError", "renderFailed");
            return false;
        }
    }
    private void drawOp(DrawOp op, ThemeStyle theme, Viewport viewport, HostViewport host, FontRenderer font) {
        switch (op.kind()) {
            case FILL_RECT -> { color(op.color()); quad(op.rect()); }
            case FILL_ROUND_RECT -> { color(op.color()); quad(op.rect()); }
            case STROKE_RECT, STROKE_ROUND_RECT -> { color(op.color()); outline(op.rect(), op.strokeWidth() <= 0.0d ? theme.metric(ThemeKeys.BORDER_WIDTH) : op.strokeWidth()); }
            case LINE -> { color(op.color()); GL11.glLineWidth((float) Math.max(1.0d, op.strokeWidth())); GL11.glBegin(GL11.GL_LINES); GL11.glVertex2d(op.rect().x(), op.rect().y()); Rect end = op.secondary(); GL11.glVertex2d(end == null ? op.rect().x() + op.rect().w() : end.x(), end == null ? op.rect().y() + op.rect().h() : end.y()); GL11.glEnd(); }
            case TEXT -> { if (op.text().isEmpty() || op.style() == null) return; GL11.glColor4f(1.0f, 1.0f, 1.0f, 1.0f); if (op.style().shadow()) font.drawStringWithShadow(op.text(), (int) Math.round(op.rect().x()), (int) Math.round(op.rect().y()), op.style().colorArgb()); else font.drawString(op.text(), (int) Math.round(op.rect().x()), (int) Math.round(op.rect().y()), op.style().colorArgb()); }
            case ICON -> { color(theme.argb(ThemeKeys.TEXT_MUTED)); quad(op.rect()); if (reportedIcons.add(op.iconKey())) diag("RTS-UI-001", "rts.ui.host.renderError", "iconPlaceholder"); }
            case PUSH_CLIP -> { Rect clip = viewport.uiRectToScreen(op.rect()); GL11.glEnable(GL11.GL_SCISSOR_TEST); int mcHeight = Minecraft.getMinecraft().displayHeight; GL11.glScissor((int) Math.floor(clip.x()), mcHeight - (int) Math.ceil(clip.y() + clip.h()), Math.max(0, (int) Math.ceil(clip.w())), Math.max(0, (int) Math.ceil(clip.h()))); }
            case POP_CLIP -> GL11.glDisable(GL11.GL_SCISSOR_TEST);
        }
    }
    private static void color(int argb) { GL11.glColor4f(((argb >>> 16) & 0xFF) / 255.0f, ((argb >>> 8) & 0xFF) / 255.0f, (argb & 0xFF) / 255.0f, ((argb >>> 24) & 0xFF) / 255.0f); }
    private static void quad(Rect r) { GL11.glBegin(GL11.GL_QUADS); GL11.glVertex2d(r.x(), r.y()); GL11.glVertex2d(r.x(), r.y() + r.h()); GL11.glVertex2d(r.x() + r.w(), r.y() + r.h()); GL11.glVertex2d(r.x() + r.w(), r.y()); GL11.glEnd(); }
    private static void outline(Rect r, double width) { double w = r.w(), h = r.h(), x = r.x(), y = r.y(); GL11.glLineWidth((float) Math.max(1.0d, width)); GL11.glBegin(GL11.GL_LINE_LOOP); GL11.glVertex2d(x, y); GL11.glVertex2d(x, y + h); GL11.glVertex2d(x + w, y + h); GL11.glVertex2d(x + w, y); GL11.glEnd(); }
    private void diag(String code, String messageKey, String reason) {
        try { diagnostics.emit(new DiagnosticEvent(0L, 0L, "ui.host", code, Severity.WARN, messageKey, "ui-host", Map.of("reason", reason), null, null)); } catch (RuntimeException ignored) { }
    }
}
