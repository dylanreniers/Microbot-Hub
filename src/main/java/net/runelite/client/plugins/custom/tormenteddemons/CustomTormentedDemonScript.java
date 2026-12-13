package net.runelite.client.plugins.custom.tormenteddemons;

import net.runelite.api.EquipmentInventorySlot;
import net.runelite.api.HeadIcon;
import net.runelite.api.NPC;
import net.runelite.api.Player;
import net.runelite.api.Skill;
import net.runelite.api.TileItem;
import net.runelite.api.coords.WorldPoint;
import net.runelite.api.gameval.VarPlayerID;
import net.runelite.client.game.ItemStats;
import net.runelite.client.plugins.microbot.Microbot;
import net.runelite.client.plugins.microbot.Script;
import net.runelite.client.plugins.microbot.api.tileitem.models.Rs2TileItemModel;
import net.runelite.client.plugins.microbot.api.tileobject.models.Rs2TileObjectModel;
import net.runelite.client.plugins.microbot.inventorysetups.InventorySetup;
import net.runelite.client.plugins.microbot.util.Rs2InventorySetup;
import net.runelite.client.plugins.microbot.util.bank.Rs2Bank;
import net.runelite.client.plugins.microbot.util.camera.Rs2Camera;
import net.runelite.client.plugins.microbot.util.combat.Rs2Combat;
import net.runelite.client.plugins.microbot.util.dialogues.Rs2Dialogue;
import net.runelite.client.plugins.microbot.util.equipment.JewelleryLocationEnum;
import net.runelite.client.plugins.microbot.util.equipment.Rs2Equipment;
import net.runelite.client.plugins.microbot.api.npc.models.Rs2NpcModel;
import net.runelite.client.plugins.microbot.util.inventory.Rs2Inventory;
import net.runelite.client.plugins.microbot.util.inventory.Rs2ItemModel;
import net.runelite.client.plugins.microbot.util.magic.Rs2Magic;
import net.runelite.client.plugins.microbot.util.magic.thralls.Rs2Thrall;
import net.runelite.client.plugins.microbot.util.magic.thralls.ThrallType;
import net.runelite.client.plugins.microbot.util.misc.Rs2Potion;
import net.runelite.client.plugins.microbot.util.npc.Rs2Npc;
import net.runelite.client.plugins.microbot.util.player.Rs2Player;
import net.runelite.client.plugins.microbot.util.poh.PohTeleports;
import net.runelite.client.plugins.skillcalculator.skills.MagicAction;
import net.runelite.client.plugins.microbot.util.prayer.Rs2Prayer;
import net.runelite.client.plugins.microbot.util.prayer.Rs2PrayerEnum;
import net.runelite.client.plugins.microbot.util.walker.Rs2Walker;
import net.runelite.client.plugins.microbot.util.world.Rs2WorldUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

public class CustomTormentedDemonScript extends Script {

    private static final Logger log = LoggerFactory.getLogger(CustomTormentedDemonScript.class);
    private boolean isRunning = false;
    public static int killCount = 0;
    private Rs2PrayerEnum currentDefensivePrayer = null;
    private Rs2PrayerEnum currentOffensivePrayer = null;
    private HeadIcon currentOverheadIcon = null;
    public Rs2NpcModel currentTarget;
    private boolean lootAttempted = false;
    /** A slayer task count above 0 was seen this run (see {@link #isSlayerTaskDone()}). */
    private boolean slayerTaskSeen = false;
    private String lastChatMessage = "";

    /** Set by the plugin's chat listener when the game reports the light creature is too far to be used. */
    private volatile boolean lightCreatureTooFar = false;

    // Gear/inventory setups resolved LIVE by name from the config (never the stale InventorySetup
    // snapshot the config returns). Resolved once on the first tick, when mainScheduledFuture is set.
    private boolean setupsResolved = false;
    private Rs2InventorySetup bankingSetup = null;
    private Rs2InventorySetup rangeSetup = null;
    private Rs2InventorySetup magicSetup = null;
    private Rs2InventorySetup meleeSetup = null;

    /** The setup for the combat style we've decided to attack with (counter to the demon's overhead).
     *  Kept sticky while it stays a valid counter for the current overhead + enabled styles, so a random
     *  dual-style pick isn't re-rolled every tick; re-picked as soon as it's no longer valid. */
    private Rs2InventorySetup intendedGearSetup = null;

    private static final int LOOT_RANGE = 15;
    /**
     * Demon drops consumed on the ground for their reward instead of being picked up, each with its own menu
     * action: the pile of flesh is "Eat-from", the gland is "Crush". (The smouldering heart is a normal
     * "Take", so it's left to the regular loot pass.) {@code [name, action]}.
     */
    private static final String[] SMOULDERING_DROPS = { "Smouldering pile of flesh", "Smouldering gland", "Smouldering heart"};
    /**
     * The smouldering drops consumed in place (Eat-from / Crush) by {@link #consumeSmoulderingDrops()}. The loot
     * pass must skip these so it never re-triggers their actions — e.g. clicking the pile of flesh over and over
     * at full HP, where the Eat-from does nothing and the pile never despawns. The heart is deliberately absent:
     * it's a normal "Take" and stays eligible for the regular loot pass.
     */
    private static final List<String> GROUND_CONSUMED_DROPS = Arrays.asList("Smouldering pile of flesh", "Smouldering gland");
    /**
     * Junk we deliberately drop and must never pick back up — the empty Butterfly jars left by released
     * moonlight moths (see {@link #dropEmptyButterflyJars()}). Without this, {@code lootEverything} would
     * loot them straight back off the ground.
     */
    private static final List<String> NEVER_LOOT = Arrays.asList("Butterfly jar");

    // ---- FULL_AUTO restock + travel constants ----
    private static final int FEROX_POOL_ID = 39651;
    private static final int LIGHT_CREATURE_ID = 5435;
    private static final int TOG_ROCKS_ID = 6673;       // "Climb"
    private static final int WALL_ONE_ID = 53623;        // "Climb-up"
    private static final int WALL_TWO_ID = 53624;        // "Climb-up"
    /** Matched by name rather than id — the id shifts between updates (was a stale 53622). Action "Climb-through". */
    private static final String OPENING_NAME = "Opening";
    private static final WorldPoint DEMON_LOCATION = new WorldPoint(4041, 4452, 0);
    /** Guthixian temple teleport scroll — the "Teleport Scroll" walk method teleports to the chasm with it. */
    private static final int GUTHIXIAN_TEMPLE_TELEPORT = 29684;
    /** "Teleport to house" tablet — used instead of the spell when thralls force us onto the Arceuus spellbook. */
    private static final int HOUSE_TELEPORT_TABLET = 8013;

    /**
     * Thralls in strongest-first order (Greater > Superior > Lesser). {@link #maybeCastThrall} filters this to
     * the configured {@link ThrallType} and casts the strongest tier of that type the player can afford.
     */
    private static final Rs2Thrall[] THRALLS_STRONGEST_FIRST = {
            Rs2Thrall.GREATER_ZOMBIE, Rs2Thrall.GREATER_SKELETON, Rs2Thrall.GREATER_GHOST,
            Rs2Thrall.SUPERIOR_ZOMBIE, Rs2Thrall.SUPERIOR_SKELETON, Rs2Thrall.SUPERIOR_GHOST,
            Rs2Thrall.LESSER_ZOMBIE, Rs2Thrall.LESSER_SKELETON, Rs2Thrall.LESSER_GHOST
    };
    /** Time the light creature takes to carry us into the chasm before the walls are reachable. */
    private static final int CHASM_TRAVEL_WAIT_MS = 15000;
    /** How close (tiles) to {@link #DEMON_LOCATION} counts as "already at the demons". */
    private static final int NEAR_DEMONS_DISTANCE = 20;
    /** On arrival, hop worlds until no other player is within this many tiles. */
    private static final int SOLO_CHECK_RADIUS = 20;
    /** Safety cap on consecutive world hops while trying to find an empty world. */
    private static final int MAX_SOLO_HOPS = 15;
    /** Spot in Juna's cave to stand on before using the lantern, so a light creature is in range. */
    private static final WorldPoint LANTERN_APPROACH_POINT = new WorldPoint(3228, 9527, 0);
    /**
     * The light-creature travel dialogue option that carries us DOWN into the chasm to the demons. Must match
     * "into the chasm" and not the sibling option "Travel across the chasm." — note the "the": matching on
     * "Travel into chasm" would fail the substring check against the real text "Travel into the chasm.".
     */
    private static final String TRAVEL_INTO_CHASM_OPTION = "Travel into the chasm";

    public enum State {BANKING, TRAVEL_TO_TORMENTED, FIGHTING}

    public static State BOT_STATUS = State.BANKING;

    /** Travel from Tears of Guthix (Juna's cave) down through the chasm to the Tormented Demons. */
    private enum TravelStep {CLIMB_ROCKS, USE_LANTERN, SELECT_TRAVEL, WAIT_IN_CHASM, CLIMB_WALL_ONE, CLIMB_WALL_TWO, CLIMB_OPENING, RUN_TO_DEMONS}

    private TravelStep travelStep = TravelStep.CLIMB_ROCKS;

    /**
     * Restock trip: POH -> jewellery box to Ferox -> pool + bank, then back to the demons. The return leg
     * depends on the configured walk method: POH does TELE_HOUSE_TO_TOG -> JEWELLERY_TO_TOG, while the
     * teleport-scroll method does TELEPORT_SCROLL_TO_DEMONS instead.
     */
    private enum BankingStep {TELE_HOUSE_TO_FEROX, JEWELLERY_TO_FEROX, RESTORE_AT_POOL, RESUPPLY, TELE_HOUSE_TO_TOG, JEWELLERY_TO_TOG, TELEPORT_SCROLL_TO_DEMONS}

    private BankingStep bankingStep = BankingStep.TELE_HOUSE_TO_FEROX;

    public boolean run(CustomTormentedDemonConfig config) {
        if (config.mode() == CustomTormentedDemonConfig.MODE.FULL_AUTO) {
            BOT_STATUS = State.BANKING;
        } else if (config.mode() == CustomTormentedDemonConfig.MODE.COMBAT_ONLY) {
            BOT_STATUS = State.FIGHTING;
        }

        bankingStep = BankingStep.TELE_HOUSE_TO_FEROX;
        travelStep = TravelStep.CLIMB_ROCKS;
        setupsResolved = false;
        slayerTaskSeen = Microbot.getVarbitPlayerValue(VarPlayerID.SLAYER_COUNT) > 0;
        Microbot.enableAutoRunOn = false;
        isRunning = true;

        mainScheduledFuture = scheduledExecutorService.scheduleWithFixedDelay(() -> {
            try {
                if (!Microbot.isLoggedIn() || !super.run() || CustomTormentedDemonPlugin.isDodgeActive()) return;

                resolveSetupsOnce(config);

                switch (BOT_STATUS) {
                    case BANKING:
                        handleBanking(config);
                        break;
                    case TRAVEL_TO_TORMENTED:
                        handleTravel(config);
                        break;
                    case FIGHTING:
                        handleFighting(config);
                        break;
                }
            } catch (Exception ex) {
                logOnceToChat("Error in main loop: " + ex.getMessage());
            }
        }, 0, 1000, TimeUnit.MILLISECONDS);
        return true;
    }

    /**
     * Resolve the configured inventory setups once, by NAME. The InventorySetup object the config returns
     * is a snapshot serialized when it was picked in the dropdown, so editing the setup afterwards leaves
     * it stale; the String constructor looks the setup up live from the Inventory Setups plugin. (Editing
     * a setup while the plugin runs still needs a restart to re-resolve.)
     */
    private void resolveSetupsOnce(CustomTormentedDemonConfig config) {
        if (setupsResolved) {
            return;
        }
        setupsResolved = true;
        bankingSetup = resolveSetup(config.gearSetup());
        rangeSetup = resolveSetup(config.rangeGear());
        magicSetup = resolveSetup(config.magicGear());
        meleeSetup = resolveSetup(config.meleeGear());
        warnIfMissingThrallHouseTablets(config);
    }

    /**
     * One-time startup heads-up: thralls force us onto the Arceuus spellbook, so POH travel relies on
     * "Teleport to house" tablets rather than the spell. Warn if the banking setup has none configured, since
     * the bot otherwise can't teleport home to bank/restock.
     */
    private void warnIfMissingThrallHouseTablets(CustomTormentedDemonConfig config) {
        if (!config.castThralls() || bankingSetup == null) {
            return;
        }
        boolean setupHasHouseTablet = bankingSetup.getInventoryItems().stream()
                .anyMatch(item -> item != null && item.getId() == HOUSE_TELEPORT_TABLET);
        if (!setupHasHouseTablet) {
            logOnceToChat("Thralls are enabled (Arceuus spellbook) but your banking setup has no 'Teleport to "
                    + "house' tablets — add some or the bot can't teleport to the POH to bank.");
        }
    }

    /** Build an {@link Rs2InventorySetup} resolved live by the setup's name (never the stale config snapshot). */
    private Rs2InventorySetup resolveSetup(InventorySetup setup) {
        return setup == null ? null : new Rs2InventorySetup(setup.getName(), mainScheduledFuture);
    }


    private void handleBanking(CustomTormentedDemonConfig config) {
        if (bankingSetup == null) {
            logOnceToChat("No 'Gear & Inventory setup' selected — cannot restock. Select one in the config.");
            shutdown();
            return;
        }

        // If we're already geared and stocked (the banking setup fully matches) but not yet at the demons,
        // there's nothing to restock — skip the bank trip and head straight for the demons via Tears of
        // Guthix. Gated to the first banking step so it can't fire mid-restock (e.g. right after resupply).
        if (bankingStep == BankingStep.TELE_HOUSE_TO_FEROX
                && !isNearDemons()
                && bankingSetup.doesEquipmentMatch()
                && bankingSetup.doesInventoryMatch()) {
            logOnceToChat("Already geared & stocked — heading to the demons.");
            if (Rs2Bank.isOpen()) {
                Rs2Bank.closeBank();
            }
            bankingStep = returnToDemonsStep(config);
        }

        switch (bankingStep) {
            case TELE_HOUSE_TO_FEROX:
                Microbot.status = "Teleporting to house...";
                if (teleportToHouse(config)) {
                    Rs2Player.toggleRunEnergy(true);
                    disableAllPrayers();
                    if (bankingSetup != null && !bankingSetup.doesEquipmentMatch()) {
                        bankingSetup.wearEquipment();
                    }
                    bankingStep = BankingStep.JEWELLERY_TO_FEROX;
                }
                break;

            case JEWELLERY_TO_FEROX:
                Microbot.status = "Jewellery box -> Ferox Enclave...";
                if (PohTeleports.useJewelleryBox(JewelleryLocationEnum.FEROX_ENCLAVE)) {
                    sleepUntil(() -> !PohTeleports.isInHouse(), 8000);
                    bankingStep = BankingStep.RESTORE_AT_POOL;
                }
                break;

            case RESTORE_AT_POOL:
                Microbot.status = "Restoring at the pool...";
                if (restoreAtPool()) {
                    bankingStep = BankingStep.RESUPPLY;
                }
                break;

            case RESUPPLY:
                Microbot.status = "Resupplying at bank...";
                if (resupplyAtBank()) {
                    bankingStep = returnToDemonsStep(config);
                }
                break;

            case TELE_HOUSE_TO_TOG:
                Microbot.status = "Teleporting to house...";
                if (teleportToHouse(config)) {
                    bankingStep = BankingStep.JEWELLERY_TO_TOG;
                }
                break;

            case JEWELLERY_TO_TOG:
                Microbot.status = "Jewellery box -> Tears of Guthix...";
                if (PohTeleports.useJewelleryBox(JewelleryLocationEnum.TEARS_OF_GUTHIX)) {
                    sleepUntil(() -> !PohTeleports.isInHouse(), 8000);
                    bankingStep = BankingStep.TELE_HOUSE_TO_FEROX; // reset for the next restock trip
                    travelStep = TravelStep.CLIMB_ROCKS;
                    BOT_STATUS = State.TRAVEL_TO_TORMENTED;
                }
                break;

            case TELEPORT_SCROLL_TO_DEMONS:
                Microbot.status = "Teleporting to the chasm via Guthixian temple teleport...";
                if (useGuthixianTempleTeleport()) {
                    bankingStep = BankingStep.TELE_HOUSE_TO_FEROX; // reset for the next restock trip
                    // The scroll drops us in the chasm past the light-creature travel, so pick up the
                    // descent at the wall climbs rather than the Tears-of-Guthix rocks.
                    travelStep = TravelStep.CLIMB_WALL_ONE;
                    BOT_STATUS = State.TRAVEL_TO_TORMENTED;
                }
                break;
        }
    }

    /** The banking step that begins the trip back to the demons, per the configured walk method. */
    private BankingStep returnToDemonsStep(CustomTormentedDemonConfig config) {
        return config.walkMethod() == CustomTormentedDemonConfig.WalkMethod.TELEPORT_SCROLL
                ? BankingStep.TELEPORT_SCROLL_TO_DEMONS
                : BankingStep.TELE_HOUSE_TO_TOG;
    }

    /**
     * Uses a Guthixian temple teleport from the inventory to teleport to the chasm near the Tormented Demons.
     * The scroll's teleport action name varies, so the first teleport-like action it exposes is used. Success
     * is detected by the player moving well away from where they stood.
     */
    private boolean useGuthixianTempleTeleport() {
        Rs2ItemModel scroll = Rs2Inventory.get(item -> item != null && item.getId() == GUTHIXIAN_TEMPLE_TELEPORT);
        if (scroll == null) {
            logOnceToChat("No Guthixian temple teleport in inventory — add it to the banking setup.");
            return false;
        }

        WorldPoint before = Rs2Player.getWorldLocation();
        String action = Arrays.stream(scroll.getInventoryActions())
                .filter(a -> a != null)
                .filter(a -> a.equalsIgnoreCase("Read") || a.equalsIgnoreCase("Teleport")
                        || a.equalsIgnoreCase("Break") || a.equalsIgnoreCase("Rub"))
                .findFirst()
                .orElse("Read");

        if (!Rs2Inventory.interact(scroll, action)) {
            return false;
        }

        return sleepUntil(() -> {
            WorldPoint now = Rs2Player.getWorldLocation();
            return now != null && before != null && before.distanceTo(now) > 20;
        }, 10000);
    }

    /** Teleports to the POH (spell or tablet) and waits until we're inside. */
    private boolean teleportToHouse(CustomTormentedDemonConfig config) {
        if (PohTeleports.isInHouse()) {
            Rs2Player.toggleRunEnergy(true);
            disableAllPrayers();
            return true;
        }
        if (!castOrBreakHouseTeleport(config)) {
            return false;
        }
        boolean arrived = sleepUntil(PohTeleports::isInHouse, 8000);
        if (arrived) {
            Rs2Player.toggleRunEnergy(true);
            disableAllPrayers();
        }
        return arrived;
    }

    /**
     * Teleports to the POH. With thralls enabled we're on the Arceuus spellbook and can't cast the standard
     * Teleport to House spell, so a "Teleport to house" tablet is broken instead (tablets work on any
     * spellbook); otherwise the spell is cast as before.
     */
    private boolean castOrBreakHouseTeleport(CustomTormentedDemonConfig config) {
        if (config.castThralls()) {
            if (!Rs2Inventory.hasItem(HOUSE_TELEPORT_TABLET)) {
                logOnceToChat("No 'Teleport to house' tablets — required because thralls run the Arceuus spellbook.");
                return false;
            }
            return Rs2Inventory.interact(HOUSE_TELEPORT_TABLET, "Break");
        }
        if (!Rs2Magic.cast(MagicAction.TELEPORT_TO_HOUSE)) {
            logOnceToChat("Could not cast Teleport to House (missing runes / not on the standard spellbook?)");
            return false;
        }
        return true;
    }

    /** Drinks at the pool (Ferox Pool of Refreshment) until HP and Prayer are back to full. */
    private boolean restoreAtPool() {
        int maxHealth = Microbot.getClient().getRealSkillLevel(Skill.HITPOINTS);
        int maxPrayer = Microbot.getClient().getRealSkillLevel(Skill.PRAYER);
        boolean full = Microbot.getClient().getBoostedSkillLevel(Skill.HITPOINTS) >= maxHealth
                && Microbot.getClient().getBoostedSkillLevel(Skill.PRAYER) >= maxPrayer;
        if (full) {
            return true;
        }
        if (Microbot.getRs2TileObjectCache().query().withId(FEROX_POOL_ID).firstOnClientThread().click("Drink")) {
            Rs2Player.waitForAnimation();
            sleepUntil(() -> Microbot.getClient().getBoostedSkillLevel(Skill.HITPOINTS) >= maxHealth
                    && Microbot.getClient().getBoostedSkillLevel(Skill.PRAYER) >= maxPrayer, 8000);
            Rs2Player.toggleRunEnergy(true);
            return Microbot.getClient().getBoostedSkillLevel(Skill.HITPOINTS) >= maxHealth;
        }
        return false;
    }

    /** Opens the Ferox bank, ensures the banking equipment is worn, deposits only inventory, and reloads inventory. */
    private boolean resupplyAtBank() {
        if (!Rs2Bank.isOpen()) {
            Rs2Bank.openBank();
            if (!sleepUntil(Rs2Bank::isOpen, 8000)) {
                return false;
            }
        }

        // Switch to the banking setup's equipment BEFORE depositing inventory so swap gear is in inventory
        if (!bankingSetup.doesEquipmentMatch()) {
            bankingSetup.wearEquipment();
            sleepUntil(bankingSetup::doesEquipmentMatch, 3000);
            if (!bankingSetup.doesEquipmentMatch()) {
                bankingSetup.loadEquipment();
                sleepUntil(bankingSetup::doesEquipmentMatch, 5000);
            }
        }

        if (!bankingSetup.doesEquipmentMatch()) {
            logOnceToChat("Could not equip banking gear setup.");
            return false;
        }

        // ONLY deposit inventory
        Rs2Bank.depositAll();
        sleepUntil(Rs2Inventory::isEmpty, 2000);

        boolean inventoryLoaded = bankingSetup.loadInventory();
        if (inventoryLoaded) {
            Rs2Bank.closeBank();
            return true;
        }
        logOnceToChat("Resupply incomplete (missing setup items in bank?) — retrying.");
        return false;
    }

    private void handleTravel(CustomTormentedDemonConfig config) {
        if (Rs2Bank.isOpen()) {
            Rs2Bank.closeBank();
        }

        switch (travelStep) {
            case CLIMB_ROCKS:
                Microbot.status = "Climbing the rocks...";
                var rocks = Microbot.getRs2TileObjectCache().query().withId(TOG_ROCKS_ID).firstOnClientThread();
                if (rocks != null) {
                    Rs2Camera.turnTo(rocks);
                    rocks.click();
                    sleep(1200);
                    sleepUntil(() -> !Rs2Player.isMoving(), 10000);
                    travelStep = TravelStep.USE_LANTERN;
                }
                break;

            case USE_LANTERN:
                Microbot.status = "Using Sapphire lantern on the light creature...";
                if (useLanternOnLightCreature()) {
                    travelStep = TravelStep.SELECT_TRAVEL;
                }
                break;

            case SELECT_TRAVEL:
                Microbot.status = "Selecting 'Travel into the chasm'...";
                if (Rs2Dialogue.sleepUntilSelectAnOption() && Rs2Dialogue.clickOption(TRAVEL_INTO_CHASM_OPTION)) {
                    travelStep = TravelStep.WAIT_IN_CHASM;
                }
                break;

            case WAIT_IN_CHASM:
                Microbot.status = "Travelling through the chasm...";
                sleepUntil(() -> Rs2Player.getWorldLocation().getX() == 4075, 30000);
                travelStep = TravelStep.CLIMB_WALL_ONE;
                break;

            case CLIMB_WALL_ONE:
                Microbot.status = "Climbing the first wall...";
                clickOnGameObjectToNextHoop(WALL_ONE_ID, TravelStep.CLIMB_WALL_TWO);
                break;

            case CLIMB_WALL_TWO:
                Microbot.status = "Climbing the second wall...";
                clickOnGameObjectToNextHoop(WALL_TWO_ID, TravelStep.CLIMB_OPENING);
                break;

            case CLIMB_OPENING:
                Microbot.status = "Climbing through the opening...";
                clickOnGameObjectToNextHoop(OPENING_NAME, TravelStep.RUN_TO_DEMONS);
                break;

            case RUN_TO_DEMONS:
                Microbot.status = "Approaching Tormented Demon location...";
                if (Rs2Walker.walkTo(DEMON_LOCATION, 3)) {
                    sleepUntil(() -> DEMON_LOCATION.distanceTo(Rs2Player.getWorldLocation()) <= 5, 8000);
                    // Arrived at the demons — hop worlds until nobody else is nearby before fighting.
                    hopUntilSoloWorld(config);
                    travelStep = TravelStep.CLIMB_ROCKS; // reset for the next trip
                    BOT_STATUS = State.FIGHTING;
                }
                break;
        }
    }

    private void clickOnGameObjectToNextHoop(int id, TravelStep nextTravelStep) {
        var wall1 = Microbot.getRs2TileObjectCache().query().withId(id).firstOnClientThread();
        clickObjectAndWait(nextTravelStep, wall1);
    }

    private void clickOnGameObjectToNextHoop(String name, TravelStep nextTravelStep) {
        var wall1 = Microbot.getRs2TileObjectCache().query().withName(name).firstOnClientThread();
        clickObjectAndWait(nextTravelStep, wall1);
    }

    private void clickObjectAndWait(TravelStep nextTravelStep, Rs2TileObjectModel wall1) {
        if (wall1 != null) {
            Rs2Camera.turnTo(wall1);
            wall1.click();
            Rs2Player.waitForAnimation(20000);
            sleepUntil(() -> !Rs2Player.isAnimating());
            sleep(600);
            travelStep = nextTravelStep;
        }
    }

    /** True if we're already at (or very close to) the Tormented Demon area. */
    private boolean isNearDemons() {
        WorldPoint location = Rs2Player.getWorldLocation();
        return location != null && DEMON_LOCATION.distanceTo(location) <= NEAR_DEMONS_DISTANCE;
    }

    /**
     * Hops worlds until no other player is within {@link #SOLO_CHECK_RADIUS} tiles, so we fight uncontested.
     * Called once on arrival at the demons. Bounded by {@link #MAX_SOLO_HOPS} so it can't loop forever when
     * every world is busy; each hop waits for the client to finish hopping and log back in before re-checking.
     */
    private void hopUntilSoloWorld(CustomTormentedDemonConfig config) {
        if (!config.hopWhenPlayersNearby()) {
            return;
        }
        for (int attempt = 0; attempt < MAX_SOLO_HOPS; attempt++) {
            if (!isPlayerWithinRadius(SOLO_CHECK_RADIUS)) {
                return; // world is clear
            }
            int targetWorld = Rs2WorldUtil.getRandomAccessibleWorld(true, true, true);
            if (targetWorld <= 0) {
                logOnceToChat("Player nearby but no suitable world to hop to — staying put.");
                return;
            }
            logOnceToChat("Player within " + SOLO_CHECK_RADIUS + " tiles — hopping to world " + targetWorld + ".");
            if (!Microbot.hopToWorld(targetWorld)) {
                sleep(2000);
                continue;
            }
            sleepUntil(() -> !Microbot.isHopping(), 15000);
            sleepUntil(Microbot::isLoggedIn, 15000);
            sleep(1500, 2500); // let the new world's players render in before re-checking
        }
        logOnceToChat("Gave up finding an empty world after " + MAX_SOLO_HOPS + " hops — continuing.");
    }

    /** True if any player other than us is within {@code radius} tiles. */
    private boolean isPlayerWithinRadius(int radius) {
        WorldPoint me = Rs2Player.getWorldLocation();
        if (me == null) {
            return false;
        }
        return Microbot.getRs2PlayerCache().query()
                .where(p -> p != null
                        && p.getPlayer() != Microbot.getClient().getLocalPlayer()
                        && p.getWorldLocation() != null
                        && p.getWorldLocation().distanceTo(me) <= radius)
                .toListOnClientThread()
                .size() > 0;
    }

    /** Called by the plugin's chat listener when the game reports the light creature is too far away. */
    public void onLightCreatureTooFar() {
        lightCreatureTooFar = true;
    }

    /**
     * Walks onto the light-creature approach spot, then uses the Sapphire lantern on the nearest light
     * creature to begin chasm travel. If the game reports "...too far away to see you clearly.", steps
     * onto that creature's tile and retries on whatever is then nearest to the player.
     */
    private boolean useLanternOnLightCreature() {
        Rs2ItemModel lantern = Rs2Inventory.get("Sapphire lantern");
        if (lantern == null) {
            logOnceToChat("No Sapphire lantern in inventory for the light creature.");
            return false;
        }

        // Position ourselves so a light creature is in range before the first attempt.
        Rs2Walker.walkFastCanvas(LANTERN_APPROACH_POINT);
        sleepUntil(() -> LANTERN_APPROACH_POINT.equals(Rs2Player.getWorldLocation()) || !Rs2Player.isMoving(), 5000);

        for (int attempt = 0; attempt < 3; attempt++) {
            // getNpc(id) returns the creature nearest the player (getNpcs sorts by distance).
            var lightCreature = Rs2Npc.getNpc(LIGHT_CREATURE_ID);
            if (lightCreature == null) {
                return false;
            }

            lightCreatureTooFar = false;
            if (!Rs2Inventory.useItemOnNpc(lantern.getId(), lightCreature)) {
                continue;
            }

            // The creature has to walk over to us before the travel dialogue opens, so give it time. Success =
            // the options dialogue appears (SELECT_TRAVEL then picks "Travel into the chasm"); the failure
            // signal is the "too far" game message. On timeout with neither, fall through and retry the lantern.
            boolean resolved = sleepUntil(() -> lightCreatureTooFar || Rs2Dialogue.hasSelectAnOption(), 10000);
            if (resolved && !lightCreatureTooFar) {
                return true;
            }

            if (lightCreatureTooFar) {
                logOnceToChat("Light creature too far — moving closer and retrying.");
                Rs2Walker.walkFastCanvas(lightCreature.getWorldLocation());
                sleepUntil(() -> !Rs2Player.isMoving(), 4000);
            }
        }
        return false;
    }

    private void handleFighting(CustomTormentedDemonConfig config) {
        if (CustomTormentedDemonPlugin.isDodgeActive()) {
            return;
        }

        if (currentTarget == null || currentTarget.isDead()) {
            disableAllPrayers();
            log.info("Tormented demon has died.");
            if (!lootAttempted) {
                sleepUntil(() -> hasLootableDrops(config), 6000);
                if (hasLootableDrops(config)) {
                    attemptLooting(config);
                }
                lootAttempted = true;
                killCount++;
                if (config.logoutWhenTaskDone() && isSlayerTaskDone()) {
                    finishTask(config);
                    return;
                }
            }

            // Before committing to another kill, bail out if we're out of food or prayer potions. Starting a
            // fight we can't sustain wastes consumables on a kill we'd abandon mid-way. In FULL_AUTO we go
            // resupply; in COMBAT_ONLY there's no restock path, so we stop rather than engage another demon.
            if (isOutOfConsumables()) {
                if (config.mode() == CustomTormentedDemonConfig.MODE.FULL_AUTO) {
                    logOnceToChat("Out of food or prayer potions — resupplying before the next kill.");
                    retreatToResupply(config);
                } else {
                    logOnceToChat("Out of food or prayer potions — stopping before the next kill.");
                    disableAllPrayers();
                    shutdown();
                }
                return;
            }

            currentTarget = findNewTarget(config);
            if (currentTarget != null && currentTarget.getInteracting() != Microbot.getClient().getLocalPlayer()) {
                int anim = Microbot.getClientThread().invoke(() -> currentTarget.getAnimation());
                if (anim != -1) {
                    currentTarget = null;
                }
            }
            if (currentTarget != null) {
                prayDefaultDefensivePrayer(config);
                currentOverheadIcon = Microbot.getClientThread().invoke(() -> currentTarget.getHeadIcon());
                Microbot.log("Acquired target overhead: " + currentOverheadIcon);
                if (currentOverheadIcon == null) {
                    logOnceToChat("Failed to retrieve HeadIcon for target.");
                    return;
                }
                switchGear(config, currentOverheadIcon);
                lootAttempted = false;
            } else {
                logOnceToChat("No target found for attack.");
                return;
            }
        }

        if (CustomTormentedDemonPlugin.isDodgeActive()) return;

        evaluateAndConsumePotions(config);

        if (CustomTormentedDemonPlugin.isDodgeActive()) return;

        if (config.mode() == CustomTormentedDemonConfig.MODE.FULL_AUTO && shouldRetreat(config)) {
            retreatToResupply(config);
            return;
        }

        if (currentTarget != null && !currentTarget.isDead()) {
            if (CustomTormentedDemonPlugin.isDodgeActive()) return;

            Rs2Player.eatAt(config.minEatPercent());
            restorePrayer(config);
            dropEmptyButterflyJars();

            if (CustomTormentedDemonPlugin.isDodgeActive()) return;

            var interactingActor = Rs2Player.getInteracting();
            int interactingIndex = (interactingActor instanceof NPC) ? ((NPC) interactingActor).getIndex() : -1;

            if (currentTarget == null) return;

            if (interactingActor == null || interactingIndex != currentTarget.getIndex()) {
                if (CustomTormentedDemonPlugin.isDodgeActive()) return;

                if (currentTarget.getInteracting() != Microbot.getClient().getLocalPlayer()) {
                    int anim = Microbot.getClientThread().invoke(() -> currentTarget.getAnimation());
                    if (anim != -1) {
                        return;
                    }
                }

                if (CustomTormentedDemonPlugin.isDodgeActive()) return;

                boolean attackSuccessful = currentTarget.click("attack");

                if (attackSuccessful) {
                    // Only wait briefly for the interaction to register. Do NOT block on
                    // Rs2Player.waitForAnimation() here: it waits up to ~5s for the attack to start and again
                    // for it to finish, stalling the loop for many seconds — which delays prayer/gear/re-attack
                    // and is why attacks were being dropped. The loop re-checks and re-attacks each tick anyway.
                    sleepUntil(() -> {
                        if (CustomTormentedDemonPlugin.isDodgeActive()) return true;
                        var a = Rs2Player.getInteracting();
                        return a instanceof NPC && ((NPC) a).getIndex() == currentTarget.getIndex();
                    }, 1200);
                } else {
                    logOnceToChat("Attack failed for target: " + (currentTarget != null ? currentTarget.getName() : "null"));
                    currentTarget = null;
                    return;
                }
            }
        }

        if (currentTarget == null || CustomTormentedDemonPlugin.isDodgeActive()) return;

        // Read the overhead + current animation on the client thread. NOTE: the demon's overhead is its
        // PROTECTION prayer (drives our gear), which is independent of the style it ATTACKS with (drives our
        // defensive prayer). "demon attack" below is the demon's current attack animation → the style we pray.
        HeadIcon newOverheadIcon = Microbot.getClientThread().invoke(() -> currentTarget.getHeadIcon());
        int demonAnim = Microbot.getClientThread().invoke(() -> currentTarget.getAnimation());
        Microbot.log("Demon overhead(protect): " + newOverheadIcon
                + " | tracked: " + currentOverheadIcon
                + " | demon attack: " + demonAttackLabel(demonAnim)
                + " | my prayer: " + Rs2Prayer.getActiveProtectionPrayer()
                + " | attacking with: " + gearLabel(intendedGearSetup));

        // Only react to a real, non-null overhead. getHeadIcon() returns null between prayer flips; treating
        // that as a change would desync tracking.
        if (newOverheadIcon != null) {
            if (newOverheadIcon != currentOverheadIcon) {
                logOnceToChat("Demon overhead changed to " + newOverheadIcon);
                currentOverheadIcon = newOverheadIcon;
                if (!Rs2Inventory.isOpen()) {
                    Rs2Inventory.open();
                    sleepUntil(Rs2Inventory::isOpen, 1000);
                }
            }
            // Enforce a valid counter-style every tick: re-picks when the overhead changed or the current
            // style is no longer allowed (e.g. that style was just toggled off in config), and re-applies
            // the gear if a previous swap couldn't complete.
            if (!CustomTormentedDemonPlugin.isDodgeActive()) {
                switchGear(config, currentOverheadIcon);
            }
        }

        if (config.enableOffensivePrayer() && !CustomTormentedDemonPlugin.isDodgeActive()) {
            activateOffensivePrayer(config);
        }

        if (!CustomTormentedDemonPlugin.isDodgeActive()) {
            maybeUseSpecialAttack(config);
            maybeCastThrall(config);
        }
    }

    /**
     * Resurrects a thrall during combat when enabled and none is active/on cooldown. Summons the thrall for
     * the "third" style — the one that is neither the style we're attacking with nor the style the demon's
     * overhead protects — so the thrall always deals unprotected damage with the style we aren't using. Casts
     * the strongest tier of that type the player can afford; {@link Rs2Thrall#canCast} enforces the Arceuus
     * spellbook, Book of the Dead, level and rune requirements, so this is a safe no-op when they aren't met.
     */
    private void maybeCastThrall(CustomTormentedDemonConfig config) {
        if (!config.castThralls() || Rs2Thrall.isActive()) {
            return;
        }
        ThrallType desiredType = desiredThrallType();
        if (desiredType == null) {
            return; // can't resolve our attack style / the demon's overhead yet
        }
        for (Rs2Thrall thrall : THRALLS_STRONGEST_FIRST) {
            if (thrall.getThrallType() == desiredType && Rs2Thrall.canCast(thrall)) {
                Rs2Thrall.cast(thrall);
                return;
            }
        }
    }

    /**
     * The thrall style to summon: the one style that is neither what we're attacking with (our counter to the
     * demon's overhead) nor what the demon is protecting against. Since those two are always distinct, exactly
     * one style remains. Returns null until both are known.
     */
    private ThrallType desiredThrallType() {
        ThrallType attackType = thrallTypeOfSetup(intendedGearSetup);
        ThrallType protectedType = thrallTypeOfHeadIcon(currentOverheadIcon);
        if (attackType == null || protectedType == null || attackType == protectedType) {
            return null;
        }
        for (ThrallType type : ThrallType.values()) {
            if (type != attackType && type != protectedType) {
                return type;
            }
        }
        return null;
    }

    /** Maps the gear setup we're attacking with to its combat style. */
    private ThrallType thrallTypeOfSetup(Rs2InventorySetup setup) {
        if (setup == null) {
            return null; // guard: an unconfigured style setup is also null, which would false-match below
        }
        if (setup == rangeSetup) {
            return ThrallType.RANGED;
        }
        if (setup == magicSetup) {
            return ThrallType.MAGIC;
        }
        if (setup == meleeSetup) {
            return ThrallType.MELEE;
        }
        return null;
    }

    /** Maps the demon's overhead protection prayer to the combat style it blocks. */
    private ThrallType thrallTypeOfHeadIcon(HeadIcon icon) {
        if (icon == null) {
            return null;
        }
        switch (icon) {
            case MELEE:
                return ThrallType.MELEE;
            case RANGED:
                return ThrallType.RANGED;
            case MAGIC:
                return ThrallType.MAGIC;
            default:
                return null;
        }
    }

    /**
     * Arms the weapon's special attack when the style we're attacking with has its spec checkbox enabled and
     * the spec bar holds enough energy. The required energy is the per-style spec cost % from the config
     * (scaled to the engine's 0-1000 range); {@link Rs2Combat#setSpecState(boolean, int)} then enables the
     * orb only when current energy >= that cost (and no-ops if the spec is already armed).
     */
    private void maybeUseSpecialAttack(CustomTormentedDemonConfig config) {
        Integer specPercent = specPercentForStyle(config, intendedGearSetup);
        if (specPercent == null) {
            return; // the style we're attacking with doesn't have the special attack enabled
        }
        Rs2Combat.setSpecState(true, specPercent * 10); // config is 0-100%, the engine uses 0-1000
    }

    /**
     * The configured spec cost % for the style we're attacking with, or null when that style doesn't have its
     * "Use ... Special Attack" checkbox enabled.
     */
    private Integer specPercentForStyle(CustomTormentedDemonConfig config, Rs2InventorySetup setup) {
        if (setup == null) {
            return null;
        }
        if (setup == rangeSetup) {
            return config.useRangeSpec() ? config.rangeSpecPercent() : null;
        }
        if (setup == magicSetup) {
            return config.useMagicSpec() ? config.magicSpecPercent() : null;
        }
        if (setup == meleeSetup) {
            return config.useMeleeSpec() ? config.meleeSpecPercent() : null;
        }
        return null;
    }

    private void activateOffensivePrayer(CustomTormentedDemonConfig config) {
        // Base the offensive prayer on the style we actually decided to attack with (intendedGearSetup),
        // NOT on inspecting worn equipment: range/magic/melee setups usually share every slot but the
        // weapon, so doesEquipmentMatch() can report the wrong style (e.g. picking a mage prayer while
        // we're attacking with range).
        if (intendedGearSetup == null) {
            return;
        }
        Rs2PrayerEnum newOffensivePrayer = null;
        if (config.useMagicStyle() && intendedGearSetup == magicSetup) {
            newOffensivePrayer = Rs2Prayer.getBestMagePrayer();
        } else if (config.useMeleeStyle() && intendedGearSetup == meleeSetup) {
            newOffensivePrayer = Rs2Prayer.getBestMeleePrayer();
        } else if (config.useRangeStyle() && intendedGearSetup == rangeSetup) {
            newOffensivePrayer = Rs2Prayer.getBestRangePrayer();
        }
        if (newOffensivePrayer != null && newOffensivePrayer != currentOffensivePrayer) {
            logOnceToChat("Changing offensive prayer to " + newOffensivePrayer);
            switchOffensivePrayer(newOffensivePrayer);
            sleep(100);
        }
    }

    private void switchOffensivePrayer(Rs2PrayerEnum newOffensivePrayer) {
        if (currentOffensivePrayer != null) {
            Rs2Prayer.toggle(currentOffensivePrayer, false);
        }
        Rs2Prayer.toggle(newOffensivePrayer, true);
        currentOffensivePrayer = newOffensivePrayer;
    }

    private Rs2NpcModel findNewTarget(CustomTormentedDemonConfig config) {
        Player localPlayer = Microbot.getClient().getLocalPlayer();

        // Prefer any demon already interacting with us
        Rs2NpcModel engagingTarget = Microbot.getRs2NpcCache().query()
                .withName("Tormented Demon")
                .where(npc -> !npc.isDead())
                .where(npc -> npc.getInteracting() == localPlayer)
                .where(npc -> {
                    HeadIcon demonHeadIcon = npc.getHeadIcon();
                    if (demonHeadIcon != null) {
                        switchGear(config, demonHeadIcon);
                        return true;
                    }
                    logOnceToChat("Null HeadIcon for NPC " + npc.getName());
                    return false;
                })
                .firstOnClientThread();

        if (engagingTarget != null) {
            return engagingTarget;
        }

        // When attacking a demon for the first time, ensure it is not animating (e.g. spawn animation 11395)
        return Microbot.getRs2NpcCache().query()
                .withName("Tormented Demon")
                .where(npc -> !npc.isDead())
                .where(npc -> npc.getInteracting() == null)
                .where(npc -> npc.getAnimation() == -1)
                .where(npc -> {
                    HeadIcon demonHeadIcon = npc.getHeadIcon();
                    if (demonHeadIcon != null) {
                        switchGear(config, demonHeadIcon);
                        return true;
                    }
                    logOnceToChat("Null HeadIcon for NPC " + npc.getName());
                    return false;
                })
                .firstOnClientThread();
    }

    /**
     * Ensures we're geared for a style the demon is NOT protecting against. Keeps the current
     * {@link #intendedGearSetup} while it's still a valid counter for this overhead and enabled styles
     * (so a random dual-style pick isn't re-rolled every tick); otherwise re-picks. Then equips it if the
     * worn gear doesn't already match. Safe to call every tick — it only wears on a mismatch.
     */
    private void switchGear(CustomTormentedDemonConfig config, HeadIcon combatNpcHeadIcon) {
        if (!config.autoGearSwitch()) {
            return;
        }

        if (!isAcceptableCounter(config, combatNpcHeadIcon, intendedGearSetup)) {
            Rs2InventorySetup target = selectGearSetup(config, combatNpcHeadIcon);
            if (target == null) {
                // Nothing valid configured/enabled for this overhead; keep whatever we have.
                return;
            }
            intendedGearSetup = target;
        }
        equipGearSetup(intendedGearSetup);
    }

    /**
     * True if {@code setup} is a currently-enabled counter-style for this overhead — i.e. a style the demon
     * is not protecting against. Used to decide whether the sticky {@link #intendedGearSetup} is still valid
     * or must be re-picked (e.g. after the demon flips prayer, or the player toggles a style off).
     */
    private boolean isAcceptableCounter(CustomTormentedDemonConfig config, HeadIcon overhead, Rs2InventorySetup setup) {
        if (setup == null) {
            return false;
        }
        boolean useRange = config.useRangeStyle();
        boolean useMagic = config.useMagicStyle();
        boolean useMelee = config.useMeleeStyle();
        switch (overhead) {
            case RANGED:
                return (useMelee && setup == meleeSetup) || (useMagic && setup == magicSetup);
            case MAGIC:
                return (useRange && setup == rangeSetup) || (useMelee && setup == meleeSetup);
            case MELEE:
                return (useRange && setup == rangeSetup) || (useMagic && setup == magicSetup);
            default:
                return false;
        }
    }

    private void equipGearSetup(Rs2InventorySetup target) {
        if (target.doesEquipmentMatch()) {
            return;
        }
        ensureSpaceForTwoHandedSwap(target);
        logOnceToChat("Changing gear to " + gearLabel(target) + " setup");
        if (!target.wearEquipment()) {
            logOnceToChat("Could not fully equip " + gearLabel(target)
                    + " setup (missing items / inventory full) — will retry");
        }
    }

    /**
     * Frees an inventory slot when a weapon swap would otherwise deadlock. Equipping a two-handed weapon while
     * wearing a one-handed weapon + shield pushes BOTH into the inventory for a net +1 slot; with a full
     * inventory (e.g. right after looting a kill) that swap is impossible, leaving the bot stuck until forced
     * to consume something. When exactly that situation is detected, scatter a pile of ashes to free the slot
     * (no food wasted), falling back to eating a piece of food only when we carry no ashes.
     */
    private void ensureSpaceForTwoHandedSwap(Rs2InventorySetup target) {
        if (!Rs2Inventory.isFull() || !wearingWeaponAndShield() || !setupUsesTwoHandedWeapon(target)) {
            return;
        }
        if (!freeOneInventorySlot()) {
            logOnceToChat("Need to equip a 2h weapon but inventory is full with no ashes or food to free a slot.");
        }
    }

    /**
     * Frees a single inventory slot, preferring to scatter a pile of ashes (free, and gives prayer xp) and
     * only eating a piece of food when no ashes are carried. Returns true once a slot is free. Shared by the
     * loot pass and the 2h-swap space check so both honour the scatter-before-eat preference.
     */
    private boolean freeOneInventorySlot() {
        if (!Rs2Inventory.isFull()) {
            return true;
        }
        if (Rs2Inventory.hasItem("Infernal ashes")) {
            logOnceToChat("Inventory full — scattering ashes to free a slot.");
            Rs2Inventory.interact("Infernal ashes", "Scatter");
            if (sleepUntil(() -> !Rs2Inventory.isFull(), 1800)) {
                return true;
            }
        }
        List<Rs2ItemModel> foods = Rs2Inventory.getInventoryFood();
        if (foods.isEmpty()) {
            return false;
        }
        Rs2ItemModel food = foods.get(0);
        logOnceToChat("Inventory full — eating " + food.getName() + " to free a slot.");
        Rs2Inventory.interact(food, "Eat");
        return sleepUntil(() -> !Rs2Inventory.isFull(), 1800);
    }

    /** True while both the weapon and shield slots are filled (a 1h+shield loadout — a shield rules out a 2h). */
    private boolean wearingWeaponAndShield() {
        return Rs2Equipment.isWearing(EquipmentInventorySlot.WEAPON)
                && Rs2Equipment.isWearing(EquipmentInventorySlot.SHIELD);
    }

    /** True if the setup's equipped loadout includes a two-handed weapon. */
    private boolean setupUsesTwoHandedWeapon(Rs2InventorySetup setup) {
        if (setup == null) {
            return false;
        }
        // Cast to Supplier<Boolean>: a bare boolean lambda would bind to ClientThread.invoke(BooleanSupplier),
        // which returns void.
        return Microbot.getClientThread().invoke((Supplier<Boolean>) () -> setup.getEquipmentItems().stream()
                .anyMatch(item -> item != null && isTwoHanded(item.getId())));
    }

    /** Looks up the item's equipment stats (on the client thread) to tell whether it is two-handed. */
    private boolean isTwoHanded(int itemId) {
        ItemStats stats = Microbot.getItemManager().getItemStats(itemId);
        return stats != null && stats.getEquipment() != null && stats.getEquipment().isTwoHanded();
    }

    /** Chooses the setup for a style the demon is NOT protecting against, honoring the enabled-style toggles. */
    private Rs2InventorySetup selectGearSetup(CustomTormentedDemonConfig config, HeadIcon combatNpcHeadIcon) {
        boolean useRange = config.useRangeStyle();
        boolean useMagic = config.useMagicStyle();
        boolean useMelee = config.useMeleeStyle();

        switch (combatNpcHeadIcon) {
            case RANGED:
                if (useMelee && useMagic) {
                    return Math.random() < 0.5 ? meleeSetup : magicSetup;
                } else if (useMelee) {
                    return meleeSetup;
                } else if (useMagic) {
                    return magicSetup;
                }
                break;

            case MAGIC:
                if (useRange && useMelee) {
                    return Math.random() < 0.5 ? rangeSetup : meleeSetup;
                } else if (useRange) {
                    return rangeSetup;
                } else if (useMelee) {
                    return meleeSetup;
                }
                break;

            case MELEE:
                if (useRange && useMagic) {
                    return Math.random() < 0.5 ? rangeSetup : magicSetup;
                } else if (useRange) {
                    return rangeSetup;
                } else if (useMagic) {
                    return magicSetup;
                }
                break;
        }
        return null;
    }

    /** Maps the demon's current attack animation to the style we should be praying against. */
    private String demonAttackLabel(int animationId) {
        switch (animationId) {
            case 11388: return "MAGIC";   // FIREY_BALLS
            case 11389: return "RANGED";  // SPARE_RIBS
            case 11392: return "MELEE";   // MELEE
            case 11387: return "SPECIAL"; // EXPLOSION_FIRE (AoE, dodged)
            default: return "-";          // idle / non-attack animation
        }
    }

    private String gearLabel(Rs2InventorySetup setup) {
        if (setup == null) {
            return "none";
        }
        if (setup == magicSetup) {
            return "magic";
        }
        if (setup == meleeSetup) {
            return "melee";
        }
        if (setup == rangeSetup) {
            return "range";
        }
        return "unknown";
    }

    private boolean shouldRetreat(CustomTormentedDemonConfig config) {
        if (CustomTormentedDemonPlugin.isDodgeActive()) {
            return false;
        }

        double currentHealthPct = Rs2Player.getHealthPercentage();
        int currentPrayer = Microbot.getClient().getBoostedSkillLevel(Skill.PRAYER);

        // Only exit on low health if we are completely out of food
        boolean lowHealthWithoutFood = !hasFood() && (currentHealthPct <= config.healthThreshold()
                || Microbot.getClient().getBoostedSkillLevel(Skill.HITPOINTS) <= config.healthThreshold());

        return lowHealthWithoutFood || (!hasPrayerRestore() && currentPrayer < 10);
    }

    /**
     * True when either consumable is fully depleted. Used between kills to decide whether to start another
     * fight at all: unlike {@link #shouldRetreat} (which waits for HP/prayer to actually run low), this bails
     * as soon as we're out of food or prayer potions so we don't commit to a kill we can't finish.
     */
    private boolean isOutOfConsumables() {
        return !hasFood() || !hasPrayerRestore();
    }

    private boolean hasFood() {
        return !Rs2Inventory.getInventoryFood().isEmpty();
    }

    /** True if we carry anything that can restore prayer — a prayer potion, moonlight moth, super restore, etc. */
    private boolean hasPrayerRestore() {
        List<String> variants = Rs2Potion.getPrayerPotionsVariants();
        return Rs2Inventory.items()
                .anyMatch(item -> item != null && item.getName() != null
                        && variants.stream().anyMatch(v -> item.getName().toLowerCase().contains(v.toLowerCase())));
    }

    /**
     * Restores prayer when it drops below the configured threshold, preferring moonlight moths over prayer
     * potions so the (more valuable) potions are conserved. Falls back to the normal potion drink once the
     * moths run out.
     */
    private void restorePrayer(CustomTormentedDemonConfig config) {
        int threshold = config.minPrayerPercent();
        if (Microbot.getClient().getBoostedSkillLevel(Skill.PRAYER) > threshold) {
            return;
        }
        if (releaseMoonlightMoth()) {
            return;
        }
        Rs2Player.drinkPrayerPotionAt(threshold);
    }

    /**
     * Consumes one moonlight moth to restore prayer. The caught moth is used via its "Release" action (matched
     * by exact name so the drinkable "Moonlight moth mix" is left to the potion fallback). The empty Butterfly
     * jar it leaves behind is NOT dropped here: the jar only appears a tick or so later, so cleanup is handled
     * each tick by {@link #dropEmptyButterflyJars()} instead. Returns false when no moth is held.
     */
    private boolean releaseMoonlightMoth() {
        Rs2ItemModel moth = Rs2Inventory.get(item -> item != null && "Moonlight moth".equals(item.getName()));
        if (moth == null) {
            return false;
        }
        boolean used = Rs2Inventory.interact(moth, "Release");
        if (used) {
            logOnceToChat("Restoring prayer with a moonlight moth");
        }
        return used;
    }

    /** Drops the empty Butterfly jars left behind by released moonlight moths. Cheap no-op when none are held. */
    private void dropEmptyButterflyJars() {
        if (Rs2Inventory.hasItem("Butterfly jar")) {
            Rs2Inventory.dropAll("Butterfly jar");
        }
    }

    /**
     * True once a slayer task seen earlier this run has reached 0 kills left. Requiring a non-zero count
     * first keeps off-task killing (count already 0, or another monster's task) from logging out.
     */
    private boolean isSlayerTaskDone() {
        int left = Microbot.getVarbitPlayerValue(VarPlayerID.SLAYER_COUNT);
        if (left > 0) {
            slayerTaskSeen = true;
            return false;
        }
        return slayerTaskSeen;
    }

    /** Slayer task finished: POH -> jewellery box to Ferox Enclave, log out and stop the plugin. */
    private void finishTask(CustomTormentedDemonConfig config) {
        logOnceToChat("Slayer task complete — teleporting to Ferox Enclave and logging out.");
        currentTarget = null;
        disableAllPrayers();
        if (teleportToHouse(config) && PohTeleports.useJewelleryBox(JewelleryLocationEnum.FEROX_ENCLAVE)) {
            sleepUntil(() -> !PohTeleports.isInHouse(), 8000);
        } else {
            logOnceToChat("Couldn't reach Ferox Enclave — logging out where we are.");
        }
        Rs2Player.logout();
        sleepUntil(() -> !Microbot.isLoggedIn(), 10000);
        Microbot.stopPlugin(CustomTormentedDemonPlugin.class);
    }

    /** Abandons the current fight and kicks off the FULL_AUTO restock trip (POH -> Ferox -> bank -> back). */
    private void retreatToResupply(CustomTormentedDemonConfig config) {
        currentTarget = null;
        currentOverheadIcon = null;
        intendedGearSetup = null;
        disableAllPrayers();
        Rs2Player.toggleRunEnergy(true);
        // Start the restock trip from the top: teleport home, jewellery box to Ferox, restore, resupply.
        bankingStep = BankingStep.TELE_HOUSE_TO_FEROX;
        BOT_STATUS = State.BANKING;
        teleportToHouse(config);
    }

    public void disableAllPrayers() {
        if (Rs2Prayer.isQuickPrayerEnabled()) {
            Rs2Prayer.toggleQuickPrayer(false);
        }
        Rs2Prayer.disableAllPrayers();
        currentDefensivePrayer = null;
        currentOffensivePrayer = null;
    }

    /**
     * Pre-prays Protect from Melee at the start of a fight (before the demon has attacked, so its style is
     * unknown) — a 1/3 chance to block the opening hit. Only sets it when no protection prayer is active, so
     * it never overrides a correct prayer the plugin already flicked.
     */
    private void prayDefaultDefensivePrayer(CustomTormentedDemonConfig config) {
        if (!config.enableDefensivePrayer()) {
            return;
        }
        if (Rs2Prayer.getActiveProtectionPrayer() == null) {
            Rs2Prayer.toggle(Rs2PrayerEnum.PROTECT_MELEE, true);
        }
    }

    private void attemptLooting(CustomTormentedDemonConfig config) {
        Microbot.log("Checking loot..");
        consumeSmoulderingDrops();

        long startTime = System.currentTimeMillis();
        long deadline = startTime + 15_000;

        while (System.currentTimeMillis() < deadline) {
            lootNextDrop(config);
            sleep(600);
        }

        if (config.scatterAshes()) {
            scatterCarriedAshes();
        }
    }

    private boolean lootNextDrop(CustomTormentedDemonConfig config) {
        var items = getLootOnTheGround();

        log.info("Looting items...  " + items.size());
        List<String> lootItems = parseLootItems(config.lootItems());

        for (var item : items) {

            String name = item.getName();
            if (name == null || name.isEmpty()) {
                continue;
            }

            // Handled in place by consumeSmoulderingDrops() (Eat-from / Crush); never let the loot pass click them.
            if (GROUND_CONSUMED_DROPS.stream().anyMatch(name::equalsIgnoreCase)) {
                continue;
            }

            // Jars we dropped ourselves — skip so lootEverything doesn't pick them straight back up.
            if (NEVER_LOOT.stream().anyMatch(name::equalsIgnoreCase)) {
                continue;
            }

            boolean shouldLoot = false;
            String lowerName = name.toLowerCase();

            for (String needle : lootItems) {
                if (!needle.isEmpty() && lowerName.contains(needle)) {
                    shouldLoot = true;
                    break;
                }
            }

            if (!shouldLoot && config.lootEverything()) {
                shouldLoot = true;
            }

            if (!shouldLoot) {
                continue;
            }

            if (needsInventorySpace(item)) {
                if (!makeSpaceForLoot()) {
                    continue;
                }
            }

            if (item.click()) {
                Rs2Inventory.waitForInventoryChanges(2400);
                if (config.scatterAshes() && Rs2Inventory.hasItem("Infernal ashes")) {
                    scatterCarriedAshes();
                }
                return true;
            }
        }
        return false;
    }

    private static List<Rs2TileItemModel> getLootOnTheGround() {
        return Microbot.getRs2TileItemCache().query()
                .where((candidate) -> candidate.getTileItem().getOwnership() == TileItem.OWNERSHIP_SELF)
                .toListOnClientThread();
    }

    private boolean needsInventorySpace(Rs2TileItemModel item) {
        if (!Rs2Inventory.isFull()) {
            return false;
        }
        if (item != null) {
            if (item.isStackable() && Rs2Inventory.hasItem(item.getId())) {
                return false;
            }
        }
        return true;
    }

    private boolean makeSpaceForLoot() {
        // Scatter ashes first (free), eating food only as a fallback — see freeOneInventorySlot().
        return freeOneInventorySlot();
    }

    private boolean hasLootableDrops(CustomTormentedDemonConfig config) {
        var groundItems = getLootOnTheGround();

        List<String> lootItems = parseLootItems(config.lootItems());

        for (Rs2TileItemModel item : groundItems) {
            if (item == null) continue;

            String name = item.getName();
            if (name == null || name.isEmpty()) continue;

            // Jars we dropped ourselves aren't loot — ignore them so we don't trigger a loot pass for junk.
            if (NEVER_LOOT.stream().anyMatch(name::equalsIgnoreCase)) {
                continue;
            }

            String lowerName = name.toLowerCase();

            for (String needle : lootItems) {
                if (!needle.isEmpty() && lowerName.contains(needle)) {
                    return true;
                }
            }

            if (config.lootEverything()) {
                return true;
            }
        }
        return false;
    }

    /**
     * Consume the demon's smouldering drops on the ground for their reward rather than taking them, using each
     * item's OWN menu action (pile of flesh = "Eat-from", gland = "Crush"). A bare {@code click()} fires the
     * ground item's first/default action (usually "Take"/"Walk here"), which does NOT consume these — the
     * explicit action is required. The Smouldering heart has no in-place action here; it's a normal "Take" and
     * is left to the regular loot pass.
     */
    private void consumeSmoulderingDrops() {
        var smoulderingItems = Microbot.getRs2TileItemCache().query()
                .withNames(SMOULDERING_DROPS)
                .where((candidate) -> candidate.getTileItem().getOwnership() == TileItem.OWNERSHIP_SELF)
                .toListOnClientThread();
        int maxHealth = Microbot.getClient().getRealSkillLevel(Skill.HITPOINTS);
        boolean full = Microbot.getClient().getBoostedSkillLevel(Skill.HITPOINTS) >= maxHealth;

        smoulderingItems.forEach(item -> {
            String action = smoulderingConsumeAction(item.getName());
            if (action == null) {
                return; // e.g. the Smouldering heart — taken by the normal loot pass, not consumed here
            }
            // Eating from the pile at full HP does nothing and the pile never despawns, so skip it then.
            if (full && "Eat-from".equalsIgnoreCase(action)) {
                return;
            }
            item.click(action);
            sleep(1200, 1800);
        });
    }

    /** The in-place menu action that consumes a given smouldering drop, or null if it isn't consumed in place. */
    private String smoulderingConsumeAction(String name) {
        if ("Smouldering pile of flesh".equalsIgnoreCase(name)) {
            return "Eat-from";
        }
        if ("Smouldering gland".equalsIgnoreCase(name)) {
            return "Crush";
        }
        return null;
    }

    private void scatterCarriedAshes() {
        String ashesName = "Infernal ashes";
        while (Rs2Inventory.hasItem(ashesName)) {
            Rs2Inventory.interact(ashesName, "Scatter");
            sleep(600, 1000);
        }
    }

    private List<String> parseLootItems(String lootFilter) {
        return Arrays.asList(lootFilter.toLowerCase().split(","));
    }

    private void evaluateAndConsumePotions(CustomTormentedDemonConfig config) {
        int threshold = config.boostedStatsThreshold();

        if (!isCombatPotionActive(config.combatPotionType(), threshold)) {
            consumeCombatPotion(config.combatPotionType(), threshold);
        }

        if (!isRangingPotionActive(config.rangingPotionType(), threshold)) {
            consumeRangingPotion(config.rangingPotionType());
        }
    }

    private boolean isCombatPotionActive(CustomTormentedDemonConfig.CombatPotionType combatPotionType, int threshold) {
        switch (combatPotionType) {
            case SUPER_COMBAT:
            case SUPER_ATTACK_AND_STRENGTH:
                return Rs2Player.hasAttackActive(threshold) && Rs2Player.hasStrengthActive(threshold);
            case DIVINE_SUPER_COMBAT:
                return Rs2Player.hasDivineCombatActive();
            default:
                return true;
        }
    }

    private boolean isRangingPotionActive(CustomTormentedDemonConfig.RangingPotionType rangingPotionType, int threshold) {
        switch (rangingPotionType) {
            case RANGING:
                return Rs2Player.hasRangingPotionActive(threshold);
            case DIVINE_RANGING:
                return Rs2Player.hasDivineRangedActive();
            case BASTION:
                return Rs2Player.hasDivineBastionActive();
            default:
                return true;
        }
    }

    private void consumeCombatPotion(CustomTormentedDemonConfig.CombatPotionType combatPotionType, int threshold) {
        switch (combatPotionType) {
            case SUPER_COMBAT:
                consumePotion("super combat");
                break;
            case DIVINE_SUPER_COMBAT:
                consumePotion("divine super combat");
                break;
            case SUPER_ATTACK_AND_STRENGTH:
                // Drink only the boost that has decayed so we don't waste doses of the other.
                if (!Rs2Player.hasStrengthActive(threshold)) {
                    consumePotion("super strength");
                }
                if (!Rs2Player.hasAttackActive(threshold)) {
                    consumePotion("super attack");
                }
                break;
            default:
                break;
        }
    }

    private void consumeRangingPotion(CustomTormentedDemonConfig.RangingPotionType rangingPotionType) {
        String potion = null;
        switch (rangingPotionType) {
            case RANGING:
                potion = "ranging potion";
                break;
            case DIVINE_RANGING:
                potion = "divine ranging potion";
                break;
            case BASTION:
                potion = "bastion potion";
                break;
            default:
                return;
        }
        consumePotion(potion);
    }

    private void consumePotion(String keyword) {
        Rs2Inventory.getPotions().stream()
                .filter(potion -> potion.getName().toLowerCase().contains(keyword))
                .findFirst()
                .ifPresent(potion -> {
                    Rs2Inventory.interact(potion, "Drink");
                    logOnceToChat("Drinking potion: " + potion.getName());
                });
    }

    void logOnceToChat(String message) {
        if (!message.equals(lastChatMessage)) {
            Microbot.log(message);
            lastChatMessage = message;
        }
    }

    @Override
    public void shutdown() {
        super.shutdown();
        isRunning = false;
        disableAllPrayers();
        BOT_STATUS = State.BANKING;
        travelStep = TravelStep.CLIMB_ROCKS;
        bankingStep = BankingStep.TELE_HOUSE_TO_FEROX;
        currentTarget = null;
        killCount = 0;
        lootAttempted = false;  // Reset here
        lightCreatureTooFar = false;
        currentDefensivePrayer = null;
        currentOffensivePrayer = null;
        currentOverheadIcon = null;
        setupsResolved = false;
        bankingSetup = null;
        rangeSetup = null;
        magicSetup = null;
        meleeSetup = null;
        intendedGearSetup = null;
        if (mainScheduledFuture != null && !mainScheduledFuture.isCancelled()) {
            mainScheduledFuture.cancel(true);
        }
        logOnceToChat("Shutting down Tormented Demon script");
    }
}
