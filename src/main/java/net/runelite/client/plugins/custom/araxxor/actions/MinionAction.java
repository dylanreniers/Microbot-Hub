package net.runelite.client.plugins.custom.araxxor.actions;

import lombok.extern.slf4j.Slf4j;
import net.runelite.api.NPC;
import net.runelite.api.Player;
import net.runelite.client.plugins.custom.araxxor.constants.AraxxorConstants;
import net.runelite.client.plugins.microbot.Microbot;
import net.runelite.client.plugins.microbot.util.Rs2InventorySetup;

import java.util.function.Supplier;

/**
 * Kills mirrorbacks (they reflect damage we deal to Araxxor) and acidics with the range-switch setup, so the
 * mirrorback's melee recoil never applies; mirrorback first. With no araxyte to kill it switches back to the
 * melee setup, and {@link AttackAction} holds until that's on. Waits while a dodge or Acid Drip walk is on
 * (an attack click would cancel the walk).
 */
@Slf4j
public class MinionAction implements AraxxorAction {

    private boolean warnedNoRangeSetup;

    @Override
    public int order() {
        return 400;
    }

    @Override
    public String key() {
        return "minion";
    }

    @Override
    public boolean needsExecution(AraxxorState state) {
        AraxxorContext ctx = state.context();
        int tick = AraxxorHelpers.tick();
        if (!state.fighting() || state.walkUnder() || state.executed("dodge") || state.executed("ruptura")
                || state.executed("enrage")
                || ctx.getLastMoveTick() == tick || ctx.isAcidDripActive(tick)) {
            return false;
        }
        NPC target = target(state);
        Rs2InventorySetup wanted = target != null ? ctx.getRangeSetup() : ctx.getMeleeSetup();
        return AraxxorHelpers.needsSwitch(wanted) || (target != null && !isAttacking(target));
    }

    @Override
    public Object execute(AraxxorState state) {
        AraxxorContext ctx = state.context();
        NPC target = target(state);
        Rs2InventorySetup wanted = target != null ? ctx.getRangeSetup() : ctx.getMeleeSetup();
        if (AraxxorHelpers.needsSwitch(wanted)) {
            if (!state.claimClick()) {
                return null;
            }
            log.info("[araxxor] switching to the {} setup", target != null ? "range" : "melee");
            AraxxorHelpers.switchTo(wanted);
            return "switch";
        }
        if (target == null || !state.claimClick()) {
            return null;
        }
        int id = target == ctx.getMirrorback() ? AraxxorConstants.MIRRORBACK_ID : AraxxorConstants.ACIDIC_ID;
        Boolean attacked = Microbot.getClientThread().invoke((Supplier<Boolean>) () -> Microbot.getRs2NpcCache().query()
                .withId(id)
                .interact("Attack"));
        log.info("[araxxor] attacking the {} -> {}", id == AraxxorConstants.MIRRORBACK_ID ? "mirrorback" : "acidic", attacked);
        return attacked;
    }

    /** The araxyte to kill now: a mirrorback first, then an acidic; null if none (or no range setup). While
     *  enraged with the walk-under method {@link EnrageAction} kills them in its own cycle instead. */
    private NPC target(AraxxorState state) {
        if (state.walkUnder()) {
            return null;
        }
        AraxxorContext ctx = state.context();
        if (ctx.getRangeSetup() == null) {
            if (!warnedNoRangeSetup && (ctx.getMirrorback() != null || ctx.getAcidic() != null)) {
                log.warn("[araxxor] no range switch setup configured — leaving araxytes alone");
                warnedNoRangeSetup = true;
            }
            return null;
        }
        return pickTarget(state);
    }

    /**
     * Shared with {@link EnrageAction}: the araxyte to shoot NOW (mirrorback first) — once it's within crossbow
     * range with line of sight from where we stand, OR once it has stopped moving. Shooting at one that's
     * still walking over dragged us off Araxxor (out of his melee range he hits with magic through Protect
     * from Melee); but an acidic attacks from beyond our crossbow range and never comes closer, so once it
     * stands still we go for it (the attack click walks us just into range).
     */
    static NPC pickTarget(AraxxorState state) {
        NPC live = liveTarget(state);
        if (live == null) {
            return null;
        }
        if (state.context().minionStopped(live, AraxxorHelpers.tick(), STOPPED_TICKS)) {
            return live;
        }
        // Already holding the range switch: a little slack, so one stepping at the edge doesn't flip-flop gear.
        boolean rangeOn = !AraxxorHelpers.needsSwitch(state.context().getRangeSetup());
        int range = AraxxorConstants.RANGED_ATTACK_RANGE + (rangeOn ? RANGE_SLACK : 0);
        return AraxxorHelpers.canShootFrom(AraxxorHelpers.playerTile(), live, range) ? live : null;
    }

    /** Not moved for this many ticks = it reached its attack spot. */
    private static final int STOPPED_TICKS = 2;

    /** Extra tiles of range while the crossbow is already on. */
    private static final int RANGE_SLACK = 2;

    /** The araxyte we'll kill once it's in range (mirrorback first), or null. */
    static NPC liveTarget(AraxxorState state) {
        AraxxorContext ctx = state.context();
        if (ctx.getRangeSetup() == null) {
            return null;
        }
        if (state.config().killMirrorback() && alive(ctx.getMirrorback())) {
            return ctx.getMirrorback();
        }
        if (state.config().killAcidic() && alive(ctx.getAcidic())) {
            return ctx.getAcidic();
        }
        return null;
    }

    /** Actor state is read on the client thread. */
    private static boolean alive(NPC npc) {
        return npc != null && Boolean.TRUE.equals(Microbot.getClientThread().invoke((Supplier<Boolean>) () -> !npc.isDead()));
    }

    private static boolean isAttacking(NPC npc) {
        return Boolean.TRUE.equals(Microbot.getClientThread().invoke((Supplier<Boolean>) () -> {
            Player me = Microbot.getClient().getLocalPlayer();
            return me != null && me.getInteracting() == npc;
        }));
    }

    /** Shared with {@link AttackAction}: true while an araxyte in range should be shot instead of hitting Araxxor. */
    static boolean hasTarget(AraxxorState state) {
        return !state.walkUnder() && pickTarget(state) != null;
    }
}
