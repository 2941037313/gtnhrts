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
import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.FontRenderer;
import net.minecraft.util.ResourceLocation;
import org.lwjgl.opengl.GL11;

/**
 * DrawList consumer for the real Minecraft 1.7.10/Forge OpenGL context. Virtual coordinates are
 * scaled once from Minecraft GUI units; scissor bounds use the same HostViewport transform.
 * This class is compile-verified only (no display in r2Test); actual GL/font/DPI behaviour is P147.
 */
public final class McDrawRenderer {
    // 48px cells rendered from the 0.2.0.5 LineIcons paths, row-major.
    private static final ResourceLocation ATLAS = new ResourceLocation("gtnhrts", "textures/gui/commander-line.png");
    private static final List<String> ICONS = List.of(
            "HOME", "STORAGE", "PATTERN", "TREE", "WORKAREA", "TOOLBOX", "MENU", "CHEVRON_LEFT",
            "CHEVRON_RIGHT", "SEARCH_GLOBAL", "DOCK", "CUBE_3D", "ISLAND_DOT", "SUN", "MOON", "SETTINGS",
            "LIST", "TASK", "QUEUE_ADD", "CLOCK", "FOLDER", "WORLD", "BLUEPRINTS", "ORESIM",
            "SPECIAL_LEAF", "TINKERS", "AI_SPARK", "SCAN_STORAGE", "CHEVRON_UP", "CHEVRON_DOWN", "LOCK", "SEARCH",
            "CRAFTING", "PLAY", "MORE", "LINES", "ITEM", "PROJECTION", "CHECK", "PIN");
    private final DiagnosticSink diagnostics;
    private final Set<String> reportedIcons = new HashSet<>();
    private final java.util.function.UnaryOperator<String> labels;
    public McDrawRenderer(DiagnosticSink diagnostics) { this(diagnostics, s -> s); }
    McDrawRenderer(DiagnosticSink diagnostics, java.util.function.UnaryOperator<String> labels) {
        this.diagnostics = Objects.requireNonNull(diagnostics);
        this.labels = labels;
    }
    /** Call from the client render thread inside the screen's GUI-scaled matrix. Returns false on a caught render failure. */
    public boolean render(DrawList list, ThemeStyle theme, HostViewport hostViewport, FontRenderer font, double guiScale) {
        if (list == null || theme == null || hostViewport == null || font == null) return false;
        try {
            Viewport viewport = hostViewport.viewport();
            double scale = viewport.pixelsPerUiUnit() / (guiScale > 0.0d && Double.isFinite(guiScale) ? guiScale : 1.0d);
            GL11.glPushAttrib(GL11.GL_ENABLE_BIT | GL11.GL_SCISSOR_BIT | GL11.GL_CURRENT_BIT | GL11.GL_LINE_BIT
                    | GL11.GL_TEXTURE_BIT | GL11.GL_COLOR_BUFFER_BIT);
            GL11.glPushMatrix();
            try {
                GL11.glEnable(GL11.GL_BLEND);
                GL11.glDisable(GL11.GL_DEPTH_TEST);
                GL11.glDisable(GL11.GL_LIGHTING);
                GL11.glDisable(GL11.GL_CULL_FACE);
                GL11.glDisable(GL11.GL_ALPHA_TEST);
                GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
                GL11.glScalef((float) scale, (float) scale, 1.0f);
                var clips = new ArrayDeque<Rect>();
                for (DrawOp op : list.ops()) drawOp(op, theme, viewport, clips, font);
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
    private void drawOp(DrawOp op, ThemeStyle theme, Viewport viewport, ArrayDeque<Rect> clips, FontRenderer font) {
        if (op.kind() == DrawOp.DrawOpKind.TEXT || op.kind() == DrawOp.DrawOpKind.ICON) GL11.glEnable(GL11.GL_TEXTURE_2D);
        else GL11.glDisable(GL11.GL_TEXTURE_2D);
        switch (op.kind()) {
            case FILL_RECT -> { color(op.color()); quad(op.rect()); }
            case FILL_ROUND_RECT, STROKE_ROUND_RECT -> {
                color(op.color());
                rounded(op.rect(), op.radius(), op.kind() == DrawOp.DrawOpKind.FILL_ROUND_RECT,
                        op.strokeWidth() * viewport.pixelsPerUiUnit());
            }
            case STROKE_RECT -> { color(op.color()); outline(op.rect(), op.strokeWidth() <= 0.0d ? theme.metric(ThemeKeys.BORDER_WIDTH) : op.strokeWidth()); }
            case LINE -> { color(op.color()); GL11.glLineWidth((float) Math.max(1.0d, op.strokeWidth())); GL11.glBegin(GL11.GL_LINES); GL11.glVertex2d(op.rect().x(), op.rect().y()); Rect end = op.secondary(); GL11.glVertex2d(end == null ? op.rect().x() + op.rect().w() : end.x(), end == null ? op.rect().y() + op.rect().h() : end.y()); GL11.glEnd(); }
            case TEXT -> {
                if (op.text().isEmpty() || op.style() == null) return;
                GL11.glColor4f(1, 1, 1, 1);
                String label = labels.apply(op.text());
                Rect r = op.rect();
                double scale = McTextMeasurer.scale(font, op.style().fontScale());
                double x = r.x(), y = r.y();
                if (r.h() > 0) { // A pre-laid-out TextLayout line already has its final origin.
                    scale = Math.min(scale, r.h() / font.FONT_HEIGHT);
                    int natural = font.getStringWidth(label);
                    // Keep short controls, especially the unavailable suffix, intact on narrow screens.
                    if (natural > 0 && natural * scale > r.w()) {
                        scale = Math.min(scale, Math.max(1, r.w() / natural));
                    }
                    int limit = (int) (r.w() / scale + .00001);
                    if (natural > limit) {
                        String suffix = labels.apply("rts.ui.settings.unavailable");
                        if (!label.endsWith(suffix)) suffix = "";
                        int available = limit - font.getStringWidth("..." + suffix);
                        if (available < 0 && !suffix.isEmpty()) {
                            label = suffix;
                            scale = Math.min(scale, r.w() / Math.max(1, font.getStringWidth(suffix)));
                        } else {
                            if (available < 0) return;
                            label = font.trimStringToWidth(label, available) + "..." + suffix;
                        }
                    }
                    double room = r.w() - font.getStringWidth(label) * scale;
                    x += switch (op.style().align()) { case RIGHT -> room; case CENTER -> room / 2; default -> 0; };
                    y += (r.h() - font.FONT_HEIGHT * scale) / 2;
                }
                GL11.glPushMatrix();
                try {
                    GL11.glTranslated(Math.round(x), Math.round(y), 0);
                    GL11.glScaled(scale, scale, 1);
                    if (op.style().shadow()) font.drawStringWithShadow(label, 0, 0, op.style().colorArgb());
                    else font.drawString(label, 0, 0, op.style().colorArgb());
                } finally { GL11.glPopMatrix(); }
            }
            case ICON -> {
                int index = ICONS.indexOf(op.iconKey());
                if (index < 0 && reportedIcons.add(op.iconKey())) diag("RTS-UI-001", "rts.ui.host.renderError", "iconPlaceholder");
                icon(index < 0 ? ICONS.indexOf("ITEM") : index, op.rect(), op.color());
            }
            case PUSH_CLIP, POP_CLIP -> {
                if (op.kind() == DrawOp.DrawOpKind.PUSH_CLIP) clips.push(viewport.uiRectToScreen(op.rect()));
                else clips.poll();
                if (clips.isEmpty()) { GL11.glDisable(GL11.GL_SCISSOR_TEST); return; }
                Rect clip = clips.peek();
                GL11.glEnable(GL11.GL_SCISSOR_TEST);
                GL11.glScissor((int) Math.floor(clip.x()), Minecraft.getMinecraft().displayHeight - (int) Math.ceil(clip.y() + clip.h()),
                        (int) Math.ceil(clip.w()), (int) Math.ceil(clip.h()));
            }
        }
    }
    private static void icon(int index, Rect r, int tint) {
        Minecraft.getMinecraft().getTextureManager().bindTexture(ATLAS);
        double u = (index % 8) / 8d, v = (index / 8) / 5d;
        color(tint);
        GL11.glBegin(GL11.GL_QUADS);
        GL11.glTexCoord2d(u, v); GL11.glVertex2d(r.x(), r.y());
        GL11.glTexCoord2d(u, v + .2); GL11.glVertex2d(r.x(), r.y() + r.h());
        GL11.glTexCoord2d(u + .125, v + .2); GL11.glVertex2d(r.x() + r.w(), r.y() + r.h());
        GL11.glTexCoord2d(u + .125, v); GL11.glVertex2d(r.x() + r.w(), r.y());
        GL11.glEnd();
    }
    private static void rounded(Rect box, double radius, boolean fill, double stroke) {
        double r = Math.min(radius, Math.min(box.w(), box.h()) / 2);
        if (!fill) GL11.glLineWidth((float) Math.max(1, stroke));
        GL11.glBegin(fill ? GL11.GL_TRIANGLE_FAN : GL11.GL_LINE_LOOP);
        for (int corner = 0; corner < 4; corner++) {
            double x = box.x() + (corner == 0 || corner == 3 ? box.w() - r : r);
            double y = box.y() + (corner < 2 ? box.h() - r : r);
            for (int step = 0; step <= 6; step++) {
                double angle = (corner * 6 + step) * Math.PI / 12;
                GL11.glVertex2d(x + r * Math.cos(angle), y + r * Math.sin(angle));
            }
        }
        GL11.glEnd();
    }
    private static void color(int argb) { GL11.glColor4f(((argb >>> 16) & 0xFF) / 255.0f, ((argb >>> 8) & 0xFF) / 255.0f, (argb & 0xFF) / 255.0f, ((argb >>> 24) & 0xFF) / 255.0f); }
    private static void quad(Rect r) { GL11.glBegin(GL11.GL_QUADS); GL11.glVertex2d(r.x(), r.y()); GL11.glVertex2d(r.x(), r.y() + r.h()); GL11.glVertex2d(r.x() + r.w(), r.y() + r.h()); GL11.glVertex2d(r.x() + r.w(), r.y()); GL11.glEnd(); }
    private static void outline(Rect r, double width) { double w = r.w(), h = r.h(), x = r.x(), y = r.y(); GL11.glLineWidth((float) Math.max(1.0d, width)); GL11.glBegin(GL11.GL_LINE_LOOP); GL11.glVertex2d(x, y); GL11.glVertex2d(x, y + h); GL11.glVertex2d(x + w, y + h); GL11.glVertex2d(x + w, y); GL11.glEnd(); }
    private void diag(String code, String messageKey, String reason) {
        try { diagnostics.emit(new DiagnosticEvent(0L, 0L, "ui.host", code, Severity.WARN, messageKey, "ui-host", Map.of("reason", reason), null, null)); } catch (RuntimeException ignored) { }
    }
}
