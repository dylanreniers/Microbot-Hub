package net.runelite.client.plugins.custom.cerberus.actions;

import lombok.extern.slf4j.Slf4j;
import net.runelite.api.coords.WorldPoint;
import net.runelite.client.plugins.custom.cerberus.constants.CerberusConstants;
import net.runelite.client.plugins.microbot.Microbot;
import net.runelite.client.plugins.microbot.util.combat.Rs2Combat;
import net.runelite.client.plugins.microbot.util.player.Rs2Player;

/**
 * Spends special attack energy on her with the equipped weapon, while there's at least the configured
 * cost left. Without no-ghosts it specs as soon as the fight starts; with no-ghosts only from attack 14,
 * when we start damaging her again (speccing earlier could drop her below 400 and force a reset).
 * Clicks only outside flick windows.
 */
@Slf4j
public class SpecAttackAction implements CerberusAction {

    /** The orb's sprite lags the click by a tick or so; don't click it again before this. */
    private static final int SPEC_CLICK_COOLDOWN_TICKS = 3;

    @Override
    public int order() {
        return 470;
    }

    @Override
    public String key() {
        return "spec";
    }

    @Override
    public boolean needsExecution(CerberusState state) {
        CerberusContext ctx = state.context();
        if (!state.config().useSpecialAttack() || ctx.getPhase() != CerberusContext.Phase.FIGHT
                || !ctx.isFightActive() || ctx.isHoldingDamage() || ctx.isPrayerCritical() || Rs2Player.isMoving()) {
            return false;
        }
        if (state.config().noGhosts() && ctx.isCounterSynced()
                && ctx.getAttackCount() < CerberusConstants.NO_GHOSTS_SAFE_ATTACK) {
            return false;
        }
        WorldPoint player = Rs2Player.getWorldLocation();
        return player != null && !ctx.lavaTiles().contains(player)
                && Rs2Combat.getSpecEnergy() >= energyRequired(state);
    }

    @Override
    public Object execute(CerberusState state) {
        CerberusContext ctx = state.context();
        int tick = Microbot.getClient().getTickCount();
        if (Rs2Combat.getSpecState() || tick - ctx.getLastSpecClickTick() < SPEC_CLICK_COOLDOWN_TICKS
                || !state.claimClick()) {
            return "spec-armed"; // fires on our next swing; AttackAction keeps us attacking
        }
        boolean clicked = Rs2Combat.setSpecState(true, energyRequired(state));
        ctx.setLastSpecClickTick(tick);
        log.info("[cerberus] special attack ({}% energy) -> {}", Rs2Combat.getSpecEnergy() / 10, clicked);
        return clicked;
    }

    /** The configured percentage in the varp's units (1000 = full bar). */
    private static int energyRequired(CerberusState state) {
        return state.config().specEnergy() * 10;
    }
}
