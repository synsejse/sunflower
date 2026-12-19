package com.synsenetwork.sunflower.client.config;

import com.synsenetwork.sunflower.client.render.DeviceReport;
import com.synsenetwork.sunflower.client.render.SunflowerRenderer;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.FittingMultiLineTextWidget;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;

final class DeviceReportScreen extends Screen {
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
        int half = Math.min(260, this.width / 2 - 16);
        int x = this.width / 2 - half;
        int buttonWidth = (2 * half - 8) / 3;
        var body = this.addRenderableWidget(new FittingMultiLineTextWidget(
                x, 26, half * 2, this.height - 65, this.report.text(), this.font));
        this.addRenderableWidget(Button.builder(Component.translatable("sunflower.report.copy"), button -> {
            this.minecraft.keyboardHandler.setClipboard(this.report.shareable());
            button.setMessage(Component.translatable("sunflower.report.copied"));
        }).bounds(x, this.height - 30, buttonWidth, 20).build());
        this.addRenderableWidget(Button.builder(Component.translatable("sunflower.report.refresh"), button -> {
            this.report = this.renderer.deviceReport();
            body.setMessage(this.report.text());
        }).bounds(x + buttonWidth + 4, this.height - 30, buttonWidth, 20).build());
        this.addRenderableWidget(Button.builder(CommonComponents.GUI_BACK, button -> this.onClose())
                .bounds(x + (buttonWidth + 4) * 2, this.height - 30, buttonWidth, 20).build());
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
        super.extractRenderState(graphics, mouseX, mouseY, delta);
        graphics.centeredText(this.font, this.title, this.width / 2, 10, 0xFFFFFFFF);
    }

    @Override
    public void onClose() {
        this.minecraft.gui.setScreen(this.parent);
    }
}
