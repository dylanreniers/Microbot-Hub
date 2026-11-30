package net.runelite.client.plugins.custom.araxxor.actions;

import lombok.extern.slf4j.Slf4j;
import net.runelite.api.Skill;
import net.runelite.api.coords.WorldPoint;
import net.runelite.client.plugins.custom.araxxor.AraxxorPlugin;
import net.runelite.client.plugins.custom.araxxor.constants.AraxxorConstants;
import net.runelite.client.plugins.microbot.Microbot;
import net.runelite.client.plugins.microbot.api.tileobject.models.Rs2TileObjectModel;
import net.runelite.client.plugins.microbot.util.Rs2InventorySetup;
import net.runelite.client.plugins.microbot.util.bank.Rs2Bank;
import net.runelite.client.plugins.microbot.util.camera.Rs2Camera;
import net.runelite.client.plugins.microbot.util.dialogues.Rs2Dialogue;
import net.runelite.client.plugins.microbot.util.inventory.Rs2Inventory;
import net.runelite.client.plugins.microbot.util.player.Rs2Player;
import net.runelite.client.plugins.microbot.util.poh.PohTeleports;
import net.runelite.client.plugins.microbot.util.prayer.Rs2Prayer;
import net.runelite.client.plugins.microbot.util.skills.slayer.Rs2Slayer;
import net.runelite.client.plugins.microbot.util.walker.Rs2Walker;

import java.util.function.BooleanSupplier;

import static net.runelite.client.plugins.microbot.util.Global.sleep;
import static net.runelite.client.plugins.microbot.util.Global.sleepUntil;

/**
 * Leaves for supplies (TRAVEL) or ends the run (FINISH), as ONE blocking sequence on the tick worker — the
 * Rs2 teleport/bank/walk helpers all block, so a linear script fits them better than a per-tick machine:
 * <ul>
 *   <li>house tablet (skipped when we're already outside the lair at full HP/prayer) -> POH pool</li>
 *   <li>Drakan's medallion -> Ver Sinhaza</li>
 *   <li>FINISH, or no slayer task left: stop the plugin here</li>
 *   <li>bank: load the melee setup</li>
 *   <li>walk to the cave north-east of Darkmeyer -> Enter -> web tunnel -> wait for the lair</li>
 * </ul>
 * Any failed step stops the bot (STOPPED) rather than looping, so the problem is visible.
 */
@Slf4j
public class TripAction implements AraxxorAction {

    private static final int STEP_TIMEOUT_MS = 20_000;
    private static final int WALK_TIMEOUT_MS = 120_000;
    private static final int POOL_ATTEMPTS = 3;
    private static final int POOL_ATTEMPT_TIMEOUT_MS = 8_000;
    /** Closer than this to the cave entrance, walk instead of using the medallion. */
    private static final int NEAR_CAVE_DISTANCE = 60;
    private static final int TELEPORT_ATTEMPTS = 3;
    private static final int TELEPORT_WAIT_MS = 5_000;
    private static final int TUNNEL_ATTEMPTS = 3;
    /** On entering the lair, run this many tiles west into the arena (Araxxor spawns west of the entry). */
    private static final int ARENA_RUN_TILES = 6;
    private static final int TUNNEL_TIMEOUT_MS = 10_000;

    @Override
    public int order() {
        return 800;
    }

    @Override
    public String key() {
        return "trip";
    }

    @Override
    public boolean needsExecution(AraxxorState state) {
        AraxxorContext.Phase phase = state.context().getPhase();
        return phase == AraxxorContext.Phase.TRAVEL || phase == AraxxorContext.Phase.FINISH;
    }

    @Override
    public Object execute(AraxxorState state) {
        AraxxorContext ctx = state.context();
        boolean finishing = ctx.getPhase() == AraxxorContext.Phase.FINISH;
        // The client's can't-reach recovery web-walks to the object, but the walker can't path inside the POH
        // instance; the game's own click-to-walk reaches house objects fine, so switch it off for the trip.
        boolean cantReachDetection = Microbot.isCantReachTargetDetectionEnabled;
        Microbot.isCantReachTargetDetectionEnabled = false;
        try {
            if (runTrip(state, finishing)) {
                return finishing ? "finished" : "in-lair";
            }
            if (inLair()) {
                // Never go idle inside the lair: keep praying/eating/fighting (the escape re-triggers if needed).
                log.error("[araxxor] couldn't leave the lair — back to fighting");
                Microbot.log("Araxxor: couldn't leave the lair — fighting on.");
                ctx.setPhase(AraxxorContext.Phase.FIGHT);
                return "stuck-in-lair";
            }
            log.error("[araxxor] trip aborted; the bot is now idle. Check the step above.");
            Microbot.log("Araxxor: trip aborted — the bot is idle. See the [araxxor] log lines for the failed step.");
            ctx.setPhase(AraxxorContext.Phase.STOPPED);
            return "aborted";
        } catch (Exception ex) {
            log.error("[araxxor] trip threw; aborting.", ex);
            Microbot.log("Araxxor: trip failed with an error — the bot is idle.");
            ctx.setPhase(AraxxorContext.Phase.STOPPED);
            return "error";
        } finally {
            Microbot.isCantReachTargetDetectionEnabled = cantReachDetection;
        }
    }

    private boolean runTrip(AraxxorState state, boolean finishing) {
        AraxxorContext ctx = state.context();
        Rs2Prayer.disableAllPrayers();

        if (ctx.isDirectToLair() && !finishing) {
            ctx.setDirectToLair(false);
            return goStraightToLair(state);
        }

        boolean needsRestore = !isHpFull() || !isPrayerFull() || inLair();
        if (needsRestore || finishing) {
            if (!teleportHome() || !restoreAtPool()) {
                return false;
            }
        }
        if (!medallionToVerSinhaza()) {
            return false;
        }

        if (finishing || (state.config().stopWhenTaskDone() && !Rs2Slayer.hasSlayerTask())) {
            log.info("[araxxor] slayer task done after {} kills — stopping at Ver Sinhaza", ctx.getKills());
            ctx.setPhase(AraxxorContext.Phase.STOPPED);
            Microbot.stopPlugin(AraxxorPlugin.class);
            return true;
        }

        if (state.config().restockAtBank() && !restock(ctx.getMeleeSetup())) {
            return false;
        }
        if (!enterCave() || !enterLair(ctx)) {
            return false;
        }
        ctx.setPhase(AraxxorContext.Phase.FIGHT);
        log.info("[araxxor] in the lair — fighting");
        return true;
    }

    /**
     * Started geared and stocked (inventory matches the melee setup): no POH, no bank. Medallion only when
     * we're not already near the cave; skip the entrance when we're already inside it.
     */
    private boolean goStraightToLair(AraxxorState state) {
        AraxxorContext ctx = state.context();
        if (state.config().stopWhenTaskDone() && !Rs2Slayer.hasSlayerTask()) {
            log.info("[araxxor] no slayer task — nothing to do");
            ctx.setPhase(AraxxorContext.Phase.STOPPED);
            Microbot.stopPlugin(AraxxorPlugin.class);
            return true;
        }
        log.info("[araxxor] inventory ready — going straight to Araxxor");
        if (!inCave() && !near(AraxxorConstants.CAVE_ENTRANCE, NEAR_CAVE_DISTANCE) && !medallionToVerSinhaza()) {
            return false;
        }
        if (!inCave() && !enterCave()) {
            return false;
        }
        if (!enterLair(ctx)) {
            return false;
        }
        ctx.setPhase(AraxxorContext.Phase.FIGHT);
        log.info("[araxxor] in the lair — fighting");
        return true;
    }

    /** In the cave outside the lair (underground, not the lair instance). */
    private boolean inCave() {
        WorldPoint me = Rs2Player.getWorldLocation();
        return me != null && me.getY() > 9000 && me.distanceTo(AraxxorConstants.LAIR_TUNNEL_SPOT) < 60 && !inLair();
    }

    // ---- Steps ----

    /**
     * House tablet, re-clicked until we're home. From the lair this is the escape, so it must not give up
     * early: Global.sleepUntil returns false the moment the human touches mouse/keyboard (that ended the
     * first escape after 7s and left us to die), so wait with {@link #waitFor} instead. If the tablet won't
     * take us, Drakan's medallion at least gets us out (the trip then continues from Ver Sinhaza).
     */
    private boolean teleportHome() {
        if (PohTeleports.isInHouse()) {
            return true;
        }
        for (int attempt = 1; attempt <= TELEPORT_ATTEMPTS; attempt++) {
            if (!Rs2Inventory.hasItem(AraxxorConstants.HOUSE_TABLET)) {
                log.warn("[araxxor] no '{}' tablet", AraxxorConstants.HOUSE_TABLET);
                break;
            }
            boolean clicked = Rs2Inventory.interact(AraxxorConstants.HOUSE_TABLET, "Break");
            log.info("[araxxor] house tablet (attempt {}) -> {}", attempt, clicked);
            if (waitFor(PohTeleports::isInHouse, TELEPORT_WAIT_MS)) {
                sleep(600, 1000);
                return true;
            }
        }
        log.warn("[araxxor] house tablet didn't take us home");
        if (inLair()) {
            log.warn("[araxxor] still in the lair — escaping with {} instead", AraxxorConstants.DRAKANS_MEDALLION);
            Rs2Inventory.interact(AraxxorConstants.DRAKANS_MEDALLION, AraxxorConstants.MEDALLION_VER_SINHAZA);
            waitFor(() -> near(AraxxorConstants.VER_SINHAZA, 15), TELEPORT_WAIT_MS);
        }
        return false;
    }

    /** Polls {@code condition} for up to {@code timeoutMs}; unlike Global.sleepUntil it keeps waiting while
     *  the human uses the mouse/keyboard. */
    private static boolean waitFor(BooleanSupplier condition, long timeoutMs) {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            if (condition.getAsBoolean()) {
                return true;
            }
            try {
                Thread.sleep(100);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return condition.getAsBoolean();
    }

    /** Drink from whichever restoration pool the house has; judged by the restore itself, re-clicked if needed. */
    private boolean restoreAtPool() {
        for (int attempt = 1; attempt <= POOL_ATTEMPTS; attempt++) {
            Rs2TileObjectModel pool = null;
            for (String name : AraxxorConstants.POH_POOLS) {
                pool = Microbot.getRs2TileObjectCache().query().withName(name).nearestOnClientThread();
                if (pool != null) {
                    break;
                }
            }
            if (pool == null) {
                log.warn("[araxxor] no restoration pool found in the house");
                return false;
            }
            log.info("[araxxor] drinking from the pool (attempt {})", attempt);
            if (!Rs2Camera.isTileOnScreen(pool)) {
                Rs2Camera.turnTo(pool);
            }
            pool.click();
            if (sleepUntil(() -> isHpFull() && isPrayerFull(), POOL_ATTEMPT_TIMEOUT_MS)) {
                return true;
            }
        }
        log.warn("[araxxor] the pool didn't restore HP/prayer after {} attempts", POOL_ATTEMPTS);
        return false;
    }

    private boolean medallionToVerSinhaza() {
        log.info("[araxxor] Drakan's medallion -> Ver Sinhaza");
        if (!Rs2Inventory.interact(AraxxorConstants.DRAKANS_MEDALLION, AraxxorConstants.MEDALLION_VER_SINHAZA)) {
            log.warn("[araxxor] couldn't use {} (in the inventory?)", AraxxorConstants.DRAKANS_MEDALLION);
            return false;
        }
        if (!sleepUntil(() -> near(AraxxorConstants.VER_SINHAZA, 15), STEP_TIMEOUT_MS)) {
            log.warn("[araxxor] didn't arrive at Ver Sinhaza");
            return false;
        }
        sleep(600, 1000);
        return true;
    }

    private boolean restock(Rs2InventorySetup melee) {
        if (melee == null) {
            log.warn("[araxxor] no melee setup configured — can't restock");
            return false;
        }
        log.info("[araxxor] walking to the Ver Sinhaza bank");
        Rs2Walker.walkTo(AraxxorConstants.VER_SINHAZA_BANK, 3);
        if (!sleepUntil(() -> near(AraxxorConstants.VER_SINHAZA_BANK, 6), WALK_TIMEOUT_MS)) {
            log.warn("[araxxor] didn't reach the Ver Sinhaza bank at {}", AraxxorConstants.VER_SINHAZA_BANK);
            return false;
        }
        log.info("[araxxor] restocking at the Ver Sinhaza bank");
        if (!Rs2Bank.openBank() && !sleepUntil(Rs2Bank::isOpen, 5_000)) {
            log.warn("[araxxor] couldn't open the bank at {} (standing at {})", AraxxorConstants.VER_SINHAZA_BANK,
                    Rs2Player.getWorldLocation());
            return false;
        }
        boolean loaded = melee.loadInventory();
        Rs2Bank.closeBank();
        sleepUntil(() -> !Rs2Bank.isOpen(), 3_000);
        if (!melee.doesEquipmentMatch()) {
            melee.wearEquipment();
        }
        if (!loaded) {
            log.warn("[araxxor] the melee setup's inventory didn't load fully (out of supplies?)");
        }
        return loaded;
    }

    private boolean enterCave() {
        log.info("[araxxor] walking to the cave");
        Rs2Walker.walkTo(AraxxorConstants.CAVE_ENTRANCE, 2);
        if (!sleepUntil(() -> near(AraxxorConstants.CAVE_ENTRANCE, 6), WALK_TIMEOUT_MS)) {
            log.warn("[araxxor] didn't reach the cave entrance");
            return false;
        }
        if (!clickObject(AraxxorConstants.CAVE_ENTRANCE_ID, "Enter")) {
            return false;
        }
        // The cave is underground (y > 9000).
        if (!sleepUntil(() -> {
            WorldPoint me = Rs2Player.getWorldLocation();
            return me != null && me.getY() > 9000;
        }, STEP_TIMEOUT_MS)) {
            log.warn("[araxxor] didn't enter the cave");
            return false;
        }
        sleep(600, 1000);
        return true;
    }

    private boolean enterLair(AraxxorContext ctx) {
        log.info("[araxxor] walking to the lair tunnel");
        Rs2Walker.walkTo(AraxxorConstants.LAIR_TUNNEL_SPOT, 2);
        if (!sleepUntil(() -> near(AraxxorConstants.LAIR_TUNNEL_SPOT, 5), WALK_TIMEOUT_MS)) {
            log.warn("[araxxor] didn't reach the lair tunnel");
            return false;
        }
        for (int attempt = 1; attempt <= TUNNEL_ATTEMPTS; attempt++) {
            // A click sent right as the walker's last walk click lands gets dropped (the first plugin run clicked
            // within a second of arriving and never moved): settle first.
            sleepUntil(() -> !Rs2Player.isMoving(), 3_000);
            sleep(600, 900);
            boolean clicked = clickObject(AraxxorConstants.LAIR_TUNNEL_ID, "Squeeze-through");
            log.info("[araxxor] squeeze through the web tunnel (attempt {}) -> {}", attempt, clicked);
            // The first time the game asked something before the crawl (an option dialog, then a message box).
            if (sleepUntil(() -> Rs2Dialogue.hasSelectAnOption() || Rs2Dialogue.hasContinue()
                    || Rs2Player.isAnimating(), 4_000)) {
                if (Rs2Dialogue.hasSelectAnOption()) {
                    log.info("[araxxor] tunnel asked a question — choosing 'Yes'");
                    Rs2Dialogue.clickOption("Yes");
                } else if (Rs2Dialogue.hasContinue()) {
                    Rs2Dialogue.clickContinue();
                }
            }
            if (waitFor(TripAction::inInstance, TUNNEL_TIMEOUT_MS)) {
                runIntoArena(ctx);
                if (!waitFor(this::inLair, TUNNEL_TIMEOUT_MS)) {
                    log.warn("[araxxor] in the lair instance but Araxxor didn't show up");
                }
                return true;
            }
            log.warn("[araxxor] still outside the lair after attempt {} (at {})", attempt, Rs2Player.getWorldLocation());
        }
        return false;
    }

    /**
     * Just through the tunnel: a dialog shows and Araxxor spawns a few seconds later. Run west into the arena
     * right away (the walk click also closes the dialog); the potions get drunk by SustainAction meanwhile.
     */
    private void runIntoArena(AraxxorContext ctx) {
        sleep(600, 900); // let the scene settle after the load
        SceneTile me = AraxxorHelpers.playerTile();
        if (me == null) {
            return;
        }
        SceneTile west = me.offset(-ARENA_RUN_TILES, 0);
        log.info("[araxxor] in the lair — running west {} -> {}", me, west);
        AraxxorHelpers.walkTo(ctx, west);
    }

    /** In an instance (the lair is one). Client thread read. */
    private static boolean inInstance() {
        return Boolean.TRUE.equals(Microbot.getClientThread().runOnClientThreadOptional(
                () -> Microbot.getClient().getTopLevelWorldView().isInstance()).orElse(false));
    }

    // ---- helpers ----

    private boolean clickObject(int id, String action) {
        Rs2TileObjectModel object = Microbot.getRs2TileObjectCache().query().withId(id).nearestOnClientThread();
        if (object == null) {
            log.warn("[araxxor] object {} ('{}') not found nearby", id, action);
            return false;
        }
        if (!Rs2Camera.isTileOnScreen(object)) {
            Rs2Camera.turnTo(object);
        }
        return object.click(action);
    }

    private boolean inLair() {
        return AraxxorHelpers.inLair();
    }

    private static boolean near(WorldPoint point, int distance) {
        WorldPoint me = Rs2Player.getWorldLocation();
        return me != null && me.distanceTo(point) <= distance;
    }

    private static boolean isHpFull() {
        return Rs2Player.getBoostedSkillLevel(Skill.HITPOINTS) >= Rs2Player.getRealSkillLevel(Skill.HITPOINTS);
    }

    private static boolean isPrayerFull() {
        return Rs2Player.getBoostedSkillLevel(Skill.PRAYER) >= Rs2Player.getRealSkillLevel(Skill.PRAYER);
    }
}
