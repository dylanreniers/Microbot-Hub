package net.runelite.client.plugins.custom.thrallsummoner;

import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.gameval.VarbitID;
import net.runelite.client.plugins.microbot.Microbot;
import net.runelite.client.plugins.microbot.Script;
import net.runelite.client.plugins.microbot.globval.enums.InterfaceTab;
import net.runelite.client.plugins.microbot.util.magic.Rs2Magic;
import net.runelite.client.plugins.microbot.util.magic.thralls.Rs2Thrall;
import net.runelite.client.plugins.microbot.util.player.Rs2Player;
import net.runelite.client.plugins.microbot.util.tabs.Rs2Tab;

import java.util.concurrent.TimeUnit;

/**
 * Keeps the configured thrall up while we're in combat: whenever we're fighting and no thrall is up (and the
 * resurrection cooldown is over), summon the strongest tier we can cast.
 *
 * <p>Up/down comes from the chat messages the plugin feeds in ({@link #setThrallUntilTick}), not from
 * {@link Rs2Thrall#isActive()}: its resurrection-active varbit can stay 1 without a thrall after teleporting.
 */
@Slf4j
public class ThrallSummonerScript extends Script {

    private static final int ARCEUUS_SPELLBOOK = 3;
    /** After a cast attempt, wait this long before trying again (the cast must register; no-runes spam). */
    private static final int RETRY_TICKS = 5;

    /** Our thrall is up until this tick (set from chat by the plugin), -1 when none. */
    @Setter
    private volatile int thrallUntilTick = -1;
    private int lastAttemptTick = -100;
    private boolean cantCastWarned;

    public boolean run(ThrallSummonerConfig config) {
        thrallUntilTick = -1;
        lastAttemptTick = -100;
        cantCastWarned = false;
        mainScheduledFuture = scheduledExecutorService.scheduleWithFixedDelay(() -> {
            try {
                if (!super.run() || !Microbot.isLoggedIn()) {
                    return;
                }
                int tick = Microbot.getClient().getTickCount();
                if (!Rs2Player.isInCombat() || tick <= thrallUntilTick || tick - lastAttemptTick < RETRY_TICKS
                        || Microbot.getVarbitValue(VarbitID.ARCEUUS_RESURRECTION_COOLDOWN) != 0) {
                    return;
                }
                summon(config.thrall(), tick);
            } catch (Exception ex) {
                log.error("[thrallsummoner] loop error", ex);
            }
        }, 0, 600, TimeUnit.MILLISECONDS);
        return true;
    }

    private void summon(ThrallSummonerConfig.Thrall thrall, int tick) {
        lastAttemptTick = tick;
        for (Rs2Thrall tier : thrall.getTiersStrongestFirst()) {
            if (tier.hasRequirements() && Rs2Magic.hasRequiredRunes(tier)) {
                boolean cast = Rs2Magic.cast(tier);
                log.info("[thrallsummoner] summoning {} -> {}", tier, cast);
                if (cast) {
                    Rs2Tab.switchTo(InterfaceTab.INVENTORY);
                    cantCastWarned = false;
                }
                return;
            }
        }
        if (!cantCastWarned) {
            cantCastWarned = true;
            String why = Microbot.getVarbitValue(VarbitID.SPELLBOOK) != ARCEUUS_SPELLBOOK
                    ? "you're not on the Arceuus spellbook"
                    : "check the Book of the Dead, Magic level and runes";
            log.warn("[thrallsummoner] can't summon a {} thrall — {}", thrall, why);
            Microbot.log("Thrall Summoner: can't summon a thrall — " + why + ".");
        }
    }

    @Override
    public void shutdown() {
        thrallUntilTick = -1;
        super.shutdown();
    }
}
