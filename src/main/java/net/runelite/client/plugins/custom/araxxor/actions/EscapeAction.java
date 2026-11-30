package net.runelite.client.plugins.custom.araxxor.actions;

import lombok.extern.slf4j.Slf4j;
import net.runelite.client.plugins.microbot.util.inventory.Rs2Inventory;
import net.runelite.client.plugins.microbot.util.player.Rs2Player;

/**
 * Mid-fight emergency: below the escape HP with no food left, hand over to the trip — its first step is
 * the house tablet, which gets us out of the lair at once (then POH restore -> Ver Sinhaza -> bank -> lair).
 */
@Slf4j
public class EscapeAction implements AraxxorAction {

    @Override
    public int order() {
        return 50;
    }

    @Override
    public String key() {
        return "escape";
    }

    @Override
    public boolean needsExecution(AraxxorState state) {
        int escapeAt = state.config().escapeHpPercent();
        return escapeAt > 0 && state.fighting()
                && Rs2Player.getHealthPercentage() <= escapeAt
                && Rs2Inventory.getInventoryFood().isEmpty();
    }

    @Override
    public Object execute(AraxxorState state) {
        log.warn("[araxxor] {}% HP and out of food — escaping", (int) Rs2Player.getHealthPercentage());
        state.context().setPhase(AraxxorContext.Phase.TRAVEL);
        return true;
    }
}
