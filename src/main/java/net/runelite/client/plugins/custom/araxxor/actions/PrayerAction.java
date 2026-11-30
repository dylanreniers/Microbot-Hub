package net.runelite.client.plugins.custom.araxxor.actions;

import lombok.extern.slf4j.Slf4j;
import net.runelite.client.plugins.custom.araxxor.constants.AraxxorConstants;
import net.runelite.client.plugins.microbot.util.prayer.Rs2Prayer;
import net.runelite.client.plugins.microbot.util.prayer.Rs2PrayerEnum;

/**
 * Camps Protect from Melee and the configured offensive prayer while Araxxor is alive. Uses the one-arg
 * toggle (the two-arg one sleepUntils up to 10s when a click doesn't land) with a short pending guard so a
 * click that hasn't registered yet isn't clicked again (which would toggle it back off).
 */
@Slf4j
public class PrayerAction implements AraxxorAction {

    private Rs2PrayerEnum pending;
    private int pendingTick = -100;

    @Override
    public int order() {
        return 60;
    }

    @Override
    public String key() {
        return "prayer";
    }

    @Override
    public boolean needsExecution(AraxxorState state) {
        return state.fighting() && !Rs2Prayer.isOutOfPrayer() && missingPrayer(state) != null;
    }

    @Override
    public Object execute(AraxxorState state) {
        Rs2PrayerEnum prayer = missingPrayer(state);
        int tick = AraxxorHelpers.tick();
        if (prayer == null || (prayer == pending && tick - pendingTick <= AraxxorConstants.PRAYER_PENDING_TICKS)
                || !state.claimClick()) {
            return null;
        }
        log.info("[araxxor] prayer on: {}", prayer);
        Rs2Prayer.toggle(prayer);
        pending = prayer;
        pendingTick = tick;
        return prayer;
    }

    /** Protect from Melee first, then the offensive prayer; null when both are up. */
    private Rs2PrayerEnum missingPrayer(AraxxorState state) {
        if (!Rs2Prayer.isPrayerActive(Rs2PrayerEnum.PROTECT_MELEE)) {
            return Rs2PrayerEnum.PROTECT_MELEE;
        }
        Rs2PrayerEnum offensive = state.config().offensivePrayer().getPrayer();
        if (offensive != null && !Rs2Prayer.isPrayerActive(offensive)) {
            return offensive;
        }
        return null;
    }
}
