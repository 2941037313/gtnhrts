package com.rtsforeman.legacy.building.topdown.client.screen.blueprint;

import com.rtsforeman.legacy.building.topdown.client.controller.ClientRtsController;
import com.rtsforeman.legacy.building.topdown.client.screen.panel.RtsWindowPanel;
import com.rtsforeman.legacy.building.topdown.client.input.overlay.LegacyGuiGraphics;
import com.rtsforeman.legacy.building.topdown.client.screen.standalone.BuilderScreen;
import com.rtsforeman.legacy.building.topdown.common.persist.PersistableProperty;
import com.rtsforeman.legacy.ui.kit.layout.BlueprintWindowLayout;
import com.rtsforeman.legacy.ui.core.blueprint.BlueprintMaterialUiState;
import com.rtsforeman.legacy.ui.core.blueprint.BlueprintUiAction;
import com.rtsforeman.legacy.ui.core.blueprint.BlueprintUiState;
import com.rtsforeman.legacy.building.topdown.platform.math.MathHelper;
import net.minecraft.util.IChatComponent;
import net.minecraft.util.ChatComponentTranslation;
import org.lwjgl.input.Keyboard;

import java.util.List;
import java.util.Collections;

/**
 * 蓝图材料详情的浮动窗口外壳。
 *
 * <p>当前选中的蓝图与材料统计仍归 {@link BlueprintPanel} 持有；本面板仅负责让详情弹窗具备
 * 标准 RTS 浮动窗口的层级（Z 序）、位置持久化与统一输入分发行为。
 */
public final class BlueprintMaterialWindowPanel extends RtsWindowPanel {
    private static final int DEFAULT_W = BlueprintWindowLayout.MATERIAL_W;
    private static final int DEFAULT_H = BlueprintWindowLayout.MATERIAL_H;
    private static final int MIN_W = 300;
    private static final int MIN_H = 208;

    @Override
    public void init(BuilderScreen screen, ClientRtsController controller) {
        super.init(screen, controller);
    }

    public void syncWithBlueprintState() {
        if (BlueprintUiStateAdapter.snapshot().materialWindowOpen) {
            if (!isOpen()) {
                setOpen(true);
                markBroughtToFront();
            }
        } else if (isOpen()) {
            setOpen(false);
        }
    }

    @Override
    protected void renderContent(LegacyGuiGraphics g, int mouseX, int mouseY, float partialTick) {
        BlueprintUiState state = BlueprintUiStateAdapter.snapshot(controller);
        if (!state.materialWindowOpen || state.materials.blueprintName.isEmpty()) {
            BlueprintUiStateAdapter.dispatch(BlueprintUiAction.simple(
                    BlueprintUiAction.Type.CLOSE_MATERIALS), controller);
            return;
        }
        int scroll = BlueprintMaterialDialog.renderCoreContent(g,
                net.minecraft.client.Minecraft.getMinecraft().fontRenderer, state.materials,
                contentX(), contentY(), contentWidth(), contentHeight(),
                mouseX, mouseY, state.materialScroll);
        if (scroll != state.materialScroll) {
            BlueprintUiStateAdapter.dispatch(BlueprintUiAction.vector(
                    BlueprintUiAction.Type.SCROLL_MATERIALS, 0, scroll - state.materialScroll, 0), controller);
        }
    }

    @Override
    protected void handleContentClick(double mouseX, double mouseY, int button) {
        // 材料窗口仅供查看；窗口内点击只负责将焦点保持在当前窗口，
        // 并阻止事件穿透到世界或镜头控制。
    }

    @Override
    protected boolean handleContentScroll(double mouseX, double mouseY, double scrollX, double scrollY) {
        BlueprintUiState state = BlueprintUiStateAdapter.snapshot(controller);
        if (!state.materialWindowOpen) {
            return true;
        }
        int next = BlueprintMaterialDialog.scrolledCore(
                state.materialScroll, scrollY, state.materials, contentWidth(), contentHeight());
        BlueprintUiStateAdapter.dispatch(BlueprintUiAction.vector(
                BlueprintUiAction.Type.SCROLL_MATERIALS, 0, next - state.materialScroll, 0), controller);
        return true;
    }

    @Override
    protected boolean handleWindowKeyPressed(int keyCode, int scanCode, int modifiers) {
        if (keyCode == Keyboard.KEY_RETURN || keyCode == Keyboard.KEY_NUMPADENTER) {
            BlueprintUiStateAdapter.dispatch(BlueprintUiAction.simple(
                    BlueprintUiAction.Type.CLOSE_MATERIALS), controller);
            setOpen(false);
            return true;
        }
        return true;
    }

    @Override
    protected void onClose() {
        if (BlueprintUiStateAdapter.snapshot().materialWindowOpen) {
            BlueprintUiStateAdapter.dispatch(BlueprintUiAction.simple(
                    BlueprintUiAction.Type.CLOSE_MATERIALS), controller);
        }
    }

    @Override
    protected IChatComponent getTitle() {
        return new ChatComponentTranslation("screen.rtsbuilding.blueprints.details_title");
    }

    @Override
    protected int getDefaultWidth() {
        return DEFAULT_W;
    }

    @Override
    protected int getDefaultHeight() {
        return DEFAULT_H;
    }

    @Override
    protected int getMinWindowWidth() {
        return MIN_W;
    }

    @Override
    protected int getMinWindowHeight() {
        return MIN_H;
    }

    @Override
    protected void computeDefaultPosition() {
        this.windowX = Math.max(8, (this.screen.width - this.windowWidth) / 2);
        this.windowY = MathHelper.clamp((this.screen.height - this.windowHeight) / 2,
                24, Math.max(24, this.screen.height - this.windowHeight - 8));
    }

    private final List<PersistableProperty> properties = Collections.singletonList(
            PersistableProperty.bounds("blueprint_materials", this)
    );

    @Override
    public List<PersistableProperty> persistableProperties() {
        return properties;
    }
}
