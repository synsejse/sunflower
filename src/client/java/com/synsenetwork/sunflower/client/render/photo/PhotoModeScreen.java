package com.synsenetwork.sunflower.client.render.photo;

import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.blaze3d.platform.Window;
import com.synsenetwork.sunflower.client.render.photo.PhotoCamera.Move;
import net.minecraft.client.Options;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.util.Util;
import net.minecraft.world.level.MoonPhase;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.Locale;
import java.util.function.DoubleConsumer;
import java.util.function.DoubleFunction;
import java.util.function.DoubleSupplier;

/** The controls of the {@link PhotoMode}: a panel over the picture, the camera's keys and the mouse. */
final class PhotoModeScreen extends Screen {
    private enum Tab {
        CAMERA, PLAYER, WORLD, PICTURE;

        private Component title() {
            return Component.translatable("sunflower.photo.tab." + this.name().toLowerCase(Locale.ROOT));
        }
    }

    /**
     * What a slider can set.
     *
     * @param bend how much finer the slider is at the low end: 1 for the same everywhere, more for finer
     */
    private record Range(double min, double max, double step, double bend) {
        double valueAt(double position) {
            double value = this.min + (this.max - this.min) * Math.pow(position, this.bend);
            return Math.clamp(Math.round(value / this.step) * this.step, this.min, this.max);
        }

        double positionOf(double value) {
            double share = (value - this.min) / (this.max - this.min);
            return Math.pow(Math.clamp(share, 0, 1), 1 / this.bend);
        }
    }

    private static final Identifier PANEL_SPRITE = Identifier.withDefaultNamespace("popup/background");
    private static final int PANEL_WIDTH = 200;
    private static final int PANEL_MARGIN = 6;
    private static final int PADDING = 9;
    private static final int CONTENT_WIDTH = PANEL_WIDTH - 2 * PADDING;
    private static final int WIDGET_HEIGHT = 20;
    private static final int ROW_STEP = 22;
    private static final int GAP = 4;

    // From the top of the panel.
    private static final int TITLE_Y = 9;
    private static final int TABS_Y = 22;
    private static final int ROWS_Y = 48;
    private static final int MAX_ROWS = 5;
    private static final int PHOTO_Y = ROWS_Y + MAX_ROWS * ROW_STEP + GAP;
    private static final int BOTTOM_Y = PHOTO_Y + ROW_STEP;
    private static final int PANEL_HEIGHT = BOTTOM_Y + WIDGET_HEIGHT + PADDING;

    private static final int TEXT_X = 8;
    private static final int LINE_HEIGHT = 11;
    private static final int TITLE_COLOR = 0xFFFFFFFF;
    private static final int HINT_COLOR = 0xFFC8C8C8;
    /** Of the lines that help to compose a picture, by the rule of thirds. */
    private static final int GRID_PARTS = 3;
    private static final int GRID_COLOR = 0x80FFFFFF;
    /** How long to say what has become of a photo. */
    private static final long MESSAGE_MS = 6000;

    private static final Range FIELD_OF_VIEW = new Range(5, 120, 1, 1);
    private static final Range ROLL = new Range(-180, 180, 1, 1);
    private static final Range APERTURE = new Range(0, 100, 0.5, 2);
    private static final Range FOCUS_DISTANCE =
            new Range(PhotoMode.MIN_FOCUS_DISTANCE, PhotoMode.MAX_FOCUS_DISTANCE, 0.05, 3);
    private static final Range TURN = new Range(-180, 180, 1, 1);
    private static final Range MINUTES = new Range(0, PhotoSky.DAY_MINUTES - 5, 5, 1);
    private static final Range MOON = new Range(0, MoonPhase.COUNT - 1, 1, 1);
    private static final Range WEATHER = new Range(0, PhotoSky.MAX_WEATHER, 0.01, 1);
    private static final Range WETNESS = new Range(0, 1, 0.01, 1);
    private static final Range EXPOSURE = new Range(-4, 4, 0.1, 1);
    private static final Range CONTRAST = new Range(0.5, 2, 0.01, 1);
    private static final Range SATURATION = new Range(0, 2, 0.01, 1);
    private static final Range WARMTH = new Range(-1, 1, 0.01, 1);
    private static final Range VIGNETTE = new Range(0, 2, 0.01, 1);

    /** Four times the pixels already take over half a gigabyte when a photo is saved in a window of 2560×1440. */
    private static final List<Integer> PHOTO_SCALES = List.of(1, 2);

    /** How much of the field of view is left after a step of the mouse wheel. */
    private static final double ZOOM_STEP = 0.95;
    /** Vanilla's, of mouse movement to degrees with the sensitivity at 100 %. */
    private static final double DEGREES_PER_PIXEL = 8 * 0.15;
    /** As vanilla's sensitivity is meant for this field of view. */
    private static final double USUAL_FIELD_OF_VIEW = 70;
    /** A click that moves the mouse no more than this, in GUI pixels, doesn't turn the camera but focuses. */
    private static final double MAX_CLICK_DISTANCE = 2;
    private static final int LEFT_BUTTON = 1;

    private final PhotoMode photoMode;
    private Tab tab = Tab.CAMERA;
    private boolean showsPanel = true;
    private boolean showsGrid;
    /** As the controls were made. The game only pauses once the screen is open. */
    private boolean wasFrozen;
    /** Whether the mouse, held down outside of the panel, turns the camera. */
    private boolean turns;
    private double draggedDistance;
    private @Nullable Component message;
    private long messageMs;

    PhotoModeScreen(PhotoMode photoMode) {
        super(Component.translatable("sunflower.photo.title"));
        this.photoMode = photoMode;
    }

    @Override
    public void added() {
        this.photoMode.enter(this.minecraft);
    }

    @Override
    protected void init() {
        this.wasFrozen = this.photoMode.isWorldFrozen(this.minecraft);
        if (!this.showsPanel) {
            return;
        }

        int left = this.panelX() + PADDING;
        int top = this.panelY();
        Tab[] tabs = Tab.values();
        int tabWidth = (CONTENT_WIDTH - (tabs.length - 1) * GAP) / tabs.length;
        for (Tab tab : tabs) {
            Button button = Button.builder(tab.title(), pressed -> this.select(tab))
                    .bounds(left + tab.ordinal() * (tabWidth + GAP), top + TABS_Y, tabWidth, WIDGET_HEIGHT).build();
            button.active = tab != this.tab;
            this.addRenderableWidget(button);
        }

        switch (this.tab) {
            case CAMERA -> this.addCameraRows(left, top + ROWS_Y);
            case PLAYER -> this.addPlayerRows(left, top + ROWS_Y);
            case WORLD -> this.addWorldRows(left, top + ROWS_Y);
            case PICTURE -> this.addPictureRows(left, top + ROWS_Y);
        }

        this.addRenderableWidget(Button.builder(
                        Component.translatable("sunflower.photo.take"), button -> this.takePhoto())
                .bounds(left, top + PHOTO_Y, CONTENT_WIDTH, WIDGET_HEIGHT).build());
        int halfWidth = (CONTENT_WIDTH - GAP) / 2;
        this.addRenderableWidget(Button.builder(Component.translatable("sunflower.photo.reset"), button -> {
            this.photoMode.resetSettings(this.minecraft);
            this.rebuildWidgets();
        }).bounds(left, top + BOTTOM_Y, halfWidth, WIDGET_HEIGHT).build());
        this.addRenderableWidget(Button.builder(CommonComponents.GUI_DONE, button -> this.onClose())
                .bounds(left + halfWidth + GAP, top + BOTTOM_Y, halfWidth, WIDGET_HEIGHT).build());
    }

    @Override
    public void tick() {
        if (this.photoMode.isWorldFrozen(this.minecraft) != this.wasFrozen) {
            this.rebuildWidgets();
        }
    }

    private void addCameraRows(int x, int y) {
        PhotoSettings settings = this.photoMode.settings();
        this.addSlider(x, y, "field_of_view", FIELD_OF_VIEW, () -> settings.fieldOfView,
                value -> settings.fieldOfView = (float) value, value -> this.format("%.0f°", value));
        this.addSlider(x, y + ROW_STEP, "roll", ROLL, () -> settings.roll,
                value -> settings.roll = (float) value, value -> this.format("%.0f°", value));
        this.addSlider(x, y + 2 * ROW_STEP, "aperture", APERTURE, () -> settings.apertureCm,
                value -> settings.apertureCm = (float) value, value -> value == 0
                        ? Component.translatable("options.off") : this.format("%.1f cm", value));
        this.addSlider(x, y + 3 * ROW_STEP, "focus_distance", FOCUS_DISTANCE, () -> settings.focusDistance,
                value -> settings.focusDistance = (float) value, value -> this.format("%.1f m", value));
        CycleButton<Integer> size = CycleButton.builder(this::photoSize, settings.photoScale)
                .withValues(PHOTO_SCALES)
                .create(x, y + 4 * ROW_STEP, CONTENT_WIDTH, WIDGET_HEIGHT,
                        Component.translatable("sunflower.photo.size"),
                        (button, value) -> settings.photoScale = value);
        // More pixels only come from many frames of the same world.
        size.active = this.wasFrozen;
        this.addRenderableWidget(size);
    }

    private Component photoSize(int scale) {
        Window window = this.minecraft.getWindow();
        return Component.literal(window.getWidth() * scale + "×" + window.getHeight() * scale);
    }

    private void addPlayerRows(int x, int y) {
        PhotoSettings settings = this.photoMode.settings();
        this.addRenderableWidget(CycleButton.onOffBuilder(settings.player.isShown())
                .create(x, y, CONTENT_WIDTH, WIDGET_HEIGHT, Component.translatable("sunflower.photo.show_player"),
                        (button, value) -> settings.player = settings.player.shown(value)));
        this.addRenderableWidget(CycleButton.builder(this::poseName, settings.player.pose())
                .withValues(PhotoPose.values())
                .create(x, y + ROW_STEP, CONTENT_WIDTH, WIDGET_HEIGHT, Component.translatable("sunflower.photo.pose"),
                        (button, value) -> settings.player = settings.player.inPose(value)));
        this.addSlider(x, y + 2 * ROW_STEP, "turn", TURN, () -> settings.player.turnDegrees(),
                value -> settings.player = settings.player.turned((float) value), value -> this.format("%.0f°", value));
        this.addRenderableWidget(CycleButton.onOffBuilder(settings.player.looksAtCamera())
                .create(x, y + 3 * ROW_STEP, CONTENT_WIDTH, WIDGET_HEIGHT,
                        Component.translatable("sunflower.photo.look_at_camera"),
                        (button, value) -> settings.player = settings.player.lookingAtCamera(value)));
    }

    private Component poseName(PhotoPose pose) {
        return Component.translatable("sunflower.photo.pose." + pose.name().toLowerCase(Locale.ROOT));
    }

    private void addWorldRows(int x, int y) {
        PhotoSettings settings = this.photoMode.settings();
        List<Slider> sliders = List.of(
                this.addSlider(x, y, "time", MINUTES, () -> settings.sky.minutes(),
                        value -> settings.sky = settings.sky.atMinutes((int) value), this::clock),
                this.addSlider(x, y + ROW_STEP, "moon", MOON, () -> settings.sky.moonPhase().index(),
                        value -> settings.sky = settings.sky.withMoon(MoonPhase.values()[(int) value]),
                        value -> Component.translatable("sunflower.photo.moon."
                                + MoonPhase.values()[(int) value].getSerializedName())),
                this.addSlider(x, y + 2 * ROW_STEP, "weather", WEATHER, () -> settings.sky.weather(),
                        value -> settings.sky = settings.sky.withWeather((float) value), this::weather),
                this.addSlider(x, y + 3 * ROW_STEP, "wetness", WETNESS, () -> settings.sky.wetness(),
                        value -> settings.sky = settings.sky.withWetness((float) value), this::percent));

        boolean canChange = this.photoMode.canChangeSky(this.minecraft);
        sliders.forEach(slider -> slider.active = canChange);
    }

    private Component clock(double minutes) {
        return Component.literal(String.format(Locale.ROOT, "%02d:%02d", (int) minutes / 60, (int) minutes % 60));
    }

    private Component weather(double weather) {
        if (weather == 0) {
            return Component.translatable("sunflower.photo.weather.clear");
        }
        return weather <= 1
                ? Component.translatable("sunflower.photo.weather.rain", this.percent(weather))
                : Component.translatable("sunflower.photo.weather.thunder", this.percent(weather - 1));
    }

    private void addPictureRows(int x, int y) {
        PhotoSettings settings = this.photoMode.settings();
        this.addSlider(x, y, "exposure", EXPOSURE, () -> settings.exposureStops,
                value -> settings.exposureStops = (float) value, value -> this.format("%+.1f", value));
        this.addSlider(x, y + ROW_STEP, "contrast", CONTRAST, () -> settings.contrast,
                value -> settings.contrast = (float) value, this::percent);
        this.addSlider(x, y + 2 * ROW_STEP, "saturation", SATURATION, () -> settings.saturation,
                value -> settings.saturation = (float) value, this::percent);
        this.addSlider(x, y + 3 * ROW_STEP, "warmth", WARMTH, () -> settings.warmth,
                value -> settings.warmth = (float) value, this::percent);
        this.addSlider(x, y + 4 * ROW_STEP, "vignette", VIGNETTE, () -> settings.vignette,
                value -> settings.vignette = (float) value, this::percent);
    }

    private Slider addSlider(int x, int y, String name, Range range, DoubleSupplier getter, DoubleConsumer setter,
                             DoubleFunction<Component> format) {
        return this.addRenderableWidget(new Slider(x, y, Component.translatable("sunflower.photo." + name), range,
                getter, setter, format));
    }

    private Component percent(double value) {
        return this.format("%.0f%%", value * 100);
    }

    private Component format(String pattern, double value) {
        // Without a sign for what rounds to 0.
        return Component.literal(String.format(Locale.ROOT, pattern, value == 0 ? 0 : value));
    }

    private void select(Tab tab) {
        this.tab = tab;
        this.rebuildWidgets();
    }

    /** The picture without this screen on it. Always {@code true}, as the screenshot key is taken by that. */
    boolean takePhoto() {
        this.photoMode.requestPhoto(message -> this.minecraft.execute(() -> this.tell(message)));
        return true;
    }

    /** Large photos take a while to save, and the player may have left in the meantime. */
    private void tell(Component message) {
        if (this.minecraft.gui.screen() != this) {
            this.minecraft.showDebugChat(message);
            return;
        }

        this.message = message;
        this.messageMs = Util.getMillis();
    }

    /** Nothing may cover or blur the picture. */
    @Override
    public void extractBackground(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
        if (this.showsGrid) {
            this.addGrid(graphics);
        }
        if (!this.showsPanel) {
            if (this.hasNews()) {
                List<FormattedCharSequence> news = this.font.split(this.message, this.width - 2 * TEXT_X);
                this.addLines(graphics, news, this.height - TEXT_X - news.size() * LINE_HEIGHT, TITLE_COLOR);
            }
            return;
        }

        int left = this.panelX();
        int top = this.panelY();
        graphics.blitSprite(RenderPipelines.GUI_TEXTURED, PANEL_SPRITE, left, top, PANEL_WIDTH, PANEL_HEIGHT);
        graphics.centeredText(this.font, this.title, left + PANEL_WIDTH / 2, top + TITLE_Y, TITLE_COLOR);
        super.extractRenderState(graphics, mouseX, mouseY, delta);

        int textWidth = left - 2 * TEXT_X;
        List<FormattedCharSequence> status = this.font.split(this.status(), textWidth);
        List<FormattedCharSequence> hints = this.hints().stream()
                .flatMap(hint -> this.font.split(hint, textWidth).stream()).toList();
        int y = this.height - TEXT_X - (status.size() + hints.size()) * LINE_HEIGHT;
        y = this.addLines(graphics, status, y, TITLE_COLOR);
        this.addLines(graphics, hints, y, HINT_COLOR);
    }

    private void addGrid(GuiGraphicsExtractor graphics) {
        for (int part = 1; part < GRID_PARTS; part++) {
            int x = this.width * part / GRID_PARTS;
            int y = this.height * part / GRID_PARTS;
            graphics.fill(x, 0, x + 1, this.height, GRID_COLOR);
            graphics.fill(0, y, this.width, y + 1, GRID_COLOR);
        }
    }

    /** @return where the next line goes */
    private int addLines(GuiGraphicsExtractor graphics, List<FormattedCharSequence> lines, int y, int color) {
        for (FormattedCharSequence line : lines) {
            graphics.text(this.font, line, TEXT_X, y, color);
            y += LINE_HEIGHT;
        }
        return y;
    }

    /** What the keys and the mouse do. */
    private List<Component> hints() {
        Options options = this.minecraft.options;
        return List.of(
                Component.translatable("sunflower.photo.hint.move",
                        options.keyUp.getTranslatedKeyMessage(), options.keyLeft.getTranslatedKeyMessage(),
                        options.keyDown.getTranslatedKeyMessage(), options.keyRight.getTranslatedKeyMessage(),
                        options.keyJump.getTranslatedKeyMessage(), options.keyShift.getTranslatedKeyMessage(),
                        options.keySprint.getTranslatedKeyMessage()),
                Component.translatable("sunflower.photo.hint.mouse"),
                Component.translatable("sunflower.photo.hint.keys",
                        options.keyScreenshot.getTranslatedKeyMessage()));
    }

    /** Whether {@link #message} is to be read. */
    private boolean hasNews() {
        return this.message != null && Util.getMillis() - this.messageMs < MESSAGE_MS;
    }

    private Component status() {
        if (this.hasNews()) {
            return this.message;
        }
        if (!this.photoMode.isWorldFrozen(this.minecraft)) {
            return Component.translatable("sunflower.photo.status.world_goes_on");
        }

        int frames = this.photoMode.exposure().rawFrames();
        return frames == 0
                ? Component.translatable("sunflower.photo.status.starting")
                : Component.translatable("sunflower.photo.status.frames", String.format(Locale.ROOT, "%,d", frames));
    }

    private int panelX() {
        return this.width - PANEL_WIDTH - PANEL_MARGIN;
    }

    private int panelY() {
        return Math.max((this.height - PANEL_HEIGHT) / 2, 0);
    }

    private boolean isOverPanel(double x, double y) {
        return this.showsPanel && x >= this.panelX() && x < this.panelX() + PANEL_WIDTH
                && y >= this.panelY() && y < this.panelY() + PANEL_HEIGHT;
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        if (this.isOverPanel(event.x(), event.y())) {
            return super.mouseClicked(event, doubleClick);
        }

        this.clearFocus();
        this.turns = true;
        this.draggedDistance = 0;
        return true;
    }

    @Override
    public boolean mouseDragged(MouseButtonEvent event, double dx, double dy) {
        if (!this.turns) {
            return super.mouseDragged(event, dx, dy);
        }

        this.draggedDistance += Math.abs(dx) + Math.abs(dy);
        if (this.draggedDistance > MAX_CLICK_DISTANCE) {
            // As vanilla does, but slower the closer the camera has zoomed in.
            double sensitivity = Math.pow(this.minecraft.options.sensitivity().get() * 0.6 + 0.2, 3);
            double zoom = this.photoMode.settings().fieldOfView / USUAL_FIELD_OF_VIEW;
            double degrees = sensitivity * DEGREES_PER_PIXEL * zoom * this.minecraft.getWindow().getGuiScale();
            double yaw = this.minecraft.options.invertMouseX().get() ? -dx : dx;
            double pitch = this.minecraft.options.invertMouseY().get() ? -dy : dy;
            this.photoMode.camera().turn((float) (yaw * degrees), (float) (pitch * degrees));
        }
        return true;
    }

    @Override
    public boolean mouseReleased(MouseButtonEvent event) {
        if (!this.turns) {
            return super.mouseReleased(event);
        }

        this.turns = false;
        if (event.button() == LEFT_BUTTON && this.draggedDistance <= MAX_CLICK_DISTANCE) {
            this.photoMode.focusOn(this.minecraft,
                    event.x() / this.width * 2 - 1, 1 - event.y() / this.height * 2);
        }
        return true;
    }

    @Override
    public boolean mouseScrolled(double x, double y, double scrollX, double scrollY) {
        PhotoSettings settings = this.photoMode.settings();
        settings.fieldOfView = (float) Math.clamp(settings.fieldOfView * Math.pow(ZOOM_STEP, scrollY),
                FIELD_OF_VIEW.min(), FIELD_OF_VIEW.max());
        return true;
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        Move move = this.moveOf(event);
        if (move != null) {
            this.photoMode.camera().hold(move, true);
            return true;
        }
        if (event.key() == InputConstants.KEY_H) {
            this.showsPanel = !this.showsPanel;
            this.rebuildWidgets();
            return true;
        }
        if (event.key() == InputConstants.KEY_G) {
            this.showsGrid = !this.showsGrid;
            return true;
        }
        return super.keyPressed(event);
    }

    @Override
    public boolean keyReleased(KeyEvent event) {
        Move move = this.moveOf(event);
        if (move == null) {
            return super.keyReleased(event);
        }

        this.photoMode.camera().hold(move, false);
        return true;
    }

    /** The player's own keys as far as there are any. */
    private @Nullable Move moveOf(KeyEvent event) {
        Options options = this.minecraft.options;
        if (options.keyUp.matches(event)) {
            return Move.FORWARD;
        }
        if (options.keyDown.matches(event)) {
            return Move.BACK;
        }
        if (options.keyLeft.matches(event)) {
            return Move.LEFT;
        }
        if (options.keyRight.matches(event)) {
            return Move.RIGHT;
        }
        if (options.keyJump.matches(event)) {
            return Move.UP;
        }
        if (options.keyShift.matches(event)) {
            return Move.DOWN;
        }
        if (options.keySprint.matches(event)) {
            return Move.FAST;
        }
        return switch (event.key()) {
            case InputConstants.KEY_Q -> Move.ROLL_LEFT;
            case InputConstants.KEY_E -> Move.ROLL_RIGHT;
            default -> null;
        };
    }

    @Override
    public void removed() {
        this.photoMode.leave(this.minecraft);
    }

    /** Shows what is set, also when something else than the slider has set it. */
    private static final class Slider extends AbstractSliderButton {
        private final Component name;
        private final Range range;
        private final DoubleSupplier getter;
        private final DoubleConsumer setter;
        private final DoubleFunction<Component> format;

        Slider(int x, int y, Component name, Range range, DoubleSupplier getter, DoubleConsumer setter,
               DoubleFunction<Component> format) {
            super(x, y, CONTENT_WIDTH, WIDGET_HEIGHT, name, range.positionOf(getter.getAsDouble()));
            this.name = name;
            this.range = range;
            this.getter = getter;
            this.setter = setter;
            this.format = format;
            this.updateMessage();
        }

        @Override
        public void extractWidgetRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
            this.value = this.range.positionOf(this.getter.getAsDouble());
            this.updateMessage();
            super.extractWidgetRenderState(graphics, mouseX, mouseY, delta);
        }

        @Override
        protected void updateMessage() {
            this.setMessage(CommonComponents.optionNameValue(
                    this.name, this.format.apply(this.getter.getAsDouble())));
        }

        @Override
        protected void applyValue() {
            this.setter.accept(this.range.valueAt(this.value));
        }
    }
}
