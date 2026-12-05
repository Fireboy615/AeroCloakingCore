package net.fireboy.aerocloakingcore.client.screen;

import net.fireboy.aerocloakingcore.block.entity.CloakingCoreBlockEntity;
import net.fireboy.aerocloakingcore.client.CloakRenderMode;
import net.fireboy.aerocloakingcore.cloak.CloakingCoreSettings;
import net.fireboy.aerocloakingcore.menu.CloakingCoreMenu;
import net.fireboy.aerocloakingcore.network.ServerConfigClientState;
import net.fireboy.aerocloakingcore.network.UpdateCloakingCoreLinkFrequencyPayload;
import net.fireboy.aerocloakingcore.network.UpdateCloakingCoreRevealDistancePayload;
import net.fireboy.aerocloakingcore.network.UpdateCloakingCoreSettingsPayload;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;

import net.neoforged.neoforge.network.PacketDistributor;
import org.lwjgl.glfw.GLFW;

import java.math.BigDecimal;
import java.util.Locale;
import java.util.function.DoubleConsumer;
import java.util.function.DoubleFunction;

/**
 * Compact Create-inspired control screen for the Cloaking Core.
 *
 * Settings are applied as soon as the player changes them. There is no
 * separate Done/Save action: Escape/E can simply close the screen at any time.
 */
public class CloakingCoreScreen extends AbstractContainerScreen<CloakingCoreMenu> {

    private static final int GUI_WIDTH = 176;
    private static final ResourceLocation CONTAINER_TEXTURE =
            ResourceLocation.withDefaultNamespace("textures/gui/container/generic_54.png");
    // Vanilla's chest inventory strip starts at V=126. Trim four blank
    // rows above its slots to fit both panels at a scaled height of 240.
    private static final int INVENTORY_TEXTURE_Y = 130;
    private static final int INVENTORY_HEIGHT = 92;

    private static final int CONTROL_X = 8;
    private static final int CONTROL_WIDTH = 160;
    private static final int REVEALED_CENTER_X = 29;
    private static final int DISTANCE_INPUT_X = 122;
    private static final int DISTANCE_INPUT_WIDTH = 46;
    private static final int DISTANCE_INPUT_Y = 27;

    /** Prevents an older server echo from snapping the slider backwards. */
    private static final long LOCAL_EDIT_GRACE_NANOS = 300_000_000L;

    private float cloakStrength;
    private CloakRenderMode renderMode;
    private boolean cloakConnectedSubLevels;
    private boolean cloakRopeConnectedSubLevels;

    private ValueSlider strengthSlider;
    private DistanceInput fullyRevealedInput;
    private DistanceInput fullyInvisibleInput;
    private CycleButton<CloakRenderMode> renderModeButton;
    private CycleButton<Boolean> connectedSublevelsButton;
    private CycleButton<Boolean> ropeConnectedSublevelsButton;
    private boolean draggingStrengthSlider;
    private long ignoreServerStrengthUntilNanos;
    private long ignoreServerControlsUntilNanos;

    public CloakingCoreScreen(
            CloakingCoreMenu menu,
            Inventory playerInventory,
            Component title
    ) {
        super(menu, playerInventory, title);

        imageWidth = GUI_WIDTH;
        imageHeight = CloakingCoreMenu.INVENTORY_PANEL_Y + INVENTORY_HEIGHT;

        CloakingCoreSettings settings = menu.getInitialSettings();
        cloakStrength = settings.cloakStrength();
        renderMode = settings.renderMode();
        cloakConnectedSubLevels = settings.cloakConnectedSubLevels();
        cloakRopeConnectedSubLevels = settings.cloakRopeConnectedSubLevels();
    }

    @Override
    protected void init() {
        super.init();
        draggingStrengthSlider = false;

        strengthSlider = new ValueSlider(
                leftPos + 53,
                topPos + DISTANCE_INPUT_Y,
                66,
                16,
                0.0,
                1.0,
                cloakStrength,
                value -> {
                    cloakStrength = (float) value;
                    ignoreServerStrengthUntilNanos =
                            System.nanoTime() + LOCAL_EDIT_GRACE_NANOS;
                    sendSettings(true);
                },
                value -> Component.translatable(
                        "screen.aerocloakingcore.cloaking_core.strength_compact",
                        Math.round(value * 100.0)
                )
        );
        addRenderableWidget(strengthSlider);

        fullyRevealedInput = addRenderableWidget(new DistanceInput(
                REVEALED_CENTER_X - DISTANCE_INPUT_WIDTH / 2, true
        ));
        fullyInvisibleInput = addRenderableWidget(new DistanceInput(DISTANCE_INPUT_X, false));
        refreshRevealDistances();

        renderModeButton = addRenderableWidget(
                CycleButton.<CloakRenderMode>builder(CloakingCoreScreen::renderModeName)
                        .withValues(CloakRenderMode.values())
                        .withInitialValue(renderMode)
                        .create(
                                leftPos + CONTROL_X,
                                topPos + 51,
                                CONTROL_WIDTH,
                                16,
                                Component.literal("Render Mode"),
                                (button, value) -> {
                                    renderMode = value;
                                    ignoreServerControlsUntilNanos =
                                            System.nanoTime() + LOCAL_EDIT_GRACE_NANOS;
                                    sendSettings(false);
                                }
                        )
        );

        connectedSublevelsButton = addRenderableWidget(
                CycleButton.<Boolean>builder(
                                value -> Component.literal(value ? "On" : "Off")
                        )
                        .withValues(Boolean.FALSE, Boolean.TRUE)
                        .withInitialValue(cloakConnectedSubLevels)
                        .create(
                                leftPos + 8,
                                topPos + 68,
                                78,
                                16,
                                Component.literal("Attached"),
                                (button, value) -> {
                                    cloakConnectedSubLevels = value;
                                    ignoreServerControlsUntilNanos =
                                            System.nanoTime() + LOCAL_EDIT_GRACE_NANOS;
                                    sendSettings(false);
                                }
                        )
        );

        ropeConnectedSublevelsButton = addRenderableWidget(
                CycleButton.<Boolean>builder(
                                value -> Component.literal(value ? "On" : "Off")
                        )
                        .withValues(Boolean.FALSE, Boolean.TRUE)
                        .withInitialValue(cloakRopeConnectedSubLevels)
                        .create(
                                leftPos + 90,
                                topPos + 68,
                                78,
                                16,
                                Component.literal("Ropes"),
                                (button, value) -> {
                                    cloakRopeConnectedSubLevels = value;
                                    ignoreServerControlsUntilNanos =
                                            System.nanoTime() + LOCAL_EDIT_GRACE_NANOS;
                                    sendSettings(false);
                                }
                        )
        );
    }

    @Override
    protected void containerTick() {
        super.containerTick();

        // Settings are owned by the cloak system. Keep all existing open
        // menus synchronized when another Core/player changes the settings.
        // setValue() refreshes the CycleButton label without its click handler.
        if (menu.hasServerStats()
                && System.nanoTime() >= ignoreServerControlsUntilNanos) {
            CloakRenderMode serverMode = menu.getServerRenderMode();
            if (renderModeButton != null && renderMode != serverMode) {
                renderMode = serverMode;
                renderModeButton.setValue(serverMode);
            }
            boolean serverConnected = menu.getServerConnectedSubLevels();
            if (connectedSublevelsButton != null
                    && cloakConnectedSubLevels != serverConnected) {
                cloakConnectedSubLevels = serverConnected;
                connectedSublevelsButton.setValue(serverConnected);
            }
            boolean serverRopes = menu.getServerRopeConnectedSubLevels();
            if (ropeConnectedSublevelsButton != null
                    && cloakRopeConnectedSubLevels != serverRopes) {
                cloakRopeConnectedSubLevels = serverRopes;
                ropeConnectedSublevelsButton.setValue(serverRopes);
            }
        }

        refreshRevealDistances();

        if (strengthSlider == null || draggingStrengthSlider
                || !menu.hasServerStats()
                || System.nanoTime() < ignoreServerStrengthUntilNanos) {
            return;
        }

        float serverStrength = Mth.clamp(
                menu.getServerCloakStrength(),
                0.0F,
                1.0F
        );

        if (Math.abs(serverStrength - cloakStrength) > 0.0001F) {
            cloakStrength = serverStrength;
            strengthSlider.setActualValueSilently(serverStrength);
        }
    }

    @Override
    public boolean mouseClicked(
            double mouseX,
            double mouseY,
            int button
    ) {
        if (getFocused() instanceof DistanceInput input && !input.isMouseOver(mouseX, mouseY)) {
            setFocused(null);
        }
        Slot hovered = getSlotUnderMouse();

        if (hovered instanceof CloakingCoreMenu.FrequencySlot frequencySlot
                && (button == 0 || button == 1)) {

            ItemStack frequency;

            if (button == 1 || menu.getCarried().isEmpty()) {
                frequency = ItemStack.EMPTY;
            } else {
                frequency = menu.getCarried().copyWithCount(1);
            }

            frequencySlot.set(frequency.copy());

            PacketDistributor.sendToServer(
                    new UpdateCloakingCoreLinkFrequencyPayload(
                            menu.containerId,
                            frequencySlot.isFirst(),
                            frequency
                    )
            );

            return true;
        }

        if (button == 0 && strengthSlider.isMouseOver(mouseX, mouseY)) {
            draggingStrengthSlider = true;
        }

        return super.mouseClicked(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseDragged(
            double mouseX,
            double mouseY,
            int button,
            double dragX,
            double dragY
    ) {
        if (button == 0 && draggingStrengthSlider) {
            strengthSlider.setValueFromScreenMouse(mouseX);
            return true;
        }

        return super.mouseDragged(
                mouseX,
                mouseY,
                button,
                dragX,
                dragY
        );
    }

    @Override
    public boolean mouseReleased(
            double mouseX,
            double mouseY,
            int button
    ) {
        if (button == 0 && draggingStrengthSlider) {
            strengthSlider.setValueFromScreenMouse(mouseX);
            draggingStrengthSlider = false;
            ignoreServerStrengthUntilNanos = System.nanoTime() + LOCAL_EDIT_GRACE_NANOS;
        }

        return super.mouseReleased(mouseX, mouseY, button);
    }

    private void sendSettings(boolean updateStrength) {
        PacketDistributor.sendToServer(
                new UpdateCloakingCoreSettingsPayload(
                        menu.containerId,
                        updateStrength,
                        cloakStrength,
                        renderMode,
                        cloakConnectedSubLevels,
                        cloakRopeConnectedSubLevels
                )
        );
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (getFocused() instanceof DistanceInput input) {
            if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
                input.setValue(input.syncedText);
                setFocused(null);
                return true;
            }
            if (keyCode == GLFW.GLFW_KEY_ENTER || keyCode == GLFW.GLFW_KEY_KP_ENTER) {
                setFocused(null);
                return true;
            }
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    @Override
    public void setFocused(GuiEventListener listener) {
        if (getFocused() instanceof DistanceInput input && listener != input) {
            input.submit();
        }
        super.setFocused(listener);
        refreshRevealDistances();
    }

    private void refreshRevealDistances() {
        if (fullyRevealedInput != null && fullyInvisibleInput != null) {
            fullyRevealedInput.refresh(menu.getFullyRevealedDistance());
            fullyInvisibleInput.refresh(menu.getRevealStartDistance());
        }
    }

    @Override
    protected void renderLabels(
            GuiGraphics guiGraphics,
            int mouseX,
            int mouseY
    ) {
        guiGraphics.drawCenteredString(
                font,
                title,
                imageWidth / 2,
                4,
                0x343434
        );

        drawRevealDistances(guiGraphics);
        drawSystemOverview(guiGraphics);
        drawRedstoneLink(guiGraphics);

        guiGraphics.drawString(
                font,
                playerInventoryTitle,
                8,
                CloakingCoreMenu.INVENTORY_PANEL_Y + 1,
                0x404040,
                false
        );
    }

    private void drawRevealDistances(GuiGraphics guiGraphics) {
        int invisibleCenter = DISTANCE_INPUT_X + DISTANCE_INPUT_WIDTH / 2;
        drawDistanceLabel(guiGraphics, Component.translatable("screen.aerocloakingcore.cloaking_core.fully_revealed"),
                REVEALED_CENTER_X, 18);
        drawDistanceLabel(guiGraphics, Component.translatable("screen.aerocloakingcore.cloaking_core.fully_invisible"),
                invisibleCenter, 18);
        if (menu.isRevealTargetEditable()) {
            double serverMinimum = ServerConfigClientState.get().settings().fullyVisibleDistance();
            drawDistanceLabel(guiGraphics, Component.translatable("screen.aerocloakingcore.cloaking_core.minimum_distance",
                    formatDistance(serverMinimum)), REVEALED_CENTER_X, 44);
            drawDistanceLabel(guiGraphics, Component.translatable("screen.aerocloakingcore.cloaking_core.minimum_distance",
                    formatDistance(menu.getMinimumRevealDistance())), invisibleCenter, 44);
        }
    }

    private void drawDistanceLabel(GuiGraphics guiGraphics, Component label, int centerX, int y) {
        String text = label.getString();
        float scale = 0.66F;
        drawScaledString(guiGraphics, text, centerX - Math.round(font.width(text) * scale / 2), y, scale, 0x5E5140);
    }

    private static String formatDistance(double blocks) {
        return String.format(Locale.ROOT, "%.2f", blocks).replaceFirst("\\.?0+$", "");
    }

    private final class DistanceInput extends EditBox {
        private final boolean fullyRevealed;
        private String syncedText = "";
        private long ignoreServerUntilNanos;

        private DistanceInput(int x, boolean fullyRevealed) {
            super(font, leftPos + x, topPos + DISTANCE_INPUT_Y, DISTANCE_INPUT_WIDTH, 16,
                    Component.translatable(fullyRevealed
                            ? "screen.aerocloakingcore.cloaking_core.fully_revealed"
                            : "screen.aerocloakingcore.cloaking_core.fully_invisible"));
            this.fullyRevealed = fullyRevealed;
            setMaxLength(9);
            setFilter(value -> value.matches("[0-9]{0,6}(\\.[0-9]{0,2})?"));
            setHint(Component.literal("—"));
            setTooltip(Tooltip.create(Component.translatable(fullyRevealed
                    ? "screen.aerocloakingcore.cloaking_core.fully_revealed.tooltip"
                    : "screen.aerocloakingcore.cloaking_core.reveal_distance.tooltip")));
        }

        private void submit() {
            String value = getValue();
            if (menu.isRevealTargetEditable() && !value.isEmpty() && !value.equals(".") && !value.equals(syncedText)) {
                int target = new BigDecimal(value).movePointRight(2).intValueExact();
                ignoreServerUntilNanos = System.nanoTime() + LOCAL_EDIT_GRACE_NANOS;
                PacketDistributor.sendToServer(new UpdateCloakingCoreRevealDistancePayload(
                        menu.containerId, fullyRevealed, target
                ));
            }
        }

        private void refresh(double distance) {
            active = menu.isRevealTargetEditable();
            if (!isFocused() && (!active || System.nanoTime() >= ignoreServerUntilNanos)) {
                syncedText = active ? formatDistance(distance) : "";
                if (!syncedText.equals(getValue())) {
                    setValue(syncedText);
                    moveCursorToStart(false);
                }
            }
        }
    }

    private void drawSystemOverview(GuiGraphics guiGraphics) {
        int status = menu.getSystemStatus();

        guiGraphics.drawString(
                font,
                Component.literal("Cloaking System"),
                10,
                86,
                0x4A3D2B,
                false
        );

        drawStatusIndicator(guiGraphics, status, 164, 89);
        drawRightAlignedString(
                guiGraphics,
                statusText(status),
                158,
                86,
                statusColor(status)
        );

        int leftX = 10;
        int rightX = 90;
        int rightEdge = 166;

        drawScaledString(guiGraphics, String.format(Locale.ROOT, "Core: %.0f RPM", menu.getRpm()),
                leftX, 96, 0.78F, 0x343434);

        String shipLine = String.format(
                Locale.ROOT,
                "Ship: %d core%s  %.0f avg",
                menu.getSystemCoreCount(),
                menu.getSystemCoreCount() == 1 ? "" : "s",
                menu.getSystemRpm()
        );
        drawScaledRightAlignedString(
                guiGraphics,
                shipLine,
                rightEdge,
                96,
                0.72F,
                0x343434
        );

        String coreCapacity = String.format(
                Locale.ROOT,
                "%d / %d",
                menu.getAssignedBlocks(),
                menu.getCorePotentialCapacity()
        );
        String shipCapacity = String.format(
                Locale.ROOT,
                "%d / %d",
                menu.getSystemBlocks(),
                menu.getSystemOperationalCapacity()
        );

        guiGraphics.drawString(
                font,
                Component.literal(coreCapacity),
                leftX,
                104,
                0x565656,
                false
        );
        drawRightAlignedString(
                guiGraphics,
                shipCapacity,
                rightEdge,
                104,
                0x565656
        );

        drawCapacityBar(
                guiGraphics,
                leftX,
                114,
                70,
                menu.getAssignedBlocks(),
                menu.getCorePotentialCapacity()
        );
        drawCapacityBar(
                guiGraphics,
                rightX,
                114,
                rightEdge - rightX,
                menu.getSystemBlocks(),
                menu.getSystemOperationalCapacity()
        );

        String metrics = String.format(
                Locale.ROOT,
                "%s SU   %d%% eff   T %.1fs",
                formatSu(getDisplayedSu()),
                Math.round(menu.getSystemEfficiencyFactor() * 100.0F),
                menu.getTransitionSeconds()
        );
        drawScaledString(guiGraphics, metrics, 10, 119, 0.69F, 0x5E5140);
    }

    private void drawRedstoneLink(GuiGraphics guiGraphics) {
        guiGraphics.drawString(
                font,
                Component.literal("Redstone Link"),
                60,
                CloakingCoreMenu.FREQUENCY_Y,
                0x40372D,
                false
        );
        drawScaledString(
                guiGraphics,
                "0-15 -> cloak strength",
                60,
                CloakingCoreMenu.FREQUENCY_Y + 9,
                0.68F,
                0x6C5A47
        );
    }

    private void drawStatusIndicator(
            GuiGraphics guiGraphics,
            int status,
            int centerX,
            int centerY
    ) {
        int color = statusColor(status);
        guiGraphics.fill(
                centerX - 2,
                centerY - 2,
                centerX + 3,
                centerY + 3,
                0xFF4B4338
        );
        guiGraphics.fill(
                centerX - 1,
                centerY - 1,
                centerX + 2,
                centerY + 2,
                0xFF000000 | color
        );
    }

    private void drawCapacityBar(
            GuiGraphics guiGraphics,
            int x,
            int y,
            int width,
            int used,
            int capacity
    ) {
        guiGraphics.fill(x, y, x + width, y + 4, 0xFF5F5447);
        guiGraphics.fill(x + 1, y + 1, x + width - 1, y + 3, 0xFFBBA989);

        float ratio = capacity <= 0
                ? 0.0F
                : Mth.clamp(used / (float) capacity, 0.0F, 1.0F);

        int filled = Math.round((width - 2) * ratio);
        int barColor = used > capacity
                ? 0xFFC15C54
                : ratio > 0.85F
                        ? 0xFFD0A44E
                        : 0xFF709B6E;

        if (filled > 0) {
            guiGraphics.fill(x + 1, y + 1, x + 1 + filled, y + 3, barColor);
        }
    }

    private void drawScaledString(
            GuiGraphics guiGraphics,
            String text,
            int x,
            int y,
            float scale,
            int color
    ) {
        guiGraphics.pose().pushPose();
        guiGraphics.pose().translate(x, y, 0.0F);
        guiGraphics.pose().scale(scale, scale, 1.0F);
        guiGraphics.drawString(font, Component.literal(text), 0, 0, color, false);
        guiGraphics.pose().popPose();
    }

    private void drawScaledRightAlignedString(
            GuiGraphics guiGraphics,
            String text,
            int right,
            int y,
            float scale,
            int color
    ) {
        int width = font.width(text);

        guiGraphics.pose().pushPose();
        guiGraphics.pose().translate(right, y, 0.0F);
        guiGraphics.pose().scale(scale, scale, 1.0F);
        guiGraphics.drawString(
                font,
                Component.literal(text),
                -width,
                0,
                color,
                false
        );
        guiGraphics.pose().popPose();
    }

    private void drawRightAlignedString(
            GuiGraphics guiGraphics,
            String text,
            int right,
            int y,
            int color
    ) {
        guiGraphics.drawString(
                font,
                Component.literal(text),
                right - font.width(text),
                y,
                color,
                false
        );
    }

    private static String formatSu(float su) {
        if (Math.abs(su - Math.round(su)) < 0.01F) {
            return String.format(Locale.ROOT, "%,d", Math.round(su));
        }

        return String.format(Locale.ROOT, "%,.1f", su);
    }

    /**
     * While the player drags the slider, predict SU locally. As soon as the
     * server echo arrives the authoritative Create stress value takes over.
     */
    private float getDisplayedSu() {
        if (!draggingStrengthSlider
                && System.nanoTime() >= ignoreServerStrengthUntilNanos
                && menu.hasServerStats()) {
            return menu.getAuthoritativeDisplayedSu();
        }

        float rpm = menu.getRpm() > 0.001F
                ? menu.getRpm()
                : menu.getTheoreticalRpm();

        return Math.max(
                0.0F,
                CloakingCoreBlockEntity.calculateRequiredSu(
                        menu.getAssignedBlockLoad(),
                        Mth.clamp(cloakStrength, 0.0F, 1.0F),
                        menu.getSystemEfficiencyFactor(),
                        rpm
                )
        );
    }

    private static String statusText(int status) {
        return switch (status) {
            case 1 -> "Low RPM";
            case 2 -> "Overstressed";
            case 3 -> "No Capacity";
            case 4 -> "Ready";
            case 5 -> "Stalled";
            default -> "No Ship";
        };
    }

    private static int statusColor(int status) {
        return switch (status) {
            case 4 -> 0x4A8A50;
            case 3 -> 0xA97922;
            case 1, 2, 5 -> 0xA94E4E;
            default -> 0x6F6F6F;
        };
    }

    @Override
    protected void renderBg(
            GuiGraphics guiGraphics,
            float partialTick,
            int mouseX,
            int mouseY
    ) {
        drawCreateControlPanel(guiGraphics);
        guiGraphics.blit(CONTAINER_TEXTURE, leftPos, topPos + CloakingCoreMenu.INVENTORY_PANEL_Y,
                0, INVENTORY_TEXTURE_Y, imageWidth, INVENTORY_HEIGHT);

        drawFrequencySlot(
                guiGraphics,
                CloakingCoreMenu.FREQUENCY_FIRST_X,
                CloakingCoreMenu.FREQUENCY_Y,
                0xFFB64A4A,
                0xFF7E3939,
                0xFFB7877F
        );
        drawFrequencySlot(
                guiGraphics,
                CloakingCoreMenu.FREQUENCY_SECOND_X,
                CloakingCoreMenu.FREQUENCY_Y,
                0xFF4E70B8,
                0xFF3B5687,
                0xFF8799B9
        );
    }

    private void drawCreateControlPanel(GuiGraphics guiGraphics) {
        int left = leftPos;
        int top = topPos;
        int right = leftPos + imageWidth;
        int bottom = topPos + CloakingCoreMenu.INVENTORY_PANEL_Y;

        // Dark Create-style outline and grey title rail.
        guiGraphics.fill(left - 2, top, right + 2, bottom, 0xFF282828);
        guiGraphics.fill(left, top, right, top + 14, 0xFFAEB1AE);
        guiGraphics.fill(left + 2, top + 2, right - 2, top + 13, 0xFFBFC1BE);
        guiGraphics.fill(left, top + 14, right, top + 16, 0xFF555753);

        // Warm Create brass/canvas body.
        guiGraphics.fill(left, top + 16, right, bottom - 2, 0xFFCBB595);
        drawCreatePattern(guiGraphics, left + 2, top + 17, right - 2, bottom - 2);

        // Lower rail of the control module.
        guiGraphics.fill(left, bottom - 2, right, bottom, 0xFF78756F);
    }

    private void drawCreatePattern(
            GuiGraphics guiGraphics,
            int left,
            int top,
            int right,
            int bottom
    ) {
        for (int y = top; y < bottom; y += 6) {
            int offset = ((y - top) / 6 & 1) == 0 ? 0 : 3;

            for (int x = left + offset; x < right; x += 6) {
                guiGraphics.fill(
                        x,
                        y,
                        Math.min(x + 2, right),
                        Math.min(y + 2, bottom),
                        0x18FFFFFF
                );
            }
        }
    }

    private void drawFrequencySlot(
            GuiGraphics guiGraphics,
            int x,
            int y,
            int border,
            int background,
            int emptyTint
    ) {
        int screenX = leftPos + x;
        int screenY = topPos + y;

        guiGraphics.fill(screenX - 2, screenY - 2, screenX + 18, screenY + 18, border);
        guiGraphics.fill(screenX - 1, screenY - 1, screenX + 17, screenY + 17, background);
        guiGraphics.fill(screenX, screenY, screenX + 16, screenY + 16, emptyTint);
        guiGraphics.fill(screenX + 2, screenY + 2, screenX + 14, screenY + 14, 0xFF8F8F8F);
    }

    private static Component renderModeName(CloakRenderMode mode) {
        return switch (mode) {
            case DITHER -> Component.literal("Dither");
            case ALPHA -> Component.literal("Alpha (Classic)");
            case ALPHA_SURFACE -> Component.literal("Alpha (Surface)");
        };
    }

    /** Create-themed light slider instead of the very dark vanilla slider. */
    private static final class ValueSlider extends AbstractSliderButton {

        private final double min;
        private final double max;
        private final DoubleConsumer setter;
        private final DoubleFunction<Component> formatter;

        private ValueSlider(
                int x,
                int y,
                int width,
                int height,
                double min,
                double max,
                double initialValue,
                DoubleConsumer setter,
                DoubleFunction<Component> formatter
        ) {
            super(
                    x,
                    y,
                    width,
                    height,
                    Component.empty(),
                    normalize(initialValue, min, max)
            );

            this.min = min;
            this.max = max;
            this.setter = setter;
            this.formatter = formatter;
            updateMessage();
        }

        private double actualValue() {
            return min + value * (max - min);
        }

        @Override
        protected void updateMessage() {
            setMessage(formatter.apply(actualValue()));
        }

        @Override
        protected void applyValue() {
            setter.accept(actualValue());
        }

        @Override
        public void renderWidget(
                GuiGraphics guiGraphics,
                int mouseX,
                int mouseY,
                float partialTick
        ) {
            int x = getX();
            int y = getY();
            int width = getWidth();
            int height = getHeight();

            guiGraphics.fill(x, y, x + width, y + height, 0xFF4A4A47);
            guiGraphics.fill(x + 1, y + 1, x + width - 1, y + height - 1, 0xFFB8B8B2);
            guiGraphics.fill(x + 2, y + 2, x + width - 2, y + height - 2, 0xFFD0CEC5);

            int trackLeft = x + 5;
            int trackRight = x + width - 5;
            int trackY = y + height - 4;

            guiGraphics.fill(trackLeft, trackY, trackRight, trackY + 2, 0xFF695D4E);

            int knobX = trackLeft + (int) Math.round((trackRight - trackLeft) * value);
            guiGraphics.fill(knobX - 2, trackY - 2, knobX + 3, y + height - 1, 0xFF6A5A43);
            guiGraphics.fill(knobX - 1, trackY - 1, knobX + 2, y + height - 2, 0xFFB89B62);

            Minecraft minecraft = Minecraft.getInstance();
            guiGraphics.drawString(
                    minecraft.font,
                    getMessage(),
                    x + (width - minecraft.font.width(getMessage())) / 2,
                    y + 2,
                    active ? 0x303030 : 0x777777,
                    false
            );
        }

        private void setValueFromScreenMouse(double mouseX) {
            double oldValue = value;

            value = Mth.clamp(
                    (mouseX - (getX() + 5.0))
                            / (getWidth() - 10.0),
                    0.0,
                    1.0
            );

            if (Math.abs(oldValue - value) > 0.000001) {
                applyValue();
            }

            updateMessage();
        }

        private void setActualValueSilently(double actualValue) {
            value = normalize(actualValue, min, max);
            updateMessage();
        }

        private static double normalize(
                double value,
                double min,
                double max
        ) {
            if (max <= min) {
                return 0.0;
            }

            return Math.max(
                    0.0,
                    Math.min(1.0, (value - min) / (max - min))
            );
        }
    }
}
