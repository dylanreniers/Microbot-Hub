package net.runelite.client.plugins.custom.araxxor;

import lombok.extern.slf4j.Slf4j;
import net.runelite.api.Skill;
import net.runelite.api.gameval.VarPlayerID;
import net.runelite.api.coords.WorldPoint;
import net.runelite.client.plugins.custom.araxxor.constants.AraxxorConstants;
import net.runelite.client.plugins.custom.araxxor.core.AraxxorContext;
import net.runelite.client.plugins.custom.araxxor.core.AraxxorHelpers;
import net.runelite.client.plugins.custom.araxxor.core.SceneTile;
import net.runelite.client.plugins.microbot.Microbot;
import net.runelite.client.plugins.microbot.api.npc.models.Rs2NpcModel;
import net.runelite.client.plugins.microbot.api.tileobject.models.Rs2TileObjectModel;
import net.runelite.client.plugins.microbot.globval.enums.InterfaceTab;
import net.runelite.client.plugins.microbot.util.Rs2InventorySetup;
import net.runelite.client.plugins.microbot.util.bank.Rs2Bank;
import net.runelite.client.plugins.microbot.util.camera.Rs2Camera;
import net.runelite.client.plugins.microbot.util.combat.Rs2Combat;
import net.runelite.client.plugins.microbot.util.dialogues.Rs2Dialogue;
import net.runelite.client.plugins.microbot.util.grounditem.LootingParameters;
import net.runelite.client.plugins.microbot.util.grounditem.Rs2GroundItem;
import net.runelite.client.plugins.microbot.util.inventory.Rs2Inventory;
import net.runelite.client.plugins.microbot.util.inventory.Rs2ItemModel;
import net.runelite.client.plugins.microbot.util.magic.Rs2Magic;
import net.runelite.client.plugins.microbot.util.magic.thralls.Rs2Thrall;
import net.runelite.client.plugins.microbot.util.misc.Rs2Potion;
import net.runelite.client.plugins.microbot.util.player.Rs2Player;
import net.runelite.client.plugins.microbot.util.poh.PohTeleports;
import net.runelite.client.plugins.microbot.util.prayer.Rs2Prayer;
import net.runelite.client.plugins.microbot.util.prayer.Rs2PrayerEnum;
import net.runelite.client.plugins.microbot.util.skills.slayer.Rs2Slayer;
import net.runelite.client.plugins.microbot.util.tabs.Rs2Tab;
import net.runelite.client.plugins.microbot.util.walker.Rs2Walker;

import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static net.runelite.client.plugins.microbot.util.Global.sleep;
import static net.runelite.client.plugins.microbot.util.Global.sleepUntil;

/**
 * The blocking, linear parts of the run — the Rs2 teleport/bank/walk helpers all block, so these are plain
 * step-by-step methods called from the script loop:
 * <ul>
 *   <li>{@link #postKill()}: harvest/destroy the corpse, loot, decide: next kill, restock or finish</li>
 *   <li>{@link #travel()}: house tablet (skipped when already outside at full HP/prayer) -> POH pool ->
 *       Drakan's medallion -> Ver Sinhaza -> (FINISH / no task: stop) -> bank: load the melee setup ->
 *       cave north-east of Darkmeyer -> web tunnel -> lair</li>
 * </ul>
 * Any failed trip step stops the bot (STOPPED) rather than looping, so the problem is visible.
 */
@Slf4j
public class AraxxorTrip {

    private static final int STEP_TIMEOUT_MS = 20_000;
    private static final int WALK_TIMEOUT_MS = 120_000;
    private static final int POOL_ATTEMPTS = 3;
    private static final int POOL_ATTEMPT_TIMEOUT_MS = 8_000;
    /** Closer than this to the cave entrance, walk instead of using the medallion. */
    private static final int NEAR_CAVE_DISTANCE = 60;
    private static final int TELEPORT_ATTEMPTS = 3;
    private static final int TELEPORT_WAIT_MS = 5_000;
    private static final int TUNNEL_ATTEMPTS = 3;
    /** Click the lair tunnel directly when it's within this many tiles (from the cave entrance it is). */
    private static final int TUNNEL_SEARCH_DISTANCE = 30;
    /** Walk to a tunnel clicked from up to {@value #TUNNEL_SEARCH_DISTANCE} tiles away, then the crawl. */
    private static final int TUNNEL_WALK_TIMEOUT_MS = 20_000;
    /** On entering the lair, run this many tiles west into the arena (Araxxor spawns west of the entry). */
    private static final int ARENA_RUN_TILES = 9;
    private static final int TUNNEL_TIMEOUT_MS = 10_000;

    private static final Pattern DOSES = Pattern.compile("\\((\\d)\\)$");
    private static final int CORPSE_ATTEMPTS = 3;
    private static final int CORPSE_TIMEOUT_MS = 5_000;
    /** Harvest puts the loot in the inventory; only what doesn't fit lands on the floor. */
    private static final long LOOT_MAX_MS = 12_000;

    private final AraxxorContext ctx;
    private final AraxxorConfig config;

    public AraxxorTrip(AraxxorContext ctx, AraxxorConfig config) {
        this.ctx = ctx;
        this.config = config;
    }

    /** The corpse is there: use it, loot, and set the next phase. */
    public void postKill() {
        ctx.setPhase(AraxxorContext.Phase.POST_KILL);
        ctx.setKills(ctx.getKills() + 1);
        ctx.setLastKillTick(AraxxorHelpers.tick());
        log.info("[araxxor] kill #{} done", ctx.getKills());
        Rs2Prayer.disableAllPrayers();

        AraxxorConfig.CorpseChoice choice = config.corpseChoice();
        if (!useCorpse(choice)) {
            log.warn("[araxxor] couldn't {} the corpse — stopping", choice);
            ctx.setPhase(AraxxorContext.Phase.STOPPED);
            return;
        }
        if (choice == AraxxorConfig.CorpseChoice.HARVEST) {
            loot();
        }
        topUpHp();

        AraxxorContext.Phase next = nextPhase();
        log.info("[araxxor] after kill #{}: {} food, {} prayer doses, task left {} -> {}", ctx.getKills(),
                Rs2Inventory.getInventoryFood().size(), prayerDoses(), Rs2Slayer.getSlayerTaskSize(), next);
        ctx.setPhase(next);
    }

    /**
     * Eat to the between-kills HP target BEFORE the food check: the check used to count food the top-up then
     * ate (2026-12-10: 6 food -> stay -> ate 3 -> next kill started with 3 and ran out).
     */
    private void topUpHp() {
        for (int bite = 0; bite < 10 && Rs2Player.getHealthPercentage() < config.betweenKillsEatToPercent()
                && !Rs2Inventory.getInventoryFood().isEmpty() && !respawned(); bite++) {
            log.info("[araxxor] between kills: topping up ({}% HP)", (int) Rs2Player.getHealthPercentage());
            Rs2Player.eatAt(100, true);
            sleep(1_800, 2_000); // food delay; the next bite must see the healed HP
        }
    }

    /**
     * Post-kill steps stop once he's back (the fight loop takes over), and Protect from Melee goes on shortly
     * before: 2026-12-10 harvest + loot + top-up took 21 s and he hit us twice with prayers off.
     */
    private boolean respawned() {
        if (ctx.getBoss() != null) {
            log.info("[araxxor] Araxxor respawned — leaving the post-kill steps");
            return true;
        }
        if (AraxxorHelpers.tick() - ctx.getLastKillTick() >= AraxxorConstants.RESPAWN_PRAYER_TICKS
                && !Rs2Prayer.isPrayerActive(Rs2PrayerEnum.PROTECT_MELEE) && !Rs2Prayer.isOutOfPrayer()) {
            log.info("[araxxor] respawn is close — Protect from Melee on");
            Rs2Prayer.toggle(Rs2PrayerEnum.PROTECT_MELEE);
        }
        return false;
    }

    private boolean useCorpse(AraxxorConfig.CorpseChoice choice) {
        String option = choice.getOption();
        for (int attempt = 1; attempt <= CORPSE_ATTEMPTS && ctx.isCorpsePresent(); attempt++) {
            Boolean clicked = Microbot.getClientThread().invoke((Supplier<Boolean>) () -> {
                Rs2NpcModel corpse = Microbot.getRs2NpcCache().query()
                        .withId(AraxxorConstants.ARAXXOR_CORPSE_ID)
                        .nearest();
                return corpse != null && corpse.click(option);
            });
            log.info("[araxxor] {} corpse (attempt {}) -> {}", option, attempt, clicked);
            if (choice == AraxxorConfig.CorpseChoice.DESTROY
                    && sleepUntil(Rs2Dialogue::isInDialogue, 3_000)) {
                // Confirmation prompt; the exact wording isn't recorded yet.
                Rs2Dialogue.clickOption("Yes", "Destroy");
            }
            if (sleepUntil(() -> !ctx.isCorpsePresent(), CORPSE_TIMEOUT_MS)) {
                return true;
            }
        }
        return !ctx.isCorpsePresent();
    }

    private void loot() {
        LootingParameters all = new LootingParameters(0, Integer.MAX_VALUE, AraxxorConstants.LOOT_RANGE, 1, 0,
                false, false, new String[0]);
        long deadline = System.currentTimeMillis() + LOOT_MAX_MS;
        sleep(1_200, 1_800); // let any overflow land
        while (System.currentTimeMillis() < deadline && !respawned()) {
            if (Rs2Inventory.isFull() && !Rs2Inventory.getInventoryFood().isEmpty()) {
                Rs2Player.eatAt(100, true);
                sleep(600, 900);
            }
            boolean looted = Rs2GroundItem.lootItemBasedOnValue(all);
            looted |= Rs2GroundItem.lootUntradables(all);
            looted |= Rs2GroundItem.lootCoins(all);
            if (!looted) {
                return;
            }
            sleep(600, 900);
        }
    }

    private AraxxorContext.Phase nextPhase() {
        if (config.stopWhenTaskDone() && !Rs2Slayer.hasSlayerTask()) {
            return AraxxorContext.Phase.FINISH;
        }
        if (Rs2Inventory.getInventoryFood().size() < config.minFood()
                || prayerDoses() < config.minPrayerDoses()) {
            return AraxxorContext.Phase.TRAVEL;
        }
        return AraxxorContext.Phase.FIGHT;
    }

    private static int prayerDoses() {
        int doses = 0;
        for (Rs2ItemModel item : Rs2Inventory.all()) {
            String name = item.getName();
            if (name == null) {
                continue;
            }
            for (String base : Rs2Potion.getPrayerPotionsVariants()) {
                if (name.toLowerCase().startsWith(base.toLowerCase() + "(")) {
                    Matcher m = DOSES.matcher(name);
                    doses += m.find() ? Integer.parseInt(m.group(1)) : 1;
                    break;
                }
            }
        }
        return doses;
    }

    /** TRAVEL or FINISH: one blocking trip; sets the phase it ends in. */
    public void travel() {
        boolean finishing = ctx.getPhase() == AraxxorContext.Phase.FINISH;
        // The client's can't-reach recovery web-walks to the object, but the walker can't path inside the POH
        // instance; the game's own click-to-walk reaches house objects fine, so switch it off for the trip.
        boolean cantReachDetection = Microbot.isCantReachTargetDetectionEnabled;
        Microbot.isCantReachTargetDetectionEnabled = false;
        try {
            if (runTrip(finishing)) {
                return;
            }
            if (inLair()) {
                // Never go idle inside the lair: keep praying/eating/fighting (the escape re-triggers if needed).
                log.error("[araxxor] couldn't leave the lair — back to fighting");
                Microbot.log("Araxxor: couldn't leave the lair — fighting on.");
                ctx.setPhase(AraxxorContext.Phase.FIGHT);
                return;
            }
            log.error("[araxxor] trip aborted; the bot is now idle. Check the step above.");
            Microbot.log("Araxxor: trip aborted — the bot is idle. See the [araxxor] log lines for the failed step.");
            ctx.setPhase(AraxxorContext.Phase.STOPPED);
        } catch (Exception ex) {
            log.error("[araxxor] trip threw; aborting.", ex);
            Microbot.log("Araxxor: trip failed with an error — the bot is idle.");
            ctx.setPhase(AraxxorContext.Phase.STOPPED);
        } finally {
            Microbot.isCantReachTargetDetectionEnabled = cantReachDetection;
        }
    }

    private boolean runTrip(boolean finishing) {
        Rs2Prayer.disableAllPrayers();
        // An escape mid-minion leaves the crossbow on, and the bank's melee-setup load then fails on it
        // ("bank short: Rune crossbow", 2026-12-10 13:53).
        if (AraxxorHelpers.needsSwitch(ctx.getMeleeSetup())) {
            log.info("[araxxor] putting the melee setup back on before leaving");
            AraxxorHelpers.switchTo(ctx.getMeleeSetup());
            sleep(600, 900);
        }

        if (ctx.isDirectToLair() && !finishing) {
            ctx.setDirectToLair(false);
            return goStraightToLair();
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

        if (finishing || (config.stopWhenTaskDone() && !Rs2Slayer.hasSlayerTask())) {
            log.info("[araxxor] slayer task done after {} kills — stopping at Ver Sinhaza", ctx.getKills());
            ctx.setPhase(AraxxorContext.Phase.STOPPED);
            Microbot.stopPlugin(AraxxorPlugin.class);
            return true;
        }

        if (config.restockAtBank() && !restock(ctx.getMeleeSetup())) {
            return false;
        }
        if (!enterCave() || !enterLair()) {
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
    private boolean goStraightToLair() {
        if (config.stopWhenTaskDone() && !Rs2Slayer.hasSlayerTask()) {
            log.info("[araxxor] no slayer task — nothing to do");
            ctx.setPhase(AraxxorContext.Phase.STOPPED);
            Microbot.stopPlugin(AraxxorPlugin.class);
            return true;
        }
        log.info("[araxxor] inventory ready — going straight to Araxxor");
        if (!inCave() && !near(AraxxorConstants.CAVE_ENTRANCE, NEAR_CAVE_DISTANCE) && !medallionToVerSinhaza()) {
            return false;
        }
        if (inCave()) {
            prepForCave(); // started inside the cave: still prep before the walk to the tunnel
        } else if (!enterCave()) {
            return false;
        }
        if (!enterLair()) {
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
        prepForCave();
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

    /**
     * At the cave entrance (user, 2026-12-08): a sip of anti-venom and Protect from Melee on, so the aggressive
     * araxytes on the way to the tunnel cost less. The fight keeps both up from there.
     */
    private void prepForCave() {
        Rs2ItemModel antiVenom = firstDosed(Rs2Potion.getAntiVenomVariants());
        if (antiVenom != null) {
            boolean drank = Rs2Inventory.interact(antiVenom, "Drink");
            if (drank) {
                ctx.setLastVenomTick(AraxxorHelpers.tick());
                ctx.setVenomRefreshPending(false);
            }
            log.info("[araxxor] cave prep: anti-venom ({}) -> {}", antiVenom.getName(), drank);
            sleep(1_200, 1_500);
        } else {
            log.warn("[araxxor] cave prep: no anti-venom in the inventory");
        }
        if (!Rs2Prayer.isPrayerActive(Rs2PrayerEnum.PROTECT_MELEE)) {
            Rs2Prayer.toggle(Rs2PrayerEnum.PROTECT_MELEE); // 1-arg: the 2-arg toggle can block for 10s
            boolean on = sleepUntil(() -> Rs2Prayer.isPrayerActive(Rs2PrayerEnum.PROTECT_MELEE), 2_000);
            log.info("[araxxor] cave prep: Protect from Melee -> {}", on);
        }
        // Auto retaliate walks us after any araxyte hitting us whenever we stand idle — straight across acid
        // (2026-12-10 15:07:27 death). The fight clicks every attack itself.
        if (Microbot.getVarbitPlayerValue(VarPlayerID.OPTION_NODEF) == 0) {
            boolean off = Rs2Combat.setAutoRetaliate(false);
            log.info("[araxxor] cave prep: auto retaliate off -> {}", off);
            Rs2Tab.switchTo(InterfaceTab.INVENTORY);
        }
    }

    /** A dosed potion whose name starts with one of {@code names} (e.g. "Extended anti-venom+(3)"). */
    private static Rs2ItemModel firstDosed(List<String> names) {
        for (Rs2ItemModel item : Rs2Inventory.all()) {
            String name = item.getName();
            if (name == null || !DOSES.matcher(name).find()) {
                continue;
            }
            for (String base : names) {
                if (name.toLowerCase().startsWith(base.toLowerCase() + "(")) {
                    return item;
                }
            }
        }
        return null;
    }

    private boolean enterLair() {
        // The tunnel is clickable straight from the cave entrance: the game walks us there (user, 2026-12-08).
        // Only walk first when it isn't within reach.
        boolean inReach = Microbot.getRs2TileObjectCache().query().withId(AraxxorConstants.LAIR_TUNNEL_ID)
                .nearestOnClientThread(TUNNEL_SEARCH_DISTANCE) != null;
        if (!inReach) {
            log.info("[araxxor] walking to the lair tunnel");
            Rs2Walker.walkTo(AraxxorConstants.LAIR_TUNNEL_SPOT, 2);
            if (!sleepUntil(() -> near(AraxxorConstants.LAIR_TUNNEL_SPOT, 5), WALK_TIMEOUT_MS)) {
                log.warn("[araxxor] didn't reach the lair tunnel");
                return false;
            }
        }
        for (int attempt = 1; attempt <= TUNNEL_ATTEMPTS; attempt++) {
            // A click sent right as a walk click lands gets dropped (the first plugin run clicked within a second
            // of arriving and never moved): settle first.
            sleepUntil(() -> !Rs2Player.isMoving(), 3_000);
            sleep(600, 900);
            boolean clicked = clickObject(AraxxorConstants.LAIR_TUNNEL_ID, "Squeeze-through");
            log.info("[araxxor] squeeze through the web tunnel (attempt {}) -> {}", attempt, clicked);
            // The first time the game asked something before the crawl (an option dialog, then a message box).
            // Clicked from up to TUNNEL_SEARCH_DISTANCE away: allow for the walk there.
            if (sleepUntil(() -> Rs2Dialogue.hasSelectAnOption() || Rs2Dialogue.hasContinue()
                    || Rs2Player.isAnimating() || inInstance(), TUNNEL_WALK_TIMEOUT_MS)) {
                if (Rs2Dialogue.hasSelectAnOption()) {
                    log.info("[araxxor] tunnel asked a question — choosing 'Yes'");
                    Rs2Dialogue.clickOption("Yes");
                } else if (Rs2Dialogue.hasContinue()) {
                    Rs2Dialogue.clickContinue();
                }
            }
            if (waitFor(AraxxorTrip::inInstance, TUNNEL_TIMEOUT_MS)) {
                runIntoArena();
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
     * Just through the tunnel: a dialog shows and Araxxor spawns a few seconds later. Run directly into melee
     * range of Araxxor's spawn spot, drink combat potion, summon greater ghost thrall, and turn on prayers.
     */
    private void runIntoArena() {
        sleep(600, 900); // let the scene settle after the load
        SceneTile me = AraxxorHelpers.playerTile();
        if (me == null) {
            return;
        }
        SceneTile spawnMeleeSpot = me.offset(-ARENA_RUN_TILES, 2);
        log.info("[araxxor] in the lair — running into boss melee spawn spot {} -> {}", me, spawnMeleeSpot);
        AraxxorHelpers.walkTo(ctx, spawnMeleeSpot);
        sleep(600, 900);
        prepForLair();
    }

    /** Pre-pot combat potion, summon greater ghost thrall, and ensure prayers are active before Araxxor spawns. */
    private void prepForLair() {
        // 1. Drink combat potion
        Rs2ItemModel barrel = Rs2Inventory.get(AraxxorConstants.CHUGGING_BARREL_ID);
        if (barrel != null) {
            boolean drank = Rs2Inventory.interact(barrel, "Drink");
            log.info("[araxxor] lair prep: chugging barrel -> {}", drank);
            sleep(600, 900);
        } else {
            Rs2ItemModel combatPot = firstDosed(List.of(
                    "Divine super combat potion", "Super combat potion", "Combat potion",
                    "Divine super attack potion", "Super attack", "Attack potion"
            ));
            if (combatPot != null) {
                boolean drank = Rs2Inventory.interact(combatPot, "Drink");
                log.info("[araxxor] lair prep: combat potion ({}) -> {}", combatPot.getName(), drank);
                sleep(600, 900);
            }
        }

        // 2. Summon Greater Ghost thrall
        if (config.summonThrall()) {
            for (Rs2Thrall ghost : new Rs2Thrall[]{Rs2Thrall.GREATER_GHOST, Rs2Thrall.SUPERIOR_GHOST, Rs2Thrall.LESSER_GHOST}) {
                if (ghost.hasRequirements() && Rs2Magic.hasRequiredRunes(ghost)) {
                    boolean cast = Rs2Magic.cast(ghost);
                    log.info("[araxxor] lair prep: summoning {} -> {}", ghost, cast);
                    sleep(600, 900);
                    break;
                }
            }
        }

        // 3. Ensure Protect from Melee + offensive prayer (Piety) are ON
        if (!Rs2Prayer.isPrayerActive(Rs2PrayerEnum.PROTECT_MELEE)) {
            Rs2Prayer.toggle(Rs2PrayerEnum.PROTECT_MELEE);
            sleep(300, 500);
        }
        Rs2PrayerEnum offensive = config.offensivePrayer().getPrayer();
        if (offensive != null && !Rs2Prayer.isPrayerActive(offensive)) {
            Rs2Prayer.toggle(offensive);
            sleep(300, 500);
        }

        // 4. Ensure Inventory tab is open
        Rs2Tab.switchTo(InterfaceTab.INVENTORY);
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
