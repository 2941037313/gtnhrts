package com.rtsforeman.command;

import java.util.List;
import java.util.Locale;

import net.minecraft.client.Minecraft;
import net.minecraft.command.CommandBase;
import net.minecraft.command.ICommandSender;
import net.minecraft.util.ChatComponentText;
import net.minecraft.util.EnumChatFormatting;
import net.minecraft.util.MovingObjectPosition;

import com.rtsforeman.camera.CameraMode;
import com.rtsforeman.scan.ForemanStations;
import com.rtsforeman.scan.ForemanStations.BindResult;
import com.rtsforeman.scan.ForemanStations.Entry;
import com.rtsforeman.view.ActionBus;
import com.rtsforeman.view.UiAction;

/**
 * Client-side local command for explicit station binding.
 *
 * <p>Examples: {@code /rtsforeman bind} (block under the crosshair), {@code /rtsforeman unbind},
 * {@code /rtsforeman bind 376 4 280}, {@code /rtsforeman list}, {@code /rtsforeman status},
 * {@code /rtsforeman uipreview [window|hud|off]} (UI preview window / HUD force toggle / both off;
 * these only queue an intent on the action bus and are applied on the next client tick).</p>
 */
public final class ForemanCommand extends CommandBase {

    private static final String PREFIX = EnumChatFormatting.GOLD + "[RTS Foreman] " + EnumChatFormatting.RESET;

    @Override
    public String getCommandName() {
        return "rtsforeman";
    }

    @Override
    public String getCommandUsage(ICommandSender sender) {
        return "用法：/rtsforeman <bind|unbind|list|status|view|uipreview> [x y z]";
    }

    @Override
    public int getRequiredPermissionLevel() {
        return 0;
    }

    @Override
    public void processCommand(ICommandSender sender, String[] args) {
        if (args == null || args.length == 0) {
            reply(sender, EnumChatFormatting.YELLOW, getCommandUsage(sender));
            return;
        }
        String action = args[0].toLowerCase(Locale.ROOT);
        if ("list".equals(action)) {
            list(sender);
            return;
        }
        if ("status".equals(action)) {
            status(sender);
            return;
        }
        if ("view".equals(action)) {
            view(sender, args);
            return;
        }
        if ("uipreview".equals(action)) {
            uiPreview(sender, args);
            return;
        }
        if (!"bind".equals(action) && !"unbind".equals(action)) {
            reply(sender, EnumChatFormatting.RED, "未知子命令。" + getCommandUsage(sender));
            return;
        }
        int[] target = resolveTarget(sender, args);
        if (target == null) return;
        BindResult result;
        if ("bind".equals(action)) {
            result = ForemanStations.get().bindAt(target[0], target[1], target[2], target[3]);
        } else {
            result = ForemanStations.get().unbindAt(target[0], target[1], target[2], target[3]);
        }
        reply(sender, result.ok ? EnumChatFormatting.GREEN : EnumChatFormatting.RED, result.message);
    }

    /**
     * UI preview controls: {@code /rtsforeman uipreview [window|hud|off]}.
     *
     * <p>Never opens or closes a screen synchronously: a command runs while {@code GuiChat} is
     * still the current screen and would be torn down right after, closing anything we displayed.
     * Instead the intent is posted to {@link ActionBus} and executed on the next client tick,
     * after chat has closed.</p>
     */
    private static void uiPreview(ICommandSender sender, String[] args) {
        String mode = args != null && args.length >= 2 ? args[1].toLowerCase(Locale.ROOT) : "window";
        if (args == null || args.length > 2) {
            reply(sender, EnumChatFormatting.YELLOW, "用法：/rtsforeman uipreview [window|hud|off]");
            return;
        }
        if ("window".equals(mode)) {
            ActionBus.post(UiAction.OPEN_PREVIEW);
            reply(sender, EnumChatFormatting.GREEN, "正在打开 UI 预览窗口…");
            return;
        }
        if ("hud".equals(mode)) {
            ActionBus.post(UiAction.TOGGLE_HUD_PREVIEW);
            reply(sender, EnumChatFormatting.GREEN, "正在切换 HUD 预览（强制显示开关）。");
            return;
        }
        if ("off".equals(mode)) {
            ActionBus.post(UiAction.CLOSE_WINDOW);
            ActionBus.post(UiAction.DISABLE_HUD_FORCE);
            reply(sender, EnumChatFormatting.GREEN, "正在关闭预览窗口并取消 HUD 强制显示。");
            return;
        }
        reply(sender, EnumChatFormatting.YELLOW, "用法：/rtsforeman uipreview [window|hud|off]");
    }

    /** Client-side camera view: /rtsforeman view [on|off|toggle|status]. */
    private static void view(ICommandSender sender, String[] args) {
        String mode = args.length >= 2 ? args[1].toLowerCase(Locale.ROOT) : "toggle";
        if (args.length > 2 || (!"on".equals(mode) && !"off".equals(mode)
                && !"toggle".equals(mode) && !"status".equals(mode))) {
            reply(sender, EnumChatFormatting.YELLOW, "用法：/rtsforeman view [on|off|toggle|status]");
            return;
        }
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.thePlayer == null || mc.theWorld == null) {
            reply(sender, EnumChatFormatting.RED, "当前不在世界中。");
            return;
        }
        CameraMode camera = CameraMode.get();
        if ("status".equals(mode)) {
            reply(sender, EnumChatFormatting.GRAY, "RTS 视角：" + (camera.isActive() ? "开启" : "关闭"));
            return;
        }
        boolean want = "on".equals(mode) || ("toggle".equals(mode) && !camera.isActive());
        if (want == camera.isActive()) {
            reply(sender, EnumChatFormatting.GRAY, "RTS 视角已经" + (want ? "开启" : "关闭") + "。");
            return;
        }
        if (!camera.setEnabled(mc, want)) {
            reply(sender, EnumChatFormatting.RED, "无法切换 RTS 视角（需要先进入世界）。");
            return;
        }
        if (want) {
            reply(sender, EnumChatFormatting.GREEN, "RTS 视角已开启。");
            reply(sender, EnumChatFormatting.GRAY, "鼠标此时是光标，不再转动视角；");
            reply(sender, EnumChatFormatting.GRAY, "按住中键拖动旋转镜头，滚轮缩放；输入 /rtsforeman view off 关闭。");
        } else {
            reply(sender, EnumChatFormatting.GREEN, "RTS 视角已关闭。");
        }
    }

    /** Returns {dim, x, y, z}, or null after reporting an error to the sender. */
    private static int[] resolveTarget(ICommandSender sender, String[] args) {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.theWorld == null || mc.thePlayer == null) {
            reply(sender, EnumChatFormatting.RED, "当前不在世界中。");
            return null;
        }
        int dim = mc.theWorld.provider.dimensionId;
        if (args.length == 4) {
            try {
                return new int[] { dim, Integer.parseInt(args[1]), Integer.parseInt(args[2]), Integer.parseInt(args[3]) };
            } catch (NumberFormatException bad) {
                reply(sender, EnumChatFormatting.RED, "坐标必须是整数：/rtsforeman " + args[0] + " x y z");
                return null;
            }
        }
        if (args.length != 1) {
            reply(sender, EnumChatFormatting.RED, "用法：/rtsforeman " + args[0] + " [x y z]");
            return null;
        }
        MovingObjectPosition hit = mc.objectMouseOver;
        if (hit == null || hit.typeOfHit != MovingObjectPosition.MovingObjectType.BLOCK) {
            reply(sender, EnumChatFormatting.RED, "请对准已放置的容器或设备，或传入 x y z 坐标。");
            return null;
        }
        return new int[] { dim, hit.blockX, hit.blockY, hit.blockZ };
    }

    private static void list(ICommandSender sender) {
        List<Entry> entries = ForemanStations.get().snapshot();
        if (entries.isEmpty()) {
            reply(sender, EnumChatFormatting.YELLOW, "当前没有已绑定的站点。");
            return;
        }
        int dim = ForemanStations.get().currentDim();
        int current = 0;
        for (Entry e : entries) if (e.dim == dim) current++;
        if (current == 0) {
            reply(sender, EnumChatFormatting.YELLOW, "当前维度没有已绑定的站点。");
            return;
        }
        reply(sender, EnumChatFormatting.GOLD, "本维度已绑定的站点（" + current + "）：");
        int shown = 0;
        for (Entry e : entries) {
            if (e.dim != dim) continue;
            if (shown >= 12) break;
            String prefix = ForemanStations.get().isLive(e) ? "  " : "  （离线）";
            reply(sender, EnumChatFormatting.GRAY,
                prefix + e.name + " [" + e.type + "] @ " + e.x + ", " + e.y + ", " + e.z);
            shown++;
        }
        if (current > shown) {
            reply(sender, EnumChatFormatting.DARK_GRAY, "  ……还有 " + (current - shown) + " 个");
        }
    }

    private static void status(ICommandSender sender) {
        ForemanStations stations = ForemanStations.get();
        List<Entry> entries = stations.snapshot();
        int currentDim = stations.currentDim();
        int current = 0;
        int live = 0;
        for (Entry e : entries) {
            if (e.dim != currentDim) continue;
            current++;
            if (stations.isLive(e)) live++;
        }
        int registered = stations.rtsRegisteredCount();
        reply(sender, EnumChatFormatting.GOLD, "RTS Foreman 站点账本状态");
        reply(sender, EnumChatFormatting.GRAY,
            "  本维度已绑定：" + current + "，所有维度：" + entries.size() + "，在线：" + live
                + "，已同步到 RTS：" + registered);
        String error = stations.lastSyncError();
        if (error != null && !error.isEmpty()) {
            reply(sender, EnumChatFormatting.RED, "  最近同步错误：" + error);
        } else {
            reply(sender, EnumChatFormatting.GREEN, "  RTS 同步：正常");
        }
    }

    private static void reply(ICommandSender sender, EnumChatFormatting color, String message) {
        if (sender == null) return;
        sender.addChatMessage(new ChatComponentText(PREFIX + color.toString() + message));
    }
}
