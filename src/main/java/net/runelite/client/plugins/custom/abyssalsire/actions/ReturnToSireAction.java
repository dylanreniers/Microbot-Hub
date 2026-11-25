package net.runelite.client.plugins.custom.abyssalsire.actions;

import lombok.extern.slf4j.Slf4j;
import net.runelite.api.Skill;
import net.runelite.client.plugins.custom.abyssalsire.constants.SireConstants;
import net.runelite.client.plugins.microbot.Microbot;
import net.runelite.client.plugins.microbot.api.tileobject.models.Rs2TileObjectModel;
import net.runelite.client.plugins.microbot.inventorysetups.InventorySetupsItem;
import net.runelite.client.plugins.microbot.util.Rs2InventorySetup;
import net.runelite.client.plugins.microbot.util.bank.Rs2Bank;
import net.runelite.client.plugins.microbot.util.bank.enums.BankLocation;
import net.runelite.client.plugins.microbot.util.camera.Rs2Camera;
import net.runelite.client.plugins.microbot.util.equipment.Rs2Equipment;
import net.runelite.client.plugins.microbot.util.inventory.Rs2Inventory;
import net.runelite.client.plugins.microbot.util.inventory.Rs2ItemModel;
import net.runelite.client.plugins.microbot.util.misc.Rs2Potion;
import net.runelite.client.plugins.microbot.util.player.Rs2Player;
import net.runelite.client.plugins.microbot.util.poh.PohTeleports;
import net.runelite.client.plugins.microbot.util.prayer.Rs2Prayer;
import net.runelite.client.plugins.microbot.util.walker.Rs2Walker;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static net.runelite.client.plugins.microbot.util.Global.sleep;
import static net.runelite.client.plugins.microbot.util.Global.sleepUntil;

/**
 * Between-kills restock + travel loop, armed by {@link LootAction} once looting finishes (when
 * "Restock between kills" is on). Runs as ONE blocking sequence on the tick worker thread — the Rs2
 * helpers (teleport, bank, walk) all block via {@code sleepUntil}, so a linear script fits them
 * better than a per-tick machine. The tick overlap guard skips other ticks while it runs; nothing
 * else needs to run between kills. On any step failure it aborts, logs and clears the flag (the bot
 * goes idle so the problem is visible rather than looping).
 *
 * <p>Route: house tablet -> if supplies are low (food, prayer doses, or any other setup potion run
 * out — see {@link #needResupply}), POH portal to the Grand Exchange and restock the RANGE setup, then
 * house tablet back -> drink from the Ornate pool of Rejuvenation (restores HP, prayer, stats, spec and
 * run energy) -> fairy ring (last-destination = DIP) -> walk to the barrage spot with the regular
 * walker. Then {@link #execute} resets the context so the fight state machine takes over.
 */
@Slf4j
public class ReturnToSireAction implements SireAction {

    private static final String HOUSE_TABLET = "Teleport to House";
    private static final String POOL_NAME = "Ornate pool of Rejuvenation";
    private static final String GE_PORTAL_NAME = "Grand Exchange Portal"; // POH portal set to the GE
    private static final String FAIRY_RING_NAME = "Fairy ring";
    private static final int DRAMEN_STAFF_ID = 772;
    /** A potion name with its dose suffix, e.g. "Prayer potion(3)" -> base "Prayer potion", 3 doses. */
    private static final Pattern POTION_DOSE = Pattern.compile("^(.+)\\((\\d)\\)$");
    private static final int STEP_TIMEOUT_MS = 20_000;
    private static final int POOL_ATTEMPTS = 3;
    private static final int POOL_ATTEMPT_TIMEOUT_MS = 8_000;

    @Override
    public int order() {
        return 800; // after LootAction (700)
    }

    @Override
    public String key() {
        return "return-to-sire";
    }

    @Override
    public boolean needsExecution(SireState state) {
        return state.context().isPrepPending();
    }

    @Override
    public Object execute(SireState state) {
        SireContext ctx = state.context();
        try {
            if (runTrip(ctx)) {
                log.info("[restock] back at the Sire — ready for the next kill");
                return "restock-complete";
            }
            log.error("[restock] trip aborted; the bot is now idle. Check the step above.");
            return "restock-aborted";
        } catch (Exception ex) {
            log.error("[restock] trip threw; aborting.", ex);
            return "restock-error";
        } finally {
            ctx.setPrepPending(false);
            ctx.reset(); // fresh fight; the bootstrap re-seeds phase 1 once the Sire is found
        }
    }

    private boolean runTrip(SireContext ctx) {
        // The client's can't-reach recovery web-walks to the object, but the walker can't path inside the
        // POH instance — it fails at once and the interact reports false (aborted the trip at the pool).
        // The game's own click-to-walk reaches house objects fine, so switch the recovery off for the trip.
        boolean cantReachDetection = Microbot.isCantReachTargetDetectionEnabled;
        Microbot.isCantReachTargetDetectionEnabled = false;
        try {
            return runTripSteps(ctx);
        } finally {
            Microbot.isCantReachTargetDetectionEnabled = cantReachDetection;
        }
    }

    private boolean runTripSteps(SireContext ctx) {
        Rs2Prayer.disableAllPrayers();

        if (!teleportHome()) {
            return false;
        }

        if (needResupply(ctx)) {
            Rs2InventorySetup range = ctx.getRangeSetup();
            if (range == null) {
                log.warn("[restock] no range inventory setup configured");
                return false;
            }
            // GE path: wear the range armour first, then resupply the range inventory (the gear must be
            // worn for the full inventory to fit). HP is restored by the pool once we're back home.
            log.info("[restock] supplies low — resupplying at the Grand Exchange");
            if (!pohPortalToGe() || !resupply(range) || !teleportHome()) {
                return false;
            }
        }

        // Don't touch the gear otherwise — GearSwitchAction swaps it back at the boss.
        return restoreAtPool() && fairyRingBack() && walkToSpot();
    }

    // ---- Steps ----

    private boolean teleportHome() {
        log.info("[restock] teleporting to the house");
        if (!SireHelpers.teleportToHouse()) {
            log.warn("[restock] could not teleport home (no '{}' tablet, or it didn't fire)", HOUSE_TABLET);
            return false;
        }
        return true;
    }

    /**
     * True if we're too low on supplies for another kill: fewer than the configured food or prayer-potion
     * doses, or out of any other potion the range setup carries (anti-venom, combat boosts, ...).
     * HP/prayer themselves don't matter — the pool restores both.
     */
    private boolean needResupply(SireContext ctx) {
        int food = Rs2Inventory.getInventoryFood().size();
        Map<String, Integer> doses = carriedPotionDoses();
        int prayerDoses = 0;
        for (String prayerPotion : Rs2Potion.getPrayerPotionsVariants()) {
            prayerDoses += doses.getOrDefault(prayerPotion.toLowerCase(), 0);
        }
        log.info("[restock] supply check — {} food (min {}), {} prayer doses (min {})",
                food, ctx.getMinFood(), prayerDoses, ctx.getMinPrayerDoses());
        if (food < ctx.getMinFood() || prayerDoses < ctx.getMinPrayerDoses()) {
            return true;
        }
        Rs2InventorySetup range = ctx.getRangeSetup();
        if (range == null) {
            return false;
        }
        for (InventorySetupsItem item : range.getInventoryItems()) {
            String base = item == null ? null : potionBaseName(item.getName());
            if (base != null && doses.getOrDefault(base, 0) == 0) {
                log.info("[restock] out of '{}'", base);
                return true;
            }
        }
        return false;
    }

    /** Doses carried per potion base name (lower-cased), e.g. {"prayer potion": 7}. */
    private Map<String, Integer> carriedPotionDoses() {
        Map<String, Integer> doses = new HashMap<>();
        for (Rs2ItemModel item : Rs2Inventory.all()) {
            Matcher m = POTION_DOSE.matcher(item.getName() == null ? "" : item.getName().trim());
            if (m.matches()) {
                doses.merge(m.group(1).trim().toLowerCase(), Integer.parseInt(m.group(2)), Integer::sum);
            }
        }
        return doses;
    }

    /** The lower-cased base name of a dosed potion ("Prayer potion(4)" -> "prayer potion"), else null. */
    private static String potionBaseName(String name) {
        if (name == null) {
            return null;
        }
        Matcher m = POTION_DOSE.matcher(name.trim());
        return m.matches() ? m.group(1).trim().toLowerCase() : null;
    }

    private boolean isHpFull() {
        return Rs2Player.getBoostedSkillLevel(Skill.HITPOINTS) >= Rs2Player.getRealSkillLevel(Skill.HITPOINTS);
    }

    /** POH portal set to the Grand Exchange (found by name; its id varies with the portal frame). */
    private boolean pohPortalToGe() {
        log.info("[restock] POH portal -> Grand Exchange");
        if (!interactObject(GE_PORTAL_NAME, null)) {
            log.warn("[restock] '{}' not found (is a POH portal set to the GE?)", GE_PORTAL_NAME);
            return false;
        }
        if (!sleepUntil(() -> Rs2Player.getWorldLocation()
                .distanceTo(BankLocation.GRAND_EXCHANGE.getWorldPoint()) < 20, STEP_TIMEOUT_MS)) {
            log.warn("[restock] did not arrive at the Grand Exchange");
            return false;
        }
        sleep(600, 1000);
        return true;
    }

    /**
     * Bank at the Grand Exchange without banking our gear: wear the range gear from the inventory, deposit
     * only what isn't part of the range inventory, withdraw any missing gear piece and wear it, then top
     * the range inventory up. The dramen staff and rune pouch are always kept.
     */
    private boolean resupply(Rs2InventorySetup range) {
        Rs2Bank.walkToBankAndUseBank(BankLocation.GRAND_EXCHANGE);
        if (!sleepUntil(Rs2Bank::isOpen, STEP_TIMEOUT_MS)) {
            log.warn("[restock] could not open the Grand Exchange bank");
            return false;
        }

        // 1) Wear the range gear from the inventory. Never loadEquipment(): on a full inventory it deposits
        //    EVERYTHING, and if anything worn isn't in the setup it deposits all worn equipment too.
        range.wearEquipment();
        sleepUntil(range::doesEquipmentMatch, 3_000);

        // Desired inventory (id -> quantity) from the setup, skipping the rune pouch (handled by the game).
        Map<Integer, Integer> desired = setupItemQuantities(range.getInventoryItems());

        // 2) Deposit only what doesn't belong in the range inventory (loot, the gear we just swapped off if
        //    it isn't part of the setup, part-used leftovers). Keep the rune pouch and the dramen staff
        //    (needed for the POH fairy ring).
        Rs2Bank.depositAllExcept(item -> item != null
                && (isRunePouch(item.getName()) || item.getId() == DRAMEN_STAFF_ID
                    || desired.containsKey(item.getId())));
        sleep(400, 800);

        // Safety net: if the pouch did end up in the bank, take it back out.
        int pouchId = setupRunePouchId(range);
        if (pouchId > 0 && !Rs2Inventory.hasItem(pouchId)) {
            log.info("[restock] rune pouch is in the bank — withdrawing it");
            Rs2Bank.withdrawOne(pouchId);
            Rs2Inventory.waitForInventoryChanges(1800);
        }

        // 3) Any range gear piece we neither wear nor carry: withdraw it and put it on.
        if (!range.doesEquipmentMatch()) {
            for (InventorySetupsItem piece : range.getEquipmentItems()) {
                if (piece == null || piece.getId() <= 0 || InventorySetupsItem.isEmptySlot(piece)
                        || Rs2Equipment.isWearing(piece.getId()) || Rs2Inventory.hasItem(piece.getId())) {
                    continue;
                }
                log.info("[restock] withdrawing missing gear: {}", piece.getName());
                if (!Rs2Bank.withdrawDeficit(piece.getId(), Math.max(1, piece.getQuantity()))) {
                    log.warn("[restock] could not withdraw {} (not in the bank?)", piece.getName());
                }
                Rs2Inventory.waitForInventoryChanges(1800);
            }
            range.wearEquipment();
            sleepUntil(range::doesEquipmentMatch, 3_000);
        }

        // 4) Resupply: top each setup inventory item up to its target quantity.
        for (Map.Entry<Integer, Integer> want : desired.entrySet()) {
            if (!Rs2Bank.withdrawDeficit(want.getKey(), want.getValue())) {
                log.warn("[restock] could not top up item id {} to {}", want.getKey(), want.getValue());
            }
            Rs2Inventory.waitForInventoryChanges(1800);
        }
        Rs2Bank.closeBank();

        if (!range.doesEquipmentMatch()) {
            log.warn("[restock] range gear not fully on after restock");
            return false;
        }
        if (pouchId > 0 && !Rs2Inventory.hasItem(pouchId)) {
            log.warn("[restock] restock incomplete — rune pouch missing");
            return false;
        }
        for (Integer id : desired.keySet()) {
            if (!Rs2Inventory.hasItem(id)) {
                log.warn("[restock] restock incomplete — missing item id {} (not enough in the bank?)", id);
                return false;
            }
        }
        return true;
    }

    /** The rune pouch's item id in the setup's inventory, or -1 if the setup carries none. */
    private int setupRunePouchId(Rs2InventorySetup setup) {
        for (InventorySetupsItem item : setup.getInventoryItems()) {
            if (item != null && item.getId() > 0 && isRunePouch(item.getName())) {
                return item.getId();
            }
        }
        return -1;
    }

    /** Collapse a setup item list to id -> total quantity, skipping blanks and the rune pouch. */
    private Map<Integer, Integer> setupItemQuantities(List<InventorySetupsItem> items) {
        Map<Integer, Integer> quantities = new LinkedHashMap<>();
        for (InventorySetupsItem item : items) {
            if (item == null || item.getId() <= 0 || isRunePouch(item.getName())) {
                continue;
            }
            quantities.merge(item.getId(), Math.max(1, item.getQuantity()), Integer::sum);
        }
        return quantities;
    }

    private boolean restoreAtPool() {
        // The Ornate pool restores everything (HP, prayer, stats, spec, run energy) in one drink, so we
        // always drink — even with full prayer, the HP/spec top-up is what the next kill needs.
        // The interact result is unreliable right after the teleport, so judge by the restore itself and
        // re-click if it hasn't happened yet.
        for (int attempt = 1; attempt <= POOL_ATTEMPTS; attempt++) {
            log.info("[restock] drinking from the {} (attempt {})", POOL_NAME, attempt);
            interactObject(POOL_NAME, null);
            if (sleepUntil(() -> isHpFull() && isPrayerFull(), POOL_ATTEMPT_TIMEOUT_MS)) {
                return true;
            }
        }
        log.warn("[restock] the pool didn't restore HP/prayer after {} attempts", POOL_ATTEMPTS);
        return false;
    }

    private boolean isPrayerFull() {
        return Rs2Player.getBoostedSkillLevel(Skill.PRAYER) >= Rs2Player.getRealSkillLevel(Skill.PRAYER);
    }

    private boolean fairyRingBack() {
        log.info("[restock] fairy ring (last-destination = DIP) back to the Sire");
        if (Rs2Inventory.hasItem(DRAMEN_STAFF_ID)) {
            Rs2Inventory.wield(DRAMEN_STAFF_ID);
            sleep(300, 600);
        }
        if (!interactObject(FAIRY_RING_NAME, "Last-destination")) {
            log.warn("[restock] POH fairy ring not usable (is DIP the last code?)");
            return false;
        }
        if (!sleepUntil(() -> !PohTeleports.isInHouse(), STEP_TIMEOUT_MS)) {
            log.warn("[restock] fairy ring didn't fire (still in the house)");
            return false;
        }
        sleepUntil(() -> !Rs2Player.isAnimating(), STEP_TIMEOUT_MS);
        sleep(600, 1000);
        return true;
    }

    private boolean walkToSpot() {
        log.info("[restock] walking to the barrage spot (regular walker)");
        Rs2Walker.walkTo(SireConstants.ORIGINAL_POSITION);
        return sleepUntil(
                () -> Rs2Player.getWorldLocation().distanceTo(SireConstants.ORIGINAL_POSITION) <= 3,
                STEP_TIMEOUT_MS);
    }

    // ---- helpers ----

    private boolean interactObject(String name, String action) {
        Rs2TileObjectModel obj = Microbot.getRs2TileObjectCache()
                .query().withName(name).nearestOnClientThread();
        if (obj == null) {
            log.warn("[restock] object '{}' not found nearby", name);
            return false;
        }
        if (!Rs2Camera.isTileOnScreen(obj)) {
            Rs2Camera.turnTo(obj);
        }
        return action == null ? obj.click() : obj.click(action);
    }

    private static boolean isRunePouch(String name) {
        return name != null && name.toLowerCase().contains("rune pouch");
    }
}
