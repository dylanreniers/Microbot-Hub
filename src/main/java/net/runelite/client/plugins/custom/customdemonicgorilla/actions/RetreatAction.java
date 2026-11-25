package net.runelite.client.plugins.custom.customdemonicgorilla.actions;

import lombok.extern.slf4j.Slf4j;
import net.runelite.api.HeadIcon;
import net.runelite.api.Skill;
import net.runelite.client.plugins.custom.customdemonicgorilla.CustomDemonicGorillaConfig;
import net.runelite.client.plugins.custom.customdemonicgorilla.actions.GorillaContext.State;
import net.runelite.client.plugins.microbot.Microbot;
import net.runelite.client.plugins.microbot.api.tileobject.models.Rs2TileObjectModel;
import net.runelite.client.plugins.microbot.util.camera.Rs2Camera;
import net.runelite.client.plugins.microbot.util.inventory.Rs2Inventory;
import net.runelite.client.plugins.microbot.util.magic.Rs2Magic;
import net.runelite.client.plugins.microbot.util.player.Rs2Player;
import net.runelite.client.plugins.microbot.util.poh.PohTeleports;
import net.runelite.client.plugins.skillcalculator.skills.MagicAction;

import static net.runelite.client.plugins.custom.customdemonicgorilla.actions.GorillaHelpers.SAFE_LOCATION;
import static net.runelite.client.plugins.microbot.util.Global.sleep;
import static net.runelite.client.plugins.microbot.util.Global.sleepUntil;

/**
 * FIGHTING phase: when supplies run out, cast Teleport to House, drink from the Ornate pool of
 * Rejuvenation (restores HP, prayer, stats and spec — so banking no longer spends food/prayer potions
 * topping up), then commune the Royal seed pod to the Grand Tree, drop prayers and switch back to
 * travel gear, and return to BANKING. If the spell can't be cast it falls back to communing the pod
 * straight from the cave (banking then tops up with food/potions as before). Runs before any attacking
 * this tick so we bail as soon as we're low; setting the status to BANKING short-circuits the rest of
 * the fight pipeline.
 */
@Slf4j
public class RetreatAction implements GorillaAction {

    private static final String POOL_NAME = "Ornate pool of Rejuvenation";
    private static final int TELEPORT_TIMEOUT_MS = 20_000;
    private static final int POOL_ATTEMPTS = 3;
    private static final int POOL_ATTEMPT_TIMEOUT_MS = 8_000;

    @Override
    public int order() {
        return 350;
    }

    @Override
    public String key() {
        return "retreat";
    }

    @Override
    public boolean needsExecution(GorillaState state) {
        return state.context().getBotStatus() == State.FIGHTING
                && GorillaHelpers.shouldRetreat(state.config());
    }

    @Override
    public Object execute(GorillaState state) {
        GorillaContext ctx = state.context();
        CustomDemonicGorillaConfig config = state.config();

        ctx.setCurrentTarget(null);
        ctx.setCurrentOverheadIcon(null);
        ctx.setCurrentTripKillCount(0);
        Microbot.pauseAllScripts.compareAndSet(false, true);
        // The client's can't-reach recovery web-walks to the object, but the walker can't path inside the
        // POH instance, so the pool interact would fail at once. The game's own click-to-walk reaches house
        // objects fine, so switch the recovery off for the trip.
        boolean cantReachDetection = Microbot.isCantReachTargetDetectionEnabled;
        Microbot.isCantReachTargetDetectionEnabled = false;
        try {
            if (teleportHome()) {
                // Nothing attacks us in the house, so prayers can go off before the pool.
                GorillaHelpers.disableAllPrayers(ctx);
                restoreAtPool();
            } else {
                GorillaHelpers.logOnce(ctx, "Teleport to House failed (missing runes / wrong spellbook?) — seed pod straight to the bank");
            }
            Rs2Inventory.interact("Royal seed pod", "Commune");
            sleepUntil(() -> SAFE_LOCATION.equals(
                    Microbot.getClientThread().invoke(() -> Microbot.getClient().getLocalPlayer().getWorldLocation())), 10_000);
        } finally {
            Microbot.isCantReachTargetDetectionEnabled = cantReachDetection;
        }
        GorillaHelpers.disableAllPrayers(ctx);
        Microbot.pauseAllScripts.compareAndSet(true, false);
        ctx.setBotStatus(State.BANKING);
        Microbot.log("Changing to default gear");
        GorillaHelpers.switchGear(ctx, config, HeadIcon.RANGED);
        return State.BANKING;
    }

    /** Cast the standard-spellbook Teleport to House and wait until we're inside the POH. False if it
     *  can't be cast (missing runes / wrong spellbook) or didn't fire. */
    private boolean teleportHome() {
        if (PohTeleports.isInHouse()) {
            return true;
        }
        if (!Rs2Magic.cast(MagicAction.TELEPORT_TO_HOUSE)) {
            return false;
        }
        if (!sleepUntil(PohTeleports::isInHouse, TELEPORT_TIMEOUT_MS)) {
            return false;
        }
        sleep(600, 1000);
        return true;
    }

    /** Drink from the Ornate pool until HP and prayer are full. The interact result is unreliable right
     *  after the teleport, so judge by the restore itself and re-click if it hasn't happened yet. */
    private void restoreAtPool() {
        for (int attempt = 1; attempt <= POOL_ATTEMPTS; attempt++) {
            log.info("[retreat] drinking from the {} (attempt {})", POOL_NAME, attempt);
            clickPool();
            if (sleepUntil(() -> isFull(Skill.HITPOINTS) && isFull(Skill.PRAYER), POOL_ATTEMPT_TIMEOUT_MS)) {
                return;
            }
        }
        log.warn("[retreat] the pool didn't restore HP/prayer after {} attempts", POOL_ATTEMPTS);
    }

    private void clickPool() {
        Rs2TileObjectModel pool = Microbot.getRs2TileObjectCache()
                .query().withName(POOL_NAME).nearestOnClientThread();
        if (pool == null) {
            log.warn("[retreat] '{}' not found in the house", POOL_NAME);
            return;
        }
        if (!Rs2Camera.isTileOnScreen(pool)) {
            Rs2Camera.turnTo(pool);
        }
        pool.click();
    }

    private static boolean isFull(Skill skill) {
        return Rs2Player.getBoostedSkillLevel(skill) >= Rs2Player.getRealSkillLevel(skill);
    }
}
