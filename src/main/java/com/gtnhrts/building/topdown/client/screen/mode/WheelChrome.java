package com.gtnhrts.building.topdown.client.screen.mode;

import com.gtnhrts.RtsConfig;
import com.gtnhrts.compat.nei.NeiBridge;
import com.gtnhrts.ui.glass.CommanderSkin;
import com.gtnhrts.ui.glass.LiquidGlassRenderer;
import com.gtnhrts.ui.glass.RtsTrueTypeFont;
import com.gtnhrts.ui.theme.RtsTheme;
import net.minecraft.client.renderer.OpenGlHelper;
import net.minecraft.client.renderer.Tessellator;
import org.lwjgl.opengl.GL11;

/** Common frame for mode, orientation and block-state wheels. Option centers stay on the hit-test angles. */
final class WheelChrome {
    private WheelChrome() {}

    static void caption(double vcx, double vcy, double vDist, double maxNodeR,
                        double vw, double vh, String title, String hint, RtsTheme.Palette pal) {
        var fTit = RtsTrueTypeFont.bold(13);
        var fHint = RtsTrueTypeFont.regular(11);
        float available = (float) Math.min(354, vw - 66);
        title = fTit.trimLabel(title == null ? "" : title, available);
        hint = fHint.trimLabel(hint == null ? "" : hint, available);
        double titW = fTit.width(title);
        double hintW = fHint.width(hint);
        double pillW = Math.max(168.0, Math.min(vw - 32.0, Math.max(titW, hintW) + 34.0));
        double pillH = 40.0;

        boolean neiOn = RtsConfig.uiShowBuilderNeiSidebars && NeiBridge.isNeiVisible();
        double bottomHudTop = vh - (neiOn ? 52.0 : 24.0) - 122.0;
        double belowY = vcy + vDist + maxNodeR + 12.0;
        double py = (belowY + pillH <= bottomHudTop)
                ? belowY
                : Math.max(54.0, vcy - vDist - maxNodeR - 12.0 - pillH);
        double px = Math.max(16.0, Math.min(vw - pillW - 16.0, vcx - pillW * 0.5));

        CommanderSkin.toastBox(pal, px, py, pillW, pillH, pal.accent);

        double textCx = px + pillW * 0.5 + 3.0;
        fTit.drawCentered(title, textCx, py + 5.0, pal.ink);
        fHint.drawCentered(hint, textCx, py + 22.0, pal.muted);
    }

    static void track(double cx, double cy, double distance, double nodeRadius, double progress,
                      int count, int current, int hovered, RtsTheme.Palette pal) {
        if (count <= 0) return;
        int active = hovered < 0 ? current : hovered;
        double rIn = 20, rOut = Math.max(rIn + 2, distance + nodeRadius * .92);
        int fillActive = LiquidGlassRenderer.modulateAlpha(RtsTheme.withAlpha(pal.accent, 0.22f));
        int fillIdle = LiquidGlassRenderer.modulateAlpha(RtsTheme.withAlpha(pal.plate(), pal.dark ? 0.52f : 0.72f));
        int arcActive = LiquidGlassRenderer.modulateAlpha(pal.accent);
        int arcIdle = LiquidGlassRenderer.modulateAlpha(pal.frameOuter());

        GL11.glDisable(GL11.GL_TEXTURE_2D);
        GL11.glEnable(GL11.GL_BLEND);
        GL11.glDisable(GL11.GL_ALPHA_TEST);
        GL11.glDisable(GL11.GL_CULL_FACE);
        GL11.glDisable(GL11.GL_LIGHTING);
        OpenGlHelper.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA,
                GL11.GL_ONE, GL11.GL_ONE_MINUS_SRC_ALPHA);

        Tessellator t = Tessellator.instance;
        t.startDrawingQuads();
        int steps = Math.max(8, 64 / count);
        double halfSpan = Math.PI / count - Math.toRadians(Math.min(3, 30.0 / count));
        for (int s = 0; s < count; s++) {
            boolean sel = s == active;
            int fillCol = sel ? fillActive : fillIdle;
            int arcCol = sel ? arcActive : arcIdle;
            double angle = angle(s, count);
            double aStart = angle - halfSpan, aEnd = angle + halfSpan;
            // 扇区主体环形填充
            t.setColorRGBA((fillCol >> 16) & 0xFF, (fillCol >> 8) & 0xFF, fillCol & 0xFF, (fillCol >>> 24) & 0xFF);
            for (int i = 0; i < steps; i++) {
                double a0 = aStart + (aEnd - aStart) * (i / (double) steps);
                double a1 = aStart + (aEnd - aStart) * ((i + 1) / (double) steps);
                double c0 = Math.cos(a0), s0 = Math.sin(a0);
                double c1 = Math.cos(a1), s1 = Math.sin(a1);
                t.addVertex(cx + c0 * rIn, cy + s0 * rIn, 0.0);
                t.addVertex(cx + c0 * rOut, cy + s0 * rOut, 0.0);
                t.addVertex(cx + c1 * rOut, cy + s1 * rOut, 0.0);
                t.addVertex(cx + c1 * rIn, cy + s1 * rIn, 0.0);
            }
            // 外沿 1px 弧线
            t.setColorRGBA((arcCol >> 16) & 0xFF, (arcCol >> 8) & 0xFF, arcCol & 0xFF, (arcCol >>> 24) & 0xFF);
            for (int i = 0; i < steps; i++) {
                double a0 = aStart + (aEnd - aStart) * (i / (double) steps);
                double a1 = aStart + (aEnd - aStart) * ((i + 1) / (double) steps);
                double c0 = Math.cos(a0), s0 = Math.sin(a0);
                double c1 = Math.cos(a1), s1 = Math.sin(a1);
                t.addVertex(cx + c0 * (rOut - 1.0), cy + s0 * (rOut - 1.0), 0.0);
                t.addVertex(cx + c0 * rOut, cy + s0 * rOut, 0.0);
                t.addVertex(cx + c1 * rOut, cy + s1 * rOut, 0.0);
                t.addVertex(cx + c1 * (rOut - 1.0), cy + s1 * (rOut - 1.0), 0.0);
            }
            // 选中扇区外沿弧线两端各加一个 2px 短刻度
            if (sel) {
                for (int end = 0; end < 2; end++) {
                    double ang = end == 0 ? aStart : aEnd;
                    double ca = Math.cos(ang), sa = Math.sin(ang);
                    double nx = -sa * 0.65, ny = ca * 0.65;
                    double x0 = cx + ca * (rOut - 2.0), y0 = cy + sa * (rOut - 2.0);
                    double x1 = cx + ca * (rOut + 2.0), y1 = cy + sa * (rOut + 2.0);
                    t.addVertex(x0 - nx, y0 - ny, 0.0);
                    t.addVertex(x1 - nx, y1 - ny, 0.0);
                    t.addVertex(x1 + nx, y1 + ny, 0.0);
                    t.addVertex(x0 + nx, y0 + ny, 0.0);
                }
            }
        }
        t.draw();
        GL11.glEnable(GL11.GL_TEXTURE_2D);
        GL11.glColor4f(1.0f, 1.0f, 1.0f, 1.0f);

        double r = 13 + progress * 3;
        int edge = hovered >= 0 ? pal.accent : pal.frameOuter();
        if (pal.isChamfer()) {
            LiquidGlassRenderer.chamferFill(cx-r,cy-r,r*2,r*2,4,LiquidGlassRenderer.CORNERS_ALL,pal.plate());
            LiquidGlassRenderer.chamferFrame(cx-r,cy-r,r*2,r*2,4,LiquidGlassRenderer.CORNERS_ALL,edge,
                    pal.bevelLight(),pal.bevelDark(),true);
        } else {
            LiquidGlassRenderer.drawRoundedRect(cx-r,cy-r,r*2,r*2,r,pal.plate());
            LiquidGlassRenderer.drawRoundedOutline(cx-r,cy-r,r*2,r*2,r,1,edge);
        }
        LiquidGlassRenderer.chamferFill(cx-3,cy-3,6,6,0,0,hovered >= 0 ? pal.accent : pal.muted);
        if (hovered >= 0) {
            double direction = angle(hovered, count);
            double x = cx + Math.cos(direction) * (r - 4.5), y = cy + Math.sin(direction) * (r - 4.5);
            LiquidGlassRenderer.chamferFill(x-2,y-2,4,4,0,0,pal.accent);
        }
    }

    static double angle(int index, int count) { return -Math.PI / 2 + Math.PI * 2 * index / count; }

    static void node(double cx, double cy, double r, boolean current,
                     boolean hovered, float hover, RtsTheme.Palette pal) {
        if (hover > 0.04f) {
            double glowR = r + 4.0 * hover;
            LiquidGlassRenderer.drawRoundedRect(
                    cx - glowR, cy - glowR, glowR * 2.0, glowR * 2.0, glowR,
                    RtsTheme.withAlpha(pal.accent, 0.24f * hover));
        }
        int bgCol = hovered ? pal.accent
                : RtsTheme.withAlpha(pal.trmSurface(), pal.dark ? 0.95f : 0.99f);
        int borderCol = hovered ? pal.accent : (current ? pal.accent : pal.trmLine());
        float strokeW = hovered ? 1.5f : (current ? 1.8f : 1.0f);
        LiquidGlassRenderer.drawSdfPanel(
                cx - r, cy - r, r * 2.0, r * 2.0, r,
                bgCol, bgCol, borderCol, strokeW,
                pal.dark ? 0.48f : 0.16f, 16.0f, 5.0f, 0f, -1f);
        if (current && !hovered) {
            double innerR = Math.max(4.0, r - 2.0);
            LiquidGlassRenderer.drawRoundedRect(
                    cx - innerR, cy - innerR, innerR * 2.0, innerR * 2.0, innerR, pal.trmAccentSoft());
        }
    }
}
