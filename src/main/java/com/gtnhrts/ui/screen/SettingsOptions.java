package com.gtnhrts.ui.screen;

import com.cleanroommc.modularui.widgets.layout.Flow;
import com.gtnhrts.RtsConfig;
import com.gtnhrts.api.ui.RtsUiApi;
import com.gtnhrts.building.topdown.Config;
import com.gtnhrts.building.topdown.common.persist.RtsClientUiStateStore;
import com.gtnhrts.client.RtsKeyHandler;
import com.gtnhrts.navigation.FlightSafety;
import com.gtnhrts.navigation.MovementStrategy;
import com.gtnhrts.production.execution.TaskManager;
import com.gtnhrts.production.recipe.GtCraftTools;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.production.recipe.ProductionQueue;
import com.gtnhrts.ui.core.settings.SettingsId;
import com.gtnhrts.ui.core.settings.SettingsSectionId;
import com.gtnhrts.ui.core.settings.SettingsUiReducer;
import com.gtnhrts.ui.glass.CommanderSkin;
import com.gtnhrts.ui.glass.LiquidGlassRenderer;
import com.gtnhrts.ui.glass.RtsIcons;
import com.gtnhrts.ui.island.MuoniumIslandBridge;
import com.gtnhrts.ui.island.RtsDynamicIsland;
import com.gtnhrts.ui.island.TaskHudPreview;
import com.gtnhrts.ui.theme.RtsTheme;
import com.gtnhrts.world.StorageAccessConfig;
import net.minecraft.client.Minecraft;

import java.util.function.Consumer;

import static com.gtnhrts.client.RtsI18n.zhEn;
import static com.gtnhrts.ui.core.settings.SettingsId.*;
import static com.gtnhrts.ui.screen.CommanderWidgets.*;
import static com.gtnhrts.ui.screen.SettingsRows.title;

final class SettingsOptions {
    private SettingsOptions() {}

    static void build(SettingsRows r, SettingsSectionId section, Consumer<String> toast) {
        switch (section) {
            case DISPLAY -> appearance(r);
            case ANIMATION -> world(r);
            case HUD -> hud(r);
            case CRAFT -> crafting(r, toast);
            case MOVEMENT -> movement(r);
            case CONTROLS -> BuilderPreferences.camera(r);
            case HELPERS -> {
                storageScope(r);
                r.heading(zhEn("合成归仓", "After crafting"));
                r.toggle(RETURN_BORROWED_TOOLS, true, () -> RtsConfig.returnBorrowedTools,
                        v -> { RtsConfig.returnBorrowedTools = v; RtsConfig.save(); });
                r.link(TOOL_RETURN_LIST, RtsConfig.toolReturnList, () ->
                        r.owner.edit(TOOL_RETURN_LIST, RtsConfig.toolReturnList, false, 2048, value -> {
                            var list = com.gtnhrts.production.execution.StorageReturnPolicy.normalize(value);
                            if (list == null) return zhEn("用逗号分隔 tools、模组名:物品名@数值 或 ore:矿辞名",
                                    "Separate tools, mod:item@meta or ore:tag with commas");
                            RtsConfig.toolReturnList = list;
                            RtsConfig.save();
                            return "";
                        }));
                r.toggle(STORE_BYPRODUCTS, true, () -> RtsConfig.storeByproducts,
                        v -> { RtsConfig.storeByproducts = v; RtsConfig.save(); });
                r.heading(zhEn("建造仓储", "Build storage"));
                BuilderPreferences.storage(r);
            }
            case SOUND -> BuilderPreferences.sound(r);
            case KEYS -> r.owner.services.keys(r);
            case AI -> r.owner.services.ai(r);
            case SERVER -> r.owner.services.server(r);
            case ABOUT -> r.owner.services.about(r);
        }
    }

    static StorageScopeSwitch storageState() {
        var mc = Minecraft.getMinecraft();
        if (mc == null || mc.thePlayer == null || mc.theWorld == null || mc.theWorld.provider == null
                || mc.thePlayer.dimension != mc.theWorld.provider.dimensionId) return StorageScopeSwitch.UNAVAILABLE;
        var rules = StorageAccessConfig.get();
        rules.ensureLoadedCurrent();
        var tasks = TaskManager.get();
        return new StorageScopeSwitch(mc.theWorld, rules.worldId(), rules.onlyListedStorage(),
                tasks.terminalBusy() || tasks.hasWorkspaceOperations());
    }

    private static void storageScope(SettingsRows r) {
        var state = storageState();
        r.heading(zhEn("当前世界", "Current world"));
        String disabled = !state.available() ? zhEn("进入世界后可设置", "Enter a world to change this setting")
                : state.busy() ? zhEn("任务结束后才能更改仓储范围", "Finish active tasks before changing storage access") : "";
        r.disabled(disabled);
        r.toggle(ONLY_LISTED_STORAGE, disabled.isEmpty() ? SettingsRows.hint(ONLY_LISTED_STORAGE) : disabled,
                false, state::enabled, desired -> changeStorageScope(r.owner, state, desired, false));
        r.disabled("");
    }

    private static void changeStorageScope(CommanderSettings owner, StorageScopeSwitch opened,
                                           boolean desired, boolean confirmed) {
        String message = switch (opened.change(storageState(), desired, confirmed, StorageAccessConfig.get()::setOnlyListedStorage)) {
            case CONFIRM -> {
                owner.confirm(zhEn("关闭只用指定仓储？", "Turn off designated storage only?"),
                        zhEn("关闭后，角色也能自动打开工作范围内其他允许访问的普通箱。黑名单仍然生效。",
                                "This also allows automatic access to other permitted chests in the work area. Blocked storage stays blocked."),
                        zhEn("确认关闭", "Turn off"), () -> changeStorageScope(owner, opened, false, true));
                yield null;
            }
            case ENABLED -> zhEn("已开启。未指定仓储时不会自动开普通箱。", "Enabled. No designated storage means no automatic chest access.");
            case DISABLED -> zhEn("已关闭。将按工作范围和黑名单使用仓储。", "Disabled. Work area and blocked storage rules still apply.");
            case BUSY -> zhEn("任务进行中，未更改仓储范围。", "Storage access unchanged while a task is active.");
            case STALE, UNAVAILABLE -> zhEn("世界或仓储设置已变化，请重试。", "World or storage settings changed. Try again.");
            case FAILED -> zhEn("保存失败，仓储范围未更改。", "Save failed. Storage access unchanged.");
        };
        if (message != null) {
            owner.invalidate();
            owner.message(message);
        }
    }

    private static void appearance(SettingsRows r) {
        var choices = new java.util.ArrayList<RtsTheme.ThemeDef>(RtsTheme.all());
        int presets = choices.size();
        for (var theme : RtsTheme.all()) {
            if (RtsTheme.hasCustomColors(theme.id)) choices.add(theme);
        }
        var labels = new String[choices.size()];
        int selected = 0;
        for (int i = 0; i < choices.size(); i++) {
            var theme = choices.get(i);
            boolean custom = i >= presets;
            labels[i] = theme.shortName() + (custom ? zhEn(" · 自定义", " · Custom") : "");
            if (theme == RtsTheme.active() && (!custom || RtsConfig.uiUsePaletteOverrides)) selected = i;
        }
        r.themeChoice(THEME, labels, selected, i -> {
            RtsConfig.uiUsePaletteOverrides = i >= presets;
            RtsTheme.select(choices.get(i).id);
        });
        BuilderPreferences.scale(r);
        r.choice(DENSITY, new String[]{zhEn("宽松","Roomy"),zhEn("标准","Standard"),zhEn("紧凑","Compact")},
                UiDensity.current().ordinal(), RtsConfig.DEFAULT_UI_DENSITY, i -> { RtsConfig.uiDensity = i; RtsConfig.save(); });
        r.heading(zhEn("布局","Layout"));
        if (RtsConfig.uiLayoutLocked) {
            if (RtsConfig.uiCommanderWidthPercent != 66 && r.query.isEmpty()) r.defaults.add(() -> {
                RtsConfig.uiCommanderWidthPercent = 66;
                RtsConfig.save();
            });
            r.link(PANEL_WIDTH,title(PANEL_WIDTH),zhEn("布局已锁定","Layout locked"),
                    RtsConfig.uiCommanderWidthPercent + "% · " + zhEn("解锁","Unlock"), () -> {
                        RtsConfig.uiLayoutLocked = false;
                        RtsConfig.save();
                        r.owner.changed();
                    });
        } else r.slider(PANEL_WIDTH,"",CommanderLayout.MIN_WIDTH_PERCENT,CommanderLayout.MAX_WIDTH_PERCENT,66,
                () -> RtsConfig.uiCommanderWidthPercent, value -> RtsConfig.uiCommanderWidthPercent = value, i -> i + "%");
        r.toggle(LAYOUT_LOCK,false,() -> RtsConfig.uiLayoutLocked, v -> { RtsConfig.uiLayoutLocked = v; RtsConfig.save(); });
        r.choice(COMBINED_TERMINAL,new String[]{zhEn("分开","Separate"),zhEn("合并","Combined")},
                RtsConfig.uiCombinedTerminal ? 1 : 0,0,i -> { RtsConfig.uiCombinedTerminal = i == 1; RtsConfig.save(); });
        r.toggle(NEI_SIDEBARS,true,() -> RtsConfig.uiShowNeiSidebars, v -> { RtsConfig.uiShowNeiSidebars = v; RtsConfig.save(); });
        r.toggle(BUILDER_NEI,false,() -> RtsConfig.uiShowBuilderNeiSidebars,
                v -> { RtsConfig.uiShowBuilderNeiSidebars = v; RtsConfig.save(); });
        r.toggle(UI_ANIMATIONS,Config.ENABLE_UI_ANIMATIONS.defaultValue(),Config::isUiAnimationsEnabled,Config::setUiAnimationsEnabled);
    }

    private static void world(SettingsRows r) {
        r.toggle(RENDER_PATH,true,() -> RtsConfig.renderPath,RtsUiApi.config()::setRenderPath);
        r.toggle(ACCESS_OVERLAY,true,() -> RtsConfig.showAccessOverlay,v -> { RtsConfig.showAccessOverlay = v; RtsConfig.save(); });
        BuilderPreferences.playerStatus(r);
        r.toggle(INVENTORY_BUTTON,true,Config::isInventoryRtsButtonEnabled,Config::setInventoryRtsButtonEnabled);
        r.toggle(PUZZLE_HINTS,true,() -> RtsConfig.puzzleHints,v -> { RtsConfig.puzzleHints = v; RtsConfig.save(); });
        r.heading(zhEn("放置与拆除","Building and demolition"));
        String[] modes = {zhEn("虚影","Ghost"),zhEn("线框","Wire"),zhEn("两者","Both"),zhEn("关","Off")};
        r.choice(PREVIEW_MODE,modes,SettingsUiReducer.effect(Config.isPlacementBlockGhostPreviewEnabled(),
                        Config.isPlacementWireframePreviewEnabled()),
                SettingsUiReducer.effect(Config.USE_BLOCK_GHOST_PREVIEW.defaultValue(),Config.USE_WIREFRAME_PREVIEW.defaultValue()),
                i -> {
                    Config.USE_BLOCK_GHOST_PREVIEW.set(SettingsUiReducer.ghost(i));
                    Config.USE_WIREFRAME_PREVIEW.set(SettingsUiReducer.wire(i));
                    Config.USE_WIREFRAME_PREVIEW.save();
                });
        int effect = SettingsUiReducer.effect(Config.isPlaceBlockGhostAnimationEnabled(),Config.isPlaceWireframeAnimationEnabled(),
                Config.isDestroyBlockGhostAnimationEnabled(),Config.isDestroyWireframeAnimationEnabled());
        r.choice(EFFECT_MODE,effect < 0 ? zhEn("自定义 · 选择后统一放置和拆除", "Mixed. Select to apply to both actions.")
                        : SettingsRows.hint(EFFECT_MODE),modes,effect,
                SettingsUiReducer.effect(Config.USE_PLACE_BLOCK_GHOST_ANIMATION.defaultValue(),
                        Config.USE_PLACE_WIREFRAME_ANIMATION.defaultValue()), i -> {
                    Config.USE_PLACE_BLOCK_GHOST_ANIMATION.set(SettingsUiReducer.ghost(i));
                    Config.USE_DESTROY_BLOCK_GHOST_ANIMATION.set(SettingsUiReducer.ghost(i));
                    Config.USE_PLACE_WIREFRAME_ANIMATION.set(SettingsUiReducer.wire(i));
                    Config.USE_DESTROY_WIREFRAME_ANIMATION.set(SettingsUiReducer.wire(i));
                    Config.USE_DESTROY_WIREFRAME_ANIMATION.save();
                });
        r.toggle(RANGE_DESTROY_SKELETON,true,Config::isRangeDestroySkeletonEnabled,Config::setRangeDestroySkeletonEnabled);
    }

    private static void movement(SettingsRows r) {
        var cfg = RtsUiApi.config();
        r.toggle(SPRINT,true,() -> RtsConfig.allowSprint,cfg::setAllowSprint);
        r.choice(MOVEMENT_STRATEGY, new String[]{zhEn("仅步行", "Walk only"), zhEn("智能飞行", "Smart flight"),
                        zhEn("优先飞行", "Prefer flight")}, RtsConfig.movementStrategy.ordinal(), 1,
                i -> cfg.setMovementStrategy(MovementStrategy.values()[i]));
        r.choice(FLIGHT_SAFETY, new String[]{zhEn("安全飞行", "Safe"), zhEn("激进飞行", "Aggressive")},
                RtsConfig.flightSafety.ordinal(), FlightSafety.SAFE.ordinal(), i -> cfg.setFlightSafety(FlightSafety.values()[i]));
        r.link(NO_FLY_ZONES, NoFlyZonePage.countLabel(), r.owner::openNoFlyZones);
        r.toggle(AUTO_CAMERA,false,() -> RtsConfig.automationCamera,cfg::setAutomationCamera);
        r.toggle(FREE_LOOK,false,() -> RtsConfig.freeLook,cfg::setFreeLook);
        r.heading(zhEn("途中的方块","Blocks along the route"));
        r.warning(true);
        r.toggle(PATH_BREAK,false,() -> RtsConfig.allowPathBreakBlocks,cfg::setAllowPathBreakBlocks);
        r.warning(false);
        r.toggle(PATH_PLACE,false,() -> RtsConfig.allowPathPlaceBlocks,cfg::setAllowPathPlaceBlocks);
        r.toggle(KEEP_MINING,false,() -> RtsConfig.continueMiningWhenFull,v -> { RtsConfig.continueMiningWhenFull = v; RtsConfig.save(); });
        r.toggle(AUTO_SLEEP,false,() -> RtsConfig.autoSleepAtNight,cfg::setAutoSleepAtNight);
    }

    private static void containers(SettingsRows r) {
        var modes = java.util.List.of("AUTO", "UFC", "METAL", "TANK");
        String selected = RtsConfig.preferredFluidContainer;
        String note = SettingsRows.hint(PREFERRED_FLUID_CONTAINER);
        if (!modes.contains(selected)) note = selected + " · " + note;
        r.choice(PREFERRED_FLUID_CONTAINER, note,
                new String[]{zhEn("自动", "Auto"), zhEn("通用单元", "UFC"),
                        zhEn("金属大单元", "Metal"), zhEn("便携缸", "Tank")},
                modes.indexOf(selected), 0, index -> {
                    RtsConfig.preferredFluidContainer = modes.get(index);
                    RtsConfig.save();
                });
        var mc = Minecraft.getMinecraft();
        if (mc == null || mc.thePlayer == null || mc.thePlayer.inventory == null) return;
        var seen = new java.util.HashSet<String>();
        for (var stack : mc.thePlayer.inventory.mainInventory) {
            if (stack == null || !ItemKeyAdapter.canSupplyMachineFluid(stack)
                    || !ItemKeyAdapter.isEmptyFluidContainer(stack) && !ItemKeyAdapter.isBulkFluidCarrier(stack)) continue;
            String id = ItemKeyAdapter.getCachedRegistryId(stack.getItem());
            if (id == null) continue;
            String model = id + "@" + stack.getItemDamage();
            if (!seen.add(model) || !model.equals(RtsConfig.normalizeFluidContainer(model))) continue;
            r.link(PREFERRED_FLUID_CONTAINER, stack.getDisplayName(), model,
                    selected.equals(model) ? zhEn("已选", "Selected") : zhEn("从背包选择", "Use from bag"), () -> {
                        RtsConfig.preferredFluidContainer = model;
                        RtsConfig.save();
                        r.owner.changed();
                    });
        }
    }

    private static void crafting(SettingsRows r, Consumer<String> toast) {
        r.heading(zhEn("样板与合成","Patterns and crafting"));
        r.choice(PATTERN_POLICY,
                new String[]{zhEn("仅样板", "Patterns only"), zhEn("样板优先", "Prefer patterns")},
                ProductionQueue.get().requiresPatterns() ? 0 : 1,
                0,
                i -> {
                    boolean required = i == 0;
                    if (ProductionQueue.get().requiresPatterns() == required) return;
                    RtsConfig.requirePatterns = required;
                    RtsConfig.save();
                    ProductionQueue.get().setRequirePatterns(required);
                    com.gtnhrts.api.ui.CraftingUiApi.get().requestQueuePreview();
                });
        containers(r);
        r.heading(zhEn("调度与记录", "Scheduling and recording"));
        String strategyMode = RtsConfig.normalizeSchedulingStrategy(RtsConfig.schedulingStrategy);
        int strategyIdx = RtsConfig.SCHEDULER_CONSTRAINT.equals(strategyMode) ? 1
                : (RtsConfig.SCHEDULER_ORTOOLS.equals(strategyMode) ? 2 : 0);
        r.choice(SCHEDULING_STRATEGY,
                new String[]{zhEn("启发式", "Heuristic"), zhEn("约束规划", "Constraint"), "OR-Tools"},
                strategyIdx,
                0,
                i -> {
                    RtsConfig.schedulingStrategy = switch (i) {
                        case 1 -> RtsConfig.SCHEDULER_CONSTRAINT;
                        case 2 -> RtsConfig.SCHEDULER_ORTOOLS;
                        default -> RtsConfig.SCHEDULER_HEURISTIC;
                    };
                    RtsConfig.save();
                });
        r.toggle(PRODUCTION_RECORDER, false,
                () -> RtsConfig.productionRecorderEnabled,
                v -> {
                    RtsConfig.productionRecorderEnabled = v;
                    RtsConfig.save();
                });
        r.heading(zhEn("工具补做","Replacement tools"));
        r.number(DURABILITY,RtsConfig.toolMinDurability,0,100,5,RtsUiApi.config()::setToolMinDurability);
        var queue = ProductionQueue.get();
        boolean any = false;
        for (var role : GtCraftTools.Role.values()) {
            String material = queue.toolPreferences().get(role);
            if (material == null) continue;
            any = true;
            String name = role.title() + " · " + ToolMaterialPicker.name(material);
            if (!r.accept(MATERIALS,name,title(MATERIALS))) continue;
            r.rows.add(Flow.row().size(r.width,36)
                    .child(r.k.action(r.width - 62,36,(w,h,o) -> {
                        if (o) rect(0,1,w,h - 2,5,r.p.hover);
                        text(name,10,0,w - 76,h,13,r.p.ink);
                        right(zhEn("更改","Change"),w - 62,0,58,h,13,r.p.accent);
                        if (o) r.k.tooltip(name);
                    }, mouse -> { if (mouse == 0) r.owner.chooseTool(role); }))
                    .child(r.k.action(62,36,(w,h,o) -> {
                        if (o) rect(0,1,w,h - 2,5,r.p.hover);
                        center(zhEn("清除","Clear"),0,0,w,h,13,r.p.ink);
                    }, mouse -> {
                        if (mouse != 0) return;
                        if (queue.setToolPreference(role,null)) r.owner.changed();
                        else toast.accept(zhEn("工具材料未保存，请重试", "Could not save this material. Try again."));
                    })));
        }
        if (!any) r.link(MATERIALS,"",null);
    }

    private static final int[] STYLES = {RtsDynamicIsland.STYLE_LIQUID_GLASS, RtsDynamicIsland.STYLE_PILL,
            RtsDynamicIsland.STYLE_COMPACT, RtsDynamicIsland.STYLE_BOUNCE, RtsDynamicIsland.STYLE_MUSIC_CAPSULE};

    private static void hud(SettingsRows r) {
        r.toggle(SHOW_HUD,zhEn("快捷键 ","Shortcut ") + SettingsServices.key(RtsKeyHandler.KEY_TOGGLE_HUD),
                true,() -> RtsConfig.showHud,RtsUiApi.config()::setShowHud);
        boolean enabled = RtsConfig.showHud;
        String reason = zhEn("需先开启任务浮窗","Enable the task HUD first");
        r.disabled(enabled ? "" : reason);
        String[] names = {zhEn("玻璃","Glass"),zhEn("经典","Classic"),zhEn("紧凑","Compact"),
                zhEn("回弹","Bounce"),zhEn("音乐","Music")};
        if (r.accept(HUD_STYLE, title(HUD_STYLE), String.join(" ",names))) {
            var row = Flow.row().size(r.width,58);
            for (int i = 0; i < STYLES.length; i++) {
                int index = i;
                row.child(r.k.action(r.width / 5,58,(w,h,o) -> {
                    var p = r.p;
                    boolean selected = RtsConfig.uiIslandStyle == STYLES[index];
                    CommanderSkin.tile(p,2,1,w - 4,h - 2,enabled && o,false);
                    if (selected) LiquidGlassRenderer.drawRoundedOutline(2,1,w - 4,h - 2,5,1,enabled ? p.accent : p.muted);
                    int width = Math.min(w - 14,index == 2 ? 36 : 58), x = (w - width) / 2;
                    int y = index == 3 ? 7 : 10;
                    rect(x,y,width,index == 2 ? 12 : 18,index == 0 ? 4 : 9,p.bg);
                    int color = enabled ? p.accent : p.muted;
                    if (index == 4) RtsIcons.draw(RtsIcons.Icon.MUSIC,x + 8,y + 9,10,color);
                    else rect(x + 4,y + (index == 2 ? 4 : 6),5,5,2,color);
                    rect(x + 12,y + (index == 2 ? 5 : 6),width - 18,2,1,p.ink);
                    if (index != 2) rect(x + 12,y + 11,(width - 18) / 2,2,1,color);
                    if (index == 3) rect(x + 6,y + 21,width - 12,2,1,p.border);
                    center(names[index],2,31,w - 4,23,11,enabled && selected ? p.accent : p.muted);
                    if (o) r.k.tooltip(enabled ? names[index] : reason);
                }, mouse -> {
                    if (enabled && mouse == 0) { MuoniumIslandBridge.setIslandStyle(STYLES[index]); r.owner.changed(); }
                }));
            }
            r.rows.add(row);
            if (RtsConfig.uiIslandStyle != STYLES[0] && r.query.isEmpty()) r.defaults.add(() -> MuoniumIslandBridge.setIslandStyle(STYLES[0]));
        }
        if (r.accept(HUD_PREVIEW, title(HUD_PREVIEW), "")) {
            boolean preview = enabled && r.owner.previewHud;
            r.link(HUD_PREVIEW,preview ? zhEn("收起","Hide") : "",() -> {
                r.owner.previewHud = !r.owner.previewHud;
                r.owner.invalidate();
            });
            if (preview) {
                var sample = new TaskHudPreview();
                r.rows.add(r.k.action(r.width, sample.height(), (w,h,o) -> sample.draw(w,h), null));
            }
        }
        r.heading(zhEn("空闲时显示","While idle"));
        r.toggle(HUD_ROTATE,true,() -> RtsConfig.uiIslandRotate,v -> { RtsConfig.uiIslandRotate = v; RtsConfig.save(); });
        if (enabled && !RtsConfig.uiIslandRotate) r.disabled(zhEn("需先开启空闲轮换","Enable idle rotation first"));
        r.toggle(HUD_FPS,true,() -> RtsConfig.uiIslandShowFps,v -> { RtsConfig.uiIslandShowFps = v; RtsConfig.save(); });
        r.toggle(HUD_PING,true,() -> RtsConfig.uiIslandShowPing,v -> { RtsConfig.uiIslandShowPing = v; RtsConfig.save(); });
        r.toggle(HUD_CLOCK,true,() -> RtsConfig.uiIslandShowClock,v -> { RtsConfig.uiIslandShowClock = v; RtsConfig.save(); });
        r.disabled("");
        r.heading(zhEn("建造提示","Building notifications"));
        BuilderPreferences.notifications(r);
    }
}
