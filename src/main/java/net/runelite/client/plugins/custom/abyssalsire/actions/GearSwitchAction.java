package net.runelite.client.plugins.custom.abyssalsire.actions;

import lombok.extern.slf4j.Slf4j;
import net.runelite.client.plugins.microbot.util.Rs2InventorySetup;
import net.runelite.client.plugins.microbot.util.inventory.Rs2Inventory;
import net.runelite.client.plugins.microbot.util.player.Rs2Player;

/**
 * Swaps to the phase's setup (range for phase 1, melee for phases 2-3). Equipping is mouseless and
 * does not interrupt movement, but the combat actions hold their attack click until the gear matches
 * (see {@link SireHelpers#gearReady}), so this always has a free tick to equip a mismatched piece.
 * {@code wearEquipment()} equips the mismatched pieces per call.
 *
 * <p>Before a kill starts, the swap is HELD until the pre-kill eat is done (EatAction, order 100):
 * eating first heals and frees inventory slots so the gear swap always has room. If the inventory is
 * still full (we arrive at full HP from the Ornate pool, so nothing gets eaten), it scatters Abyssal ashes
 * or eats a karambwan to free one slot before swapping.
 */
@Slf4j
public class GearSwitchAction implements SireAction {

    private static final String ABYSSAL_ASHES = "Abyssal ashes";
    private static final String KARAMBWAN = "Cooked karambwan";

    @Override
    public int order() {
        return 400;
    }

    @Override
    public String key() {
        return "gear-switch";
    }

    @Override
    public boolean needsExecution(SireState state) {
        SireContext ctx = state.context();
        Rs2InventorySetup setup = SireHelpers.desiredSetup(ctx);
        if (setup == null || setup.doesEquipmentMatch()) {
            return false;
        }
        // Eat first: hold the swap while a pre-kill top-up is still pending, so there's inventory room.
        return !prekillEatPending(ctx);
    }

    @Override
    public Object execute(SireState state) {
        SireContext ctx = state.context();
        Rs2InventorySetup setup = SireHelpers.desiredSetup(ctx);
        // The Ornate pool leaves us at full HP, so the pre-kill eat no longer frees a slot — and a full
        // inventory can't take the item a swap unequips (e.g. the melee weapon + defender coming off for
        // the range weapon). Free one slot first, then equip next tick.
        if (Rs2Inventory.isFull()) {
            return freeSlot(ctx);
        }
        log.info("[sire] equipping {} setup", ctx.getPhase() == SirePhase.PHASE1 ? "range" : "melee");
        setup.wearEquipment();
        return setup.doesEquipmentMatch();
    }

    /** Scatter Abyssal ashes, or else eat a karambwan, to make room for the gear swap. */
    private boolean freeSlot(SireContext ctx) {
        if (Rs2Inventory.hasItem(ABYSSAL_ASHES)) {
            log.info("[sire] inventory full — scattering {} to make room for the gear swap", ABYSSAL_ASHES);
            Rs2Inventory.interact(ABYSSAL_ASHES, "Scatter");
        } else if (Rs2Inventory.hasItem(KARAMBWAN)) {
            log.info("[sire] inventory full — eating a karambwan to make room for the gear swap");
            Rs2Inventory.interact(KARAMBWAN, "Eat");
            ctx.setLastEatMs(System.currentTimeMillis());
        } else {
            log.warn("[sire] inventory full and no {} or {} to free a slot — gear swap may fail",
                    ABYSSAL_ASHES, KARAMBWAN);
            return false;
        }
        Rs2Inventory.waitForInventoryChanges(1_800);
        return false; // equip on the next tick, now that there's room
    }

    /** True while, before a kill, we still need to (and can) eat up to the start-kill HP threshold. */
    private boolean prekillEatPending(SireContext ctx) {
        return ctx.getPhase() == SirePhase.PHASE1
                && !ctx.isFightStarted()
                && Rs2Player.getHealthPercentage() <= ctx.getStartKillMinHpPercent()
                && !Rs2Inventory.getInventoryFood().isEmpty();
    }
}
