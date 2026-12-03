/**
 * Credits to Jrod7938
 */

package net.runelite.client.plugins.custom.customvorkath;

import java.awt.Rectangle;
import net.runelite.client.plugins.microbot.util.misc.Rs2UiHelper;
import net.runelite.client.plugins.microbot.util.menu.NewMenuEntry;
import net.runelite.api.Client;
import net.runelite.api.Player;
import net.runelite.api.Point;
import net.runelite.api.Perspective;
import net.runelite.api.NPCComposition;
import net.runelite.api.NPC;
import net.runelite.api.MenuAction;
import net.runelite.api.widgets.ComponentID;
import net.runelite.api.widgets.Widget;
import net.runelite.client.plugins.microbot.util.inventory.Rs2ItemModel;
import net.runelite.client.util.Text;
import lombok.Getter;
import net.runelite.api.*;
import net.runelite.api.coords.LocalPoint;
import net.runelite.api.coords.WorldArea;
import net.runelite.api.coords.WorldPoint;
import net.runelite.api.gameval.AnimationID;
import net.runelite.api.gameval.NpcID;
import net.runelite.api.gameval.SpotanimID;
import net.runelite.api.gameval.VarbitID;
import net.runelite.api.gameval.ObjectID;
import net.runelite.client.plugins.loottracker.LootTrackerRecord;
import net.runelite.client.plugins.microbot.Microbot;
import net.runelite.client.plugins.microbot.Script;
import net.runelite.client.plugins.microbot.api.npc.models.Rs2NpcModel;
import net.runelite.client.plugins.microbot.api.tileitem.models.Rs2TileItemModel;
import net.runelite.client.plugins.microbot.api.tileobject.models.Rs2TileObjectModel;
import net.runelite.client.plugins.microbot.globval.enums.InterfaceTab;
import net.runelite.client.plugins.microbot.util.Rs2InventorySetup;
import net.runelite.client.plugins.microbot.inventorysetups.MInventorySetupsPlugin;
import net.runelite.client.plugins.microbot.inventorysetups.InventorySetupsItem;
import net.runelite.client.plugins.microbot.inventorysetups.InventorySetup;
import net.runelite.client.plugins.microbot.util.antiban.Rs2AntibanSettings;
import net.runelite.client.plugins.microbot.util.bank.Rs2Bank;
import net.runelite.client.plugins.microbot.util.combat.Rs2Combat;
import net.runelite.client.plugins.microbot.util.equipment.Rs2Equipment;
import net.runelite.client.plugins.microbot.util.grandexchange.Rs2GrandExchange;
import net.runelite.client.plugins.microbot.util.inventory.Rs2Inventory;
import net.runelite.client.plugins.microbot.util.magic.Rs2Magic;
import net.runelite.client.plugins.microbot.util.magic.Rs2Spells;
import net.runelite.client.plugins.microbot.util.math.Rs2Random;
import net.runelite.client.plugins.microbot.util.misc.Rs2Potion;
import net.runelite.client.plugins.microbot.util.player.Rs2Player;
import net.runelite.client.plugins.microbot.util.prayer.Rs2Prayer;
import net.runelite.client.plugins.microbot.util.prayer.Rs2PrayerEnum;
import net.runelite.client.plugins.microbot.util.tabs.Rs2Tab;
import net.runelite.client.plugins.microbot.util.tile.Rs2Tile;
import net.runelite.client.plugins.microbot.util.walker.Rs2Walker;
import net.runelite.client.plugins.microbot.util.widget.Rs2Widget;
import net.runelite.client.plugins.custom.customvorkath.enums.Teleport;
import net.runelite.client.plugins.skillcalculator.skills.MagicAction;
import org.slf4j.event.Level;

import javax.inject.Inject;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static net.runelite.client.plugins.microbot.Microbot.log;


enum State {
    BANKING,
    TELEPORT_TO_RELLEKKA,
    WALK_TO_VORKATH_ISLAND,
    WALK_TO_VORKATH,
    PREPARE_FIGHT,
    FIGHT_VORKATH,
    ZOMBIE_SPAWN,
    ACID,
    LOOT_ITEMS,
    TELEPORT_AWAY,
    DEAD_WALK,
    SELLING_ITEMS
}

public class CustomVorkathScript extends Script {

    private final CustomVorkathConfig config;
    @Getter
    public final int acidProjectileId = 1483;
    final String ZOMBIFIED_SPAWN = "Zombified Spawn";
    static final String NO_RELLEKKA_TELEPORT_MESSAGE = "Vorkath stopped: you died and there is no Rellekka teleport or Teleport to house tab in your inventory or bank, so the script cannot get back to Torfinn for your items. Get your items back from Torfinn in Rellekka yourself, put Rellekka teleport tabs in your bank (or Teleport to house tabs if your house is in Rellekka and 'POH in Rellekka' is on), then start the script again at a bank.";
    static final int MIN_WOOX_RUN = 4;
    private static final int[] WOOX_ROW_OFFSETS = {0, 2, 3, 4};
    private final int whiteProjectileId = 395;
    private final int redProjectileId = 1481;
    private Projectile dodgedFirebomb;
    @Getter
    private final int acidRedProjectileId = 1482;
    // Vorkath does six regular attacks, then a special; the specials alternate between acid and the zombified spawn.
    // Regular attacks: dragonfire, venom, prayer-disabling fire, ranged, magic, firebomb
    private static final java.util.Set<Integer> REGULAR_ATTACK_PROJECTILES = java.util.Set.of(
            SpotanimID.DRAGON_RANGED_FIRE_ATTACK, SpotanimID.DRAGON_RANGED_VENOM_ATTACK, SpotanimID.DRAGON_RANGED_CORRUPTING_ATTACK,
            SpotanimID.VORKATH_RANGED_TRAVEL, SpotanimID.VORKATH_MAGIC_TRAVEL, SpotanimID.VORKATH_AREA_TRAVEL);
    private static final int REGULAR_ATTACKS_PER_SPECIAL = 6;
    // Client thread only: projectiles already counted, by identity
    private final java.util.Set<Projectile> countedProjectiles = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
    // Regular attacks since the last special (counted on the client thread, reset by the script thread)
    private volatile int regularAttacks;
    // The last special: ACID or ZOMBIE_SPAWN, null when unknown (the first special of a kill is random)
    private volatile State lastSpecial;
    private int lastRunClickTick = -100;
    // The spit always leaves a pool on the tile we stand on: step off it the tick Vorkath starts the acid animation
    // (client thread), instead of a tick or two later when the projectile shows up
    private volatile int acidStepTick = -1;
    // Tick of the last fireball event (plugin's ProjectileMoved). Polling the projectile list misses fireballs:
    // close up they land within a tick, so the sky is empty between two of them
    private volatile int lastFireballTick = -1;
    private static final int FIREBALL_END_TICKS = 2;
    // Acid phase: never walk further than this to reach the woox column or the usual run under Vorkath
    private static final int MAX_ACID_APPROACH = 3;
    private static final int LOCAL_RUN_REACH = 5;
    // Refresh antifire with about 36 s left (super: 3 x 20 ticks, regular: 2 x 30 ticks)
    private static final int SUPER_ANTIFIRE_REFRESH_UNITS = 3;
    private static final int ANTIFIRE_REFRESH_UNITS = 2;
    private static final int POTION_COOLDOWN_TICKS = 3;
    private int lastPotionTick = -100;
    private boolean acidAnimationSeen;
    @Getter
    private final HashSet<WorldPoint> acidPools = new HashSet<>();
    private WorldPoint acidWalkTarget;
    private WorldPoint lastAcidPlayerLoc;
    private int lastAcidTick = -1;
    // Once the rapid fireballs start, never stand still to attack until the acid phase ends
    private boolean acidFireballsSeen;
    // Normal acid walk: the tick of the last attack at a run end, so it never stands two ticks in a row
    private int acidRunEndAttackTick = -1;
    private static final int VORKATH_SIZE = 7;
    private static final int WOOX_EAT_PERCENT = 40;
    // Woox walk state for the current acid phase
    private Integer wooxColumnX;
    private int wooxRange = -1;
    private boolean wooxUnavailableLogged;
    // The arena's southmost row is Vorkath's SW y - 8, so the back tile can be at most 8 rows away
    private static final int MAX_WOOX_RANGE = 7;
    private static final int WOOX_MAX_STILL_TICKS = 2;
    private static final int HOLD_ROW_MAX_WALKS = 3;
    private int wooxStillTicks;
    private volatile boolean wooxAbandoned;
    // Range of the weapon used in the last woox walk, so the regular phases hold the acid weapon's row
    private int lastWooxRange = -1;
    private int holdRowWalks;
    private int lastGearClickTick = -1;
    private static final int LOOT_RANGE = 20;
    private static final int ACID_END_QUIET_TICKS = 3;
    private static final int ACID_MIN_PHASE_TICKS = 10;
    private int acidPhaseStartTick = -1;
    private int acidLastQuietTick = -1;
    private int acidQuietTicks;
    // Loot that didn't fit (full inventory, no food to eat for space), so the loot loop doesn't retry it forever
    private final java.util.Set<String> skippedLoot = new HashSet<>();
    // Tick-driven woox: the script thread plans, onGameTick clicks once per tick (see onGameTick)
    private volatile WooxPlan wooxPlan;
    // Client thread only: the tick of the last woox eat click, so food isn't clicked again during the eat delay
    private int wooxLastEatTick = -1;
    private static final int WOOX_EAT_DELAY_TICKS = 3;
    private WorldPoint wooxTickLastPlayer;
    private boolean wooxTickLastClickWasMove;
    private final java.util.concurrent.ConcurrentLinkedQueue<String> wooxTickLog = new java.util.concurrent.ConcurrentLinkedQueue<>();

    /** What onGameTick needs to click without touching the script thread's state. */
    private static final class WooxPlan {
        final WorldPoint back;
        final WorldPoint forward;
        final NPC npc;
        final MenuAction attackAction;

        WooxPlan(WorldPoint back, WorldPoint forward, NPC npc, MenuAction attackAction) {
            this.back = back;
            this.forward = forward;
            this.npc = npc;
            this.attackAction = attackAction;
        }
    }
    private boolean teleportAwayMissingLogged = false;
    private static final String LOG_PREFIX = "[CustomVorkath] ";
    private static final long FIGHT_STATUS_LOG_INTERVAL_MS = 3000;
    private static final long PRAYER_CLICK_COOLDOWN_MS = 1200;
    private final Map<Rs2PrayerEnum, Long> lastPrayerClick = new EnumMap<>(Rs2PrayerEnum.class);
    private long lastFightStatusLog = 0;
    public int vorkathSessionKills = 0;
    public int tempVorkathKills = 0;
    public int kcPerTrip = 0;
    State state = State.ZOMBIE_SPAWN;
    Rs2NpcModel vorkath;
    boolean hasEquipment = false;
    boolean hasInventory = false;
    boolean init = true;
    String primaryBolts = "";
    Rs2InventorySetup rs2InventorySetup;
    private InventorySetup mainSetup;
    private InventorySetup acidSetup;

    private static void walkToCenter() {
        Rs2Walker.walkFastLocal(
                LocalPoint.fromScene(48, 58, Microbot.getClient().getTopLevelWorldView().getScene())
        );
    }

    private static void drinkPrayer() {
        if ((Microbot.getClient().getBoostedSkillLevel(Skill.PRAYER) * 100) / Microbot.getClient().getRealSkillLevel(Skill.PRAYER) < Rs2Random.between(25, 30)) {
            Rs2Inventory.interact(Rs2Potion.getPrayerPotionsVariants().toArray(String[]::new), "drink");
        }
    }

    private void calculateState() {
        if (Microbot.getRs2NpcCache().query().withId(NpcID.VORKATH).first() != null) {
            state = State.FIGHT_VORKATH;
            return;
        }
        if (Microbot.getRs2NpcCache().query().withId(NpcID.VORKATH_SLEEPING).first() != null) {
            state = State.PREPARE_FIGHT;
            return;
        }
        if (Microbot.getRs2TileObjectCache().query().withId(ObjectID.UNGAEL_CRATER_ENTRANCE).first() != null) {
            state = State.WALK_TO_VORKATH;
            return;
        }
        if (isCloseToRelleka()) {
            state = State.WALK_TO_VORKATH_ISLAND;
            return;
        }
        if (Microbot.getRs2NpcCache().query().withId(NpcID.TORFINN_COLLECT_UNGAEL).first() != null) {
            state = State.WALK_TO_VORKATH;
        }
    }

    @Inject
    public CustomVorkathScript(CustomVorkathConfig config) {
        this.config = config;
    }

    public boolean run() {
        Microbot.enableAutoRunOn = false;
        Microbot.pauseAllScripts.compareAndSet(true, false);
        init = true;
        state = State.BANKING;
        hasEquipment = false;
        hasInventory = false;
        teleportAwayMissingLogged = false;
        tempVorkathKills = config.SellItemsAtXKills();
        Microbot.getSpecialAttackConfigs().setSpecialAttack(true);

        mainScheduledFuture = scheduledExecutorService.scheduleWithFixedDelay(() -> {
            State stateBefore = state;
            try {
                if (!Microbot.isLoggedIn()) return;
                if (!super.run()) return;
                if (Microbot.getClient().getRealSkillLevel(Skill.HITPOINTS) > 0
                        && Microbot.getClient().getBoostedSkillLevel(Skill.HITPOINTS) <= 0) {
                    acidPools.clear();
                    State afterDeath = stateAfterDeath(state);
                    if (afterDeath != state) {
                        log(LOG_PREFIX + "died in state " + state + " | " + playerStatus(), Level.WARN);
                    }
                    if (afterDeath != state) {
                        log("You died at Vorkath. After respawning the script goes back to Torfinn in Rellekka to collect your items.", Level.WARN);
                        state = afterDeath;
                    }
                    return;
                }
                if (Rs2AntibanSettings.naturalMouse) {
                    Rs2AntibanSettings.naturalMouse = false;
                    log("Woox walk is not compatible with natural mouse.");
                }

                if (init) {
                    // Built here on the first tick, not before: mainScheduledFuture is only assigned once run() returns
                    InventorySetup main = liveSetup(config.mainSetup());
                    if (main == null) {
                        String message = "Vorkath: pick a Main setup in the plugin settings (Setups).";
                        log(LOG_PREFIX + message, Level.WARN);
                        Microbot.showMessage(message);
                        Microbot.stopPlugin(CustomVorkathPlugin.class);
                        return;
                    }
                    rs2InventorySetup = new Rs2InventorySetup(main, mainScheduledFuture);
                    mainSetup = main;
                    acidSetup = liveSetup(config.acidSetup());
                    if (config.acidSetup() != null && acidSetup == null) {
                        log(LOG_PREFIX + "acid phase setup '" + config.acidSetup().getName() + "' no longer exists, not swapping gear", Level.WARN);
                    }
                    log(LOG_PREFIX + "setups: main='" + main.getName() + "' acid=" + (acidSetup == null ? "none" : "'" + acidSetup.getName() + "'"));
                    if (!rs2InventorySetup.hasSpellBook()) {
                        Microbot.showMessage("Your spellbook is not matching the inventory setup.");
                        sleep(10000);
                        return;
                    }
                    calculateState();
                    log(LOG_PREFIX + "init: calculated state " + state + " | " + playerStatus());
                    primaryBolts = Rs2Equipment.get(EquipmentInventorySlot.AMMO) != null ? Rs2Equipment.get(EquipmentInventorySlot.AMMO).getName() : "";
                }

                if (state == State.FIGHT_VORKATH && Rs2Equipment.get(EquipmentInventorySlot.AMMO) == null) {
                    leaveVorkath();
                }

                switch (state) {
                    case BANKING:
                        kcPerTrip = 0;
                        if (checkSellingItems(config)) return;
                        if (!init && Rs2Equipment.get(EquipmentInventorySlot.AMMO) == null) {
                            Microbot.showMessage("Out of ammo!");
                            sleep(5000);
                            return;
                        }
                        if (isCloseToRelleka() && Rs2Inventory.count() >= 27) {
                            state = State.WALK_TO_VORKATH_ISLAND;
                        }
                        hasEquipment = rs2InventorySetup.doesEquipmentMatch();
                        hasInventory = rs2InventorySetup.doesInventoryMatch();
                        if (!Rs2Bank.isOpen()) {
                            Rs2Bank.walkToBankAndUseBank();
                        }
                        if (!hasEquipment) {
                            hasEquipment = rs2InventorySetup.loadEquipment();
                        }
                        if (!hasInventory && rs2InventorySetup.doesEquipmentMatch()) {
                            hasInventory = rs2InventorySetup.loadInventory();
                            sleep(1000);
                        }
                        if (hasEquipment && hasInventory) {
                            if (!hasTeleportAway()) {
                                String noTeleportMessage = noTeleportAwayMessage(config.teleportMode());
                                log(noTeleportMessage, Level.WARN);
                                Microbot.showMessage(noTeleportMessage);
                                Microbot.stopPlugin(CustomVorkathPlugin.class);
                                return;
                            }
                            healAndDrinkPrayerPotion();
                            if (hasEquipment && hasInventory) {
                                state = State.TELEPORT_TO_RELLEKKA;
                            }
                        }
                        break;
                    case TELEPORT_TO_RELLEKKA:
                        if (!config.pohInRellekka() && !Rs2Inventory.hasItem("Rellekka teleport")) {
                            state = State.BANKING;
                            return;
                        }
                        if (config.pohInRellekka() && (!Rs2Magic.hasRequiredRunes(Rs2Spells.TELEPORT_TO_HOUSE) && !Rs2Inventory.hasItem("Teleport to house"))) {
                            state = State.BANKING;
                            return;
                        }
                        if (Rs2Bank.isOpen()) {
                            Rs2Bank.closeBank();
                            sleepUntil(() -> !Rs2Bank.isOpen());
                        }
                        if (!isCloseToRelleka()) {

                            if (config.pohInRellekka()) {
                                teleportToRellekkaThroughPoh();

                            } else {
                                Rs2Inventory.interact("Rellekka teleport", "break");
                                sleepUntil(this::isCloseToRelleka);
                            }
                        }
                        if (isCloseToRelleka()) {
                            state = State.WALK_TO_VORKATH_ISLAND;
                        }
                        break;
                    case WALK_TO_VORKATH_ISLAND:
                        Rs2Player.toggleRunEnergy(true);
                        Rs2Walker.walkTo(new WorldPoint(2640, 3693, 0));
                        Rs2NpcModel torfin = Microbot.getRs2NpcCache().query().withId(NpcID.TORFINN_COLLECT_RELLEKKA).first();
                        if (torfin != null) {
                            torfin.click("Ungael");
                            sleepUntil(() -> Microbot.getRs2NpcCache().query().withId(NpcID.TORFINN_COLLECT_UNGAEL).first() != null);
                        }
                        if (Microbot.getRs2NpcCache().query().withId(NpcID.TORFINN_COLLECT_UNGAEL).first() != null) {
                            state = State.WALK_TO_VORKATH;
                        }
                        break;
                    case WALK_TO_VORKATH:
                        kcPerTrip = 0;
                        Rs2Walker.walkTo(new WorldPoint(2272, 4052, 0));
                        Rs2TileObjectModel iceChunks = Microbot.getRs2TileObjectCache().query().withId(ObjectID.UNGAEL_CRATER_ENTRANCE).first();
                        if (iceChunks != null) {
                            iceChunks.click("Climb-over");
                            sleepUntil(() -> Microbot.getRs2TileObjectCache().query().withId(ObjectID.UNGAEL_CRATER_ENTRANCE).first() == null);
                        }
                        if (Microbot.getRs2TileObjectCache().query().withId(ObjectID.UNGAEL_CRATER_ENTRANCE).first() == null) {
                            state = State.PREPARE_FIGHT;
                        }
                        break;
                    case PREPARE_FIGHT:
                        // Run stays on; manageRun turns it off just before an acid phase can come
                        Rs2Player.toggleRunEnergy(true);
                        regularAttacks = 0;
                        lastSpecial = null;
                        acidStepTick = -1;

                        boolean result = drinkPotions();

                        if (result) {
                            Rs2NpcModel sleepingVorkath = Microbot.getRs2NpcCache().query().withId(NpcID.VORKATH_SLEEPING).first();
                            log(LOG_PREFIX + "prepare: potions active, sleeping vorkath found=" + (sleepingVorkath != null) + " | " + playerStatus());
                            if (sleepingVorkath != null) {
                                // Prayers before the poke: he attacks as soon as he's up, and the walks below can take a while
                                handlePrayer();
                                sleepingVorkath.click("Poke");
                                Rs2Player.waitForWalking();
                                sleepingVorkath = Microbot.getRs2NpcCache().query().withId(NpcID.VORKATH_SLEEPING).first();
                                if (sleepingVorkath != null) {
                                    sleepingVorkath.click("Poke");
                                }
                            }
                            Rs2Player.waitForAnimation(1000);
                            walkToCenter();
                            Rs2Player.waitForWalking();
                            handlePrayer();
                            boolean awake = sleepUntil(() -> Microbot.getRs2NpcCache().query().withId(NpcID.VORKATH).first() != null);
                            log(LOG_PREFIX + "prepare: waited for awake vorkath, result=" + awake
                                    + " awakeNpcPresent=" + (Microbot.getRs2NpcCache().query().withId(NpcID.VORKATH).first() != null)
                                    + " sleepingNpcPresent=" + (Microbot.getRs2NpcCache().query().withId(NpcID.VORKATH_SLEEPING).first() != null)
                                    + " | " + playerStatus());
                            if (doesProjectileExistById(redProjectileId)) {
                                handleRedBall();
                                sleep(300);
                            }
                            state = State.FIGHT_VORKATH;
                        }
                        break;
                    case FIGHT_VORKATH:
                        vorkath = Microbot.getRs2NpcCache().query().withId(NpcID.VORKATH).first();
                        if (vorkath == null || vorkath.isDead()) {
                            log(LOG_PREFIX + "fight: treating vorkath as killed (npc " + (vorkath == null ? "not found" : "isDead") + ")"
                                    + " sleepingNpcPresent=" + (Microbot.getRs2NpcCache().query().withId(NpcID.VORKATH_SLEEPING).first() != null)
                                    + " | " + playerStatus(), Level.WARN);
                            vorkathSessionKills++;
                            tempVorkathKills--;
                            kcPerTrip++;
                            state = State.LOOT_ITEMS;
                            sleep(300, 600);
                            Rs2Inventory.wield(primaryBolts);
                            togglePrayer(false);
                            sleepUntil(() -> Microbot.getRs2TileItemCache().query().withName("Superior dragon bones").within(instancePlayerLocation(), LOOT_RANGE).first() != null, 15000);
                            return;
                        }
                        if (config.KillsPerTrip() > 0 && kcPerTrip >= config.KillsPerTrip() && leaveVorkath()) {
                            return;
                        }
                        drainWooxTickLog();
                        if (acidStepTick >= 0) {
                            // onGameTick already stepped off the spit's tile; no clicks here that would walk us back
                            log(LOG_PREFIX + "fight: acid animation seen, acid phase");
                            resetAcidWalk();
                            state = State.ACID;
                            specialStarted(State.ACID);
                            break;
                        }
                        logFightStatus();
                        if (Rs2Inventory.getInventoryFood().isEmpty()) {
                            double treshHold = (double) (Microbot.getClient().getBoostedSkillLevel(Skill.HITPOINTS) * 100) / Microbot.getClient().getRealSkillLevel(Skill.HITPOINTS);
                            if (treshHold < 50) {
                                log(LOG_PREFIX + "fight: out of food below 50% hp, trying to leave | " + playerStatus(), Level.WARN);
                            }
                            if (treshHold < 50 && leaveVorkath()) {
                                return;
                            }
                        }

                        boolean dodged = handleRedBall();
                        if (!dodged && wearSetupGear(mainSetup, "main")) {
                            break;
                        }
                        if (!dodged && manageRun()) {
                            break;
                        }
                        // One click per pass: an eat or potion click in the same pass as a walk drops the walk (that
                        // kept us off the woox row for a whole kill), and a walk and an attack cancel each other
                        // Antifire before food: an unprotected dragonfire hits 40-50, and a karambwan still combo-eats
                        // in the same tick as the potion
                        boolean drank = !dodged && drinkAntifire();
                        boolean ate = !dodged && eatAt(75, "fight") || drank;
                        boolean walked = false;
                        if (ate || dodged) {
                            // walk or attack next pass
                        } else if (config.wooxWalk() && holdWooxRow()) {
                            // walking to, or attacking from, the woox forward row
                            walked = true;
                        } else if (!Rs2Combat.inCombat() && vorkath.click("Attack")) {
                            sleepUntil(() -> Rs2Combat.inCombat() || doesProjectileExistById(redProjectileId), 600);
                            handleRedBall();
                        }
                        if (!ate && !walked && !config.wooxWalk() && Microbot.getClient().getLocalPlayer().getLocalLocation().getSceneY() >= 59) {
                            walkToCenter();
                            walked = true;
                        }
                        if (!ate && !walked) {
                            drinkPotions();
                        }
                        handlePrayer();
                        if (doesProjectileExistById(whiteProjectileId)) {
                            log(LOG_PREFIX + "fight: white projectile seen, zombie spawn phase");
                            state = State.ZOMBIE_SPAWN;
                            specialStarted(State.ZOMBIE_SPAWN);
                            walkToCenter();
                            Rs2Tab.switchToMagicTab();
                        }
                        if ((doesProjectileExistById(acidProjectileId) || doesProjectileExistById(acidRedProjectileId))) {
                            log(LOG_PREFIX + "fight: acid projectile seen, acid phase");
                            resetAcidWalk();
                            state = State.ACID;
                            specialStarted(State.ACID);
                        }
                        if (vorkath.getHealthRatio() < 60 && vorkath.getHealthRatio() != -1) {
                            Rs2Inventory.wield("diamond bolts (e)", "diamond dragon bolts (e)");
                        } else if (vorkath.getHealthRatio() >= 60 && !Rs2Equipment.isWearing(primaryBolts)) {
                            Rs2Inventory.wield(primaryBolts);
                        }
                        break;
                    case ZOMBIE_SPAWN:
                        if (Microbot.getRs2NpcCache().query().withId(NpcID.VORKATH).first() == null) {
                            state = State.FIGHT_VORKATH;
                        }
                        togglePrayer(false);
                        eatAt(80, "zombie");
                        drinkPrayer();
                        Rs2NpcModel zombieSpawn = Microbot.getRs2NpcCache().query().withName(ZOMBIFIED_SPAWN).firstOnClientThread();
                        if (zombieSpawn != null) {
                            log(LOG_PREFIX + "zombie: spawn found, casting Crumble Undead | " + playerStatus());
                            Rs2NpcModel currentSpawn;
                            boolean castFailureLogged = false;
                            while ((currentSpawn = Microbot.getRs2NpcCache().query().withName(ZOMBIFIED_SPAWN).firstOnClientThread()) != null
                                    && !currentSpawn.isDead()
                                    && !doesProjectileExistById(146)) {
                                if (!castCrumbleUndead(currentSpawn) && !castFailureLogged) {
                                    log("Could not cast Crumble Undead on the Zombified Spawn. Check that you are on the standard spellbook with 39 Magic and have the runes (Air, Earth, Chaos) or a matching staff. Retrying until the spawn is gone.", Level.WARN);
                                    castFailureLogged = true;
                                }
                                sleep(600);
                            }
                            log(LOG_PREFIX + "zombie: spawn gone | " + playerStatus());
                            handleRedBall();
                            eatAt(75, "zombie");
                            togglePrayer(true);
                            Rs2Tab.switchTo(InterfaceTab.INVENTORY);
                            state = State.FIGHT_VORKATH;
                            sleepUntil(() -> Microbot.getRs2NpcCache().query().withName(ZOMBIFIED_SPAWN).firstOnClientThread() == null || doesProjectileExistById(redProjectileId));
                            if (doesProjectileExistById(redProjectileId)) {
                                handleRedBall();
                                sleep(300);
                            }

                        }
                        break;
                    case ACID:
                        setPrayer(config.protectionPrayer().getPrayer(), false);
                        handleAcidWalk();
                        break;
                    case LOOT_ITEMS:
                        if (stateBefore != State.LOOT_ITEMS) {
                            log(LOG_PREFIX + "loot: looting (kc this trip " + kcPerTrip + ")");
                        }
                        if (Rs2Inventory.isFull()) {
                            boolean hasFood = !Rs2Inventory.getInventoryFood().isEmpty();
                            if (hasFood) {
                                Rs2Player.eatAt(100);
                                Rs2Player.waitForAnimation();
                            } else {
                                state = State.PREPARE_FIGHT;
                            }
                        }
                        togglePrayer(false);

                        // One pickup per pass; the next pass picks the next item once this one is gone
                        Rs2TileItemModel loot = nextLoot();
                        if (loot != null) {
                            if (Rs2Inventory.isFull() && !(loot.isStackable() && Rs2Inventory.hasItem(loot.getId()))) {
                                log(LOG_PREFIX + "loot: inventory full, skipping " + loot.getName() + " x" + loot.getQuantity(), Level.WARN);
                                skippedLoot.add(loot.getWorldLocation() + ":" + loot.getId());
                                break;
                            }
                            log(LOG_PREFIX + "loot: picking up " + loot.getName() + " x" + loot.getQuantity() + " (" + loot.getTotalValue() + " gp)");
                            WorldPoint lootTile = loot.getWorldLocation();
                            int lootId = loot.getId();
                            loot.pickup();
                            sleepUntil(() -> Microbot.getRs2TileItemCache().query().withId(lootId)
                                    .within(lootTile, 0).first() == null, 5000);
                            break;
                        }

                        int foodInventorySize = Rs2Inventory.getInventoryFood().size();
                        boolean hasVenom = !config.useAntiVenom() || Rs2Inventory.hasItem("venom");
                        boolean hasSuperAntifire = Rs2Inventory.hasItem("super antifire");
                        boolean hasPrayerPotion = Rs2Inventory.hasItem(Rs2Potion.getPrayerPotionsVariants().toArray(String[]::new));
                        boolean hasRangePotion = Rs2Inventory.hasItem(Rs2Potion.getRangePotionsVariants().toArray(String[]::new));
                        if (config.KillsPerTrip() > 0 && kcPerTrip >= config.KillsPerTrip()) {
                            log(LOG_PREFIX + "loot: done, kills per trip reached (" + kcPerTrip + "/" + config.KillsPerTrip() + ")");
                            leaveVorkath();
                            break;
                        }
                        if (foodInventorySize < 3 || !hasVenom || !hasSuperAntifire || !hasRangePotion || (!hasPrayerPotion && !Rs2Player.hasPrayerPoints())) {
                            log(LOG_PREFIX + "loot: done, leaving for supplies: food=" + foodInventorySize
                                    + " antiVenom=" + hasVenom + " superAntifire=" + hasSuperAntifire
                                    + " rangePotion=" + hasRangePotion + " prayerPotion=" + hasPrayerPotion
                                    + " (kills this trip " + kcPerTrip + "/" + config.KillsPerTrip() + ")");
                            leaveVorkath();
                        } else {
                            log(LOG_PREFIX + "loot: done, next kill (food=" + foodInventorySize + ", kills this trip " + kcPerTrip + "/" + config.KillsPerTrip() + ")");
                            skippedLoot.clear();
                            calculateState();
                        }
                        break;
                    case TELEPORT_AWAY:
                        togglePrayer(false);
                        Rs2Player.toggleRunEnergy(true);
                        Rs2Inventory.wield(primaryBolts);
                        boolean reachedDestination = Rs2Bank.walkToBank();
                        if (reachedDestination) {
                            healAndDrinkPrayerPotion();
                            state = State.BANKING;
                        }
                        break;
                    case DEAD_WALK:
                        if (isCloseToRelleka()) {
                            Rs2Walker.walkTo(new WorldPoint(2640, 3693, 0));
                            torfin = Microbot.getRs2NpcCache().query().withId(NpcID.TORFINN_COLLECT_RELLEKKA).first();
                            if (torfin != null) {
                                torfin.click("Collect");
                                sleepUntil(() -> Rs2Widget.hasWidget("Retrieval Service"), 1500);
                                if (Rs2Widget.hasWidget("I'm afraid I don't have anything")) { // this means we looted all our stuff
                                    leaveVorkath();
                                    return;
                                }
                                final int invSize = Rs2Inventory.count();
                                Rs2Widget.clickWidget(39452678);
                                sleep(600);
                                Rs2Widget.clickWidget(39452678);
                                sleepUntil(() -> Rs2Inventory.count() != invSize);
                                boolean isWearingOriginalEquipment = rs2InventorySetup.wearEquipment();
                                if (!isWearingOriginalEquipment) {
                                    int finalInvSize = Rs2Inventory.count();
                                    Rs2Widget.clickWidget(39452678);
                                    sleepUntil(() -> Rs2Inventory.count() != finalInvSize);
                                    rs2InventorySetup.wearEquipment();
                                }
                            }
                        } else {
                            togglePrayer(false);
                            if (config.pohInRellekka() && !Rs2Bank.isOpen() && teleportToRellekkaThroughPoh()) {
                                return;
                            }
                            if (Rs2Inventory.hasItem("Rellekka teleport")) {
                                Rs2Inventory.interact("Rellekka teleport", "break");
                                Rs2Player.waitForAnimation();
                                return;
                            }
                            if (!Rs2Bank.isOpen()) {
                                Rs2Bank.walkToBankAndUseBank();
                                return;
                            }
                            sleepUntil(() -> !Rs2Bank.bankItems().isEmpty(), 1800);
                            String deadWalkTeleport = deadWalkTeleportItem(config.pohInRellekka(), Rs2Bank::hasItem);
                            if (deadWalkTeleport == null) {
                                Rs2Bank.closeBank();
                                log(NO_RELLEKKA_TELEPORT_MESSAGE, Level.WARN);
                                Microbot.showMessage(NO_RELLEKKA_TELEPORT_MESSAGE);
                                Microbot.stopPlugin(CustomVorkathPlugin.class);
                                return;
                            }
                            Rs2Bank.withdrawItem(deadWalkTeleport);
                            sleepUntil(() -> Rs2Inventory.hasItem(deadWalkTeleport), 1800);
                            Rs2Bank.closeBank();
                            sleepUntil(() -> !Rs2Bank.isOpen());
                        }
                        break;
                    case SELLING_ITEMS:
                        boolean soldAllItems = Rs2GrandExchange.sellLoot("vorkath", Arrays.stream(config.ItemsToNotSell().split(",")).collect(Collectors.toList()));
                        if (soldAllItems) {
                            state = State.BANKING;
                        }
                        break;
                }

                init = false;

            } catch (Exception ex) {
                log(LOG_PREFIX + "exception in state " + state + ": " + ex, Level.ERROR, ex);
            } finally {
                if (state != stateBefore) {
                    log(LOG_PREFIX + "state " + stateBefore + " -> " + state + " | " + playerStatus());
                }
            }
        }, 0, 80, TimeUnit.MILLISECONDS);
        return true;
    }

    /**
     * Checks if we have killed x amount of vorkaths based on a config to sell items
     *
     * @param config
     * @return true if we need to sell items
     */
    private boolean checkSellingItems(CustomVorkathConfig config) {
        if (tempVorkathKills > 0) return false;
        LootTrackerRecord lootRecord = Microbot.getAggregateLootRecords("vorkath");
        if (lootRecord != null) {
            if (tempVorkathKills % config.SellItemsAtXKills() == 0) {
                state = State.SELLING_ITEMS;
                tempVorkathKills = config.SellItemsAtXKills();
                return true;
            }
        }
        return false;
    }

    /**
     * will heal and drink pray pots
     */
    private void healAndDrinkPrayerPotion() {
        while (!Rs2Player.isFullHealth() && !Rs2Inventory.getInventoryFood().isEmpty()) {
            Rs2Bank.closeBank();
            Rs2Player.eatAt(99);
            Rs2Player.waitForAnimation();
            hasInventory = false;
        }
        while (Microbot.getClient().getRealSkillLevel(Skill.PRAYER) != Microbot.getClient().getBoostedSkillLevel(Skill.PRAYER) && Rs2Inventory.hasItem(Rs2Potion.getPrayerPotionsVariants().toArray(String[]::new))) {
            Rs2Bank.closeBank();
            Rs2Inventory.interact(Rs2Potion.getPrayerPotionsVariants().toArray(String[]::new), "drink");
            Rs2Player.waitForAnimation();
            hasInventory = false;
        }
    }

    private boolean leaveVorkath() {
        log(LOG_PREFIX + "leaving vorkath via " + config.teleportMode() + " from state " + state + " | " + playerStatus());
        kcPerTrip = 0;
        if (!hasTeleportAway() && isVorkathAwake()) {
            if (!teleportAwayMissingLogged) {
                log(noTeleportMidFightMessage(config.teleportMode()), Level.WARN);
                teleportAwayMissingLogged = true;
            }
            return false;
        }
        togglePrayer(false);
        Rs2Player.toggleRunEnergy(true);
        switch (config.teleportMode()) {
            case VARROCK_TAB:
                Rs2Inventory.interact(config.teleportMode().getItemName(), config.teleportMode().getAction());
                break;
            case CRAFTING_CAPE:
                if (Rs2Equipment.isWearing("crafting cape")) {
                    Rs2Equipment.interact("crafting cape", "teleport");
                } else {
                    Rs2Inventory.interact("crafting cape", "teleport");
                }
                break;
            case JEWELLERY_BOX:
                teleToPoh();
                if (config.rejuvinationPool()) {
                    Rs2TileObjectModel pool = Microbot.getRs2TileObjectCache().query().withId(29241).first();
                    if (pool != null) {
                        pool.click("Drink");
                        sleepUntil(() -> Rs2Player.isFullHealth());
                    } else {
                        log(LOG_PREFIX + "poh: no ornate rejuvenation pool (29241) found", Level.WARN);
                    }
                }
                // The bank walker (TELEPORT_AWAY) uses the jewellery box itself; clicking it here timed out and
                // the POH counts as an instance, so the "left the instance" wait below would hang too
                state = State.TELEPORT_AWAY;
                return true;
        }
        Rs2Player.waitForAnimation();
        sleepUntil(() -> !Microbot.getClient().isInInstancedRegion());
        if (isVorkathAwake()) {
            return true;
        }
        state = State.TELEPORT_AWAY;
        return true;
    }

    /**
     * The player's tile in the instance's own coordinates. Rs2Player.getWorldLocation() translates to the template
     * region inside instances, while ground items stay on the instance side, so its "within 20" never matches here.
     */
    private static WorldPoint instancePlayerLocation() {
        return Microbot.getClientThread().invoke(() -> {
            Player player = Microbot.getClient().getLocalPlayer();
            return player == null ? null : player.getWorldLocation();
        });
    }

    /** Nearest Vorkath's head or item worth at least the loot price within LOOT_RANGE, skipping ones that didn't fit. */
    private Rs2TileItemModel nextLoot() {
        WorldPoint me = instancePlayerLocation();
        if (me == null) return null;
        return Microbot.getRs2TileItemCache().query().within(me, LOOT_RANGE).toList().stream()
                .filter(Rs2TileItemModel::isLootAble)
                .filter(item -> !skippedLoot.contains(item.getWorldLocation() + ":" + item.getId()))
                .filter(item -> "Vorkath's head".equalsIgnoreCase(item.getName()) || item.getTotalValue() >= config.priceOfItemsToLoot())
                .min(Comparator.comparingInt(item -> item.getWorldLocation().distanceTo(me)))
                .orElse(null);
    }

    private boolean eatAt(int percentage, String phase) {
        boolean ate = Rs2Player.eatAt(percentage);
        if (ate) {
            log(LOG_PREFIX + phase + ": ate at <=" + percentage + "% | " + playerStatus());
        } else if (Rs2Player.getHealthPercentage() <= percentage) {
            log(LOG_PREFIX + phase + ": below " + percentage + "% but did not eat (food left " + Rs2Inventory.getInventoryFood().size() + ") | " + playerStatus(), Level.WARN);
        }
        return ate;
    }

    private void logFightStatus() {
        long now = System.currentTimeMillis();
        if (now - lastFightStatusLog < FIGHT_STATUS_LOG_INTERVAL_MS) return;
        lastFightStatusLog = now;
        log(LOG_PREFIX + "fight: vorkathHpRatio=" + (vorkath == null ? "?" : vorkath.getHealthRatio())
                + " inCombat=" + Rs2Combat.inCombat()
                + " food=" + Rs2Inventory.getInventoryFood().size()
                + " protection=" + config.protectionPrayer().getPrayer() + ":" + Rs2Prayer.isPrayerActive(config.protectionPrayer().getPrayer())
                + " rangedPrayer=" + Rs2Prayer.getBestRangePrayer()
                + " rangedPrayerOn=" + (Rs2Prayer.getBestRangePrayer() != null && Rs2Prayer.isPrayerActive(Rs2Prayer.getBestRangePrayer()))
                + " | " + playerStatus());
    }

    private String playerStatus() {
        return "hp=" + Microbot.getClient().getBoostedSkillLevel(Skill.HITPOINTS) + "/" + Microbot.getClient().getRealSkillLevel(Skill.HITPOINTS)
                + " prayer=" + Microbot.getClient().getBoostedSkillLevel(Skill.PRAYER)
                + " instanced=" + Microbot.getClient().isInInstancedRegion();
    }

    /** The current definition of the picked setup, looked up by name: the config holds a snapshot from when it was picked. */
    private static InventorySetup liveSetup(InventorySetup picked) {
        if (picked == null || picked.getName() == null) return null;
        List<InventorySetup> setups = MInventorySetupsPlugin.getInventorySetups();
        if (setups == null) return null;
        return setups.stream()
                .filter(Objects::nonNull)
                .filter(setup -> picked.getName().equalsIgnoreCase(setup.getName()))
                .findFirst()
                .orElse(null);
    }

    /**
     * Wields every equipment piece of the setup that is in the inventory, except ammo (the bolt swap
     * handles that). Wields only take effect next tick, so callers skip their other clicks this pass.
     *
     * @return true when it clicked something
     */
    private boolean wearSetupGear(InventorySetup setup, String which) {
        if (setup == null || setup.getEquipment() == null) return false;
        // A wield lands next tick; clicking again meanwhile only costs another standing tick
        int tick = Microbot.getClient().getTickCount();
        if (lastGearClickTick >= 0 && tick - lastGearClickTick < 2) return false;
        boolean clicked = false;
        List<InventorySetupsItem> equipment = setup.getEquipment();
        for (int slot = 0; slot < equipment.size(); slot++) {
            InventorySetupsItem item = equipment.get(slot);
            if (slot == EquipmentInventorySlot.AMMO.getSlotIdx() || item == null || item.getId() <= 0) continue;
            if (Rs2Inventory.hasItem(item.getId())) {
                Rs2Inventory.wield(item.getId());
                clicked = true;
            }
        }
        if (clicked) {
            lastGearClickTick = tick;
            log(LOG_PREFIX + "gear: switching to " + which + " setup '" + setup.getName() + "' | " + playerStatus());
        }
        return clicked;
    }

    private boolean isVorkathAwake() {
        if (!Microbot.getClient().isInInstancedRegion()) {
            return false;
        }
        Rs2NpcModel awakeVorkath = Microbot.getRs2NpcCache().query().withId(NpcID.VORKATH).first();
        return awakeVorkath != null && !awakeVorkath.isDead();
    }

    private boolean hasTeleportAway() {
        return canTeleportAway(config.teleportMode(),
                name -> Rs2Inventory.hasItem(name) || Rs2Equipment.isWearing(name),
                Rs2Magic.canCast(MagicAction.TELEPORT_TO_HOUSE));
    }

    static boolean canTeleportAway(Teleport mode, Predicate<String> carried, boolean canCastHouseTeleport) {
        switch (mode) {
            case VARROCK_TAB:
                return carried.test(mode.getItemName());
            case CRAFTING_CAPE:
                return carried.test("crafting cape");
            case JEWELLERY_BOX:
                return canCastHouseTeleport || carried.test("Teleport to house");
            default:
                return false;
        }
    }

    static String noTeleportAwayMessage(Teleport mode) {
        return "Vorkath: the 'Teleport' setting is " + mode + " but you do not have " + missingTeleport(mode)
                + ", so the script cannot leave Vorkath when your food runs out or the trip ends. Add "
                + teleportToCarry(mode) + " to your 'vorkath' inventory setup or pick another Teleport, then start the script again at a bank.";
    }

    static String noTeleportMidFightMessage(Teleport mode) {
        return "Vorkath: it is time to leave but you do not have " + missingTeleport(mode)
                + ", so the script will keep fighting and dodging. Do not stop the script now. After this trip, add "
                + teleportToCarry(mode) + " to your 'vorkath' inventory setup.";
    }

    private static String missingTeleport(Teleport mode) {
        switch (mode) {
            case CRAFTING_CAPE:
                return "a crafting cape";
            case JEWELLERY_BOX:
                return "Teleport to house tabs, or the runes and 40 Magic to cast Teleport to House on the standard spellbook";
            default:
                return "Varrock teleport tabs";
        }
    }

    private static String teleportToCarry(Teleport mode) {
        switch (mode) {
            case CRAFTING_CAPE:
                return "a crafting cape";
            case JEWELLERY_BOX:
                return "Teleport to house tabs or the runes for Teleport to House";
            default:
                return "Varrock teleport tabs";
        }
    }

    private boolean drinkPotions() {
        // Not "skip while animating": with a bow we animate most of the fight, so the antifire ran out undrunk
        // Never during the acid phase: a potion click there costs a step and the fireballs land on that tile.
        // The early refresh margin covers the phase
        if (state == State.ACID || acidStepTick >= 0
                || doesProjectileExistById(acidProjectileId) || doesProjectileExistById(acidRedProjectileId)) return false;
        int tick = Microbot.getClient().getTickCount();
        if (tick - lastPotionTick < POTION_COOLDOWN_TICKS) return false;
        boolean drinkAntiFire = drinkAntifire();
        boolean drinkRangePotion = !Rs2Player.hasDivineBastionActive() && !Rs2Player.hasDivineRangedActive() && !Rs2Player.hasRangingPotionActive(5);
        boolean drinkAntiVenom = config.useAntiVenom() && !Rs2Player.hasAntiVenomActive();

        if (drinkRangePotion) {
            Rs2Inventory.interact(Rs2Potion.getRangePotionsVariants().toArray(String[]::new), "drink");
        }
        if (drinkRangePotion || drinkAntiFire || drinkAntiVenom) {
            lastPotionTick = tick;
        }
        if (drinkAntiVenom) {
            Rs2Inventory.interact("venom", "drink");
        }

        if (!Microbot.getClient().getLocalPlayer().isInteracting() && state == State.PREPARE_FIGHT && (drinkRangePotion || drinkAntiFire || drinkAntiVenom))
            Rs2Player.waitForAnimation();

        return !drinkRangePotion && !drinkAntiFire && !drinkAntiVenom;
    }

    /** Drinks the super antifire when it is running out; never during the acid phase or within the potion cooldown. */
    private boolean drinkAntifire() {
        if (state == State.ACID || acidStepTick >= 0
                || doesProjectileExistById(acidProjectileId) || doesProjectileExistById(acidRedProjectileId)) return false;
        int tick = Microbot.getClient().getTickCount();
        if (tick - lastPotionTick < POTION_COOLDOWN_TICKS || !antifireRunningOut()) return false;
        log(LOG_PREFIX + "potions: drinking super antifire (super, regular timer " + Arrays.toString(antifireTimer()) + ") | " + playerStatus());
        if (!Rs2Inventory.interact("super antifire", "drink")) return false;
        lastPotionTick = tick;
        return true;
    }

    /**
     * Super antifire (or regular antifire) timer, read straight from the varbits; Rs2Player's cached copy can be
     * stale. Super antifire counts down in units of 20 ticks, regular antifire in units of 30 ticks.
     */
    private int[] antifireTimer() {
        int[] timers = Microbot.getClientThread().invoke(() -> new int[]{
                Microbot.getClient().getVarbitValue(VarbitID.SUPER_ANTIFIRE_POTION),
                Microbot.getClient().getVarbitValue(VarbitID.ANTIFIRE_POTION)});
        return timers == null ? new int[]{0, 0} : timers;
    }

    /** Refresh with a margin: an acid or spawn phase can sit between this check and the next dragonfire. */
    private boolean antifireRunningOut() {
        int[] timers = antifireTimer();
        return timers[0] <= SUPER_ANTIFIRE_REFRESH_UNITS && timers[1] <= ANTIFIRE_REFRESH_UNITS;
    }

    // Non-blocking: Rs2Prayer.toggle(prayer, on) waits up to 10 s for the varbit, which stalled every fight loop
    public void togglePrayer(boolean onOff) {
        if (Rs2Prayer.isOutOfPrayer()) return;
        Rs2PrayerEnum rangedPrayer = Rs2Prayer.getBestRangePrayer();
        if (rangedPrayer != null) {
            setPrayer(rangedPrayer, onOff);
        }
        setPrayer(config.protectionPrayer().getPrayer(), onOff);
    }

    private void setPrayer(Rs2PrayerEnum prayer, boolean on) {
        if (Rs2Prayer.isOutOfPrayer() || Rs2Prayer.isPrayerActive(prayer) == on) return;
        clickPrayer(prayer);
    }

    // At most one click per prayer per PRAYER_CLICK_COOLDOWN_MS: a second click that lands toggles it back
    private void clickPrayer(Rs2PrayerEnum prayer) {
        long now = System.currentTimeMillis();
        Long last = lastPrayerClick.get(prayer);
        if (last != null && now - last < PRAYER_CLICK_COOLDOWN_MS) return;
        lastPrayerClick.put(prayer, now);
        log(LOG_PREFIX + "prayer: clicking " + prayer.getName() + " | " + playerStatus());
        Rs2Prayer.toggle(prayer);
    }

    private boolean handleRedBall() {
        Projectile firebomb = Microbot.getClientThread().invoke(() -> {
            for (Projectile projectile : Microbot.getClient().getProjectiles()) {
                if (projectile.getId() == redProjectileId) return projectile;
            }
            return null;
        });
        if (firebomb == null) {
            return false;
        }
        // One dodge per firebomb: it stays in the air after the side-step, and dodging it again (random direction)
        // walked straight back onto the tile it was thrown at (12:09 death)
        if (firebomb == dodgedFirebomb) {
            return true;
        }
        dodgedFirebomb = firebomb;
        WorldPoint target = Microbot.getClientThread().invoke(firebomb::getTargetPoint);
        log(LOG_PREFIX + "red ball: firebomb at " + target + " seen in state " + state + ", side-stepping | " + playerStatus());
        redBallWalk(target);
        Rs2NpcModel vorkathNpc = Microbot.getRs2NpcCache().query().withName("Vorkath").firstOnClientThread();
        if (vorkathNpc != null) {
            vorkathNpc.click("Attack");
        }
        return true;
    }

    static boolean castCrumbleUndead(Rs2NpcModel spawn) {
        if (spawn == null || spawn.getNpc() == null) return false;
        return Rs2Magic.castOn(MagicAction.CRUMBLE_UNDEAD, new net.runelite.client.plugins.microbot.util.npc.Rs2NpcModel(spawn.getNpc()));
    }

    static State stateAfterDeath(State current) {
        switch (current) {
            case PREPARE_FIGHT:
            case FIGHT_VORKATH:
            case ZOMBIE_SPAWN:
            case ACID:
            case LOOT_ITEMS:
                return State.DEAD_WALK;
            default:
                return current;
        }
    }

    private void handlePrayer() {
        drinkPrayer();
        togglePrayer(true);
    }

    private boolean doesProjectileExistById(int id) {
        for (Projectile projectile : Microbot.getClient().getProjectiles()) {
            if (projectile.getId() == id) {
                return true;
            }
        }
        return false;
    }

    private boolean isCloseToRelleka() {
        if (Microbot.getClient().getLocalPlayer() == null) return false;
        return Microbot.getClientThread().invoke(() -> Microbot.getClient().getLocalPlayer().getWorldLocation().distanceTo(new WorldPoint(2670, 3634, 0))) < 80;
    }

    static String deadWalkTeleportItem(boolean pohInRellekka, Predicate<String> inBank) {
        if (pohInRellekka && inBank.test("Teleport to house")) {
            return "Teleport to house";
        }
        if (inBank.test("Rellekka teleport")) {
            return "Rellekka teleport";
        }
        return null;
    }

    private boolean teleportToRellekkaThroughPoh() {
        if (Microbot.getRs2TileObjectCache().query().withId(4525).first() == null && !teleToPoh()) {
            return false;
        }
        Rs2TileObjectModel pohPortal = Microbot.getRs2TileObjectCache().query().withId(4525).first();
        if (pohPortal != null) {
            pohPortal.click("Enter");
        }
        sleepUntil(this::isCloseToRelleka);
        return true;
    }

    private boolean teleToPoh() {
        if (Rs2Magic.canCast(MagicAction.TELEPORT_TO_HOUSE)) {
            Rs2Magic.cast(MagicAction.TELEPORT_TO_HOUSE);
            sleepUntil(() -> Microbot.getRs2TileObjectCache().query().withId(4525).first() != null);
            return true;
        } else if (Rs2Inventory.hasItem("Teleport to house")) {
            Rs2Inventory.interact("Teleport to house", "break");
            sleepUntil(() -> Microbot.getRs2TileObjectCache().query().withId(4525).first() != null);
            return true;
        }
        return false;
    }

    private void redBallWalk(WorldPoint target) {
        WorldPoint currentPlayerLocation = Microbot.getClientThread().invoke(() -> Microbot.getClient().getLocalPlayer().getWorldLocation());
        final WorldPoint _sideStepLocation = sideStepTile(currentPlayerLocation, target == null ? currentPlayerLocation : target,
                Rs2Random.between(0, 2) == 1, Rs2Tile::isWalkable);
        Rs2Walker.walkFastLocal(LocalPoint.fromWorld(Microbot.getClient(), _sideStepLocation));
        Rs2Player.waitForWalking();
        boolean reached = sleepUntil(() -> _sideStepLocation.equals(Microbot.getClientThread().invoke(() -> Microbot.getClient().getLocalPlayer().getWorldLocation())));
        log(LOG_PREFIX + "red ball: side-step from " + currentPlayerLocation + " to " + _sideStepLocation + " reached=" + reached);
    }

    /**
     * A walkable tile 2 east/west (then 2 north/south) of the player that is at least 2 tiles from the firebomb's
     * target: a direct hit nearly one-shots, an adjacent tile still takes half.
     */
    static WorldPoint sideStepTile(WorldPoint from, WorldPoint target, boolean west, Predicate<WorldPoint> walkable) {
        int dx = west ? -2 : 2;
        int[][] offsets = {{dx, 0}, {-dx, 0}, {0, -2}, {0, 2}, {dx, -2}, {-dx, -2}, {dx, 2}, {-dx, 2}};
        for (int[] offset : offsets) {
            WorldPoint tile = new WorldPoint(from.getX() + offset[0], from.getY() + offset[1], from.getPlane());
            int fromTarget = Math.max(Math.abs(tile.getX() - target.getX()), Math.abs(tile.getY() - target.getY()));
            if (fromTarget >= 2 && walkable.test(tile)) return tile;
        }
        return sideStepTile(from, west, walkable);
    }

    static WorldPoint sideStepTile(WorldPoint from, boolean west, Predicate<WorldPoint> walkable) {
        WorldPoint preferred = new WorldPoint(from.getX() + (west ? -2 : 2), from.getY(), 0);
        WorldPoint other = new WorldPoint(from.getX() + (west ? 2 : -2), from.getY(), 0);
        return walkable.test(preferred) || !walkable.test(other) ? preferred : other;
    }

    WorldPoint findSafeTile(WorldPoint vorkathLoc, WorldPoint playerLoc) {
        List<WorldPoint> laneTiles = safeWooxTiles(vorkathLoc, true);
        List<WorldPoint> otherTiles = safeWooxTiles(vorkathLoc, false);
        Predicate<WorldPoint> longRun = tile -> safeRunLength(vorkathLoc, tile) >= MIN_WOOX_RUN;

        List<List<WorldPoint>> candidates = List.of(
                laneTiles.stream().filter(longRun).collect(Collectors.toList()),
                otherTiles.stream().filter(longRun).collect(Collectors.toList()),
                laneTiles,
                otherTiles);
        Predicate<WorldPoint> safePath = tile -> isPathSafe(playerLoc, tile);
        return Stream.concat(
                        candidates.stream().map(tiles -> closestTile(playerLoc, tiles, safePath)),
                        candidates.stream().map(tiles -> closestTile(playerLoc, tiles, tile -> true)))
                .filter(Objects::nonNull)
                .findFirst()
                .orElse(null);
    }

    private WorldPoint closestTile(WorldPoint playerLoc, List<WorldPoint> tiles, Predicate<WorldPoint> allowed) {
        Comparator<WorldPoint> closest = Comparator.<WorldPoint>comparingInt(tile -> tile.distanceTo2D(playerLoc))
                .thenComparingInt(tile -> Math.abs(tile.getX() - playerLoc.getX()));
        return tiles.stream()
                .filter(allowed)
                .min(closest)
                .orElse(null);
    }

    private List<WorldPoint> safeWooxTiles(WorldPoint vorkathLoc, boolean laneRow) {
        List<WorldPoint> tiles = new ArrayList<>();
        for (int offset : WOOX_ROW_OFFSETS) {
            if ((offset == 0) != laneRow) {
                continue;
            }
            WorldPoint swPoint = new WorldPoint(vorkathLoc.getX() + 1, vorkathLoc.getY() - 8 + offset, 0);
            new WorldArea(swPoint, 5, 1).toWorldPointList().stream().filter(this::isTileSafe).forEach(tiles::add);
        }
        return tiles;
    }

    boolean isWooxTile(WorldPoint vorkathLoc, WorldPoint tile) {
        int offset = tile.getY() - (vorkathLoc.getY() - 8);
        return tile.getX() >= vorkathLoc.getX() + 1 && tile.getX() <= vorkathLoc.getX() + 5
                && Arrays.stream(WOOX_ROW_OFFSETS).anyMatch(rowOffset -> rowOffset == offset);
    }

    private int[] safeRun(WorldPoint vorkathLoc, WorldPoint tile) {
        int minX = vorkathLoc.getX() + 1;
        int maxX = vorkathLoc.getX() + 5;
        int west = tile.getX();
        while (west - 1 >= minX && isTileSafe(new WorldPoint(west - 1, tile.getY(), 0))) {
            west--;
        }
        int east = tile.getX();
        while (east + 1 <= maxX && isTileSafe(new WorldPoint(east + 1, tile.getY(), 0))) {
            east++;
        }
        return new int[]{west, east};
    }

    int safeRunLength(WorldPoint vorkathLoc, WorldPoint tile) {
        int[] run = safeRun(vorkathLoc, tile);
        return run[1] - run[0] + 1;
    }

    /** The far end of a safe, walkable run along the player's own row, or null when the run is too short. */
    private WorldPoint localRunTarget(WorldPoint playerLoc, WorldPoint currentTarget) {
        int y = playerLoc.getY();
        int west = playerLoc.getX();
        while (west - 1 >= playerLoc.getX() - LOCAL_RUN_REACH && isRunTile(new WorldPoint(west - 1, y, playerLoc.getPlane()))) {
            west--;
        }
        int east = playerLoc.getX();
        while (east + 1 <= playerLoc.getX() + LOCAL_RUN_REACH && isRunTile(new WorldPoint(east + 1, y, playerLoc.getPlane()))) {
            east++;
        }
        if (east - west + 1 < MIN_WOOX_RUN) {
            return null;
        }
        if (currentTarget != null && currentTarget.getY() == y && !currentTarget.equals(playerLoc)
                && currentTarget.getX() >= west && currentTarget.getX() <= east) {
            return currentTarget;
        }
        int farX = east - playerLoc.getX() >= playerLoc.getX() - west ? east : west;
        return new WorldPoint(farX, y, playerLoc.getPlane());
    }

    private boolean isRunTile(WorldPoint tile) {
        return isTileSafe(tile) && Rs2Tile.isWalkable(tile);
    }

    /** Tiles from the player to the nearest tile under Vorkath (7x7, his location is the SW tile). */
    static int distanceToVorkath(WorldPoint vorkathLoc, WorldPoint playerLoc) {
        int dx = Math.max(0, Math.max(vorkathLoc.getX() - playerLoc.getX(), playerLoc.getX() - (vorkathLoc.getX() + VORKATH_SIZE - 1)));
        int dy = Math.max(0, Math.max(vorkathLoc.getY() - playerLoc.getY(), playerLoc.getY() - (vorkathLoc.getY() + VORKATH_SIZE - 1)));
        return Math.max(dx, dy);
    }

    boolean canAttackDuringAcid(WorldPoint vorkathLoc, WorldPoint playerLoc) {
        return playerLoc.getY() == vorkathLoc.getY() - 8
                && isWooxTile(vorkathLoc, playerLoc)
                && isTileSafe(playerLoc)
                && safeRunLength(vorkathLoc, playerLoc) >= MIN_WOOX_RUN;
    }

    boolean isTileSafe(WorldPoint tile) {
        return !acidPools.contains(tile)
                && !acidPools.contains(new WorldPoint(tile.getX(), tile.getY() + 1, tile.getPlane()));
    }

    boolean isPathSafe(WorldPoint from, WorldPoint to) {
        int x = from.getX();
        int y = from.getY();
        while (x != to.getX() || y != to.getY()) {
            x += Integer.signum(to.getX() - x);
            y += Integer.signum(to.getY() - y);
            if (acidPools.contains(new WorldPoint(x, y, to.getPlane()))) {
                return false;
            }
        }
        return true;
    }

    WorldPoint wooxWalkTarget(WorldPoint vorkathLoc, WorldPoint playerLoc, WorldPoint currentTarget) {
        int rowY = vorkathLoc.getY() - 8;
        int laneY = playerLoc.getY() == rowY + 1 ? rowY : playerLoc.getY();
        WorldPoint rowTile = new WorldPoint(playerLoc.getX(), laneY, 0);
        if (!isWooxTile(vorkathLoc, rowTile) || !isTileSafe(rowTile)) {
            WorldPoint safe = findSafeTile(vorkathLoc, playerLoc);
            if (safe == null || safe.distanceTo2D(playerLoc) > MAX_ACID_APPROACH) {
                // Too far from the usual run under Vorkath: bounce along the row we're on instead of crossing the arena
                WorldPoint local = localRunTarget(playerLoc, currentTarget);
                if (local != null) {
                    return local;
                }
            }
            return safe;
        }

        int[] run = safeRun(vorkathLoc, rowTile);
        int west = run[0];
        int east = run[1];
        if (east - west + 1 < MIN_WOOX_RUN) {
            WorldPoint longerRun = findSafeTile(vorkathLoc, playerLoc);
            if (longerRun != null && isPathSafe(playerLoc, longerRun)
                    && safeRunLength(vorkathLoc, longerRun) > east - west + 1) {
                return longerRun;
            }
        }

        if (currentTarget != null && !currentTarget.equals(rowTile) && currentTarget.getY() == laneY
                && currentTarget.getX() >= west && currentTarget.getX() <= east) {
            return currentTarget;
        }
        int farX = east - rowTile.getX() >= rowTile.getX() - west ? east : west;
        return new WorldPoint(farX, laneY, 0);
    }

    /**
     * One click per tick: on the back tile click Vorkath, which steps forward into range and fires in the same
     * tick; on any other tile click the back tile. The player never stands still, so the rapid fireballs miss.
     *
     * @return false when woox walking is not possible, so the normal acid walk takes over
     */
    /**
     * Plans the woox walk for {@link #onGameTick()}, which does the clicking: one quick click right after each
     * game tick, so the step/attack rhythm can't slip a tick the way the 80 ms script loop's clicks did.
     * On the back tile it clicks Vorkath (one step forward into range, firing in the same tick); on any other
     * tile it clicks the back tile. This thread never clicks while the plan is active.
     *
     * @return false when woox walking is not possible, so the normal acid walk takes over
     */
    private boolean wooxWalk(WorldPoint vorkathLoc, WorldPoint player) {
        drainWooxTickLog();
        if (wooxAbandoned) {
            wooxPlan = null;
            return false;
        }
        // Read every tick: the acid setup swaps the weapon, and the wield lands a tick after its click
        wooxRange = attackRange();
        int forwardY = vorkathLoc.getY() - wooxRange;
        int backY = forwardY - 1;
        if (wooxRange <= 1) {
            wooxPlan = null;
            return wooxUnavailable("attack range unknown (" + wooxRange + ")");
        }
        if (wooxRange > MAX_WOOX_RANGE) {
            // The back tile has to be out of range, and with this range it would be outside the arena
            wooxPlan = null;
            return wooxUnavailable("range " + wooxRange + " is longer than the arena allows (max " + MAX_WOOX_RANGE + ")");
        }
        lastWooxRange = wooxRange;
        if (wooxColumnX == null || !isWooxColumnSafe(wooxColumnX, forwardY, backY, player.getPlane())) {
            // At the start of the phase step back diagonally: acid also lands on the tile we stood on
            Integer column = pickWooxColumn(vorkathLoc, player, forwardY, backY, wooxColumnX == null);
            if (column == null) {
                wooxPlan = null;
                return wooxUnavailable("no acid-free column at rows y=" + forwardY + "/" + backY);
            }
            if (!column.equals(wooxColumnX)) {
                log(LOG_PREFIX + "woox: column x=" + column + " rows y=" + forwardY + "/" + backY + " range=" + wooxRange + " | " + playerStatus());
            }
            wooxColumnX = column;
        }
        WorldPoint back = new WorldPoint(wooxColumnX, backY, player.getPlane());
        WorldPoint forward = new WorldPoint(wooxColumnX, forwardY, player.getPlane());
        WooxPlan plan = wooxPlan;
        if (plan == null && back.distanceTo2D(player) > MAX_ACID_APPROACH) {
            // Walking across the arena to the column under the fireballs gets us killed: dodge where we are
            wooxAbandoned = true;
            return wooxUnavailable("the woox column " + back + " is " + back.distanceTo2D(player) + " tiles away");
        }
        if (plan == null || !plan.back.equals(back)) {
            MenuAction attack = attackMenuAction();
            if (attack == null || vorkath == null || vorkath.getNpc() == null) {
                wooxPlan = null;
                return wooxUnavailable("no Attack option on Vorkath");
            }
            wooxPlan = new WooxPlan(back, forward, vorkath.getNpc(), attack);
        }
        return true;
    }

    /** Plugin's ProjectileMoved, client thread. */
    void onFireball(int tick) {
        lastFireballTick = tick;
    }

    private void specialStarted(State special) {
        log(LOG_PREFIX + "special: " + special + " after " + regularAttacks + " regular attacks (previous special " + lastSpecial + ")");
        lastSpecial = special;
        regularAttacks = 0;
    }

    /**
     * Run stays on, except from the attack before a possible acid phase until that phase ends: the acid walks
     * need one tile per tick. The acid phase can come next unless the last special was acid.
     *
     * @return true when it clicked the run orb this pass
     */
    private boolean manageRun() {
        boolean acidCanBeNext = lastSpecial != State.ACID;
        boolean wantRun = !(acidCanBeNext && regularAttacks >= REGULAR_ATTACKS_PER_SPECIAL - 1);
        int tick = Microbot.getClient().getTickCount();
        // A failed toggle (e.g. no run energy) must not take every pass from the attack clicks
        if (Rs2Player.isRunEnabled() == wantRun || tick - lastRunClickTick < 3) return false;
        lastRunClickTick = tick;
        log(LOG_PREFIX + "run: turning " + (wantRun ? "on" : "off") + " (regular attacks since the last special " + regularAttacks
                + ", previous special " + lastSpecial + ") | " + playerStatus());
        Rs2Player.toggleRunEnergy(wantRun);
        return true;
    }

    /** On the first tick of Vorkath's acid animation, step one tile south-east (or the nearest free neighbour). Client thread. */
    private void stepOffAcidSpit(Client client) {
        NPC boss = client.getTopLevelWorldView().npcs().stream()
                .filter(n -> n != null && n.getId() == NpcID.VORKATH)
                .findFirst().orElse(null);
        boolean acidAnimation = boss != null && boss.getAnimation() == AnimationID.DS2_VORKATH_ACID;
        boolean started = acidAnimation && !acidAnimationSeen;
        acidAnimationSeen = acidAnimation;
        if (!started || acidStepTick >= 0 || client.getLocalPlayer() == null) return;
        int tick = client.getTickCount();
        WorldPoint player = client.getLocalPlayer().getWorldLocation();
        int[][] offsets = {{1, -1}, {1, 0}, {-1, -1}, {-1, 0}, {0, -1}};
        for (int[] offset : offsets) {
            WorldPoint step = player.dx(offset[0]).dy(offset[1]);
            if (Rs2Tile.isWalkable(step) && quickWalk(client, step)) {
                acidStepTick = tick;
                wooxTickLog.add("acid: tick " + tick + " acid animation, stepping " + player + " -> " + step);
                return;
            }
        }
        acidStepTick = tick;
        wooxTickLog.add("acid: tick " + tick + " acid animation, no free tile next to " + player + " to step to");
    }

    /** One quick walk click on a scene tile. Client thread. */
    private boolean quickWalk(Client client, WorldPoint tile) {
        LocalPoint local = LocalPoint.fromWorld(client.getTopLevelWorldView(), tile);
        Point canvas = local == null ? null : Perspective.localToCanvas(client, local, client.getTopLevelWorldView().getPlane());
        if (canvas == null) return false;
        Microbot.doInvokeQuick(new NewMenuEntry()
                .param0(canvas.getX())
                .param1(canvas.getY())
                .type(MenuAction.WALK)
                .identifier(0)
                .itemId(-1)
                .option("Walk here"),
                new Rectangle(1, 1, client.getCanvasWidth(), client.getCanvasHeight()));
        return true;
    }

    /** Counts Vorkath's regular attacks once per projectile. Client thread. */
    private void countRegularAttacks(Client client) {
        java.util.Set<Projectile> present = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        for (Projectile projectile : client.getProjectiles()) {
            if (!REGULAR_ATTACK_PROJECTILES.contains(projectile.getId())) continue;
            present.add(projectile);
            if (countedProjectiles.add(projectile)) {
                regularAttacks++;
            }
        }
        countedProjectiles.retainAll(present);
    }

    /** Called from the plugin's GameTick subscriber, on the client thread: no logging and no blocking here. */
    void onGameTick() {
        if (state == State.FIGHT_VORKATH || state == State.PREPARE_FIGHT) {
            countRegularAttacks(Microbot.getClient());
        }
        if (state == State.FIGHT_VORKATH) {
            stepOffAcidSpit(Microbot.getClient());
        }
        WooxPlan plan = wooxPlan;
        if (plan == null || state != State.ACID || !config.wooxWalk() || wooxAbandoned) return;
        Client client = Microbot.getClient();
        Player local = client.getLocalPlayer();
        if (local == null) return;
        WorldPoint player = local.getWorldLocation();
        int tick = client.getTickCount();

        // Every woox tick clicks a move, so standing still two ticks in a row means the clicks aren't landing
        boolean stood = player.equals(wooxTickLastPlayer) && wooxTickLastClickWasMove;
        wooxTickLastPlayer = player;
        if (stood && ++wooxStillTicks >= WOOX_MAX_STILL_TICKS) {
            wooxAbandoned = true;
            wooxPlan = null;
            wooxTickLog.add("woox: tick " + tick + " player did not move for " + wooxStillTicks + " ticks at " + player + ", switching to the normal acid walk");
            return;
        }
        if (!stood) {
            wooxStillTicks = 0;
        }

        // Never stand still to eat: the fireballs land on the tile we stood on. Eating doesn't stop a walk,
        // so food is clicked right after a step click, and the attack ticks wait for the next step
        int hp = client.getBoostedSkillLevel(Skill.HITPOINTS) * 100 / Math.max(1, client.getRealSkillLevel(Skill.HITPOINTS));
        boolean wantsFood = hp <= WOOX_EAT_PERCENT && tick - wooxLastEatTick >= WOOX_EAT_DELAY_TICKS;
        if (player.equals(plan.back)) {
            wooxTickLastClickWasMove = true;
            wooxTickLog.add("woox: tick " + tick + " attack from back tile " + player + (wantsFood ? ", eating on the next step (hp " + hp + "%)" : ""));
            Rectangle box = Rs2UiHelper.getActorClickbox(plan.npc);
            Microbot.doInvokeQuick(new NewMenuEntry()
                    .param0(0)
                    .param1(0)
                    .opcode(plan.attackAction.getId())
                    .identifier(plan.npc.getIndex())
                    .itemId(-1)
                    .target("Vorkath")
                    .actor(plan.npc)
                    .option("Attack"), box);
        } else {
            LocalPoint local2 = LocalPoint.fromWorld(client.getTopLevelWorldView(), plan.back);
            Point canvas = local2 == null ? null : Perspective.localToCanvas(client, local2, client.getTopLevelWorldView().getPlane());
            if (canvas == null) {
                wooxTickLastClickWasMove = false;
                wooxTickLog.add("woox: tick " + tick + " back tile " + plan.back + " is not on screen, no click");
                return;
            }
            wooxTickLastClickWasMove = true;
            wooxTickLog.add("woox: tick " + tick + " step " + player + " -> back tile " + plan.back);
            Microbot.doInvokeQuick(new NewMenuEntry()
                    .param0(canvas.getX())
                    .param1(canvas.getY())
                    .type(MenuAction.WALK)
                    .identifier(0)
                    .itemId(-1)
                    .option("Walk here"),
                    new Rectangle(1, 1, client.getCanvasWidth(), client.getCanvasHeight()));
            if (wantsFood) {
                String food = quickEat(client);
                if (food != null) {
                    wooxLastEatTick = tick;
                }
                wooxTickLog.add("woox: tick " + tick + (food != null ? " ate " + food : " could not eat (no food, or the inventory is not open)") + " while stepping (hp " + hp + "%)");
            }
        }
    }

    /**
     * Clicks Eat on the first food in the inventory, queued right behind this tick's walk click.
     * Client thread only.
     *
     * @return the food's name, or null when nothing was clicked
     */
    private String quickEat(Client client) {
        Rs2ItemModel food = Rs2Inventory.getInventoryFood().stream().findFirst().orElse(null);
        Widget inventory = client.getWidget(ComponentID.INVENTORY_CONTAINER);
        if (food == null || inventory == null || inventory.isHidden() || inventory.getChildren() == null) return null;
        Widget slot = Arrays.stream(inventory.getChildren())
                .filter(w -> w != null && w.getIndex() == food.getSlot())
                .findFirst().orElse(null);
        String[] actions = slot != null && slot.getActions() != null ? slot.getActions() : food.getInventoryActions();
        int eat = -1;
        for (int i = 0; actions != null && i < actions.length; i++) {
            if (actions[i] != null && Text.removeTags(actions[i]).equalsIgnoreCase("Eat")) {
                eat = i;
                break;
            }
        }
        if (eat < 0) return null;
        Microbot.doInvokeQuick(new NewMenuEntry()
                .option("Eat")
                .param0(food.getSlot())
                .param1(ComponentID.INVENTORY_CONTAINER)
                .opcode(MenuAction.CC_OP.getId())
                .identifier(eat + 1)
                .itemId(food.getId())
                .target(food.getName()),
                slot == null ? new Rectangle(1, 1) : slot.getBounds());
        return food.getName();
    }

    private void drainWooxTickLog() {
        String line;
        while ((line = wooxTickLog.poll()) != null) {
            log(LOG_PREFIX + line + " | " + playerStatus());
        }
    }

    /** The menu action of Vorkath's "Attack" option, read from his composition. */
    private MenuAction attackMenuAction() {
        Integer index = Microbot.getClientThread().invoke(() -> {
            NPCComposition composition = Microbot.getClient().getNpcDefinition(NpcID.VORKATH);
            String[] actions = composition == null ? null : composition.getActions();
            if (actions == null) return -1;
            for (int i = 0; i < actions.length; i++) {
                if ("Attack".equalsIgnoreCase(actions[i])) return i;
            }
            return -1;
        });
        if (index == null) return null;
        switch (index) {
            case 0: return MenuAction.NPC_FIRST_OPTION;
            case 1: return MenuAction.NPC_SECOND_OPTION;
            case 2: return MenuAction.NPC_THIRD_OPTION;
            case 3: return MenuAction.NPC_FOURTH_OPTION;
            case 4: return MenuAction.NPC_FIFTH_OPTION;
            default: return null;
        }
    }

    private boolean wooxUnavailable(String reason) {
        if (!wooxUnavailableLogged) {
            log(LOG_PREFIX + "woox: not possible, " + reason + ", using the normal acid walk | " + playerStatus(), Level.WARN);
            wooxUnavailableLogged = true;
        }
        return false;
    }

    private int attackRange() {
        Integer range = Microbot.getClientThread().invoke(() -> Rs2Combat.getAttackRange());
        return range == null ? -1 : range;
    }

    /** Columns under Vorkath's inner five tiles, so clicking him from the back tile steps straight north. */
    Integer pickWooxColumn(WorldPoint vorkathLoc, WorldPoint player, int forwardY, int backY, boolean preferOtherColumn) {
        Comparator<Integer> order = Comparator.<Integer>comparingInt(x -> preferOtherColumn && x == player.getX() ? 1 : 0)
                .thenComparingInt(x -> Math.abs(x - player.getX()));
        return java.util.stream.IntStream.rangeClosed(vorkathLoc.getX() + 1, vorkathLoc.getX() + VORKATH_SIZE - 2)
                .boxed()
                .filter(x -> isWooxColumnSafe(x, forwardY, backY, player.getPlane()))
                .min(order)
                .orElse(null);
    }

    private boolean isWooxColumnSafe(int x, int forwardY, int backY, int plane) {
        WorldPoint forward = new WorldPoint(x, forwardY, plane);
        WorldPoint back = new WorldPoint(x, backY, plane);
        return isTileSafe(forward) && isTileSafe(back) && Rs2Tile.isWalkable(forward) && Rs2Tile.isWalkable(back);
    }

    /**
     * During the normal fight, stand on the woox forward row so the acid phase can start right away.
     *
     * @return true when it clicked this pass (a walk to the row, or the attack once there)
     */
    private boolean holdWooxRow() {
        if (Rs2Player.isMoving() || vorkath == null || holdRowWalks >= HOLD_ROW_MAX_WALKS) return false;
        int range = attackRange();
        if (range <= 1) return false;
        // Hold the acid weapon's row (learned in the last acid phase) when it is closer: both weapons reach it
        int distance = Math.min(MAX_WOOX_RANGE, lastWooxRange > 1 ? Math.min(range, lastWooxRange) : range);
        WorldPoint player = Microbot.getClientThread().invoke(() -> Microbot.getClient().getLocalPlayer().getWorldLocation());
        WorldPoint vorkathLoc = vorkath.getWorldLocation();
        if (player == null || vorkathLoc == null) return false;
        int forwardY = vorkathLoc.getY() - distance;
        int x = Math.max(vorkathLoc.getX() + 1, Math.min(vorkathLoc.getX() + VORKATH_SIZE - 2, player.getX()));
        WorldPoint spot = new WorldPoint(x, forwardY, player.getPlane());
        if (player.equals(spot)) {
            holdRowWalks = 0;
            boolean attacking = Boolean.TRUE.equals(Microbot.getClientThread().invoke((java.util.function.Supplier<Boolean>) () -> Microbot.getClient().getLocalPlayer().getInteracting() != null));
            return !attacking && vorkath.click("Attack");
        }
        if (!Rs2Tile.isWalkable(spot) || !Rs2Tile.isWalkable(new WorldPoint(x, forwardY - 1, player.getPlane()))) {
            return false;
        }
        if (++holdRowWalks >= HOLD_ROW_MAX_WALKS) {
            log(LOG_PREFIX + "woox: forward row " + spot + " not reached after " + holdRowWalks + " walks, staying put until the next acid phase", Level.WARN);
        }
        log(LOG_PREFIX + "woox: moving to forward row " + spot + " (distance " + distance + ", weapon range " + range + ") | " + playerStatus());
        Rs2Walker.walkFastLocal(LocalPoint.fromWorld(Microbot.getClient(), spot));
        return true;
    }

    void resetAcidWalk() {
        acidPhaseStartTick = -1;
        acidLastQuietTick = -1;
        acidQuietTicks = 0;
        wooxPlan = null;
        wooxLastEatTick = -1;
        wooxTickLastPlayer = null;
        wooxTickLastClickWasMove = false;
        wooxStillTicks = 0;
        wooxAbandoned = false;
        holdRowWalks = 0;
        wooxColumnX = null;
        wooxRange = -1;
        wooxUnavailableLogged = false;
        acidFireballsSeen = false;
        acidRunEndAttackTick = -1;
        acidWalkTarget = null;
        lastAcidPlayerLoc = null;
        lastAcidTick = -1;
    }

    private void handleAcidWalk() {
        drainWooxTickLog();
        Object[] clientState = Microbot.getClientThread().invoke(() -> {
            boolean hasAcidProj = doesProjectileExistById(acidProjectileId);
            boolean hasRedAcidProj = doesProjectileExistById(acidRedProjectileId);

            List<WorldPoint> acidTiles = Microbot.getRs2TileObjectCache().query()
                    .withIds(ObjectID.VORKATH_ACID, ObjectID.OLM_ACID_POOL, ObjectID.MYQ5_ACID_POOL)
                    .toList()
                    .stream()
                    .map(Rs2TileObjectModel::getWorldLocation)
                    .collect(Collectors.toCollection(ArrayList::new));

            WorldPoint playerLoc = Microbot.getClient().getLocalPlayer().getWorldLocation();
            WorldPoint vorkathLoc = vorkath.getWorldLocation();

            return new Object[]{hasAcidProj, hasRedAcidProj, acidTiles, playerLoc, vorkathLoc};
        });

        boolean hasAcidProj = (boolean) clientState[0];
        boolean hasRedAcidProj = (boolean) clientState[1];
        @SuppressWarnings("unchecked")
        List<WorldPoint> acidTiles = (List<WorldPoint>) clientState[2];
        WorldPoint playerLocation = (WorldPoint) clientState[3];
        WorldPoint vorkathLoc = (WorldPoint) clientState[4];

        int phaseTick = Microbot.getClient().getTickCount();
        if (acidPhaseStartTick < 0) {
            acidPhaseStartTick = phaseTick;
        }
        boolean quiet = !hasAcidProj && !hasRedAcidProj && acidTiles.isEmpty();
        // The spit lands a moment before its pools spawn, and the fireballs start after that: a single quiet tick
        // early in the phase is not the end of it (that ended a phase after 1 s and the fireballs killed us)
        boolean phaseOver = false;
        if (quiet && phaseTick != acidLastQuietTick) {
            acidLastQuietTick = phaseTick;
            acidQuietTicks++;
            phaseOver = acidQuietTicks >= ACID_END_QUIET_TICKS && phaseTick - acidPhaseStartTick >= ACID_MIN_PHASE_TICKS;
            if (!phaseOver) {
                log(LOG_PREFIX + "acid: quiet tick " + acidQuietTicks + " (" + (phaseTick - acidPhaseStartTick) + " ticks into the phase), not ending yet");
            }
        } else if (!quiet) {
            acidQuietTicks = 0;
        }
        // A fireball is fired every tick, so once they've started, two ticks without one means the barrage is over,
        // even though the pools are still on the floor (waiting for the pools kept us woox walking a few attacks
        // too long). Not "none in the air": they can land within a tick, which ended a phase 11 ticks in
        int lastFireball = lastFireballTick;
        boolean fireballsStarted = acidPhaseStartTick >= 0 && lastFireball >= acidPhaseStartTick;
        boolean fireballsDone = fireballsStarted && !hasRedAcidProj && phaseTick - lastFireball >= FIREBALL_END_TICKS;
        acidFireballsSeen |= hasRedAcidProj || fireballsStarted;
        phaseOver |= fireballsDone;
        if (phaseOver) {
            wooxPlan = null;
            drainWooxTickLog();
            log(LOG_PREFIX + "acid: phase over (" + (fireballsDone ? "fireballs done" : "quiet") + ", " + (phaseTick - acidPhaseStartTick) + " ticks) | " + playerStatus());
            acidStepTick = -1;
            // Protection is off during the acid phase; his next attack can be dragonfire
            setPrayer(config.protectionPrayer().getPrayer(), true);
            if (wearSetupGear(mainSetup, "main")) {
                // Gear clicks this pass; attacking now would cancel them, the fight loop attacks next pass
                state = State.FIGHT_VORKATH;
                acidPools.clear();
                resetAcidWalk();
                return;
            }
            vorkath.click("Attack");
            state = State.FIGHT_VORKATH;
            acidPools.clear();
            resetAcidWalk();
            return;
        }

        acidPools.addAll(acidTiles);

        int tick = Microbot.getClient().getTickCount();
        if (tick == lastAcidTick) {
            return;
        }
        lastAcidTick = tick;

        boolean moved = !playerLocation.equals(lastAcidPlayerLoc);
        lastAcidPlayerLoc = playerLocation;

        // Let the step off the spit's tile land before any walk click redirects it
        boolean stepping = acidStepTick >= 0 && tick <= acidStepTick + 1;

        // Failsafe for a miscounted attack: the acid walks need one tile per tick
        if (Rs2Player.isRunEnabled()) {
            log(LOG_PREFIX + "acid: run was still on, turning it off | " + playerStatus(), Level.WARN);
            Rs2Player.toggleRunEnergy(false);
            return;
        }

        // Spend a tick on the swap: a walk click in the same tick would be dropped. The acid setup is the woox
        // walk's gear, so the normal acid walk keeps the main weapon (it attacks at the run ends with it)
        if (config.wooxWalk() && wearSetupGear(acidSetup, "acid")) {
            return;
        }

        if (stepping) {
            return;
        }

        if (config.wooxWalk() && wooxWalk(vorkathLoc, playerLocation)) {
            return;
        }

        // The rapid fireballs land on the tile you stood on, so keep walking every tick: bounce straight
        // to the other end of the run instead of stopping there to attack
        boolean arrivedAtRunEnd = playerLocation.equals(acidWalkTarget);
        if (arrivedAtRunEnd) {
            acidWalkTarget = null;
        }
        acidFireballsSeen |= hasRedAcidProj;
        // One attack per run end: the fireballs fired while we stand here land after we've walked off. Only the
        // tick we arrive (we moved to get here), and only when the weapon reaches him from here, so the attack
        // click fires in place instead of walking toward him
        if (acidFireballsSeen && config.attackAtRunEnds() && arrivedAtRunEnd && moved && tick - acidRunEndAttackTick > 1) {
            int range = attackRange();
            int distance = distanceToVorkath(vorkathLoc, playerLocation);
            if (range >= distance) {
                acidRunEndAttackTick = tick;
                log(LOG_PREFIX + "acid: run end " + playerLocation + ", attacking once (range " + range + ", distance " + distance + ") | " + playerStatus());
                vorkath.click("Attack");
                return;
            }
        }
        if (!acidFireballsSeen && acidWalkTarget == null && canAttackDuringAcid(vorkathLoc, playerLocation)) {
            log(LOG_PREFIX + "acid: no fireballs yet, attacking from " + playerLocation + " | " + playerStatus());
            vorkath.click("Attack");
            return;
        }

        WorldPoint target = wooxWalkTarget(vorkathLoc, playerLocation, acidWalkTarget);
        boolean walkClick = target != null && !target.equals(playerLocation)
                && (!target.equals(acidWalkTarget) || !moved);
        if (walkClick) {
            acidWalkTarget = target;
            log(LOG_PREFIX + "acid: walk " + playerLocation + " -> " + target + " fireballs=" + hasRedAcidProj + " moved=" + moved + " | " + playerStatus());
            Rs2Walker.walkFastLocal(LocalPoint.fromWorld(Microbot.getClient(), target));
            // Eating in the same tick as the walk click drops the walk, so eat on a tick we only coast
            return;
        }
        if (target == null || target.equals(playerLocation)) {
            log(LOG_PREFIX + "acid: standing still at " + playerLocation + " (target " + target + ") fireballs=" + hasRedAcidProj + " | " + playerStatus(), Level.WARN);
        }
        eatAt(60, "acid");
    }
}