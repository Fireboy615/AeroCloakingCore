package net.fireboy.aerocloakingcore.menu;

import net.fireboy.aerocloakingcore.block.entity.CloakingCoreBlockEntity;
import net.fireboy.aerocloakingcore.client.CloakRenderMode;
import net.fireboy.aerocloakingcore.cloak.CloakingCoreSettings;
import net.fireboy.aerocloakingcore.cloak.CloakingServerSettings;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.world.Container;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ContainerData;
import net.minecraft.world.inventory.SimpleContainerData;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;

import org.jetbrains.annotations.Nullable;

public class CloakingCoreMenu extends AbstractContainerMenu {

    public static final int FREQUENCY_FIRST_SLOT = 0;
    public static final int FREQUENCY_SECOND_SLOT = 1;
    public static final int FREQUENCY_FIRST_X = 14;
    public static final int FREQUENCY_SECOND_X = 36;
    public static final int FREQUENCY_Y = 128;
    public static final int INVENTORY_PANEL_Y = 148;
    private static final int PLAYER_INVENTORY_X = 8;
    private static final int PLAYER_INVENTORY_Y = INVENTORY_PANEL_Y + 10;
    private static final int HOTBAR_Y = PLAYER_INVENTORY_Y + 58;
    private static final int INVENTORY_START = 2;
    private static final int HOTBAR_START = INVENTORY_START + 27;
    private static final int INVENTORY_END = HOTBAR_START + 9;

    public static final int DATA_RPM_X100 = 0;
    public static final int DATA_CORE_POTENTIAL_CAPACITY = 1;
    public static final int DATA_CORE_OPERATIONAL_CAPACITY = 2;
    public static final int DATA_ASSIGNED_BLOCKS_X100 = 3;
    public static final int DATA_SYSTEM_BLOCKS = 4;
    public static final int DATA_SYSTEM_POTENTIAL_CAPACITY = 5;
    public static final int DATA_SYSTEM_OPERATIONAL_CAPACITY = 6;
    public static final int DATA_SYSTEM_CORE_COUNT = 7;
    public static final int DATA_CURRENT_SU = 8;
    public static final int DATA_TRANSITION_CENTISECONDS = 9;
    public static final int DATA_STATUS = 10;
    public static final int DATA_THEORETICAL_RPM_X100 = 11;
    public static final int DATA_SYSTEM_RPM_X100 = 12;
    public static final int DATA_EFFICIENCY_X10000 = 13;
    public static final int DATA_REVEAL_DISTANCE_CENTI = 14;
    public static final int DATA_SERVER_STRENGTH_X10000 = 15;
    public static final int DATA_STRESS_IMPACT_X1000 = 16;
    public static final int DATA_SYNC_MARKER = 17;
    public static final int DATA_RENDER_MODE = 18;
    public static final int DATA_CONNECTED_SUBLEVELS = 19;
    public static final int DATA_ROPE_CONNECTED_SUBLEVELS = 20;
    private static final int DATA_REVEAL_DISTANCE_HIGH = 21;
    private static final int DATA_MIN_REVEAL_DISTANCE_LOW = 22;
    private static final int DATA_MIN_REVEAL_DISTANCE_HIGH = 23;
    private static final int DATA_REVEAL_EDITABLE = 24;
    private static final int DATA_FULLY_REVEALED_LOW = 25;
    private static final int DATA_FULLY_REVEALED_HIGH = 26;
    public static final int DATA_COUNT = 27;
    private static final int DISTANCE_WORD_BITS = 15;
    private static final int DISTANCE_WORD_MASK = (1 << DISTANCE_WORD_BITS) - 1;

    @Nullable
    private final CloakingCoreBlockEntity core;

    private final SimpleContainer frequencies = new SimpleContainer(2);
    private final ContainerData systemData;
    private CloakingCoreSettings initialSettings;

    /** Client constructor. */
    public CloakingCoreMenu(
            int containerId,
            Inventory inventory,
            RegistryFriendlyByteBuf buffer
    ) {
        super(ModMenus.CLOAKING_CORE.get(), containerId);
        this.core = null;
        this.initialSettings = CloakingCoreSettings.read(buffer);
        this.systemData = new SimpleContainerData(DATA_COUNT);

        frequencies.setItem(
                FREQUENCY_FIRST_SLOT,
                ItemStack.OPTIONAL_STREAM_CODEC.decode(buffer)
        );
        frequencies.setItem(
                FREQUENCY_SECOND_SLOT,
                ItemStack.OPTIONAL_STREAM_CODEC.decode(buffer)
        );

        addDataSlots(systemData);
        addSlots(inventory);
    }

    /** Server constructor. */
    public CloakingCoreMenu(
            int containerId,
            Inventory inventory,
            CloakingCoreBlockEntity core
    ) {
        super(ModMenus.CLOAKING_CORE.get(), containerId);
        this.core = core;
        this.initialSettings = core.getSettings();
        this.systemData = createServerData(core);

        frequencies.setItem(
                FREQUENCY_FIRST_SLOT,
                core.getLinkFrequency(true)
        );
        frequencies.setItem(
                FREQUENCY_SECOND_SLOT,
                core.getLinkFrequency(false)
        );

        addDataSlots(systemData);
        addSlots(inventory);
    }

    private static ContainerData createServerData(CloakingCoreBlockEntity core) {
        return new ContainerData() {
            @Override
            public int get(int index) {
                return switch (index) {
                    case DATA_RPM_X100 -> clampDataValue(
                            Math.round(core.getCurrentRpm() * 100.0F)
                    );
                    case DATA_CORE_POTENTIAL_CAPACITY -> clampDataValue(
                            core.getPotentialCloakCapacityBlocks()
                    );
                    case DATA_CORE_OPERATIONAL_CAPACITY -> clampDataValue(
                            core.getOperationalCloakCapacityBlocks()
                    );
                    case DATA_ASSIGNED_BLOCKS_X100 -> clampDataValue(
                            Math.round(core.getAssignedBlockLoad() * 100.0F)
                    );
                    case DATA_SYSTEM_BLOCKS -> clampDataValue(
                            core.getSystemBlockCount()
                    );
                    case DATA_SYSTEM_POTENTIAL_CAPACITY -> clampDataValue(
                            core.getSystemPotentialCapacity()
                    );
                    case DATA_SYSTEM_OPERATIONAL_CAPACITY -> clampDataValue(
                            core.getSystemOperationalCapacity()
                    );
                    case DATA_SYSTEM_CORE_COUNT -> clampDataValue(
                            core.getSystemCoreCount()
                    );
                    case DATA_CURRENT_SU -> clampDataValue(
                            Math.round(core.getCurrentRequiredSu())
                    );
                    case DATA_TRANSITION_CENTISECONDS -> clampDataValue(
                            Math.round(
                                    core.getSystemTransitionDurationSeconds()
                                            * 100.0F
                            )
                    );
                    case DATA_STATUS -> clampDataValue(
                            core.getSystemStatusCode()
                    );
                    case DATA_THEORETICAL_RPM_X100 -> clampDataValue(
                            Math.round(core.getTheoreticalRpm() * 100.0F)
                    );
                    case DATA_SYSTEM_RPM_X100 -> clampDataValue(
                            Math.round(core.getSystemEffectiveRpm() * 100.0F)
                    );
                    case DATA_EFFICIENCY_X10000 -> clampDataValue(
                            Math.round(core.getSystemEfficiencyFactor() * 10000.0F)
                    );
                    case DATA_REVEAL_DISTANCE_CENTI ->
                            distanceWord(core.getSystemFullyCloakedDistance(), false);
                    case DATA_REVEAL_DISTANCE_HIGH ->
                            distanceWord(core.getSystemFullyCloakedDistance(), true);
                    case DATA_MIN_REVEAL_DISTANCE_LOW ->
                            distanceWord(minimumRevealTarget(core), false);
                    case DATA_MIN_REVEAL_DISTANCE_HIGH ->
                            distanceWord(minimumRevealTarget(core), true);
                    case DATA_FULLY_REVEALED_LOW ->
                            distanceWord(core.getFullyRevealedDistance(serverRevealMinimum()), false);
                    case DATA_FULLY_REVEALED_HIGH ->
                            distanceWord(core.getFullyRevealedDistance(serverRevealMinimum()), true);
                    case DATA_SERVER_STRENGTH_X10000 -> clampDataValue(
                            Math.round(core.getCloakStrength() * 10000.0F)
                    );
                    case DATA_STRESS_IMPACT_X1000 -> clampDataValue(
                            Math.round(core.getCurrentStressImpact() * 1000.0F)
                    );
                    case DATA_SYNC_MARKER -> 12345;
                    case DATA_RENDER_MODE -> core.getRenderMode().ordinal();
                    case DATA_CONNECTED_SUBLEVELS ->
                            core.getSettings().cloakConnectedSubLevels() ? 1 : 0;
                    case DATA_ROPE_CONNECTED_SUBLEVELS ->
                            core.getSettings().cloakRopeConnectedSubLevels() ? 1 : 0;
                    case DATA_REVEAL_EDITABLE -> canEditRevealTarget(core) ? 1 : 0;
                    default -> 0;
                };
            }

            @Override
            public void set(int index, int value) {
                // Server values are read directly from the block entity.
            }

            @Override
            public int getCount() {
                return DATA_COUNT;
            }
        };
    }

    /**
     * Vanilla ContainerData is synchronized through signed 16-bit values.
     * The prototype HUD only needs human-readable values, so saturate rather
     * than allowing overflow to wrap negative on very large systems.
     */
    private static int clampDataValue(int value) {
        return Math.max(0, Math.min(32767, value));
    }

    // Container data uses signed shorts. Split distances so large ships retain centiblock precision.
    private static int distanceWord(double distance, boolean high) {
        int centi = (int) Math.clamp(Math.round(distance * 100.0), 0, Integer.MAX_VALUE);
        return high ? (short) (centi >>> DISTANCE_WORD_BITS) : centi & DISTANCE_WORD_MASK;
    }

    private static double serverRevealMinimum() {
        return CloakingServerSettings.fromConfig().fullyVisibleDistance();
    }

    private static double minimumRevealTarget(CloakingCoreBlockEntity core) {
        return core.getMinimumRevealTargetCenti(serverRevealMinimum()) / 100.0;
    }

    private double readDistance(int low, int high) {
        int highWord = systemData.get(high) & 0xFFFF;
        return ((highWord << DISTANCE_WORD_BITS) | systemData.get(low)) / 100.0;
    }

    private void addSlots(Inventory inventory) {
        // Two ghost frequency slots.
        addSlot(new FrequencySlot(
                frequencies,
                FREQUENCY_FIRST_SLOT,
                FREQUENCY_FIRST_X,
                FREQUENCY_Y,
                true
        ));

        addSlot(new FrequencySlot(
                frequencies,
                FREQUENCY_SECOND_SLOT,
                FREQUENCY_SECOND_X,
                FREQUENCY_Y,
                false
        ));

        // Player inventory.

        for (int row = 0; row < 3; row++) {
            for (int column = 0; column < 9; column++) {
                addSlot(new Slot(
                        inventory,
                        column + row * 9 + 9,
                        PLAYER_INVENTORY_X + column * 18,
                        PLAYER_INVENTORY_Y + row * 18
                ));
            }
        }

        // Hotbar.
        for (int column = 0; column < 9; column++) {
            addSlot(new Slot(
                    inventory,
                    column,
                    PLAYER_INVENTORY_X + column * 18,
                    HOTBAR_Y
            ));
        }
    }

    public CloakingCoreSettings getInitialSettings() {
        return initialSettings;
    }

    public float getRpm() {
        return systemData.get(DATA_RPM_X100) / 100.0F;
    }

    public float getTheoreticalRpm() {
        return systemData.get(DATA_THEORETICAL_RPM_X100) / 100.0F;
    }

    public float getSystemRpm() {
        return systemData.get(DATA_SYSTEM_RPM_X100) / 100.0F;
    }

    public float getSystemEfficiencyFactor() {
        return systemData.get(DATA_EFFICIENCY_X10000) / 10000.0F;
    }

    public double getRevealStartDistance() {
        return readDistance(DATA_REVEAL_DISTANCE_CENTI, DATA_REVEAL_DISTANCE_HIGH);
    }

    public double getMinimumRevealDistance() {
        return readDistance(DATA_MIN_REVEAL_DISTANCE_LOW, DATA_MIN_REVEAL_DISTANCE_HIGH);
    }

    public double getFullyRevealedDistance() {
        return readDistance(DATA_FULLY_REVEALED_LOW, DATA_FULLY_REVEALED_HIGH);
    }

    public boolean isRevealTargetEditable() {
        return systemData.get(DATA_REVEAL_EDITABLE) != 0;
    }

    public boolean hasServerStats() {
        return systemData.get(DATA_SYNC_MARKER) == 12345;
    }

    public float getServerCloakStrength() {
        return systemData.get(DATA_SERVER_STRENGTH_X10000) / 10000.0F;
    }

    public CloakRenderMode getServerRenderMode() {
        int index = systemData.get(DATA_RENDER_MODE);
        CloakRenderMode[] modes = CloakRenderMode.values();
        return index >= 0 && index < modes.length
                ? modes[index] : CloakRenderMode.DITHER;
    }

    public boolean getServerConnectedSubLevels() {
        return systemData.get(DATA_CONNECTED_SUBLEVELS) != 0;
    }

    public boolean getServerRopeConnectedSubLevels() {
        return systemData.get(DATA_ROPE_CONNECTED_SUBLEVELS) != 0;
    }

    public float getCurrentStressImpact() {
        return systemData.get(DATA_STRESS_IMPACT_X1000) / 1000.0F;
    }

    /**
     * Matches Create's hover readout: current stress impact multiplied by the
     * actual current shaft speed. If the network is stalled, fall back to the
     * theoretical input so the menu still explains the demand that caused it.
     */
    public float getAuthoritativeDisplayedSu() {
        float rpm = getRpm() > 0.001F ? getRpm() : getTheoreticalRpm();
        return getCurrentStressImpact() * rpm;
    }

    public int getCorePotentialCapacity() {
        return systemData.get(DATA_CORE_POTENTIAL_CAPACITY);
    }

    public int getCoreOperationalCapacity() {
        return systemData.get(DATA_CORE_OPERATIONAL_CAPACITY);
    }

    public float getAssignedBlockLoad() {
        return systemData.get(DATA_ASSIGNED_BLOCKS_X100) / 100.0F;
    }

    public int getAssignedBlocks() {
        return Math.round(getAssignedBlockLoad());
    }

    public int getSystemBlocks() {
        return systemData.get(DATA_SYSTEM_BLOCKS);
    }

    public int getSystemPotentialCapacity() {
        return systemData.get(DATA_SYSTEM_POTENTIAL_CAPACITY);
    }

    public int getSystemOperationalCapacity() {
        return systemData.get(DATA_SYSTEM_OPERATIONAL_CAPACITY);
    }

    public int getSystemCoreCount() {
        return systemData.get(DATA_SYSTEM_CORE_COUNT);
    }

    public int getCurrentSu() {
        return systemData.get(DATA_CURRENT_SU);
    }

    public float getTransitionSeconds() {
        return systemData.get(DATA_TRANSITION_CENTISECONDS) / 100.0F;
    }

    public int getSystemStatus() {
        return systemData.get(DATA_STATUS);
    }

    public void applySettings(
            Player player,
            boolean updateStrength,
            float cloakStrength,
            CloakRenderMode renderMode,
            boolean cloakConnectedSubLevels,
            boolean cloakRopeConnectedSubLevels
    ) {
        if (core == null || core.isRemoved()) {
            return;
        }

        core.setConnectionOptions(
                cloakConnectedSubLevels,
                cloakRopeConnectedSubLevels
        );
        core.setRenderMode(renderMode);

        if (updateStrength) {
            core.setManualCloakStrength(cloakStrength);
        }

        initialSettings = core.getSettings();
    }

    private static boolean canEditRevealTarget(CloakingCoreBlockEntity core) {
        if (core == null || core.isRemoved() || core.getCloakedSubLevelId() == null) {
            return false;
        }
        CloakingServerSettings config = CloakingServerSettings.fromConfig();
        return config.modEnabled() && config.proximityRevealEnabled()
                && core.getSystemMinimumRevealDistance() > config.fullyVisibleDistance();
    }

    public void applyRevealTarget(boolean fullyRevealed, int targetCenti) {
        if (canEditRevealTarget(core)) {
            core.setRevealTarget(fullyRevealed, targetCenti, serverRevealMinimum());
        }
    }

    public void applyFrequency(
            Player player,
            boolean first,
            ItemStack stack
    ) {
        if (core == null || core.isRemoved()) {
            return;
        }

        ItemStack normalized = stack.isEmpty()
                ? ItemStack.EMPTY
                : stack.copyWithCount(1);

        core.setLinkFrequency(first, normalized);

        frequencies.setItem(
                first ? FREQUENCY_FIRST_SLOT : FREQUENCY_SECOND_SLOT,
                normalized
        );

        broadcastChanges();
    }

    @Override
    public void broadcastChanges() {
        if (core != null && !core.isRemoved()) {
            // All opened menus, regardless of which Core they target, read
            // the authoritative system-wide frequency pair from their Core.
            // Vanilla's slot synchronization then sends differences to each
            // viewing client without a custom packet.
            ItemStack first = core.getLinkFrequency(true);
            ItemStack second = core.getLinkFrequency(false);
            if (!ItemStack.matches(frequencies.getItem(FREQUENCY_FIRST_SLOT), first)) {
                frequencies.setItem(FREQUENCY_FIRST_SLOT, first);
            }
            if (!ItemStack.matches(frequencies.getItem(FREQUENCY_SECOND_SLOT), second)) {
                frequencies.setItem(FREQUENCY_SECOND_SLOT, second);
            }
        }
        super.broadcastChanges();
    }

    @Override
    public ItemStack quickMoveStack(Player player, int index) {
        // The two ghost slots never participate in inventory transfers.
        if (index < INVENTORY_START || index >= INVENTORY_END) {
            return ItemStack.EMPTY;
        }
        Slot slot = slots.get(index);
        if (!slot.hasItem() || !slot.mayPickup(player)) {
            return ItemStack.EMPTY;
        }

        ItemStack stack = slot.getItem();
        ItemStack original = stack.copy();
        boolean moved = index < HOTBAR_START
                ? moveItemStackTo(stack, HOTBAR_START, INVENTORY_END, false)
                : moveItemStackTo(stack, INVENTORY_START, HOTBAR_START, false);
        if (!moved) {
            return ItemStack.EMPTY;
        }
        if (stack.isEmpty()) {
            slot.setByPlayer(ItemStack.EMPTY);
        } else {
            slot.setChanged();
        }
        slot.onTake(player, stack);
        return original;
    }

    @Override
    public boolean stillValid(Player player) {
        return core == null || !core.isRemoved();
    }

    public static final class FrequencySlot extends Slot {

        private final boolean first;

        public FrequencySlot(
                Container container,
                int slot,
                int x,
                int y,
                boolean first
        ) {
            super(container, slot, x, y);
            this.first = first;
        }

        public boolean isFirst() {
            return first;
        }

        @Override
        public boolean mayPlace(ItemStack stack) {
            return false;
        }

        @Override
        public boolean mayPickup(Player player) {
            return false;
        }

        @Override
        public int getMaxStackSize() {
            return 1;
        }
    }
}
