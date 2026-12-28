package com.gtnhrts.ui.screen;

import com.cleanroommc.modularui.widgets.layout.Flow;
import com.gtnhrts.api.ui.UiActionResult;
import com.gtnhrts.api.ui.UnifiedBindDraft;
import com.gtnhrts.navigation.FlightZone;
import com.gtnhrts.ui.core.settings.SettingsId;
import com.gtnhrts.ui.glass.CommanderSkin;
import com.gtnhrts.ui.glass.RtsIcons;
import com.gtnhrts.ui.glass.RtsIcons.Icon;
import com.gtnhrts.world.StorageAccessConfig;
import net.minecraft.client.Minecraft;

import java.util.List;

import static com.gtnhrts.client.RtsI18n.zhEn;
import static com.gtnhrts.ui.screen.CommanderWidgets.*;

/** 从移动设置进入的禁飞区管理页。新增和修改共用同一个世界选区。 */
final class NoFlyZonePage {
    private NoFlyZonePage() {}

    private static List<FlightZone> zones() {
        var config = StorageAccessConfig.get();
        config.ensureLoadedCurrent();
        return config.flightZones();
    }

    static CommanderBounds bounds(int w, int h) {
        var frame = CommanderSettings.bounds(w,h);
        int rows = StorageAccessConfig.get().flightZones().size();
        int height = Math.min(frame.h(), rows == 0 ? 232 : 140 + 54 * Math.min(rows,7));
        return new CommanderBounds(frame.x(), (h - height) / 2, frame.w(), height);
    }

    static String countLabel() {
        return countLabel(zones());
    }

    private static String countLabel(List<FlightZone> zones) {
        if (zones.isEmpty()) return zhEn("新增", "Add");
        return zones.stream().filter(FlightZone::enabled).count() + " / " + zones.size();
    }

    static void build(CommanderSettings owner, CommanderWidgets k, Runnable back) {
        var zones = zones();
        var header = k.header.inset(k.pad, 0);
        var p = k.colors;
        k.icon(header.left(28), Icon.BACK, zhEn("移动与寻路", "Movement"), back);
        k.title(header.after(34).left(155), SettingsRows.title(SettingsId.NO_FLY_ZONES));
        boolean compactHeader = header.w() < 405;
        if (header.w() > 230) {
            k.paint(header.after(190), (w,h,o) -> {
                String status = owner.currentMessage();
                String info = zones.isEmpty() ? "" : countLabel(zones) + (compactHeader ? "" : zhEn(" 已启用", " enabled"));
                right(status.isBlank() ? info : status, 0, 0, w, h, 12, p.trmAccentText());
                if (o && !status.isBlank()) k.tooltip(status);
            });
        }

        var actions = k.body.top(32);
        int button = Math.min(122, (actions.w() - 6) / 2);
        boolean compact = button < 104;
        var player = Minecraft.getMinecraft().thePlayer;
        if (actions.w() > 480 && player != null) k.paint(actions.before(2 * button + 12), (w,h,o) ->
                strong(zhEn("当前世界 · 维度 ", "Current world · Dimension ") + player.dimension,
                        2, 0, w - 4, h, 13, p.ink));
        k.button(actions.before(button + 6).right(button), zhEn("地面点选", "Pick corners"),
                compact ? null : Icon.TARGET, Style.OUTLINE, zhEn("在普通视角选择", "Select in player view"),
                () -> start(owner, null, false));
        k.button(actions.right(button), zhEn("俯视框选", "Overhead"),
                compact ? null : Icon.FIT, Style.PRIMARY, zhEn("直接进入俯视模式", "Select from above"),
                () -> start(owner, null, true));

        var content = k.body.below(42);
        if (zones.isEmpty()) {
            k.paint(content, (w,h,o) -> {
                int cy = Math.max(0, (h - 86) / 2);
                if (h >= 100) RtsIcons.draw(Icon.FIT, w / 2d, cy + 14, 28, p.accent);
                center(zhEn("点击地面的两个对角，滚轮调高度", "Pick opposite ground corners, then scroll to set height"),
                        0, cy + (h >= 100 ? 37 : 0), w, 22, 13, p.ink);
                center(zhEn("高亮范围内只步行，顶面上方可以飞过", "Walk inside the highlighted area. Flight is allowed above it."),
                        0, cy + (h >= 100 ? 60 : 24), w, 20, 12, p.muted);
            });
            return;
        }
        boolean footer = content.h() > 96;
        var list = footer ? content.above(27) : content;
        int width = list.w() - 10;
        k.list("settings_flight_zones", list, zones.size(), i -> row(owner, k, zones.get(i), width));
        if (footer) k.paint(content.bottom(24), (w,h,o) -> text(
                zhEn("点击区域可预览和调整高度。只限制自动飞行，顶面上方可以飞过。",
                        "Select a zone to preview and resize. Only automatic flight within the box is restricted."),
                2,0,w - 4,h,11.5f,p.muted));
    }

    private static Flow row(CommanderSettings owner, CommanderWidgets k, FlightZone zone, int width) {
        var p = k.colors;
        var row = Flow.row().size(width, 54);
        int tool = width < 335 ? 28 : 36;
        String size = zone.width() + " × " + zone.depth() + zhEn("  ·  高 ", "  ·  Height ") + zone.height()
                + zhEn("  ·  顶 Y=", "  ·  Top Y=") + zone.top();
        String coords = " (" + zone.minX() + ", " + zone.floor() + ", " + zone.minZ() + ") – ("
                + zone.maxX() + ", " + zone.top() + ", " + zone.maxZ() + ")";
        row.child(k.action(width - tool * 2 - 48, 54, (w,h,over) -> {
            if (over) rect(0,2,w,h - 4,5,CommanderSkin.hover(p));
            strong(zone.name(),6,4,w - 12,22,13,zone.enabled() ? p.ink : p.muted);
            text(size + (w > 420 ? "   " + coords : ""),6,25,w - 12,21,11.5f,p.muted);
            if (over) k.tooltip(zone.name() + coords + "  ·  " + zhEn("预览 / 调整", "Preview / adjust"));
        }, b -> { if (b == 0) start(owner, zone, true); }));
        icon(row, k, tool, Icon.EDIT, zhEn("重命名", "Rename"), () ->
                owner.edit(SettingsId.NO_FLY_ZONES, zone.name(), false, 48, s -> {
                    if (s.isBlank()) return zhEn("请输入区域名", "Enter a name");
                    return StorageAccessConfig.get().changeFlightZone(zone, zone.renamed(s.trim())) ? "" : error();
                }));
        icon(row, k, tool, Icon.TRASH, zhEn("删除", "Delete"), () ->
                owner.confirm(zhEn("删除禁飞区？", "Delete no-fly zone?"), zone.name() + "   " + size,
                        zhEn("删除", "Delete"), () -> change(owner, zone, null)));
        row.child(k.action(48, 54, (w,h,over) -> {
            CommanderSkin.toggle(p, 7, h / 2d, zone.enabled() ? 1 : 0, true);
            if (over) k.tooltip(zone.enabled() ? zhEn("停用", "Disable") : zhEn("启用", "Enable"));
        }, b -> { if (b == 0) change(owner, zone, zone.withEnabled(!zone.enabled())); }));
        return row;
    }

    private static void icon(Flow row, CommanderWidgets k, int width, Icon icon, String tip, Runnable click) {
        row.child(k.action(width, 54, (w,h,over) -> {
            if (over) rect(0,11,w,h - 22,5,CommanderSkin.hover(k.colors));
            RtsIcons.draw(icon,w / 2d,h / 2d,16,icon == Icon.TRASH ? k.colors.trmDanger() : k.colors.ink);
            if (over) k.tooltip(tip);
        }, b -> { if (b == 0) click.run(); }));
    }

    private static String error() {
        return zhEn("保存失败，请检查区域是否重复或已变更", "Could not save. Check for a duplicate or changed zone.");
    }

    private static void change(CommanderSettings owner, FlightZone old, FlightZone next) {
        if (StorageAccessConfig.get().changeFlightZone(old, next)) owner.changed();
        else { owner.message(error()); owner.invalidate(); }
    }

    private static String newName() {
        var labels = zones().stream().map(FlightZone::name).toList();
        String prefix = zhEn("禁飞区 ", "No-fly zone ");
        int n = 1;
        while (labels.contains(prefix + n)) n++;
        return prefix + n;
    }

    private static void start(CommanderSettings owner, FlightZone existing, boolean above) {
        var draft = UnifiedBindDraft.selectFlightZone(existing, points -> {
            var min = points.get(0);
            var max = points.get(1);
            var zone = FlightZone.fromGround(existing == null ? newName() : existing.name(), min, max, max.y - min.y)
                    .withEnabled(existing == null || existing.enabled());
            return StorageAccessConfig.get().changeFlightZone(existing, zone)
                    ? UiActionResult.ok(zhEn("已保存 ", "Saved ") + zone.name()) : UiActionResult.fail(error());
        });
        String error = WorldBinding.get().beginFlightZone(draft, above);
        if (!error.isEmpty()) { owner.message(error); owner.invalidate(); }
    }
}
