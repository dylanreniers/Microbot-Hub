package net.runelite.client.plugins.custom.araxxor.actions;

import lombok.extern.slf4j.Slf4j;
import net.runelite.api.NPC;
import net.runelite.client.plugins.custom.araxxor.constants.AraxxorConstants;
import net.runelite.client.plugins.microbot.Microbot;
import net.runelite.client.plugins.microbot.util.player.Rs2Player;

import java.util.function.Supplier;

/**
 * (Re)attacks Araxxor. After ANY move (dodge, drip line, ruptura step) he must be clicked again — the game
 * can still report us as interacting with him after a walk, and then nothing ever re-attacked during the
 * enrage (cleave dodge every 4 ticks) until the food ran out. So: attack when not engaged, or when we moved
 * since the last attack click.
 * <p>
 * Holds while: a dodge clicked this pass or we're still walking (an attack click would cancel the walk),
 * Acid Drip is on, we stand on a tile that's about to be hit (the dodge moves us first), an araxyte is being
 * killed or the melee weapon isn't back on, a ruptura is close, or right after the drip step-back.
 */
@Slf4j
public class AttackAction implements AraxxorAction {

    @Override
    public int order() {
        return 500;
    }

    @Override
    public String key() {
        return "attack";
    }

    @Override
    public boolean needsExecution(AraxxorState state) {
        AraxxorContext ctx = state.context();
        int tick = AraxxorHelpers.tick();
        if (!state.fighting() || state.walkUnder() || state.executed("dodge") || state.executed("enrage") || state.executed("ruptura") || state.executed("minion")
                || tick == ctx.getLastMoveTick() || tick < ctx.getHoldAttackUntilTick()
                || ctx.isAcidDripActive(tick) || MinionAction.hasTarget(state) || Rs2Player.isMoving()) {
            return false;
        }
        boolean movedSinceAttack = ctx.getLastMoveTick() > ctx.getLastAttackTick();
        if (ctx.isEngaged() && !movedSinceAttack) {
            return false;
        }
        SceneTile player = AraxxorHelpers.playerTile();
        if (player == null || ctx.dangerTiles(tick, AraxxorConstants.CLEAVE_LAND_TICKS).contains(player)) {
            return false;
        }
        return !AraxxorHelpers.needsSwitch(ctx.getMeleeSetup()) && !rupturaClose(ctx, player);
    }

    @Override
    public Object execute(AraxxorState state) {
        if (!state.claimClick()) {
            return null;
        }
        Boolean attacked = Microbot.getClientThread().invoke((Supplier<Boolean>) () -> Microbot.getRs2NpcCache().query()
                .withId(AraxxorConstants.ARAXXOR_ID)
                .interact("Attack"));
        if (Boolean.TRUE.equals(attacked)) {
            state.context().setLastAttackTick(AraxxorHelpers.tick());
        }
        log.info("[araxxor] attack -> {}", attacked);
        return attacked;
    }

    /** Hold while a ruptura is about to blow next to us or we just ran back from it — an attack click would
     *  walk us back into it. Until then keep hitting while it walks over. */
    private static boolean rupturaClose(AraxxorContext ctx, SceneTile player) {
        NPC ruptura = ctx.getRuptura();
        if (ruptura == null) {
            return false;
        }
        if (ctx.getRupturaRanFrom() == ruptura) {
            return true;
        }
        SceneTile rupturaTile = AraxxorHelpers.npcTile(ruptura);
        return rupturaTile != null && player.distanceTo(rupturaTile) <= AraxxorConstants.RUPTURA_LURE_RUN_DISTANCE;
    }
}
