package net.runelite.client.plugins.custom.lizardmanshaman;

import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.EquipmentInventorySlot;
import net.runelite.api.Skill;
import net.runelite.api.coords.WorldPoint;
import net.runelite.client.plugins.microbot.Microbot;
import net.runelite.client.plugins.microbot.api.tileobject.models.Rs2TileObjectModel;
import net.runelite.client.plugins.microbot.inventorysetups.InventorySetup;
import net.runelite.client.plugins.microbot.inventorysetups.InventorySetupsItem;
import net.runelite.client.plugins.microbot.util.Rs2InventorySetup;
import net.runelite.client.plugins.microbot.util.bank.Rs2Bank;
import net.runelite.client.plugins.microbot.util.bank.enums.BankLocation;
import net.runelite.client.plugins.microbot.util.camera.Rs2Camera;
import net.runelite.client.plugins.microbot.util.equipment.JewelleryLocationEnum;
import net.runelite.client.plugins.microbot.util.equipment.Rs2Equipment;
import net.runelite.client.plugins.microbot.util.inventory.Rs2Inventory;
import net.runelite.client.plugins.microbot.util.magic.Rs2Magic;
import net.runelite.client.plugins.microbot.util.player.Rs2Player;
import net.runelite.client.plugins.microbot.util.poh.PohTeleports;
import net.runelite.client.plugins.microbot.util.prayer.Rs2Prayer;
import net.runelite.client.plugins.microbot.util.prayer.Rs2PrayerEnum;
import net.runelite.client.plugins.microbot.util.walker.Rs2Walker;
import net.runelite.client.plugins.skillcalculator.skills.MagicAction;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ScheduledFuture;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;

import static net.runelite.client.plugins.microbot.util.Global.sleep;
import static net.runelite.client.plugins.microbot.util.Global.sleepUntil;

/**
 * Restock trip, one blocking step per call: house teleport → pool → jewellery box to the Farming Guild →
 * bank (inventory setup) → walk to the temple → Protect from Missiles + pots → through the Mystical barrier.
 * A failed step is retried from where we are on the next call; {@link #run} reports when the trip is done.
 */
@Slf4j
class LizardmanShamanTrip {

    enum Step {TELEPORT_HOUSE, POOL, JEWELLERY_BOX, BANK, WALK_TO_TEMPLE, PREPARE, PASS_BARRIER, DONE}

    /** Outside the barrier of our room (the walker knows the Lizard dwelling entrance on the way). */
    static final WorldPoint BARRIER_OUTSIDE = new WorldPoint(1292, 10091, 0);
    private static final int BARRIER_ID = 34542;
    private static final WorldPoint FARMING_GUILD_TELEPORT = new WorldPoint(1249, 3717, 0);
    private static final String[] POH_POOLS = {
            "Ornate pool of Rejuvenation", "Fancy pool of Rejuvenation", "Pool of Rejuvenation",
            "Pool of Revitalisation", "Pool of Restoration"
    };
    private static final int MAX_STEP_FAILURES = 3;
    private static final long TELEPORT_WAIT_MS = 10_000;
    private static final int STEP_TIMEOUT_MS = 30_000;
    private static final int WALK_TIMEOUT_MS = 180_000;

    private final LizardmanShamanConfig config;

    @Getter
    private Step step = Step.DONE;
    @Getter
    private String status = "";
    private int failures;

    LizardmanShamanTrip(LizardmanShamanConfig config) {
        this.config = config;
    }

    void start(Step from) {
        step = from;
        failures = 0;
        log.info("[shaman] trip from {}", from);
    }

    boolean isActive() {
        return step != Step.DONE;
    }

    /**
     * Runs the current step. Returns false when the trip has to be abandoned (a step failed
     * {@value #MAX_STEP_FAILURES} times in a row), true otherwise.
     */
    boolean run(ScheduledFuture<?> scheduler) {
        boolean ok;
        switch (step) {
            case TELEPORT_HOUSE:
                ok = teleportHome();
                break;
            case POOL:
                ok = restoreAtPool();
                break;
            case JEWELLERY_BOX:
                ok = jewelleryBoxToFarmingGuild();
                break;
            case BANK:
                ok = bank(scheduler);
                break;
            case WALK_TO_TEMPLE:
                ok = walkToTemple();
                break;
            case PREPARE:
                ok = prepare();
                break;
            case PASS_BARRIER:
                ok = passBarrier();
                break;
            default:
                return true;
        }
        if (ok) {
            step = Step.values()[step.ordinal() + 1];
            failures = 0;
            return true;
        }
        failures++;
        log.warn("[shaman] trip step {} failed ({}/{})", step, failures, MAX_STEP_FAILURES);
        return failures < MAX_STEP_FAILURES;
    }

    // ---- Steps --------------------------------------------------------------------------------------

    /** House tablet → construction cape → Teleport to House spell, whichever we have. */
    private boolean teleportHome() {
        status = "Teleporting to house";
        if (PohTeleports.isInHouse()) {
            return true;
        }
        boolean clicked;
        if (Rs2Inventory.hasItem("Teleport to house")) {
            clicked = Rs2Inventory.interact("Teleport to house", "Break");
        } else if (Rs2Inventory.contains(false, "construct. cape")) {
            clicked = Rs2Inventory.interact(item -> item.getName() != null
                    && item.getName().toLowerCase().startsWith("construct. cape"), "Tele to POH");
        } else if (Rs2Equipment.isWearing("Construct. cape", false)) {
            clicked = Rs2Equipment.interact(EquipmentInventorySlot.CAPE, "Tele to POH");
        } else {
            clicked = Rs2Magic.cast(MagicAction.TELEPORT_TO_HOUSE);
        }
        log.info("[shaman] house teleport clicked={}", clicked);
        if (!waitFor(PohTeleports::isInHouse, TELEPORT_WAIT_MS)) {
            return false;
        }
        sleep(600, 1000);
        Rs2Prayer.disableAllPrayers();
        return true;
    }

    private boolean restoreAtPool() {
        status = "Drinking from the pool";
        if (isHpFull() && isPrayerFull()) {
            return true;
        }
        Rs2TileObjectModel pool = null;
        for (String name : POH_POOLS) {
            pool = Microbot.getRs2TileObjectCache().query().withName(name).nearestOnClientThread();
            if (pool != null) {
                break;
            }
        }
        if (pool == null) {
            log.warn("[shaman] no restoration pool found in the house");
            return false;
        }
        if (!Rs2Camera.isTileOnScreen(pool)) {
            Rs2Camera.turnTo(pool);
        }
        pool.click();
        return sleepUntil(() -> isHpFull() && isPrayerFull(), 8_000);
    }

    private boolean jewelleryBoxToFarmingGuild() {
        status = "Jewellery box → Farming Guild";
        if (!PohTeleports.isInHouse()) {
            return near(FARMING_GUILD_TELEPORT, 30);
        }
        PohTeleports.useJewelleryBox(JewelleryLocationEnum.FARMING_GUILD);
        if (!waitFor(() -> near(FARMING_GUILD_TELEPORT, 30), TELEPORT_WAIT_MS)) {
            return false;
        }
        sleep(600, 1000);
        return true;
    }

    /**
     * Restock from the inventory setup (Zulrah's proven pattern, not loadInventory, which is slot-strict):
     * wear the setup's gear, bank everything not in the setup (loot, part-used potions), empty the herb
     * sack, then top every setup item up to its quantity and check each is present.
     */
    private boolean bank(ScheduledFuture<?> scheduler) {
        status = "Banking";
        InventorySetup selected = config.inventorySetup();
        if (selected == null) {
            log.warn("[shaman] no inventory setup selected");
            return false;
        }
        // Resolve by name: the config hands back a stale snapshot of the setup.
        Rs2InventorySetup setup = new Rs2InventorySetup(selected.getName(), scheduler);
        if (!Rs2Bank.isOpen()) {
            Rs2Bank.walkToBankAndUseBank(BankLocation.FARMING_GUILD);
            if (!sleepUntil(Rs2Bank::isOpen, STEP_TIMEOUT_MS)) {
                log.warn("[shaman] couldn't open the Farming Guild bank");
                return false;
            }
        }

        if (!setup.doesEquipmentMatch()) {
            setup.wearEquipment();
            sleepUntil(setup::doesEquipmentMatch, 3_000);
            if (!setup.doesEquipmentMatch()) {
                setup.loadEquipment();
            }
        }

        Map<Integer, Integer> desired = new LinkedHashMap<>();
        for (InventorySetupsItem item : setup.getInventoryItems()) {
            if (item == null || item.getId() <= 0 || isRunePouch(item.getName())) {
                continue;
            }
            desired.merge(item.getId(), Math.max(1, item.getQuantity()), Integer::sum);
        }
        if (Rs2Inventory.contains(false, "herb sack")) {
            Rs2Inventory.interact(item -> item.getName() != null
                    && item.getName().toLowerCase().contains("herb sack"), "Empty");
            sleep(600, 900);
        }
        Rs2Bank.depositAllExcept(item -> item != null
                && (isRunePouch(item.getName()) || desired.containsKey(item.getId())));
        sleep(400, 800);
        for (Map.Entry<Integer, Integer> want : desired.entrySet()) {
            if (!Rs2Bank.withdrawDeficit(want.getKey(), want.getValue())) {
                log.warn("[shaman] couldn't top up item {} to {}", want.getKey(), want.getValue());
            }
            Rs2Inventory.waitForInventoryChanges(1800);
        }
        Rs2Bank.closeBank();
        sleepUntil(() -> !Rs2Bank.isOpen(), 3_000);

        if (!setup.doesEquipmentMatch()) {
            log.warn("[shaman] equipment doesn't match the setup after banking");
            return false;
        }
        for (Integer id : desired.keySet()) {
            if (!Rs2Inventory.hasItem(id)) {
                log.warn("[shaman] restock incomplete — missing item {} (out of it in the bank?)", id);
                return false;
            }
        }
        return true;
    }

    private boolean walkToTemple() {
        status = "Walking to the temple";
        if (near(BARRIER_OUTSIDE, 3)) {
            return true;
        }
        Rs2Walker.walkTo(BARRIER_OUTSIDE, 1);
        return sleepUntil(() -> near(BARRIER_OUTSIDE, 3), WALK_TIMEOUT_MS);
    }

    /** Protect from Missiles before we pass, a fresh ranging dose, and an antidote if immunity is low. */
    private boolean prepare() {
        status = "Protect from Missiles + pots";
        if (!Rs2Prayer.isPrayerActive(Rs2PrayerEnum.PROTECT_RANGE)) {
            Rs2Prayer.toggle(Rs2PrayerEnum.PROTECT_RANGE, true);
        }
        if (drink(name -> name.contains("ranging potion") || name.contains("bastion"))) {
            sleep(1200, 1600);
        }
        if (LizardmanShamanScript.poisonImmunityLow()
                && drink(name -> name.contains("antidote") || name.contains("antipoison")
                || name.contains("anti-venom") || name.contains("sanfew"))) {
            sleep(1200, 1600);
        }
        return Rs2Prayer.isPrayerActive(Rs2PrayerEnum.PROTECT_RANGE);
    }

    private boolean passBarrier() {
        status = "Passing the Mystical barrier";
        if (LizardmanShamanScript.inRoom(Rs2Player.getWorldLocation())) {
            return true;
        }
        Rs2TileObjectModel barrier = Microbot.getRs2TileObjectCache().query().withId(BARRIER_ID)
                .nearestOnClientThread();
        if (barrier == null) {
            log.warn("[shaman] Mystical barrier not found");
            return false;
        }
        if (!Rs2Camera.isTileOnScreen(barrier)) {
            Rs2Camera.turnTo(barrier);
        }
        barrier.click("Pass");
        return sleepUntil(() -> LizardmanShamanScript.inRoom(Rs2Player.getWorldLocation()), 8_000);
    }

    // ---- Helpers ------------------------------------------------------------------------------------

    private static boolean drink(Predicate<String> name) {
        return Rs2Inventory.items(item -> item.getName() != null && name.test(item.getName().toLowerCase()))
                .findFirst()
                .map(potion -> Rs2Inventory.interact(potion, "Drink"))
                .orElse(false);
    }

    /** Only the (divine) rune pouch: its runes are inside it, never deposit or reconcile it. */
    private static boolean isRunePouch(String name) {
        return name != null && name.toLowerCase().contains("rune pouch");
    }

    /** Like sleepUntil, but keeps waiting while the human touches the mouse/keyboard. */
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

    private static boolean near(WorldPoint point, int distance) {
        WorldPoint me = Rs2Player.getWorldLocation();
        return me != null && me.getPlane() == point.getPlane() && me.distanceTo(point) <= distance;
    }

    private static boolean isHpFull() {
        return Rs2Player.getBoostedSkillLevel(Skill.HITPOINTS) >= Rs2Player.getRealSkillLevel(Skill.HITPOINTS);
    }

    private static boolean isPrayerFull() {
        return Rs2Player.getBoostedSkillLevel(Skill.PRAYER) >= Rs2Player.getRealSkillLevel(Skill.PRAYER);
    }
}
