package com.synsenetwork.sunflower.client.config;

import com.synsenetwork.sunflower.client.render.DeviceReport;
import com.synsenetwork.sunflower.client.render.SunflowerRenderer;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.FittingMultiLineTextWidget;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;

/** Shows a {@link DeviceReport}. Refresh makes a new one, and Copy leaves the player's folders out. */
final class DeviceReportScreen extends Screen {
    private static final int MAX_WIDTH = 520;
    private static final int SIDE_MARGIN = 16;
    private static final int TITLE_Y = 10;
    private static final int REPORT_Y = 26;
    private static final int BUTTON_HEIGHT = 20;
    private static final int BUTTON_GAP = 4;
    private static final int BUTTONS_FROM_BOTTOM = 30;
    private static final int REPORT_TO_BUTTONS = 9;
    private static final int TITLE_COLOR = 0xFFFFFFFF;

    private final Screen parent;
    private final SunflowerRenderer renderer;
    private DeviceReport report;

    DeviceReportScreen(Screen parent, SunflowerRenderer renderer) {
        super(Component.translatable("sunflower.config.device_report"));
        this.parent = parent;
        this.renderer = renderer;
    }

    @Override
    protected void init() {
        this.report = this.renderer.deviceReport();

        int width = Math.min(MAX_WIDTH, this.width - 2 * SIDE_MARGIN);
        int x = (this.width - width) / 2;
        int buttonY = this.height - BUTTONS_FROM_BOTTOM;
        int buttonWidth = (width - 2 * BUTTON_GAP) / 3;
        int buttonStep = buttonWidth + BUTTON_GAP;

        FittingMultiLineTextWidget body = this.addRenderableWidget(new FittingMultiLineTextWidget(
                x, REPORT_Y, width, buttonY - REPORT_TO_BUTTONS - REPORT_Y, this.report.text(), this.font));

        this.addRenderableWidget(Button.builder(Component.translatable("sunflower.report.copy"), button -> {
            this.minecraft.keyboardHandler.setClipboard(this.report.shareable());
            button.setMessage(Component.translatable("sunflower.report.copied"));
        }).bounds(x, buttonY, buttonWidth, BUTTON_HEIGHT).build());
        this.addRenderableWidget(Button.builder(Component.translatable("sunflower.report.refresh"), button -> {
            this.report = this.renderer.deviceReport();
            body.setMessage(this.report.text());
        }).bounds(x + buttonStep, buttonY, buttonWidth, BUTTON_HEIGHT).build());
        this.addRenderableWidget(Button.builder(CommonComponents.GUI_BACK, button -> this.onClose())
                .bounds(x + 2 * buttonStep, buttonY, buttonWidth, BUTTON_HEIGHT).build());
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
        super.extractRenderState(graphics, mouseX, mouseY, delta);
        graphics.centeredText(this.font, this.title, this.width / 2, TITLE_Y, TITLE_COLOR);
    }

    @Override
    public void onClose() {
        this.minecraft.gui.setScreen(this.parent);
    }
}
