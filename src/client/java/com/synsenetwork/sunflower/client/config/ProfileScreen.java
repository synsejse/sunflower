package com.synsenetwork.sunflower.client.config;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;

import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.util.List;

final class ProfileScreen extends Screen {
    private final Screen parent;
    private final SettingsProfiles profiles;
    private EditBox name;
    private List<String> saved = List.of();
    private Component status = Component.translatable("sunflower.profiles.hint");

    ProfileScreen(Screen parent, SettingsProfiles profiles) {
        super(Component.translatable("sunflower.config.profiles"));
        this.parent = parent;
        this.profiles = profiles;
    }

    @Override
    protected void init() {
        int x = this.width / 2;
        int y = this.height / 2 - 49;
        int half = Math.min(150, x - 12);
        try {
            this.saved = this.profiles.names();
        } catch (IOException e) {
            this.status = Component.translatable("sunflower.profiles.failed");
        }
        this.addRenderableWidget(Button.builder(Component.literal("<"), button -> this.select(-1))
                .tooltip(Tooltip.create(Component.translatable("sunflower.profiles.previous")))
                .bounds(x - half, y, 20, 20).build());
        this.addRenderableWidget(Button.builder(Component.literal(">"), button -> this.select(1))
                .tooltip(Tooltip.create(Component.translatable("sunflower.profiles.next")))
                .bounds(x + half - 20, y, 20, 20).build());
        this.name = this.addRenderableWidget(new EditBox(this.font, x - half + 24, y, half * 2 - 48, 20,
                this.name, Component.translatable("sunflower.profiles.name")));
        this.name.setMaxLength(32);
        this.name.setHint(Component.translatable("sunflower.profiles.name"));
        this.name.setResponder(value -> this.status = Component.translatable("sunflower.profiles.hint"));
        this.addRenderableWidget(Button.builder(Component.translatable("sunflower.profiles.save"), button -> this.save())
                .bounds(x - half, y + 26, half - 2, 20).build());
        this.addRenderableWidget(Button.builder(Component.translatable("sunflower.profiles.load"), button -> this.load(false))
                .bounds(x + 2, y + 26, half - 2, 20).build());
        this.addRenderableWidget(Button.builder(Component.translatable("sunflower.profiles.export"), button -> {
            this.minecraft.keyboardHandler.setClipboard(this.profiles.exportSettings());
            this.status = Component.translatable("sunflower.profiles.copied");
        }).bounds(x - half, y + 50, half - 2, 20).build());
        this.addRenderableWidget(Button.builder(Component.translatable("sunflower.profiles.import"), button -> this.load(true))
                .bounds(x + 2, y + 50, half - 2, 20).build());
        this.addRenderableWidget(Button.builder(CommonComponents.GUI_BACK, button -> this.onClose())
                .bounds(x - 75, y + 99, 150, 20).build());
    }

    private void select(int step) {
        if (this.saved.isEmpty()) {
            return;
        }
        int index = this.saved.indexOf(this.name.getValue());
        int next = index == -1 && step < 0 ? this.saved.size() - 1 : Math.floorMod(index + step, this.saved.size());
        this.name.setValue(this.saved.get(next));
    }

    private void save() {
        try {
            this.profiles.save(this.name.getValue().strip());
            this.saved = this.profiles.names();
            this.status = Component.translatable("sunflower.profiles.saved");
        } catch (FileAlreadyExistsException e) {
            this.status = Component.translatable("sunflower.profiles.exists");
        } catch (IllegalArgumentException e) {
            this.status = Component.translatable("sunflower.profiles.name_hint");
        } catch (IOException e) {
            this.status = Component.translatable("sunflower.profiles.failed");
        }
    }

    private void load(boolean clipboard) {
        try {
            if (clipboard) {
                this.profiles.apply(this.minecraft.keyboardHandler.getClipboard());
            } else {
                this.profiles.load(this.name.getValue().strip());
            }
            this.onClose();
        } catch (IllegalArgumentException e) {
            this.status = Component.translatable("sunflower.profiles.invalid");
        } catch (IOException e) {
            this.status = Component.translatable("sunflower.profiles.failed");
        }
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
        super.extractRenderState(graphics, mouseX, mouseY, delta);
        graphics.centeredText(this.font, this.title, this.width / 2, this.height / 2 - 73, 0xFFFFFFFF);
        graphics.centeredText(this.font, this.status, this.width / 2, this.height / 2 + 31, 0xFFDDDDDD);
    }

    @Override
    public void onClose() {
        this.minecraft.gui.setScreen(this.parent);
    }
}
