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

/** Saves the settings under a name, loads them again, and passes them through the clipboard as text. */
final class ProfileScreen extends Screen {
    private static final int MAX_HALF_WIDTH = 150;
    private static final int SIDE_MARGIN = 12;
    private static final int ROW_HEIGHT = 20;
    private static final int ROW_STEP = 24;
    private static final int COLUMN_GAP = 4;
    private static final int BACK_WIDTH = 150;
    private static final int MAX_NAME_LENGTH = 32;

    // From the middle of the screen: the title, the name, two rows of buttons, the status and Back.
    private static final int TITLE_Y = -73;
    private static final int NAME_Y = -49;
    private static final int BUTTONS_Y = -23;
    private static final int STATUS_Y = 31;
    private static final int BACK_Y = 50;
    private static final int TITLE_COLOR = 0xFFFFFFFF;
    private static final int STATUS_COLOR = 0xFFDDDDDD;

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
        try {
            this.saved = this.profiles.names();
        } catch (IOException e) {
            this.status = Component.translatable("sunflower.profiles.failed");
        }

        int middleX = this.width / 2;
        int middleY = this.height / 2;
        int half = Math.min(MAX_HALF_WIDTH, middleX - SIDE_MARGIN);
        int left = middleX - half;
        int right = middleX + COLUMN_GAP / 2;
        int columnWidth = half - COLUMN_GAP / 2;

        // The arrows step through the saved names, so that one loads without typing it.
        int nameY = middleY + NAME_Y;
        int nameInset = ROW_HEIGHT + COLUMN_GAP;
        this.addRenderableWidget(Button.builder(Component.literal("<"), button -> this.select(-1))
                .tooltip(Tooltip.create(Component.translatable("sunflower.profiles.previous")))
                .bounds(left, nameY, ROW_HEIGHT, ROW_HEIGHT).build());
        this.addRenderableWidget(Button.builder(Component.literal(">"), button -> this.select(1))
                .tooltip(Tooltip.create(Component.translatable("sunflower.profiles.next")))
                .bounds(middleX + half - ROW_HEIGHT, nameY, ROW_HEIGHT, ROW_HEIGHT).build());
        this.name = this.addRenderableWidget(new EditBox(this.font, left + nameInset, nameY,
                2 * (half - nameInset), ROW_HEIGHT, this.name, Component.translatable("sunflower.profiles.name")));
        this.name.setMaxLength(MAX_NAME_LENGTH);
        this.name.setHint(Component.translatable("sunflower.profiles.name"));
        this.name.setResponder(value -> this.status = Component.translatable("sunflower.profiles.hint"));

        int filesY = middleY + BUTTONS_Y;
        this.addRenderableWidget(Button.builder(
                        Component.translatable("sunflower.profiles.save"), button -> this.save())
                .bounds(left, filesY, columnWidth, ROW_HEIGHT).build());
        this.addRenderableWidget(Button.builder(
                        Component.translatable("sunflower.profiles.load"), button -> this.load(false))
                .bounds(right, filesY, columnWidth, ROW_HEIGHT).build());

        int clipboardY = filesY + ROW_STEP;
        this.addRenderableWidget(Button.builder(Component.translatable("sunflower.profiles.export"), button -> {
            this.minecraft.keyboardHandler.setClipboard(this.profiles.exportSettings());
            this.status = Component.translatable("sunflower.profiles.copied");
        }).bounds(left, clipboardY, columnWidth, ROW_HEIGHT).build());
        this.addRenderableWidget(Button.builder(
                        Component.translatable("sunflower.profiles.import"), button -> this.load(true))
                .bounds(right, clipboardY, columnWidth, ROW_HEIGHT).build());

        this.addRenderableWidget(Button.builder(CommonComponents.GUI_BACK, button -> this.onClose())
                .bounds(middleX - BACK_WIDTH / 2, middleY + BACK_Y, BACK_WIDTH, ROW_HEIGHT).build());
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
        super.extractRenderState(graphics, mouseX, mouseY, delta);
        graphics.centeredText(this.font, this.title, this.width / 2, this.height / 2 + TITLE_Y, TITLE_COLOR);
        graphics.centeredText(this.font, this.status, this.width / 2, this.height / 2 + STATUS_Y, STATUS_COLOR);
    }

    @Override
    public void onClose() {
        this.minecraft.gui.setScreen(this.parent);
    }

    private void select(int step) {
        if (this.saved.isEmpty()) {
            return;
        }

        // A name that is not saved is before the first one, so going back from it gives the last.
        int index = this.saved.indexOf(this.name.getValue());
        boolean wrapsToLast = index == -1 && step < 0;
        int next = wrapsToLast ? this.saved.size() - 1 : Math.floorMod(index + step, this.saved.size());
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
}
