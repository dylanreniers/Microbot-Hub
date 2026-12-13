package net.runelite.client.plugins.custom.lizardmanshaman;

import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.Actor;
import net.runelite.api.Client;
import net.runelite.api.MenuAction;
import net.runelite.api.NPC;
import net.runelite.api.Perspective;
import net.runelite.api.Skill;
import net.runelite.api.coords.LocalPoint;
import net.runelite.api.coords.WorldPoint;
import net.runelite.api.gameval.VarPlayerID;
import net.runelite.client.plugins.grounditems.GroundItem;
import net.runelite.client.plugins.microbot.Microbot;
import net.runelite.client.plugins.microbot.Script;
import net.runelite.client.plugins.microbot.util.bank.enums.BankLocation;
import net.runelite.client.plugins.microbot.util.combat.Rs2Combat;
import net.runelite.client.plugins.microbot.util.grounditem.Rs2GroundItem;
import net.runelite.client.plugins.microbot.util.inventory.Rs2Inventory;
import net.runelite.client.plugins.microbot.util.inventory.Rs2ItemModel;
import net.runelite.client.plugins.microbot.util.magic.Rs2Magic;
import net.runelite.client.plugins.microbot.util.menu.NewMenuEntry;
import net.runelite.client.plugins.microbot.util.npc.Rs2Npc;
import net.runelite.client.plugins.microbot.util.npc.Rs2NpcModel;
import net.runelite.client.plugins.microbot.util.player.Rs2Player;
import net.runelite.client.plugins.microbot.util.poh.PohTeleports;
import net.runelite.client.plugins.microbot.util.prayer.Rs2Prayer;
import net.runelite.client.plugins.microbot.util.prayer.Rs2PrayerEnum;
import net.runelite.client.plugins.microbot.util.tile.Rs2Tile;
import net.runelite.client.plugins.microbot.util.walker.Rs2Walker;

import java.awt.Polygon;
import java.awt.Rectangle;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;
import java.util.stream.Collectors;

/**
 * Kills the two Lizardman shamans in the temple room and restocks via {@link LizardmanShamanTrip} once a
 * kill is done and looted with food, prayer potions or antipoison used up. Simple 100ms loop, at most one click per
 * game tick (one pending menu action: a sip in the same tick would drop a dodge walk).
 *
 * <p>Priorities: move (lit spawn blast / jump landing, 4 tiles from a landing, out of melee range of
 * our target) → Protect from Missiles → eat → prayer potion →
 * antidote → ranging potion → loot (finishes all drops before attacking again) → alch (between kills) →
 * special attack → trip once out of supplies → attack.
 *
 * <p>Ids from the 2026-12-11 DRO recording (temple, 5 kills):
 * <ul>
 *   <li>shaman 8565, attack anim 7193 (ranged projectile 1291, acid 1293 → splash gfx 1294), death 7196</li>
 *   <li>jump 7152 → lands 6 ticks later (anim 6946) CENTRED on the tile we stood on when it jumped</li>
 *   <li>summon 7157 → 3 spawns (6768) 2 ticks later, one on our tile; they creep toward us, start their
 *       explosion (7159) at +5/+7/+9 ticks and blow up (gfx 1295, 3x3) 3 ticks after that</li>
 * </ul>
 */
@Slf4j
public class LizardmanShamanScript extends Script {

    static final int SHAMAN_ID = 8565;
    static final int SPAWN_ID = 6768;
    static final int ANIM_JUMP = 7152;
    static final int ANIM_SPAWN_FUSE = 7159;
    private static final int ANIM_DEATH = 7196;
    /** Jump lands 6 ticks after the 7152 animation (anim 6946). */
    private static final int JUMP_LAND_TICKS = 6;
    /** Keep the landing zone one tick past the landing. */
    private static final int JUMP_ZONE_TICKS = JUMP_LAND_TICKS + 1;
    /** After a jump, stand this far (Chebyshev) from the landing centre: 2 tiles clear of its 3x3 = out of melee. */
    private static final int JUMP_IDEAL_DISTANCE = 4;
    /** A spawn stops moving when its fuse (7159) starts and explodes exactly 3 ticks later (recording: 24/24). */
    private static final int SPAWN_FUSE_TICKS = 3;
    /** Tiles between us and the attacked shaman's footprint: 1 = adjacent = it can melee us (max 31). */
    private static final int MELEE_SAFE_DISTANCE = 2;
    private static final int DEFAULT_ATTACK_RANGE = 5;
    /** BFS depth for the room we're in (8x8, sealed by walls and the barrier). */
    private static final int ARENA_RADIUS = 9;
    private static final int SHAMAN_SIZE = 3;
    /** The prayer varbit flips only once the server applies the click; re-clicking sooner toggles it off. */
    private static final int PRAYER_PENDING_TICKS = 2;
    private static final long WALK_RECLICK_MS = 600;
    private static final long ATTACK_RECLICK_MS = 1800;
    private static final long LOOT_RECLICK_MS = 1500;
    /** High alchemy's cast delay. */
    private static final int ALCH_COOLDOWN_TICKS = 5;
    /** A kill's drop appears ~3 ticks after the death animation; wait this long before leaving for a trip. */
    private static final int LOOT_WAIT_TICKS = 5;
    /** POISON varp counts toward 0 every ~18s; -3 or higher = under a minute of immunity left. */
    private static final int POISON_IMMUNITY_MINUTE = -3;
    /** The room we fight in (inside the barrier at 1292,10092). */
    private static final int ROOM_MIN_X = 1289, ROOM_MAX_X = 1296, ROOM_MIN_Y = 10093, ROOM_MAX_Y = 10100;
    /** Give up on a drop we can't pick up (e.g. someone else's) after this long. */
    private static final long LOOT_TIMEOUT_MS = 8000;

    /** Jump landing tile (our tile when it jumped) → last tick the landing zone stays dangerous. */
    private final Map<WorldPoint, Integer> jumpTargets = new ConcurrentHashMap<>();
    /** Shaman index → tick it lands; while airborne we don't switch to the other shaman. */
    private final Map<Integer, Integer> jumpingShamans = new ConcurrentHashMap<>();
    /** Spawn index → where it will explode (it no longer moves) and on which tick. */
    private final Map<Integer, Fuse> fusedSpawns = new ConcurrentHashMap<>();
    /** Bumped on every new jump/fuse so an in-progress dodge re-plans. */
    private final AtomicInteger threatVersion = new AtomicInteger();

    private static final class Fuse {
        final WorldPoint at;
        final int explodeTick;

        Fuse(WorldPoint at, int explodeTick) {
            this.at = at;
            this.explodeTick = explodeTick;
        }
    }

    private LizardmanShamanConfig config;
    private LizardmanShamanTrip trip;
    private boolean started;
    /** Index of the shaman we've engaged and not yet killed (-1 none): a trip waits for this kill. */
    private int engagedIndex = -1;
    private int lastDeathTick = -100;
    /** Tiles reachable from us right now → walking distance; recomputed every pass (the barrier blocks
     *  movement, so building it once at startup outside the room left it holding only the corridor). */
    private Map<WorldPoint, Integer> arena = Collections.emptyMap();

    @Getter
    private volatile Set<WorldPoint> dangerTiles = Collections.emptySet();
    @Getter
    private volatile WorldPoint dodgeTarget;
    @Getter
    private volatile String status = "Starting";
    @Getter
    private int kills;

    private long dodgeClickMs;
    private int dodgeVersion;
    private int lastActionTick = -1;
    private int prayerClickTick = -100;
    private long attackClickMs;
    private int alchTick = -100;
    private long lootClickMs;
    /** The drop we're picking up; while set we don't attack (only hazards interrupt), so the attack
     *  click doesn't cancel the pickup walk. */
    private WorldPoint lootTile;
    private int lootItemId;
    private long lootStartMs;
    private int lastTargetIndex = -1;

    public boolean run(LizardmanShamanConfig config) {
        this.config = config;
        trip = new LizardmanShamanTrip(config);
        started = false;
        engagedIndex = -1;
        lastDeathTick = -100;
        arena = Collections.emptyMap();
        jumpTargets.clear();
        jumpingShamans.clear();
        fusedSpawns.clear();
        dangerTiles = Collections.emptySet();
        dodgeTarget = null;
        kills = 0;
        lastActionTick = -1;
        prayerClickTick = -100;
        lastTargetIndex = -1;
        lootTile = null;
        mainScheduledFuture = scheduledExecutorService.scheduleWithFixedDelay(() -> {
            try {
                if (!super.run() || !Microbot.isLoggedIn()) {
                    return;
                }
                loop();
            } catch (Exception ex) {
                log.error("[shaman] loop error", ex);
            }
        }, 0, 100, TimeUnit.MILLISECONDS);
        return true;
    }

    /** Called from the plugin's AnimationChanged handler (client thread — no logging). */
    void onJump(int shamanIndex, WorldPoint target, int tick) {
        jumpTargets.put(target, tick + JUMP_ZONE_TICKS);
        jumpingShamans.put(shamanIndex, tick + JUMP_LAND_TICKS);
        threatVersion.incrementAndGet();
    }

    /** Called from the plugin's AnimationChanged handler (client thread — no logging). */
    void onSpawnFuse(int spawnIndex, WorldPoint at, int tick) {
        fusedSpawns.put(spawnIndex, new Fuse(at, tick + SPAWN_FUSE_TICKS));
        threatVersion.incrementAndGet();
    }

    /** Called from the plugin's AnimationChanged handler (client thread — no logging). */
    void onShamanDeath(int shamanIndex, int tick) {
        kills++;
        lastDeathTick = tick;
        if (shamanIndex == engagedIndex) {
            engagedIndex = -1;
        }
    }

    private void loop() {
        Client client = Microbot.getClient();
        int tick = client.getTickCount();
        WorldPoint me = Rs2Player.getWorldLocation();
        if (me == null) {
            return;
        }
        if (!started) {
            started = true;
            chooseStart(me);
        }
        if (trip.isActive()) {
            status = trip.getStatus();
            if (!trip.run(mainScheduledFuture)) {
                status = "Trip failed at " + trip.getStep() + " — stopped";
                log.warn("[shaman] {}", status);
                shutdown();
            } else if (!trip.isActive()) {
                resetFight();
            }
            return;
        }
        arena = Rs2Tile.getReachableTilesFromTile(me, ARENA_RADIUS);
        jumpTargets.values().removeIf(expires -> expires < tick);
        jumpingShamans.values().removeIf(lands -> lands < tick);
        fusedSpawns.values().removeIf(fuse -> fuse.explodeTick < tick);

        List<Rs2NpcModel> spawns = Rs2Npc.getNpcs(SPAWN_ID).collect(Collectors.toList());
        List<Rs2NpcModel> shamans = Rs2Npc.getNpcs(SHAMAN_ID)
                .filter(npc -> arena.containsKey(npc.getWorldLocation()))
                .collect(Collectors.toList());
        Set<WorldPoint> danger = computeDanger();
        dangerTiles = danger;

        if (dodge(me, danger, spawns, shamans, attackTarget(shamans))) {
            return;
        }

        if (leaveNowIfStranded()) {
            return;
        }
        if (tick == lastActionTick) {
            return;
        }
        boolean acted = keepProtectionPrayer(tick, shamans)
                || eat()
                || drinkPrayer()
                || curePoison()
                || drinkRanging()
                || loot()
                || alch(tick)
                || spec()
                || leaveAfterKill(tick, shamans)
                || attack(shamans);
        if (acted) {
            lastActionTick = tick;
        }
    }

    // ---- Dodging ------------------------------------------------------------------------------------

    /** Jump landing zones (3x3 centred on the tile we stood on) and the blast of every lit spawn. Unlit
     *  spawns are harmless until their fuse starts, which still leaves 3 ticks to step away. */
    private Set<WorldPoint> computeDanger() {
        Set<WorldPoint> danger = new HashSet<>();
        for (WorldPoint target : jumpTargets.keySet()) {
            addSquare(danger, target, 1);
        }
        int reach = config.spawnSafeDistance() - 1;
        for (Fuse fuse : fusedSpawns.values()) {
            addSquare(danger, fuse.at, reach);
        }
        return danger;
    }

    private static void addSquare(Set<WorldPoint> tiles, WorldPoint centre, int radius) {
        for (int dx = -radius; dx <= radius; dx++) {
            for (int dy = -radius; dy <= radius; dy++) {
                tiles.add(centre.dx(dx).dy(dy));
            }
        }
    }

    /**
     * Moves when we stand in a blast/landing zone, closer than {@value #JUMP_IDEAL_DISTANCE} to a landing
     * shaman, or in melee range of the shaman we're attacking. Re-plans on every new jump/fuse. Returns
     * true while a walk is in progress (nothing else should click).
     */
    private boolean dodge(WorldPoint me, Set<WorldPoint> danger, List<Rs2NpcModel> spawns,
                          List<Rs2NpcModel> shamans, Rs2NpcModel attackTarget) {
        WorldPoint target = dodgeTarget;
        if (target != null && me.equals(target)) {
            dodgeTarget = null;
            target = null;
        }
        int version = threatVersion.get();
        if (target == null || danger.contains(target) || version != dodgeVersion) {
            if (target == null && !needsMove(me, danger, attackTarget)) {
                return false;
            }
            dodgeVersion = version;
            WorldPoint best = pickTile(danger, spawns, shamans, attackTarget);
            if (best == null || best.equals(me)) {
                // Nowhere better to stand (we're the best tile we can reach) — keep fighting.
                dodgeTarget = null;
                return false;
            }
            if (!best.equals(target)) {
                dodgeTarget = best;
                dodgeClickMs = 0;
                target = best;
            }
        }
        long now = System.currentTimeMillis();
        if (now - dodgeClickMs >= WALK_RECLICK_MS || (!Rs2Player.isMoving() && now - dodgeClickMs >= 300)) {
            status = "Moving to " + target;
            log.info("[shaman] move {} -> {} (jumps={}, lit spawns={}, target={})", me, target,
                    jumpTargets.keySet(), fusedSpawns.size(),
                    attackTarget == null ? null : attackTarget.getWorldLocation());
            walkClick(target);
            dodgeClickMs = now;
            lastActionTick = Microbot.getClient().getTickCount();
        }
        return true;
    }

    private boolean needsMove(WorldPoint me, Set<WorldPoint> danger, Rs2NpcModel attackTarget) {
        if (danger.contains(me) || jumpPenalty(me) > 0) {
            return true;
        }
        // While looting only hazards move us — these repositioning moves would fight the pickup walk.
        if (lootTile != null) {
            return false;
        }
        boolean meleeRange = attackTarget != null && !jumpingShamans.containsKey(attackTarget.getIndex())
                && footprintDistance(me, attackTarget.getWorldLocation()) < MELEE_SAFE_DISTANCE;
        // Off the rim: pickTile decides whether a wall tile is worth it (it keeps us put when none is safe
        // and in range), so this only walks when there's a better tile.
        return meleeRange || wallScore(me) > 0;
    }

    /**
     * 0 = against the west or south wall (the wiki: those are the walls that stop the temple jump, the 3x3
     * landing can't overlap them), 1 = against the north or east wall, 2 = open floor. A wall = the
     * neighbouring tile isn't reachable (the room is sealed, so the BFS stops at its walls).
     */
    private int wallScore(WorldPoint tile) {
        if (!arena.containsKey(tile.dx(-1)) || !arena.containsKey(tile.dy(-1))) {
            return 0;
        }
        if (!arena.containsKey(tile.dx(1)) || !arena.containsKey(tile.dy(1))) {
            return 1;
        }
        return 2;
    }

    /**
     * Best reachable tile, in order: outside every blast/landing zone → {@value #JUMP_IDEAL_DISTANCE}+ tiles
     * from a landing shaman → out of melee range of every shaman → within weapon range of our target →
     * against a wall (west/south best, see {@link #wallScore}) → not next to an unlit spawn → shortest walk. Our own tile is a candidate (walk 0), so it wins ties.
     */
    private WorldPoint pickTile(Set<WorldPoint> danger, List<Rs2NpcModel> spawns, List<Rs2NpcModel> shamans,
                                Rs2NpcModel attackTarget) {
        List<WorldPoint> grounded = shamans.stream()
                .filter(npc -> !jumpingShamans.containsKey(npc.getIndex()))
                .map(Rs2NpcModel::getWorldLocation)
                .collect(Collectors.toList());
        List<WorldPoint> unlit = spawns.stream()
                .filter(spawn -> !fusedSpawns.containsKey(spawn.getIndex()))
                .map(Rs2NpcModel::getWorldLocation)
                .collect(Collectors.toList());
        WorldPoint targetSw = attackTarget == null || jumpingShamans.containsKey(attackTarget.getIndex())
                ? null : attackTarget.getWorldLocation();
        int range = attackRange();

        Comparator<WorldPoint> order = Comparator
                .<WorldPoint>comparingInt(tile -> danger.contains(tile) ? 1 : 0)
                .thenComparingInt(this::jumpPenalty)
                .thenComparingInt(tile -> (int) grounded.stream()
                        .filter(sw -> footprintDistance(tile, sw) < MELEE_SAFE_DISTANCE).count())
                .thenComparingInt(tile -> targetSw != null && footprintDistance(tile, targetSw) > range ? 1 : 0)
                .thenComparingInt(this::wallScore)
                .thenComparingInt(tile -> unlit.stream().anyMatch(at -> chebyshev(tile, at) <= 1) ? 1 : 0)
                .thenComparingInt(arena::get);
        return arena.keySet().stream()
                .filter(tile -> grounded.stream().noneMatch(sw -> footprintDistance(tile, sw) == 0))
                .min(order)
                .orElse(null);
    }

    /** How many tiles short of {@value #JUMP_IDEAL_DISTANCE} we are from the nearest pending landing. */
    private int jumpPenalty(WorldPoint tile) {
        int penalty = 0;
        for (WorldPoint target : jumpTargets.keySet()) {
            penalty = Math.max(penalty, JUMP_IDEAL_DISTANCE - chebyshev(tile, target));
        }
        return penalty;
    }

    /** Tiles between {@code tile} and a 3x3 NPC whose south-west tile is {@code sw}; 0 = under it. */
    private static int footprintDistance(WorldPoint tile, WorldPoint sw) {
        int dx = Math.max(0, Math.max(sw.getX() - tile.getX(), tile.getX() - (sw.getX() + SHAMAN_SIZE - 1)));
        int dy = Math.max(0, Math.max(sw.getY() - tile.getY(), tile.getY() - (sw.getY() + SHAMAN_SIZE - 1)));
        return Math.max(dx, dy);
    }

    private static int chebyshev(WorldPoint a, WorldPoint b) {
        return Math.max(Math.abs(a.getX() - b.getX()), Math.abs(a.getY() - b.getY()));
    }

    private static int attackRange() {
        int range = Rs2Combat.getAttackRange(false, false);
        return range > 1 ? range : DEFAULT_ATTACK_RANGE;
    }

    /**
     * One quick "Walk here" at the tile's canvas centre. Not walkFastCanvas: it polls to confirm the walk and
     * then clicks again on the minimap, which turns a 2-tile dodge into two clicks.
     */
    private static void walkClick(WorldPoint tile) {
        Rectangle point = Microbot.getClientThread().runOnClientThreadOptional(() -> tileCentre(tile))
                .orElse(null);
        if (point == null) {
            Rs2Walker.walkFastCanvas(tile);
            return;
        }
        NewMenuEntry entry = new NewMenuEntry()
                .param0(point.x)
                .param1(point.y)
                .type(MenuAction.WALK)
                .identifier(0)
                .itemId(-1)
                .option("Walk here");
        Microbot.doInvokeQuick(entry, point);
    }

    /** Client thread only. */
    private static Rectangle tileCentre(WorldPoint tile) {
        Client client = Microbot.getClient();
        LocalPoint local = LocalPoint.fromWorld(client.getTopLevelWorldView(), tile);
        if (local == null) {
            return null;
        }
        Polygon poly = Perspective.getCanvasTilePoly(client, local);
        if (poly == null || poly.npoints != 4) {
            return null;
        }
        int cx = (poly.xpoints[0] + poly.xpoints[1] + poly.xpoints[2] + poly.xpoints[3]) / 4;
        int cy = (poly.ypoints[0] + poly.ypoints[1] + poly.ypoints[2] + poly.ypoints[3]) / 4;
        Rectangle viewport = new Rectangle(client.getViewportXOffset(), client.getViewportYOffset(),
                client.getViewportWidth(), client.getViewportHeight());
        return viewport.contains(cx, cy) ? new Rectangle(cx, cy, 1, 1) : null;
    }

    // ---- Sustain ------------------------------------------------------------------------------------

    private boolean keepProtectionPrayer(int tick, List<Rs2NpcModel> shamans) {
        if (shamans.isEmpty() || Rs2Prayer.isOutOfPrayer()
                || Rs2Prayer.isPrayerActive(Rs2PrayerEnum.PROTECT_RANGE)
                || tick - prayerClickTick <= PRAYER_PENDING_TICKS) {
            return false;
        }
        status = "Protect from Missiles";
        Rs2Prayer.toggle(Rs2PrayerEnum.PROTECT_RANGE);
        prayerClickTick = tick;
        return true;
    }

    private boolean eat() {
        if (Rs2Player.getHealthPercentage() > config.eatAtPercent()) {
            return false;
        }
        status = "Eating";
        return Rs2Player.useFood();
    }

    private boolean drinkPrayer() {
        if (Rs2Player.getBoostedSkillLevel(Skill.PRAYER) > config.prayerPotionAt()) {
            return false;
        }
        status = "Drinking prayer";
        return Rs2Player.drinkPrayerPotionAt(config.prayerPotionAt());
    }

    /** Raw POISON varp: > 0 poisoned, < 0 immune (Rs2Player's helpers miss mid-tier antidote immunity). */
    private boolean curePoison() {
        if (!config.curePoison() || Microbot.getVarbitPlayerValue(VarPlayerID.POISON) <= 0) {
            return false;
        }
        status = "Curing poison";
        return drink(name -> name.contains("antidote") || name.contains("antipoison")
                || name.contains("anti-venom") || name.contains("sanfew"));
    }

    private boolean drinkRanging() {
        int boost = Rs2Player.getBoostedSkillLevel(Skill.RANGED) - Rs2Player.getRealSkillLevel(Skill.RANGED);
        if (boost > config.rangingRedrinkBoost()) {
            return false;
        }
        status = "Drinking ranging";
        return drink(name -> name.contains("ranging potion") || name.contains("bastion"));
    }

    private static boolean drink(Predicate<String> name) {
        Rs2ItemModel potion = Rs2Inventory.items(item -> item.getName() != null
                        && name.test(item.getName().toLowerCase()))
                .findFirst().orElse(null);
        return potion != null && Rs2Inventory.interact(potion, "Drink");
    }

    // ---- Trip ---------------------------------------------------------------------------------------

    /** In the room → fight. Otherwise pick up the trip where we are. */
    private void chooseStart(WorldPoint me) {
        if (inRoom(me)) {
            return;
        }
        if (PohTeleports.isInHouse()) {
            trip.start(LizardmanShamanTrip.Step.POOL);
        } else if (me.distanceTo(BankLocation.FARMING_GUILD.getWorldPoint()) <= 30) {
            trip.start(LizardmanShamanTrip.Step.BANK);
        } else if (outOfSupplies()) {
            trip.start(LizardmanShamanTrip.Step.TELEPORT_HOUSE);
        } else {
            trip.start(LizardmanShamanTrip.Step.WALK_TO_TEMPLE);
        }
    }

    /** Out of food, out of prayer potions, or out of antipoison with under a minute of immunity left. */
    private static boolean outOfSupplies() {
        return Rs2Inventory.getInventoryFood().isEmpty()
                || !Rs2Inventory.contains(false, "prayer potion", "super restore")
                || (!Rs2Inventory.contains(false, "antidote", "antipoison", "anti-venom", "sanfew")
                && poisonImmunityLow());
    }

    /** Raw POISON varp (Rs2Player's helpers miss mid-tier antidote immunity): poisoned or < 1 min immune. */
    static boolean poisonImmunityLow() {
        return Microbot.getVarbitPlayerValue(VarPlayerID.POISON) >= POISON_IMMUNITY_MINUTE;
    }

    static boolean inRoom(WorldPoint p) {
        return p != null && p.getPlane() == 0
                && p.getX() >= ROOM_MIN_X && p.getX() <= ROOM_MAX_X
                && p.getY() >= ROOM_MIN_Y && p.getY() <= ROOM_MAX_Y;
    }

    /** Can't keep going even until this kill ends (no prayer potions at low prayer / no food at low HP). */
    private boolean leaveNowIfStranded() {
        String reason = null;
        if (Rs2Player.getBoostedSkillLevel(Skill.PRAYER) <= config.prayerPotionAt()
                && !Rs2Inventory.contains(false, "prayer potion", "super restore")) {
            reason = "out of prayer potions";
        } else if (Rs2Player.getHealthPercentage() <= config.eatAtPercent()
                && Rs2Inventory.getInventoryFood().isEmpty()) {
            reason = "out of food";
        }
        if (reason == null) {
            return false;
        }
        log.info("[shaman] {} at low prayer/HP — leaving now", reason);
        trip.start(LizardmanShamanTrip.Step.TELEPORT_HOUSE);
        return true;
    }

    /**
     * Out of supplies: finish the shaman we're on, wait for its drop and loot it (loot() runs before this
     * and keeps returning true while there's a wanted drop), then start the trip instead of a new attack.
     */
    private boolean leaveAfterKill(int tick, List<Rs2NpcModel> shamans) {
        if (!outOfSupplies()) {
            return false;
        }
        if (engagedIndex >= 0 && shamans.stream()
                .noneMatch(npc -> npc.getIndex() == engagedIndex && !isDying(npc))) {
            engagedIndex = -1; // died (or left the room) without us seeing the death animation
        }
        NPC current = currentTarget();
        if (current != null) {
            engagedIndex = current.getIndex();
            status = "Last kill before restocking";
            return false;
        }
        if (engagedIndex >= 0 || jumpingShamans.containsKey(lastTargetIndex)) {
            return false; // the engaged shaman is still alive — attack() goes back to it
        }
        if (tick - lastDeathTick < LOOT_WAIT_TICKS) {
            status = "Waiting for the drop";
            return true;
        }
        log.info("[shaman] out of supplies after {} kills — restocking", kills);
        trip.start(LizardmanShamanTrip.Step.TELEPORT_HOUSE);
        return true;
    }

    private void resetFight() {
        jumpTargets.clear();
        jumpingShamans.clear();
        fusedSpawns.clear();
        dangerTiles = Collections.emptySet();
        dodgeTarget = null;
        lootTile = null;
        engagedIndex = -1;
        lastTargetIndex = -1;
        lastActionTick = -1;
        prayerClickTick = -100;
    }

    // ---- Fighting -----------------------------------------------------------------------------------

    /**
     * Picks up wanted drops one after another and keeps returning true until the last one is in, so spec
     * and attack (which come after it) don't click and cancel the pickup walk. Dodges still run first.
     */
    private boolean loot() {
        long now = System.currentTimeMillis();
        if (lootTile != null) {
            GroundItem pending = Rs2GroundItem.getGroundItems().get(lootTile, lootItemId);
            if (pending == null || Rs2Inventory.isFull() || now - lootStartMs > LOOT_TIMEOUT_MS) {
                lootTile = null; // picked up (or given up) — look for the next drop
            } else {
                status = "Looting " + pending.getName();
                if (now - lootClickMs >= LOOT_RECLICK_MS && !Rs2Player.isMoving()) {
                    lootClickMs = now;
                    Rs2GroundItem.interact(pending); // the walk was interrupted (dodge) or the click missed
                }
                return true;
            }
        }
        if (Rs2Inventory.isFull()) {
            return false;
        }
        List<String> wanted = names(config.lootNames());
        wanted.addAll(names(config.alchItems()));
        if (wanted.isEmpty()) {
            return false;
        }
        GroundItem item = Rs2GroundItem.getGroundItems().values().stream()
                .filter(gi -> gi.getName() != null && arena.containsKey(gi.getLocation()))
                .filter(gi -> wanted.stream().anyMatch(gi.getName().toLowerCase()::contains))
                .min(Comparator.comparingInt(gi -> arena.get(gi.getLocation())))
                .orElse(null);
        if (item == null) {
            return false;
        }
        status = "Looting " + item.getName();
        lootTile = item.getLocation();
        lootItemId = item.getId();
        lootStartMs = now;
        lootClickMs = now;
        attackClickMs = 0; // re-attack straight away once the loot is in
        Rs2GroundItem.interact(item);
        return true;
    }

    /**
     * High-alchs listed items between kills (no shaman engaged), so it costs no attacks; mid-fight only when
     * the inventory is full and a drop needs the room. Runs after loot and only without pending hazards
     * (the move step runs first anyway). The cast stops our attack, so attack() re-clicks afterwards.
     */
    private boolean alch(int tick) {
        List<String> wanted = names(config.alchItems());
        if (wanted.isEmpty() || tick - alchTick < ALCH_COOLDOWN_TICKS
                || !jumpTargets.isEmpty() || !fusedSpawns.isEmpty()
                || (currentTarget() != null && !Rs2Inventory.isFull())) {
            return false;
        }
        Rs2ItemModel item = Rs2Inventory.items(i -> i.getName() != null
                        && wanted.stream().anyMatch(i.getName().toLowerCase()::contains))
                .findFirst().orElse(null);
        if (item == null) {
            return false;
        }
        status = "Alching " + item.getName();
        alchTick = tick;
        attackClickMs = 0;
        Rs2Magic.alch(item);
        return true;
    }

    private static List<String> names(String csv) {
        return Arrays.stream(csv.split(","))
                .map(name -> name.trim().toLowerCase())
                .filter(name -> !name.isEmpty())
                .collect(Collectors.toList());
    }

    private boolean spec() {
        if (!config.useSpecialAttack() || currentTarget() == null) {
            return false;
        }
        int energy = config.specEnergy() * 10;
        if (Rs2Combat.getSpecEnergy() < energy || Rs2Combat.getSpecState()) {
            return false;
        }
        status = "Special attack";
        return Rs2Combat.setSpecState(true, energy);
    }

    private boolean attack(List<Rs2NpcModel> shamans) {
        if (currentTarget() != null) {
            status = "Fighting (" + kills + " kills)";
            return false;
        }
        // The shaman we're fighting is in the air: wait for it to land rather than switching to the other.
        if (jumpingShamans.containsKey(lastTargetIndex)) {
            status = "Waiting for the shaman to land";
            return false;
        }
        Rs2NpcModel target = chooseTarget(shamans);
        if (target == null) {
            status = "Waiting for a shaman (" + kills + " kills)";
            return false;
        }
        long now = System.currentTimeMillis();
        if (target.getIndex() == lastTargetIndex && now - attackClickMs < ATTACK_RECLICK_MS) {
            return false;
        }
        status = "Attacking shaman";
        attackClickMs = now;
        lastTargetIndex = target.getIndex();
        engagedIndex = target.getIndex();
        return Rs2Npc.attack(target);
    }

    /** The live shaman we're attacking, or null. */
    private static NPC currentTarget() {
        Actor interacting = Rs2Player.getInteracting();
        if (!(interacting instanceof NPC)) {
            return null;
        }
        NPC npc = (NPC) interacting;
        return npc.getId() == SHAMAN_ID && !isDying(npc) ? npc : null;
    }

    /** The shaman we're fighting (or were, while it's in the air), else the one we'd attack next. */
    private Rs2NpcModel attackTarget(List<Rs2NpcModel> shamans) {
        NPC current = currentTarget();
        int index = current != null ? current.getIndex() : lastTargetIndex;
        return shamans.stream()
                .filter(npc -> npc.getIndex() == index)
                .findFirst()
                .orElseGet(() -> chooseTarget(shamans));
    }

    /** The one we were fighting, then one that's already on us, else the closest. Never one in the air. */
    private Rs2NpcModel chooseTarget(List<Rs2NpcModel> shamans) {
        WorldPoint me = Rs2Player.getWorldLocation();
        return shamans.stream()
                .filter(npc -> !isDying(npc) && !jumpingShamans.containsKey(npc.getIndex()))
                .min(Comparator.<Rs2NpcModel>comparingInt(npc -> npc.getIndex() == lastTargetIndex ? 0 : 1)
                        .thenComparingInt(npc -> npc.isInteractingWithPlayer() ? 0 : 1)
                        .thenComparingInt(npc -> me == null ? 0 : npc.getWorldLocation().distanceTo(me)))
                .orElse(null);
    }

    private static boolean isDying(NPC npc) {
        return npc.isDead() || npc.getAnimation() == ANIM_DEATH;
    }
}
