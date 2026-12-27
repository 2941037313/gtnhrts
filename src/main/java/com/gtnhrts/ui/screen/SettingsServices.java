package com.gtnhrts.ui.screen;

import com.gtnhrts.RtsConfig;
import com.gtnhrts.api.ui.AiProviderPreset;
import com.gtnhrts.api.ui.RtsUiApi;
import com.gtnhrts.api.ui.UiActionResult;
import com.gtnhrts.building.topdown.Config;
import com.gtnhrts.building.topdown.RtsCommunityLinks;
import com.gtnhrts.building.topdown.client.controller.ClientRtsController;
import com.gtnhrts.building.topdown.client.screen.standalone.RtsPluginManagementScreen;
import com.gtnhrts.building.topdown.common.persist.RtsClientUiStateStore;
import com.gtnhrts.building.topdown.server.service.mining.RangeMiningHarvestTier;
import com.gtnhrts.ui.core.settings.SettingsId;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiControls;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.resources.I18n;
import net.minecraft.client.settings.GameSettings;
import net.minecraft.client.settings.KeyBinding;

import java.awt.Desktop;
import java.net.URI;
import java.nio.file.Files;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Locale;
import java.util.function.Consumer;

import static com.gtnhrts.client.RtsI18n.zhEn;
import static com.gtnhrts.ui.core.settings.SettingsId.*;
import static com.gtnhrts.ui.screen.SettingsRows.title;

/** Settings which need a live Minecraft session, Forge config, or a separate editor. */
final class SettingsServices {
    private final CommanderSettings owner;
    private String lastTest = "";
    private boolean testing;

    SettingsServices(CommanderSettings owner) { this.owner = owner; }

    static String key(KeyBinding binding) {
        if (binding == null || binding.getKeyCode() == 0) return zhEn("未绑定","Unbound");
        return GameSettings.getKeyDisplayString(binding.getKeyCode());
    }

    void keys(SettingsRows r) {
        var mc = Minecraft.getMinecraft();
        var all = mc.gameSettings.keyBindings;
        for (var id : new SettingsId[]{MAIN_KEYS,BUILD_KEYS}) {
            String prefix = id == MAIN_KEYS ? "key.gtnhrts." : "key.rtsbuilding.";
            r.heading(title(id));
            for (var bind : all) {
                if (bind == null || !bind.getKeyDescription().startsWith(prefix)) continue;
                StringBuilder conflicts = new StringBuilder();
                if (bind.getKeyCode() != 0) for (var other : all) {
                    if (other == null || other == bind || other.getKeyCode() != bind.getKeyCode()) continue;
                    if (conflicts.length() > 0) conflicts.append(", ");
                    conflicts.append(I18n.format(other.getKeyDescription()));
                }
                r.warning(conflicts.length() > 0);
                r.link(id,I18n.format(bind.getKeyDescription()),conflicts.length() == 0 ? ""
                        : zhEn("共用按键 · ","Also bound to ") + conflicts,key(bind),null);
            }
        }
        r.warning(false);
        r.heading("");
        r.link(CONTROLS_LINK,"",() -> mc.displayGuiScreen(new GuiControls(mc.currentScreen,mc.gameSettings)));
    }

    private static String masked(String text) {
        return text == null || text.isEmpty() ? zhEn("未填写","Not set") : "••••••••";
    }

    private void text(SettingsRows r, SettingsId id, String value, int max, boolean hidden, Consumer<String> set) {
        String detail = hidden ? masked(value) : value.replace('\n',' ');
        r.link(id,detail,() -> owner.edit(id,value,hidden,max,s -> {
            if ((id == AI_MODEL || id == AI_URL) && s.isBlank()) return zhEn("此项不能为空","This field cannot be empty");
            set.accept(s.trim());
            return "";
        }));
    }

    private void preset(SettingsRows r) {
        var options = new ArrayList<LiquidWidgets.MenuOption>();
        var ai = RtsUiApi.ai();
        for (var item : ai.getProviderPresets()) {
            options.add(LiquidWidgets.MenuOption.item(item.displayName(),item.defaultBaseUrl.equals(RtsConfig.aiApiBaseUrl),
                    () -> owner.confirm(item.displayName(),zhEn("替换地址和模型，保留现有密钥","Replace URL and model. Keep your current key."),
                            zhEn("应用预设","Apply preset"),() -> {
                                ai.applyProviderPreset(item);
                                owner.changed();
                            })));
        }
        var ctx = r.k.root.getContext();
        r.k.ui.openContextMenu("settings_ai_preset",ctx.getAbsMouseX(),ctx.getAbsMouseY(),title(AI_PRESET),options);
    }

    private void local(boolean enabled, int port, String token) {
        UiActionResult result = RtsUiApi.ai().setLocalServerConfig(enabled,port,token);
        owner.invalidate();
        if (!result.ok) owner.message(result.message);
        else owner.changed();
    }

    void ai(SettingsRows r) {
        var ai = RtsUiApi.ai();
        r.toggle(AI_ENABLED,true,() -> RtsConfig.aiApiEnabled,ai::setApiEnabled);
        r.heading(zhEn("模型与连接","Model and connection"));
        String provider = zhEn("自定义","Custom");
        for (var preset : AiProviderPreset.values()) if (preset.defaultBaseUrl.equals(RtsConfig.aiApiBaseUrl))
            provider = preset.displayName();
        r.link(AI_PRESET,provider,() -> preset(r));
        text(r,AI_URL,RtsConfig.aiApiBaseUrl,512,false,ai::setBaseUrl);
        text(r,AI_KEY,RtsConfig.aiApiKey,1024,true,ai::setApiKey);
        text(r,AI_MODEL,RtsConfig.aiModel,160,false,ai::setModel);
        r.number(AI_ROUNDS,RtsConfig.aiMaxToolRounds,1,16,6,ai::setMaxToolRounds);
        text(r,AI_PROMPT,RtsConfig.aiSystemPromptExtra,1024,false,ai::setSystemPromptExtra);
        if (testing) r.disabled(zhEn("正在测试连接","Testing connection"));
        r.link(TEST_CONNECTION,lastTest,() -> {
            testing = true;
            lastTest = zhEn("连接中…","Connecting…");
            owner.invalidate();
            ai.testConnectionAsync(result -> {
                testing = false;
                lastTest = result.message;
                owner.invalidate();
            });
        });
        r.disabled("");
        r.heading(zhEn("本机访问","Local access"));
        r.toggle(LOCAL_SERVER,true,() -> RtsConfig.aiLocalServerEnabled,
                enabled -> local(enabled,RtsConfig.aiLocalServerPort,RtsConfig.aiLocalServerToken));
        boolean enabled = RtsConfig.aiLocalServerEnabled;
        if (!enabled) r.disabled(zhEn("需先开启本地接口","Enable the local API first"));
        String address = ai.getLocalMcpUrl();
        if (enabled && address.isEmpty()) r.disabled(zhEn("服务未启动，请检查端口","Service offline. Check the port."));
        r.link(LOCAL_MCP, title(LOCAL_MCP), address, address.isEmpty() ? "" : zhEn("复制","Copy"), () -> {
            String current = ai.getLocalMcpUrl();
            if (current.isEmpty()) return;
            GuiScreen.setClipboardString(current);
            owner.message(zhEn("已复制 MCP 地址","MCP address copied"));
        });
        if (enabled) r.disabled("");
        r.link(LOCAL_PORT,Integer.toString(RtsConfig.aiLocalServerPort),() ->
                owner.edit(LOCAL_PORT,Integer.toString(RtsConfig.aiLocalServerPort),false,5,s -> {
                    try {
                        int port = Integer.parseInt(s.trim());
                        if (port >= 1024 && port <= 65535) {
                            var result = ai.setLocalServerConfig(true,port,RtsConfig.aiLocalServerToken);
                            return result.ok ? "" : result.message;
                        }
                    } catch (NumberFormatException ignored) {}
                    return zhEn("有效端口为 1024 – 65535","Enter a port between 1024 and 65535");
                }));
        boolean blank = enabled && RtsConfig.aiLocalServerToken.isEmpty();
        r.warning(blank);
        r.link(LOCAL_TOKEN,title(LOCAL_TOKEN),blank ? zhEn("留空时，本机任何程序都能查看游戏和操作角色","No token. Any local app can view and control your game.") : "",
                masked(RtsConfig.aiLocalServerToken),() -> owner.edit(LOCAL_TOKEN,RtsConfig.aiLocalServerToken,true,1024,s -> {
                    var result = ai.setLocalServerConfig(true,RtsConfig.aiLocalServerPort,s.trim());
                    return result.ok ? "" : result.message;
                }));
        r.warning(false);
        String regenerate = zhEn("重新生成访问令牌","Generate a new token");
        r.link(LOCAL_TOKEN,regenerate,"","",() -> owner.confirm(regenerate,
                zhEn("现有连接需要改用新令牌","Existing clients will need the new token."),
                zhEn("生成令牌","Generate token"),() -> {
                    byte[] bytes = new byte[32];
                    new SecureRandom().nextBytes(bytes);
                    local(true,RtsConfig.aiLocalServerPort,Base64.getUrlEncoder().withoutPadding().encodeToString(bytes));
                }));
        r.disabled("");
    }

    static boolean serverReadOnly(boolean inWorld, boolean integrated) {
        // These options write local Forge files. No protocol exists for changing a remote server here.
        return inWorld && !integrated;
    }

    private static void limit(SettingsRows r, SettingsId id, Config.IntValue property) {
        r.number(id,property.getAsInt(),property.minimum(),property.maximum(),property.defaultValue(),v -> {
            property.set(v);
            property.save();
        });
    }

    private static void flag(SettingsRows r, SettingsId id, Config.BooleanValue property) {
        r.toggle(id,property.defaultValue(),property::getAsBoolean,v -> {
            property.set(v);
            property.save();
            if (id == SURVIVAL) ClientRtsController.get().setSurvivalProgressionEnabled(v);
        });
    }

    void server(SettingsRows r) {
        var mc = Minecraft.getMinecraft();
        boolean remote = serverReadOnly(mc.theWorld != null,mc.isIntegratedServerRunning());
        String locked = zhEn("由服务器管理员设置。此处显示本地配置","Set by the server administrator. Values shown here are local.");
        r.readOnly(remote);
        if (remote) r.disabled(locked);
        r.heading(remote ? zhEn("服务器 · 本地配置只读","Server · local values, read only") : zhEn("玩法与蓝图","Gameplay and blueprints"));
        flag(r,SURVIVAL,Config.ENABLE_SURVIVAL_PROGRESSION);
        flag(r,TEAM,Config.SHARE_SURVIVAL_PROGRESSION_WITH_TEAMS);
        limit(r,RADIUS,Config.MAX_ACTION_RADIUS_BLOCKS);
        flag(r,BLUEPRINTS,Config.ENABLE_BLUEPRINTS);
        limit(r,BLUEPRINT_LIMIT,Config.MAX_BLUEPRINT_BLOCKS);
        if (!remote && mc.thePlayer == null) r.disabled(zhEn("进入世界后可用","Join a world first"));
        r.link(PLUGIN_LINK,"",() -> mc.displayGuiScreen(new RtsPluginManagementScreen(mc.currentScreen)));
        r.disabled(remote ? locked : "");
        r.heading(zhEn("范围拆除上限","Area limits"));
        limit(r,MINE_WIDTH,Config.AREA_MINE_MAX_WIDTH);
        limit(r,MINE_HEIGHT,Config.AREA_MINE_MAX_HEIGHT);
        limit(r,MINE_DEPTH,Config.AREA_MINE_MAX_DEPTH);
        limit(r,MINE_VOLUME,Config.AREA_MINE_MAX_VOLUME);
        limit(r,MINE_TARGETS,Config.AREA_DESTROY_MAX_TARGETS);
        r.choice(MINE_TIER,new String[]{zhEn("石","Stone"),zhEn("铁","Iron"),zhEn("钻石","Diamond"),zhEn("不限","All")},
                Config.areaMineMaxHarvestTier().ordinal(),Config.AREA_MINE_MAX_HARVEST_TIER.defaultValue().ordinal(),i -> {
                    Config.AREA_MINE_MAX_HARVEST_TIER.set(RangeMiningHarvestTier.values()[i]);
                    Config.AREA_MINE_MAX_HARVEST_TIER.save();
                });
        r.heading(zhEn("开发者","Developer"));
        if (r.query.isEmpty()) r.link(DEVELOPER,zhEn("开发者选项","Developer options"),"",
                owner.developer ? zhEn("收起","Hide") : zhEn("展开","Show"),() -> {
                    owner.developer = !owner.developer;
                    owner.invalidate();
                });
        if (!r.query.isEmpty() || owner.developer) flag(r,DEVELOPER,Config.DEVELOPER_MODE);
        r.readOnly(false);
        r.disabled("");
    }

    private void open(String target) {
        try {
            if (target.startsWith("https://")) Desktop.getDesktop().browse(URI.create(target));
            else {
                var directory = Minecraft.getMinecraft().mcDataDir.toPath().resolve(target);
                Files.createDirectories(directory);
                Desktop.getDesktop().open(directory.toFile());
            }
        } catch (Exception unavailable) {
            GuiScreen.setClipboardString(target.startsWith("https://") ? target
                    : new java.io.File(Minecraft.getMinecraft().mcDataDir,target).getAbsolutePath());
            owner.message(zhEn("已复制地址","Address copied"));
        }
    }

    void about(SettingsRows r) {
        r.link(VERSION,"GTNH RTS",SettingsRows.hint(VERSION),RtsUiApi.get().getModVersion(),null);
        r.link(LOGS,"",() -> open("logs/gtnhrts"));
        r.link(CONFIG,"",() -> open("config"));
        r.link(TIPS,"",() -> {
            var state = RtsClientUiStateStore.load();
            state.dismissedIntroReminderKeys.clear();
            RtsClientUiStateStore.cache().flush();
            owner.changed();
        });
        r.heading(zhEn("反馈与社区","Feedback and community"));
        r.link(GITHUB,"",() -> open("https://github.com/2941037313/gtnhrts/issues"));
        r.link(DISCORD,"",() -> open(RtsCommunityLinks.DISCORD_INVITE));
        r.link(QQ,RtsCommunityLinks.QQ_GROUP,() -> {
            GuiScreen.setClipboardString(RtsCommunityLinks.QQ_GROUP);
            owner.message(zhEn("已复制","Copied"));
        });
        r.link(CREDITS,"RTSBuilding · GTNH · ModularUI",null);
    }
}
