package net.runelite.client.plugins.custom.araxxor.actions;

import lombok.extern.slf4j.Slf4j;
import net.runelite.api.gameval.VarbitID;
import net.runelite.client.plugins.microbot.Microbot;
import net.runelite.client.plugins.microbot.util.magic.Rs2Magic;
import net.runelite.client.plugins.microbot.util.magic.thralls.Rs2Thrall;

/**
 * Keeps a ghost thrall up from the moment we enter the lair: the strongest tier we can cast (Greater > Superior >
 * Lesser).
 * <p>
 * Not {@link Rs2Thrall#isActive()} / {@link Rs2Thrall#cast}: the resurrection-active varbit (12413) stayed 1
 * for minutes with no thrall anywhere (live check, 2026-11-27) — likely because our trips teleport out while
 * a thrall is up (Cerberus, which doesn't, summons fine with those helpers). With it stuck, isActive() is
 * true and cast() refuses via canCast(), so this plugin never summoned. Whether ours is up comes from the
 * chat messages instead ({@link AraxxorContext#getThrallUntilTick()}), plus the real cast cooldown varbit.
 */
@Slf4j
public class ThrallAction implements AraxxorAction {

    private static final Rs2Thrall[] GHOSTS_STRONGEST_FIRST = {
            Rs2Thrall.GREATER_GHOST, Rs2Thrall.SUPERIOR_GHOST, Rs2Thrall.LESSER_GHOST
    };
    /** {@link VarbitID#SPELLBOOK} value of the Arceuus spellbook (0 = standard). */
    private static final int ARCEUUS_SPELLBOOK = 3;
    /** After an attempt, wait this long before trying again (the cast must register; no-runes spam). */
    private static final int RETRY_TICKS = 10;

    private int lastAttemptTick = -100;
    private boolean warned;

    @Override
    public int order() {
        return 460;
    }

    @Override
    public String key() {
        return "thrall";
    }

    @Override
    public boolean needsExecution(AraxxorState state) {
        int tick = AraxxorHelpers.tick();
        // In the lair (FIGHT phase), boss or not: summoned on entering, ready before Araxxor spawns.
        // Not during the walk-under enrage: casting opens the spellbook and the tab switches back stall the
        // loop for most of a tick, which made the cleave cycle miss its "outside" click.
        return state.config().summonThrall() && state.context().getPhase() == AraxxorContext.Phase.FIGHT
                && !state.walkUnder()
                && !state.executed("dodge")
                && !state.executed("enrage") && state.context().getLastMoveTick() != tick
                && tick - lastAttemptTick >= RETRY_TICKS
                && tick > state.context().getThrallUntilTick()
                && Microbot.getVarbitValue(VarbitID.ARCEUUS_RESURRECTION_COOLDOWN) == 0;
    }

    @Override
    public Object execute(AraxxorState state) {
        lastAttemptTick = AraxxorHelpers.tick();
        for (Rs2Thrall ghost : GHOSTS_STRONGEST_FIRST) {
            if (ghost.hasRequirements() && Rs2Magic.hasRequiredRunes(ghost)) {
                if (!state.claimClick()) {
                    return null;
                }
                boolean cast = Rs2Magic.cast(ghost);
                log.info("[araxxor] summoning {} -> {}", ghost, cast);
                return cast;
            }
        }
        if (!warned) {
            warned = true;
            String why = Microbot.getVarbitValue(VarbitID.SPELLBOOK) != ARCEUUS_SPELLBOOK
                    ? "you're not on the Arceuus spellbook"
                    : "check the Book of the Dead, Magic level and runes";
            log.warn("[araxxor] can't summon a ghost thrall — {}", why);
            Microbot.log("Araxxor: can't summon a thrall — " + why + ".");
        }
        return false;
    }
}
