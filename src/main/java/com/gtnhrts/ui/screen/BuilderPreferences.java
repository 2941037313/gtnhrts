package com.gtnhrts.ui.screen;

import com.gtnhrts.building.topdown.Config;
import com.gtnhrts.building.topdown.client.bootstrap.ClientKeyMappings;
import com.gtnhrts.building.topdown.client.controller.ClientRtsController;
import com.gtnhrts.building.topdown.client.screen.standalone.BuilderScreen;
import com.gtnhrts.building.topdown.client.service.CameraSensitivitySettings;
import com.gtnhrts.building.topdown.common.persist.RtsClientUiStateStore;
import com.gtnhrts.building.topdown.compat.bd.RtsBdCompat;
import com.gtnhrts.ui.core.settings.SettingsId;
import com.gtnhrts.ui.glass.UiScaleFrame;
import net.minecraft.client.Minecraft;

import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.DoubleConsumer;
import java.util.function.IntConsumer;
import java.util.function.IntSupplier;

import static com.gtnhrts.client.RtsI18n.zhEn;
import static com.gtnhrts.ui.core.settings.SettingsId.*;

/** Write just the edited preference. Applying an entire builder snapshot here would reset live selections. */
final class BuilderPreferences {
    private BuilderPreferences() {}

    private static BuilderScreen screen() {
        var mc = Minecraft.getMinecraft();
        return mc != null && mc.currentScreen instanceof BuilderScreen builder ? builder : null;
    }

    private static void flag(SettingsRows r, SettingsId id, boolean def, BooleanSupplier get,
                             Consumer<Boolean> set, Consumer<BuilderScreen> toggle) {
        r.toggle(id,def,get,v -> {
            if (get.getAsBoolean() == v) return;
            var screen = screen();
            if (screen != null) toggle.accept(screen);
            else set.accept(v);
            RtsClientUiStateStore.cache().flushIfDirty();
        });
    }

    private static void preference(SettingsRows r, SettingsId id, boolean def, BooleanSupplier get,
                                   Consumer<Boolean> store, Consumer<Boolean> apply) {
        r.toggle(id,def,get,v -> {
            apply.accept(v);
            store.accept(v);
            RtsClientUiStateStore.cache().flush();
        });
    }

    private static void sensitivity(SettingsRows r, SettingsId id, String key, IntSupplier get,
                                    IntConsumer save, DoubleConsumer apply) {
        int last = CameraSensitivitySettings.count() - 1;
        r.slider(id,key,0,last,2,() -> {
            int index = get.getAsInt();
            if (index < 0) index = RtsClientUiStateStore.load().camera.inputSensitivityIndex;
            return Math.max(0, Math.min(last,index));
        }, v -> {
            save.accept(v);
            apply.accept(v / (double)last);
            RtsClientUiStateStore.cache().markDirty();
        },CameraSensitivitySettings::label);
    }

    static void scale(SettingsRows r) {
        // The persisted builder value ranges from 1x to 4x in half steps. 2x is the automatic size.
        r.stepper(UI_SCALE, (int) Math.round(UiScaleFrame.preferredScale() * 2), 2, 8, 4, step -> {
            var builder = screen();
            double value = step * .5;
            if (builder != null) builder.adjustRtsGuiScale(value - builder.getRtsGuiScale());
            else RtsClientUiStateStore.load().camera.rtsGuiScale = value;
            UiScaleFrame.setPreferredScale(value);
            RtsClientUiStateStore.cache().flush();
        }, step -> step * 25 + "%", false);
    }

    static void playerStatus(SettingsRows r) {
        var overlay = RtsClientUiStateStore.load().overlay;
        preference(r,PLAYER_STATUS_OVERLAY,true,() -> overlay.playerStatusOverlayEnabled,
                v -> overlay.playerStatusOverlayEnabled = v,ClientRtsController.get()::setPlayerStatusOverlayEnabled);
    }

    static void camera(SettingsRows r) {
        var state = RtsClientUiStateStore.load();
        var cam = state.camera;
        var c = ClientRtsController.get();
        var input = Minecraft.getMinecraft().gameSettings;
        r.heading(zhEn("镜头","Camera"));
        sensitivity(r,PAN_DRAG_SENSITIVITY,SettingsServices.key(ClientKeyMappings.CAMERA_PAN_DRAG),
                () -> cam.panDragSensitivityIndex,v -> cam.panDragSensitivityIndex = v,c::setPanDragSensitivityByFraction);
        sensitivity(r,ROTATE_VIEW_SENSITIVITY,SettingsServices.key(ClientKeyMappings.CAMERA_ROTATE_DRAG),
                () -> cam.rotateViewSensitivityIndex,v -> cam.rotateViewSensitivityIndex = v,c::setRotateViewSensitivityByFraction);
        sensitivity(r,KEYBOARD_MOVE_SENSITIVITY,String.join(" / ",SettingsServices.key(input.keyBindForward),
                        SettingsServices.key(input.keyBindLeft),SettingsServices.key(input.keyBindBack),SettingsServices.key(input.keyBindRight)),
                () -> cam.keyboardMoveSensitivityIndex,v -> cam.keyboardMoveSensitivityIndex = v,c::setKeyboardMoveSensitivityByFraction);
        sensitivity(r,WHEEL_ZOOM_SENSITIVITY,zhEn("鼠标滚轮","Mouse wheel"),
                () -> cam.wheelZoomSensitivityIndex,v -> cam.wheelZoomSensitivityIndex = v,c::setWheelZoomSensitivityByFraction);
        preference(r,INVERT_PAN_X,false,() -> cam.invertPanDragX,v -> cam.invertPanDragX = v,c::setInvertPanDragX);
        preference(r,INVERT_PAN_Y,false,() -> cam.invertPanDragY,v -> cam.invertPanDragY = v,c::setInvertPanDragY);
        preference(r,START_CAMERA_AT_HEAD,false,() -> cam.startCameraAtPlayerHead,
                v -> cam.startCameraAtPlayerHead = v,c::setStartCameraAtPlayerHead);
        preference(r,SMOOTH_CAMERA,true,() -> cam.smoothCamera,v -> cam.smoothCamera = v,c::setSmoothCamera);
        r.heading(zhEn("安全","Safety"));
        r.toggle(KEYBOARD_BATCH_CONFIRM,SettingsRows.hint(KEYBOARD_BATCH_CONFIRM) + " · "
                        + SettingsServices.key(ClientKeyMappings.CONFIRM_BATCH_PLACE) + " / "
                        + SettingsServices.key(ClientKeyMappings.CONFIRM_BATCH_DESTROY),
                Config.REQUIRE_KEYBOARD_BATCH_CONFIRM.defaultValue(),Config::isKeyboardBatchConfirmEnabled,Config::setKeyboardBatchConfirmEnabled);
        preference(r,DAMAGE_AUTO_RETURN,true,() -> state.combat.damageAutoReturnEnabled,
                v -> state.combat.damageAutoReturnEnabled = v,c::setDamageAutoReturnEnabled);
        preference(r,TOOL_PROTECTION,true,() -> state.combat.toolProtectionEnabled,
                v -> state.combat.toolProtectionEnabled = v,c::setToolProtectionEnabled);
    }

    static void notifications(SettingsRows r) {
        flag(r,SHOW_STORAGE_READY_POPUP,true,RtsClientUiStateStore::isShowStorageReadyPopupEnabled,
                RtsClientUiStateStore::setShowStorageReadyPopupEnabled,BuilderScreen::toggleShowStorageReadyPopup);
        flag(r,SHOW_WORKFLOW_PANEL,false,RtsClientUiStateStore::isShowWorkflowPanelEnabled,
                RtsClientUiStateStore::setShowWorkflowPanelEnabled,BuilderScreen::toggleShowWorkflowPanelEnabled);
    }

    static void storage(SettingsRows r) {
        var state = RtsClientUiStateStore.load();
        flag(r,CONTAINER_OVERLAY,false,RtsClientUiStateStore::isContainerOverlayEnabled,
                RtsClientUiStateStore::setContainerOverlayEnabled,BuilderScreen::toggleContainerOverlayEnabled);
        if (!state.overlay.containerOverlayEnabled) r.disabled(zhEn("需先开启容器 RTS 按钮","Enable container RTS buttons first"));
        flag(r,SHIFT_IMPORT,false,RtsClientUiStateStore::isOverlayShiftImportEnabled,
                RtsClientUiStateStore::setOverlayShiftImportEnabled,BuilderScreen::toggleOverlayShiftImportEnabled);
        r.disabled("");
        flag(r,STORAGE_AUTO_REFRESH,true,RtsClientUiStateStore::isStorageAutoRefreshEnabled,
                RtsClientUiStateStore::setStorageAutoRefreshEnabled,BuilderScreen::toggleStorageAutoRefreshEnabled);
        flag(r,STORAGE_REFRESH_QUIET,false,RtsClientUiStateStore::isStorageRefreshQuietEnabled,
                RtsClientUiStateStore::setStorageRefreshQuietEnabled,BuilderScreen::toggleStorageRefreshQuietEnabled);
        preference(r,PLACED_RECOVERY,false,() -> state.debug.allowPlacedBlockRecovery,
                v -> state.debug.allowPlacedBlockRecovery = v,ClientRtsController.get()::setAllowPlacedBlockRecovery);
        var c = ClientRtsController.get();
        // These two preferences belong to the server-side storage session, never to the local config.
        boolean connected = Minecraft.getMinecraft().thePlayer != null && c.hasStoragePageSnapshot();
        if (!connected) {
            r.disabled(zhEn("请在游戏中先打开建造储存","Open build storage in a world first"));
            r.readOnly(true);
        }
        r.toggle(AUTO_STORE,true,c::isAutoStoreMinedDrops,c::setAutoStoreMinedDrops);
        if (RtsBdCompat.isAvailable()) r.toggle(BD_NETWORK,true,c::isBdNetworkEnabled,c::setBdNetworkEnabled);
        r.readOnly(false);
        r.disabled("");
    }

    static void sound(SettingsRows r) {
        var state = RtsClientUiStateStore.load();
        r.toggle(RTS_SOUNDS,true,RtsClientUiStateStore::isRtsSoundsEnabled,v -> {
            RtsClientUiStateStore.setRtsSoundsEnabled(v);
            RtsClientUiStateStore.cache().flushIfDirty();
        });
        if (!RtsClientUiStateStore.isRtsSoundsEnabled()) r.disabled(zhEn("需先开启 GTNH RTS 音效","Enable GTNH RTS sounds first"));
        r.toggle(PLACEMENT_SOUNDS,true,RtsClientUiStateStore::isRtsPlacementSoundsEnabled,v -> {
            RtsClientUiStateStore.setRtsPlacementSoundsEnabled(v);
            RtsClientUiStateStore.cache().flushIfDirty();
        });
        r.toggle(BREAK_SOUNDS,true,RtsClientUiStateStore::isRtsBreakSoundsEnabled,v -> {
            RtsClientUiStateStore.setRtsBreakSoundsEnabled(v);
            RtsClientUiStateStore.cache().flushIfDirty();
        });
        preference(r,DAMAGE_SOUND,true,() -> state.combat.damageSoundEnabled,v -> state.combat.damageSoundEnabled = v,
                ClientRtsController.get()::setDamageSoundEnabled);
        r.number(BLOCK_SOUNDS_PER_TICK,RtsClientUiStateStore.getRtsBlockSoundsPerTick(),1,16,8,v -> {
            RtsClientUiStateStore.setRtsBlockSoundsPerTick(v);
            RtsClientUiStateStore.cache().flushIfDirty();
        });
        r.disabled("");
    }
}
