package net.runelite.client.plugins.custom.araxxor;

import lombok.extern.slf4j.Slf4j;
import net.runelite.api.ItemContainer;
import net.runelite.api.NPC;
import net.runelite.api.Skill;
import net.runelite.api.gameval.VarbitID;
import net.runelite.client.plugins.custom.araxxor.constants.AraxxorConstants;
import net.runelite.client.plugins.custom.araxxor.core.AraxxorContext;
import net.runelite.client.plugins.custom.araxxor.core.AraxxorHelpers;
import net.runelite.client.plugins.custom.araxxor.core.SceneTile;
import net.runelite.client.plugins.microbot.Microbot;
import net.runelite.client.plugins.microbot.util.Rs2InventorySetup;
import net.runelite.client.plugins.microbot.util.inventory.Rs2Inventory;
import net.runelite.client.plugins.microbot.util.inventory.Rs2ItemModel;
import net.runelite.client.plugins.microbot.util.magic.Rs2Magic;
import net.runelite.client.plugins.microbot.util.magic.thralls.Rs2Thrall;
import net.runelite.client.plugins.microbot.util.misc.Rs2Potion;
import net.runelite.client.plugins.microbot.util.player.Rs2Player;
import net.runelite.client.plugins.microbot.util.prayer.Rs2Prayer;
import net.runelite.client.plugins.microbot.util.prayer.Rs2PrayerEnum;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * The fight, as one decision per game tick. {@link #tick()} is called every ~50 ms; once something clicks,
 * nothing else runs until the next game tick (two synthetic clicks in one tick clobber each other). Every
 * tick walks one fixed priority list top to bottom and the first item that applies wins:
 * <ol>
 *   <li>escape (low HP, no food) -> TRAVEL</li>
 *   <li>ruptura within {@value AraxxorConstants#RUPTURA_LURE_RUN_DISTANCE} tiles: run back (before anything)</li>
 *   <li>prayers: Protect from Melee, then the offensive prayer</li>
 *   <li>critical HP: eat</li>
 *   <li>enraged (real enrage animation or first "Skree!"): step-under — wait 2 tiles under him, attack on each
 *       "Skree!", back under as soon as the swing is out; eat/drink while waiting under</li>
 *   <li>dodge: Acid Ball, Acid Drip line, standing on acid</li>
 *   <li>ruptura: stand on our side, run back when it touches us</li>
 *   <li>eat / prayer potion at the configured thresholds</li>
 *   <li>araxytes: range switch + shoot the mirrorback / acidic once in range</li>
 *   <li>thrall: one up from his spawn on, re-summoned until the enrage (a cast there costs a cycle)</li>
 *   <li>between araxytes: move to his side nearest the next mirrorback / acidic (egg); in an Acid Ball fight
 *       instead hold tile 3 or 5 of his south side so the ball always rolls down the same line</li>
 *   <li><b>attack Araxxor whenever we're not attacking him</b> — after a dodge, eat, switch, anything</li>
 *   <li>anti-venom, combat potions</li>
 * </ol>
 * A step that must not be interrupted (walking the Acid Drip line, running from a ruptura) HOLDS the tick:
 * nothing below it runs, so an attack click can't cancel the walk.
 */
@Slf4j
public class AraxxorFight {

    /** What a step did with this tick. */
    private enum Result {
        /** Clicked: the tick is used. */
        CLICKED,
        /** Nothing clicked, but nothing below may run this tick either (a walk is in progress). */
        HOLD
    }

    private static final Result CLICKED = Result.CLICKED;
    private static final Result HOLD = Result.HOLD;

    // ---- Tuning ----
    private static final int CRITICAL_HP_PERCENT = 25;
    /** One eat/drink per this many ticks so a dose registers before the next. */
    private static final int SUSTAIN_COOLDOWN_TICKS = AraxxorConstants.SUSTAIN_COOLDOWN_TICKS;
    /** How far around us to look for a dodge tile. */
    private static final int SEARCH_RADIUS = 3;
    /** Acid Ball side-step: at least this many tiles off our spot (the ball is 3 wide). */
    private static final int ACID_BALL_SIDESTEP = 2;
    /** Acid Drip line: WALK this many tiles in one click (user's method); shorter lines down to the minimum. */
    private static final int DRIP_LINE_LENGTH = 6;
    private static final int DRIP_LINE_MIN = 3;
    /** Window after the Acid Drip animation in which the drip is expected (it lands ~4 ticks after). */
    private static final int DRIP_PREP_TICKS = 6;
    /** Start the drip line this many ticks after the cast — one tick before the drip lands. */
    private static final int DRIP_LINE_LEAD = 3;
    /** Enrage: wait this many tiles under him for the "Skree!". */
    private static final int ENRAGE_DEPTH = 2;
    /** Enrage: no swing seen this many ticks after the attack click -> go back under anyway. */
    private static final int ENRAGE_SWING_TIMEOUT_TICKS = 2;
    /**
     * After an attack / gear / dodge click, the game reports it a tick later (interacting, inventory, tile):
     * don't send the same click again within this many ticks (every click went out twice, 2026-12-08 22:46).
     */
    private static final int CLICK_PENDING_TICKS = 1;
    /**
     * Enrage: attack this many ticks after we SEE the "Skree!" (we see it a tick late). 1 (v1.1.1) kept us
     * under him too long: the swing and the walk back under slid into the next shout, so most cleaves caught
     * us outside on the previous cleave's pools (2026-12-08 22:25 log). The attack swings in place from under
     * him, on the tile the cleave pool lands on +2 — leave as soon as the swing is out.
     */
    private static final int ENRAGE_ATTACK_DELAY_TICKS = 0;
    /** Enrage: no shout for this many ticks -> fight normally until the next one. */
    private static final int ENRAGE_NO_SHOUT_TICKS = 8;
    /** After an anti-venom dose, don't drink another for this long unless the game warns it's wearing off. */
    private static final int VENOM_RECHECK_TICKS = 50;
    /** Ticks after a barrel drink to check that it boosted anything; if not, it's treated as empty. */
    private static final int BARREL_CHECK_TICKS = 6;
    /** After a thrall attempt, wait this long before trying again (the cast must register). */
    private static final int THRALL_RETRY_TICKS = 10;
    /** {@link VarbitID#SPELLBOOK} value of the Arceuus spellbook (0 = standard). */
    private static final int ARCEUUS_SPELLBOOK = 3;
    /** Araxyte: not moved for this many ticks = it reached its attack spot. */
    private static final int MINION_STOPPED_TICKS = 2;
    /** Extra tiles of range while the crossbow is already on (no gear flip-flop at the edge). */
    private static final int RANGE_SLACK = 2;
    /** Araxyte side: only move round him when it gets us at least this much closer to the egg/araxyte. */
    private static final int REPOSITION_MIN_GAIN = 3;
    private static final int REPOSITION_COOLDOWN_TICKS = 8;
    /** Eggs hatch clockwise, the first one south-east: start the clockwise search just above SE (-45). */
    private static final double FIRST_HATCH_FROM_DEGREES = -22.5;

    private static final Skill[] MELEE_STATS = {Skill.ATTACK, Skill.STRENGTH, Skill.DEFENCE};
    private static final Rs2Thrall[] GHOSTS_STRONGEST_FIRST = {
            Rs2Thrall.GREATER_GHOST, Rs2Thrall.SUPERIOR_GHOST, Rs2Thrall.LESSER_GHOST
    };
    /** A combat potion and the melee stats it boosts. */
    private static final Object[][] COMBAT_POTIONS = {
            {"Divine super combat potion", MELEE_STATS},
            {"Super combat potion", MELEE_STATS},
            {"Combat potion", new Skill[]{Skill.ATTACK, Skill.STRENGTH}},
            {"Divine super attack potion", new Skill[]{Skill.ATTACK}},
            {"Super attack", new Skill[]{Skill.ATTACK}},
            {"Attack potion", new Skill[]{Skill.ATTACK}},
            {"Divine super strength potion", new Skill[]{Skill.STRENGTH}},
            {"Super strength", new Skill[]{Skill.STRENGTH}},
            {"Strength potion", new Skill[]{Skill.STRENGTH}},
            {"Divine super defence potion", new Skill[]{Skill.DEFENCE}},
            {"Super defence", new Skill[]{Skill.DEFENCE}},
            {"Defence potion", new Skill[]{Skill.DEFENCE}},
    };

    private final AraxxorContext ctx;
    private final AraxxorConfig config;

    private int lastClickTick = -1;
    /** The boss the per-fight state below belongs to. */
    private NPC fightBoss;

    // prayers
    private Rs2PrayerEnum prayerPending;
    private int prayerPendingTick = -100;
    // sustain
    private int lastSustainTick = -100;
    private int lastVenomTick = -1000;
    private int barrelDrinkTick = -1;
    private int barrelBoostBefore;
    /** A barrel drink boosted nothing; cleared on the next trip (it's refilled at the bank). */
    private boolean barrelEmpty;
    // thrall
    private int lastThrallTick = -100;
    private boolean thrallWarned;
    // araxytes
    private boolean warnedNoRangeSetup;
    // acid drip line
    /** The cast the current/last line was started for (one line per drip). */
    private int dripLineCast = -100;
    private SceneTile dripLineEnd;
    private boolean dripFallback;
    /** Run was on before we switched it off for the drip line (restored afterwards). */
    private boolean restoreRun;
    // ruptura
    private NPC rupturaLockedFor;
    private boolean rupturaNorthSouth;
    private int rupturaSignX;
    private int rupturaSignY;
    // araxyte side
    private int lastRepositionTick = -100;
    // acid ball home: side 0 = south, 1 = west, 2 = north, 3 = east; sign = which of tiles 3/5 (-1 / +1)
    private int homeSide = -1;
    private int homeSign;
    // enrage cycle
    private int enrageStartTick = -1;
    private int cycleShout = -100;
    /** Tick we first saw the current shout (the attack goes out {@value #ENRAGE_ATTACK_DELAY_TICKS} later). */
    private int shoutSeenTick = -100;
    /** Tick we clicked attack on a "Skree!"; -1 once we're heading back under. */
    private int enrageAttackTick = -1;
    /** Ate on the swing tick: walk back under on the next one. */
    private boolean enrageUnderNext;
    // pending clicks
    private int lastSwitchTick = -100;
    private int lastMinionAttackTick = -100;
    private int lastBallDodgeTick = -100;
    // standing still: our tile and the tick it last changed (Rs2Player.isMoving() is a pose check that turning
    // in place also trips, and it kept us on pools: 2026-12-09 T6536-6543 on (44,41) with no step)
    private SceneTile lastSeenTile;
    private int stillSinceTick = -100;

    public AraxxorFight(AraxxorContext ctx, AraxxorConfig config) {
        this.ctx = ctx;
        this.config = config;
    }

    /** Leaving the lair: the next trip refills the barrel; drip/ruptura state is meaningless outside. */
    public void onTrip() {
        barrelEmpty = false;
        barrelDrinkTick = -1;
        resetFightState();
    }

    private void resetFightState() {
        dripLineEnd = null;
        dripFallback = false;
        rupturaLockedFor = null;
        lastSeenTile = null;
        enrageStartTick = -1;
        cycleShout = -100;
        shoutSeenTick = -100;
        enrageAttackTick = -1;
        enrageUnderNext = false;
        lastRepositionTick = -100;
        homeSide = -1;
        prayerPending = null;
    }

    /** One pass; at most one click per game tick. */
    public void tick() {
        int tick = AraxxorHelpers.tick();
        if (tick == lastClickTick) {
            return;
        }
        NPC boss = ctx.getBoss();
        if (boss != fightBoss) {
            fightBoss = boss;
            resetFightState();
        }
        Result result = boss == null ? waitForBoss(tick) : fight(tick, boss);
        if (result == CLICKED) {
            lastClickTick = tick;
        }
    }

    /** In the lair without a live boss (respawn / just entered): pre-boost and thrall only. */
    private Result waitForBoss(int tick) {
        Result r = sustain(tick);
        if (r == null) {
            r = thrall(tick);
        }
        return r != null ? r : potions(tick);
    }

    private Result fight(int tick, NPC boss) {
        SceneTile player = AraxxorHelpers.playerTile();
        SceneTile centre = ctx.getBossCentre();
        if (player == null || centre == null) {
            return null;
        }
        if (!player.equals(lastSeenTile)) {
            lastSeenTile = player;
            stillSinceTick = tick;
        }
        if (ctx.isDying()) {
            return HOLD; // death animation: no prayer flicks / potions, wait for the corpse
        }
        if (shouldEscape()) {
            log.warn("[araxxor] {}% HP and out of food — escaping", (int) Rs2Player.getHealthPercentage());
            ctx.setPhase(AraxxorContext.Phase.TRAVEL);
            return HOLD;
        }
        // A ruptura about to blow next to us beats everything: one tick late is a 49.
        Result r = ctx.isEnraged() ? null : rupturaRunBack(tick, player, centre);
        if (r == null) {
            r = prayers(tick);
        }
        if (r == null && !ctx.isEnraged() && dripLineEnd == null && onAcid(tick, player) && standingStill(tick)) {
            // A safe tile before food, always: eating on a pool just feeds the pool (2026-12-08: out of food).
            r = stepToSafeTile("standing on acid", player, centre);
        }
        if (r == null && Rs2Player.getHealthPercentage() <= CRITICAL_HP_PERCENT && hasFood()) {
            r = eat(tick, "critical HP");
        }
        if (r == null && ctx.isEnraged()) {
            r = enrage(tick, boss, player, centre);
        }
        if (r == null) {
            r = dodge(tick, player, centre);
        }
        if (r == null) {
            r = ruptura(tick, player, centre);
        }
        if (r == HOLD) {
            if (ctx.isEnraged()) {
                return HOLD; // waiting for our swing: food would delay it (enrage eats only while under him)
            }
            // Walking a drip line / away from a ruptura: no click may cancel the walk, but eating doesn't.
            Result eat = sustain(tick);
            return eat != null ? eat : HOLD;
        }
        if (r == null) {
            r = sustain(tick);
        }
        if (r == null) {
            r = araxytes(tick);
        }
        if (r == null) {
            r = thrall(tick); // one up as soon as he spawns, re-summoned all fight (user, 2026-12-08)
        }
        if (r == null) {
            r = acidBallFight() ? acidBallHome(tick, player, centre) : araxyteSide(tick, player, centre);
        }
        if (r == null) {
            r = attackBoss(tick, boss, player);
        }
        return r != null ? r : potions(tick);
    }

    // =============================================================================================
    // Prayers / escape
    // =============================================================================================

    private boolean shouldEscape() {
        int escapeAt = config.escapeHpPercent();
        return escapeAt > 0 && Rs2Player.getHealthPercentage() <= escapeAt && !hasFood();
    }

    /** Protect from Melee first, then the offensive prayer. 1-arg toggle (the 2-arg one blocks up to 10s). */
    private Result prayers(int tick) {
        if (Rs2Prayer.isOutOfPrayer()) {
            return null;
        }
        Rs2PrayerEnum missing = null;
        if (!Rs2Prayer.isPrayerActive(Rs2PrayerEnum.PROTECT_MELEE)) {
            missing = Rs2PrayerEnum.PROTECT_MELEE;
        } else {
            Rs2PrayerEnum offensive = config.offensivePrayer().getPrayer();
            if (offensive != null && !Rs2Prayer.isPrayerActive(offensive)) {
                missing = offensive;
            }
        }
        if (missing == null || (missing == prayerPending
                && tick - prayerPendingTick <= AraxxorConstants.PRAYER_PENDING_TICKS)) {
            return null;
        }
        log.info("[araxxor] prayer on: {}", missing);
        Rs2Prayer.toggle(missing);
        prayerPending = missing;
        prayerPendingTick = tick;
        return CLICKED;
    }

    // =============================================================================================
    // Enrage: step-under cycle
    // =============================================================================================

    /**
     * Step-under (the user's method, Desktop "Araxxor_step-under_cropped.mp4"): always wait
     * {@value #ENRAGE_DEPTH} tiles under him; on every "Skree!" click him (we step out and swing, the cleave
     * lands on him), and as soon as the swing is out walk back under. A 4-tick weapon then hits on every
     * cleave (they're 4 ticks apart: 2026-12-08 T381/385/389/393). Shouts are seen a tick late, so the attack
     * goes out the tick we see one. Shouts stop for a while -> he's fought normally (never idle). Ruptura
     * close: step away. Araxytes are ignored while enraged; melee gear goes back on.
     */
    private Result enrage(int tick, NPC boss, SceneTile player, SceneTile centre) {
        if (enrageStartTick < 0) {
            enrageStartTick = tick;
            log.info("[araxxor] enrage started");
            if (!Rs2Player.isRunEnabled()) {
                Rs2Player.toggleRunEnergy(true); // in and out from under him every cycle
                return CLICKED;
            }
        }
        NPC ruptura = ctx.getRuptura();
        SceneTile rupturaTile = AraxxorHelpers.npcTile(ruptura);
        if (rupturaTile != null && player.distanceTo(rupturaTile) <= AraxxorConstants.RUPTURA_DANGER_DISTANCE) {
            return stepAwayFromRuptura(player, rupturaTile, centre, player.distanceTo(rupturaTile));
        }
        if (AraxxorHelpers.needsSwitch(ctx.getMeleeSetup())) {
            if (tick - lastSwitchTick <= CLICK_PENDING_TICKS) {
                return HOLD;
            }
            log.info("[araxxor] enrage: melee gear back on");
            AraxxorHelpers.switchTo(ctx.getMeleeSetup());
            lastSwitchTick = tick;
            return CLICKED;
        }
        int shout = ctx.getCleaveTick();
        // A fresh shout is one seen within the land window; once seen, the delayed attack still goes out.
        if (shout != cycleShout && (shoutSeenTick >= shout || tick - shout <= AraxxorConstants.CLEAVE_LAND_TICKS)) {
            if (shoutSeenTick < shout) {
                shoutSeenTick = tick;
            }
            if (tick - shoutSeenTick < ENRAGE_ATTACK_DELAY_TICKS) {
                return HOLD; // stay under until the cleave has committed to his tiles
            }
            cycleShout = shout;
            enrageAttackTick = tick;
            boolean attacked = AraxxorHelpers.attack(AraxxorConstants.ARAXXOR_ID);
            if (attacked) {
                ctx.setLastAttackTick(tick);
            }
            log.info("[araxxor] enrage: Skree! (+{}) — attack from {} -> {}", tick - shout, player, attacked);
            return CLICKED;
        }
        boolean backUnder = enrageUnderNext;
        enrageUnderNext = false;
        if (enrageAttackTick >= 0) {
            // The swing can start on the click tick itself (from melee range): 4 of 8 cycles at 22:48 were
            // logged "no swing seen" and waited out the timeout because only later ticks counted.
            boolean swung = ctx.getPlayerSwingTick() >= enrageAttackTick;
            if (!swung && tick - enrageAttackTick < ENRAGE_SWING_TIMEOUT_TICKS) {
                return HOLD; // stepping out to hit him
            }
            log.info("[araxxor] enrage: {} — back under", swung ? "swing is out" : "no swing seen");
            enrageAttackTick = -1;
            backUnder = true;
            // Food delays the next attack and every bite costs a step-under hit, even right after a swing
            // (22:56 T206 swing, T208 eat -> T210 no swing): eat only below the lower enrage threshold, on the
            // swing tick (eaten while waiting under him it also cost the cycle, 22:49 T196).
            if (swung && Rs2Player.getHealthPercentage() <= config.enrageEatAtPercent() && hasFood()) {
                enrageUnderNext = true;
                return eat(tick, "enrage: eat on the swing");
            }
        }
        if (tick - Math.max(cycleShout, enrageStartTick) > ENRAGE_NO_SHOUT_TICKS) {
            return null; // no shout coming: the normal list keeps us attacking
        }
        Set<SceneTile> danger = ctx.dangerTiles(tick, AraxxorConstants.CLEAVE_LAND_TICKS);
        // Re-checked every tick against his CURRENT centre: he steps a tile on most Skrees (22:56: (42,54) ->
        // (41,50)), and a pair picked before the step can land the next attack on a pool (T217-225: stuck on
        // pooled (45,49), ~40 damage).
        if (!backUnder && AraxxorHelpers.distanceToBoss(player, centre) == 0 && !danger.contains(player)
                && landingClean(player, centre, danger)) {
            // No food (delays the Skree attack) and no thrall (the cast stalls a tick: 22:56 T193-198 lost a
            // cycle); a prayer dose is free.
            Result r = prayerPotion(tick);
            return r != null ? r : HOLD; // under him: wait for the shout
        }
        if (!backUnder && Rs2Player.isMoving() && tick - ctx.getLastMoveTick() <= 2) {
            return HOLD;
        }
        SceneTile under = underTile(player, centre, ENRAGE_DEPTH);
        if (under == null) {
            log.warn("[araxxor] enrage: no clean tile under him near {}", player);
            return null;
        }
        log.info("[araxxor] enrage: under him {} -> {}", player, under);
        AraxxorHelpers.walkTo(ctx, under);
        return CLICKED;
    }

    /**
     * A tile {@value #ENRAGE_DEPTH} deep under him (deepest first) that is clean AND whose landing tile — the
     * melee tile straight out from his nearest edge, where the attack click puts us — is clean too: venom on
     * either hurts (user, 2026-12-08). Nearby first; if nothing near us qualifies, anywhere under him, on the
     * side with the most clean space round the landing tile.
     */
    private SceneTile underTile(SceneTile player, SceneTile centre, int maxDepth) {
        Set<SceneTile> danger = ctx.dangerTiles(AraxxorHelpers.tick(), AraxxorConstants.CLEAVE_LAND_TICKS);
        Set<SceneTile> avoid = new HashSet<>(danger);
        avoid.add(player);
        Predicate<SceneTile> ok = tile -> AraxxorHelpers.distanceToBoss(tile, centre) == 0
                && depth(tile, centre) <= maxDepth && landingClean(tile, centre, danger);
        SceneTile near = AraxxorHelpers.findTile(player, SEARCH_RADIUS, avoid, ok,
                Comparator.<SceneTile>comparingInt(tile -> poolsOnPath(player, tile, danger))
                        .thenComparingInt(tile -> -depth(tile, centre))
                        .thenComparingInt(player::distanceTo));
        if (near != null) {
            return near;
        }
        SceneTile other = AraxxorHelpers.findTile(centre, AraxxorConstants.ARAXXOR_HALF_SIZE, avoid, ok,
                Comparator.<SceneTile>comparingInt(tile -> poolsOnPath(player, tile, danger))
                        .thenComparingInt(tile -> -landingSpace(tile, centre, danger))
                        .thenComparingInt(tile -> -depth(tile, centre))
                        .thenComparingInt(player::distanceTo));
        if (other != null) {
            log.info("[araxxor] enrage: no clean under/landing pair near {} — switching side to {}", player, other);
        }
        return other;
    }

    /**
     * Pools on the way from {@code from} to {@code to} (destination excluded), along the game's path shape:
     * diagonal until lined up, then straight. Walking back under through a pool cost 5 (22:56 T192).
     */
    private static int poolsOnPath(SceneTile from, SceneTile to, Set<SceneTile> danger) {
        int x = from.getX();
        int y = from.getY();
        int pools = 0;
        while (x != to.getX() || y != to.getY()) {
            x += Integer.signum(to.getX() - x);
            y += Integer.signum(to.getY() - y);
            if ((x != to.getX() || y != to.getY()) && danger.contains(new SceneTile(x, y))) {
                pools++;
            }
        }
        return pools;
    }

    /** The melee tile(s) the attack walks us to from under him: straight out of his nearest edge (both on a tie). */
    private static List<SceneTile> landingTiles(SceneTile tile, SceneTile centre) {
        int half = AraxxorConstants.ARAXXOR_HALF_SIZE;
        int dx = tile.getX() - centre.getX();
        int dy = tile.getY() - centre.getY();
        int toEdgeX = half - Math.abs(dx);
        int toEdgeY = half - Math.abs(dy);
        List<SceneTile> landing = new ArrayList<>();
        if (toEdgeX <= toEdgeY && dx != 0) {
            landing.add(new SceneTile(centre.getX() + Integer.signum(dx) * (half + 1), tile.getY()));
        }
        if (toEdgeY <= toEdgeX && dy != 0) {
            landing.add(new SceneTile(tile.getX(), centre.getY() + Integer.signum(dy) * (half + 1)));
        }
        return landing;
    }

    private static boolean landingClean(SceneTile tile, SceneTile centre, Set<SceneTile> danger) {
        List<SceneTile> landing = landingTiles(tile, centre);
        if (landing.isEmpty()) {
            return false;
        }
        for (SceneTile land : landing) {
            if (danger.contains(land) || !AraxxorHelpers.walkable(land)) {
                return false;
            }
        }
        return true;
    }

    /** Clean tiles in the 3x3 round the landing tile(s): room for the next cycles on that side. */
    private static int landingSpace(SceneTile tile, SceneTile centre, Set<SceneTile> danger) {
        int clean = 0;
        for (SceneTile land : landingTiles(tile, centre)) {
            for (int dx = -1; dx <= 1; dx++) {
                for (int dy = -1; dy <= 1; dy++) {
                    clean += danger.contains(land.offset(dx, dy)) ? 0 : 1;
                }
            }
        }
        return clean;
    }

    /** How many tiles inside his 7x7 body a tile is: 1 = the edge row, 4 = his centre. */
    private static int depth(SceneTile tile, SceneTile centre) {
        int half = AraxxorConstants.ARAXXOR_HALF_SIZE;
        int fromEdgeX = half - Math.abs(tile.getX() - centre.getX());
        int fromEdgeY = half - Math.abs(tile.getY() - centre.getY());
        return Math.min(fromEdgeX, fromEdgeY) + 1;
    }

    // =============================================================================================
    // Dodging
    // =============================================================================================

    /**
     * Acid Ball: leave its 3-wide strip. Acid Drip (the user's method): run off when he casts it, one click
     * to WALK a straight line of {@value #DRIP_LINE_LENGTH} tiles (1 tile and 1 pool a tick — running drops 2),
     * then attack from its end. Otherwise: never stand on acid / a
     * splatter warning.
     */
    private Result dodge(int tick, SceneTile player, SceneTile centre) {
        if (ctx.isAcidBallActive(tick) && ctx.getAcidBallTiles().contains(player)) {
            if (tick - lastBallDodgeTick <= CLICK_PENDING_TICKS) {
                return HOLD; // the dodge step is still landing
            }
            lastBallDodgeTick = tick;
            return dodgeAcidBall(player, centre);
        }
        int cast = ctx.getAcidDripCastTick();
        int sinceCast = tick - cast;
        boolean dripping = ctx.isAcidDripActive(tick);
        boolean dripDue = sinceCast >= DRIP_LINE_LEAD && sinceCast <= DRIP_PREP_TICKS;
        if ((dripping || dripDue) && dripLineCast != cast) {
            // One line per drip, clicked a tick BEFORE it lands (cast +3; it lands at +4).
            dripLineCast = cast;
            return startDripLine(player, centre);
        }
        if (dripLineEnd != null) {
            return walkDripLine(tick, player, centre, dripping);
        }
        boolean dripExpected = sinceCast >= 0 && sinceCast <= DRIP_PREP_TICKS;
        if (dripExpected && Rs2Player.isRunEnabled()) {
            restoreRun = true;
            log.info("[araxxor] acid drip cast — run off for the drip line");
            Rs2Player.toggleRunEnergy(false);
            return CLICKED;
        }
        if (restoreRun && !dripExpected && !dripping) {
            restoreRun = false;
            Rs2Player.toggleRunEnergy(true);
            return CLICKED;
        }
        if (ctx.dangerTiles(tick, AraxxorConstants.CLEAVE_LAND_TICKS).contains(player)) {
            return stepToSafeTile("standing on danger", player, centre); // never eat first: step off
        }
        return null;
    }

    /**
     * One walk click down the best straight line (8 directions) of clean tiles: the full
     * {@value #DRIP_LINE_LENGTH} tiles first, then the most tiles in melee range (along his side), then the
     * end nearest the next araxyte. Melee range is a preference, not a requirement: after a ruptura run-back
     * we're tiles away from him and still need a line (2026-12-08: "best 0" -> tile by tile on our own pools).
     */
    private Result startDripLine(SceneTile player, SceneTile centre) {
        Set<SceneTile> danger = ctx.dangerTiles(AraxxorHelpers.tick(), AraxxorConstants.CLEAVE_LAND_TICKS);
        SceneTile focus = nextAraxyte();
        SceneTile bestEnd = null;
        int bestLength = 0;
        int bestInMelee = -1;
        int bestFocus = Integer.MAX_VALUE;
        for (int dirX = -1; dirX <= 1; dirX++) {
            for (int dirY = -1; dirY <= 1; dirY++) {
                if (dirX == 0 && dirY == 0) {
                    continue;
                }
                int length = 0;
                int inMelee = 0;
                for (int k = 1; k <= DRIP_LINE_LENGTH; k++) {
                    SceneTile tile = player.offset(dirX * k, dirY * k);
                    if (danger.contains(tile) || AraxxorHelpers.distanceToBoss(tile, centre) < 1
                            || !AraxxorHelpers.walkable(tile)) {
                        break;
                    }
                    length = k;
                    inMelee += AraxxorHelpers.inMeleeRange(tile, centre) ? 1 : 0;
                }
                if (length == 0) {
                    continue;
                }
                SceneTile end = player.offset(dirX * length, dirY * length);
                int toFocus = focus == null ? 0 : end.distanceTo(focus);
                boolean better = length != bestLength ? length > bestLength
                        : inMelee != bestInMelee ? inMelee > bestInMelee
                        : toFocus < bestFocus;
                if (better) {
                    bestEnd = end;
                    bestLength = length;
                    bestInMelee = inMelee;
                    bestFocus = toFocus;
                }
            }
        }
        if (bestEnd == null || bestLength < DRIP_LINE_MIN) {
            log.info("[araxxor] acid drip — no straight line from {} (best {}), stepping tile by tile", player, bestLength);
            dripLineEnd = player;
            dripFallback = true;
            return HOLD;
        }
        if (Rs2Player.isRunEnabled()) {
            restoreRun = true;
            Rs2Player.toggleRunEnergy(false);
        }
        dripLineEnd = bestEnd;
        log.info("[araxxor] acid drip — walking a {}-tile line {} -> {} ({} in melee range)", bestLength, player,
                bestEnd, bestInMelee);
        AraxxorHelpers.walkTo(ctx, bestEnd);
        return CLICKED;
    }

    /**
     * Walking the line: nothing may cancel it. At its end (or stopped short) we attack straight away — no step
     * back out (user, 2026-12-09: it stood, then stepped a tile off a safe tile instead of attacking). Only
     * while it still drips do we keep stepping to fresh tiles (standing at the line's end put 5-9 ticks of
     * pool damage on us: 2026-12-09 T6494-6498, T6535-6543).
     */
    private Result walkDripLine(int tick, SceneTile player, SceneTile centre, boolean dripping) {
        if (dripFallback) {
            if (dripping) {
                return standingStill(tick) ? stepToSafeTile("acid drip", player, centre) : HOLD; // a fresh tile each step
            }
            if (tick - ctx.getAcidDripCastTick() <= DRIP_PREP_TICKS) {
                return HOLD; // not landed yet
            }
            return endDrip(tick, player, centre);
        }
        boolean arrived = player.equals(dripLineEnd) && tick - ctx.getLastMoveTick() >= 1;
        if (!arrived && !standingStill(tick)) {
            return HOLD; // walking the line (or the click hasn't moved us yet)
        }
        if (dripping) {
            return stepToSafeTile("acid drip still on us", player, centre);
        }
        log.info("[araxxor] acid drip line done at {}", player);
        return endDrip(tick, player, centre);
    }

    /** Drip over: leave the pool we may be standing on right away, then the normal list takes over. */
    private Result endDrip(int tick, SceneTile player, SceneTile centre) {
        dripLineEnd = null;
        dripFallback = false;
        return onAcid(tick, player) ? stepToSafeTile("acid drip over, on a pool", player, centre) : null;
    }

    /** Our tile hasn't changed since the last tick and no walk click is still on its way. */
    private boolean standingStill(int tick) {
        return tick - stillSinceTick >= 1 && tick - ctx.getLastMoveTick() >= 2;
    }

    /** Step at least {@value #ACID_BALL_SIDESTEP} tiles sideways off the ball's centre line. */
    private Result dodgeAcidBall(SceneTile player, SceneTile centre) {
        SceneTile out = homeDodgeTile(player, centre);
        if (out != null) {
            log.info("[araxxor] acid ball — 2 tiles out from our home tile {} -> {}", player, out);
            AraxxorHelpers.walkTo(ctx, out);
            return CLICKED;
        }
        int dirX = ctx.getAcidBallDirX();
        int dirY = ctx.getAcidBallDirY();
        SceneTile origin = ctx.getAcidBallOrigin();
        if ((dirX == 0 && dirY == 0) || (dirX != 0 && dirY != 0) || origin == null) {
            return stepToSafeTile("acid ball (diagonal)", player, centre);
        }
        int perpX = dirY != 0 ? 1 : 0;
        int perpY = dirX != 0 ? 1 : 0;
        int offset = perpX != 0 ? player.getX() - origin.getX() : player.getY() - origin.getY();
        int preferred = offset != 0 ? Integer.signum(offset) : 1;
        Set<SceneTile> danger = ctx.dangerTiles(AraxxorHelpers.tick(), AraxxorConstants.CLEAVE_LAND_TICKS);
        SceneTile best = null;
        int bestScore = Integer.MAX_VALUE;
        for (int side : new int[]{preferred, -preferred}) {
            for (int k = ACID_BALL_SIDESTEP; k <= ACID_BALL_SIDESTEP + 2; k++) {
                SceneTile tile = player.offset(perpX * side * k, perpY * side * k);
                if (danger.contains(tile) || AraxxorHelpers.distanceToBoss(tile, centre) < 1
                        || !AraxxorHelpers.walkable(tile)) {
                    continue;
                }
                int score = (AraxxorHelpers.inMeleeRange(tile, centre) ? 0 : 100) + (side == preferred ? 0 : 10) + k;
                if (score < bestScore) {
                    bestScore = score;
                    best = tile;
                }
            }
        }
        if (best == null) {
            return stepToSafeTile("acid ball", player, centre);
        }
        log.info("[araxxor] acid ball rolling ({},{}) — side-stepping {} -> {}", dirX, dirY, player, best);
        AraxxorHelpers.walkTo(ctx, best);
        return CLICKED;
    }

    /** On an acid pool or a live splatter warning (not a pending cleave: the enrage cycle owns those). */
    private boolean onAcid(int tick, SceneTile player) {
        Integer splatterUntil = ctx.getSplatterTiles().get(player);
        return ctx.getAcidPools().contains(player) || (splatterUntil != null && tick <= splatterUntil);
    }

    /** The nearest clean tile off our current one, in melee range if possible. */
    private Result stepToSafeTile(String reason, SceneTile player, SceneTile centre) {
        Set<SceneTile> danger = ctx.dangerTiles(AraxxorHelpers.tick(), AraxxorConstants.CLEAVE_LAND_TICKS);
        danger.add(player);
        SceneTile target = AraxxorHelpers.findTile(player, SEARCH_RADIUS, danger,
                tile -> AraxxorHelpers.distanceToBoss(tile, centre) >= 1,
                Comparator.<SceneTile>comparingInt(tile -> AraxxorHelpers.inMeleeRange(tile, centre) ? 0 : 1)
                        .thenComparingInt(player::distanceTo));
        if (target == null) {
            log.warn("[araxxor] {} at {} but no safe tile nearby", reason, player);
            return null;
        }
        log.info("[araxxor] {} — {} -> {}{}", reason, player, target,
                AraxxorHelpers.inMeleeRange(target, centre) ? "" : " (out of melee range)");
        AraxxorHelpers.walkTo(ctx, target);
        return CLICKED;
    }

    // =============================================================================================
    // Ruptura
    // =============================================================================================

    /**
     * Lure it under Araxxor (the user's method): on hatch pick the side of him OPPOSITE to it, once; keep
     * attacking while it comes; when it's {@value AraxxorConstants#RUPTURA_LURE_RUN_DISTANCE} tiles away run
     * {@value AraxxorConstants#RUPTURA_LURE_RUN_TILES} tiles straight back. Until it has blown we hold (an
     * attack click would walk us back into it).
     */
    private Result ruptura(int tick, SceneTile player, SceneTile centre) {
        NPC ruptura = ctx.getRuptura();
        SceneTile rupturaTile = AraxxorHelpers.npcTile(ruptura);
        if (!config.lureRuptura() || rupturaTile == null) {
            return null;
        }
        Set<SceneTile> danger = ctx.dangerTiles(tick, AraxxorConstants.CLEAVE_LAND_TICKS);
        int distance = player.distanceTo(rupturaTile);
        if (ruptura != rupturaLockedFor) {
            rupturaLockedFor = ruptura;
            int dx = rupturaTile.getX() - centre.getX();
            int dy = rupturaTile.getY() - centre.getY();
            rupturaNorthSouth = Math.abs(dy) >= Math.abs(dx);
            rupturaSignX = Integer.signum(dx);
            rupturaSignY = Integer.signum(dy);
            log.info("[araxxor] ruptura at {} (boss {}) — our side: {}", rupturaTile, centre,
                    rupturaNorthSouth ? (rupturaSignY < 0 ? "north" : "south") : (rupturaSignX < 0 ? "east" : "west"));
        }
        if (ctx.getRupturaRanFrom() == ruptura) {
            return HOLD; // ran from it: wait for the explosion
        }
        int half = AraxxorConstants.ARAXXOR_HALF_SIZE;
        // Get in position while it's still well away (and not instead of eating).
        if (distance <= AraxxorConstants.RUPTURA_DANGER_DISTANCE || Rs2Player.isMoving()
                || (Rs2Player.getHealthPercentage() <= config.eatAtPercent() && hasFood())) {
            return null;
        }
        SceneTile spot = rupturaNorthSouth
                ? new SceneTile(centre.getX() + rupturaSignX * half, centre.getY() - (rupturaSignY != 0 ? rupturaSignY : 1) * (half + 1))
                : new SceneTile(centre.getX() - (rupturaSignX != 0 ? rupturaSignX : 1) * (half + 1), centre.getY() + rupturaSignY * half);
        if (player.distanceTo(spot) <= 1) {
            return null;
        }
        if (danger.contains(spot) || !AraxxorHelpers.walkable(spot)) {
            int sideX = rupturaNorthSouth ? 0 : -(rupturaSignX != 0 ? rupturaSignX : 1);
            int sideY = rupturaNorthSouth ? -(rupturaSignY != 0 ? rupturaSignY : 1) : 0;
            spot = AraxxorHelpers.findTile(spot, half, danger,
                    tile -> AraxxorHelpers.inMeleeRange(tile, centre)
                            && (sideX == 0 || Integer.signum(tile.getX() - centre.getX()) == sideX)
                            && (sideY == 0 || Integer.signum(tile.getY() - centre.getY()) == sideY),
                    Comparator.comparingInt(player::distanceTo));
            if (spot == null || player.distanceTo(spot) <= 1) {
                return null;
            }
        }
        log.info("[araxxor] ruptura at {} — moving to our side of Araxxor {} -> {}", rupturaTile, player, spot);
        AraxxorHelpers.walkTo(ctx, spot);
        return CLICKED;
    }

    /**
     * The ruptura is {@value AraxxorConstants#RUPTURA_LURE_RUN_DISTANCE} tiles away: run
     * {@value AraxxorConstants#RUPTURA_LURE_RUN_TILES} tiles straight back, away from it and from Araxxor
     * (it comes from the south -> run north). Checked before everything else in the tick.
     */
    private Result rupturaRunBack(int tick, SceneTile player, SceneTile centre) {
        NPC ruptura = ctx.getRuptura();
        SceneTile rupturaTile = AraxxorHelpers.npcTile(ruptura);
        if (!config.lureRuptura() || rupturaTile == null || ctx.getRupturaRanFrom() == ruptura) {
            return null;
        }
        int distance = player.distanceTo(rupturaTile);
        if (distance > AraxxorConstants.RUPTURA_LURE_RUN_DISTANCE) {
            return null;
        }
        ctx.setRupturaRanFrom(ruptura);
        if (ruptura != rupturaLockedFor) {
            // Never got to pick a side (it hatched close): straight away from it.
            return stepAwayFromRuptura(player, rupturaTile, centre, distance, true);
        }
        int runX = rupturaNorthSouth ? 0 : -(rupturaSignX != 0 ? rupturaSignX : 1);
        int runY = rupturaNorthSouth ? -(rupturaSignY != 0 ? rupturaSignY : 1) : 0;
        SceneTile run = player.offset(runX * AraxxorConstants.RUPTURA_LURE_RUN_TILES,
                runY * AraxxorConstants.RUPTURA_LURE_RUN_TILES);
        if (ctx.dangerTiles(tick, AraxxorConstants.CLEAVE_LAND_TICKS).contains(run) || !AraxxorHelpers.walkable(run)
                || run.distanceTo(rupturaTile) <= distance) {
            return stepAwayFromRuptura(player, rupturaTile, centre, distance, true);
        }
        log.info("[araxxor] ruptura at {} is {} tiles away — running back {} -> {}", rupturaTile, distance, player, run);
        AraxxorHelpers.walkTo(ctx, run);
        return CLICKED;
    }

    /** Any tile at least {@value AraxxorConstants#RUPTURA_SAFE_DISTANCE} from it, in melee range if possible. */
    private Result stepAwayFromRuptura(SceneTile player, SceneTile rupturaTile, SceneTile centre, int distance) {
        return stepAwayFromRuptura(player, rupturaTile, centre, distance, false);
    }

    /** {@code now}: click even while a step is still walking (the run-back can't wait a tick). */
    private Result stepAwayFromRuptura(SceneTile player, SceneTile rupturaTile, SceneTile centre, int distance,
                                       boolean now) {
        if (!now && Rs2Player.isMoving() && AraxxorHelpers.tick() - ctx.getLastMoveTick() <= 2) {
            return HOLD; // already stepping away
        }
        Set<SceneTile> danger = ctx.dangerTiles(AraxxorHelpers.tick(), AraxxorConstants.CLEAVE_LAND_TICKS);
        SceneTile away = AraxxorHelpers.findTile(player, AraxxorConstants.RUPTURA_SAFE_DISTANCE, danger,
                tile -> tile.distanceTo(rupturaTile) >= AraxxorConstants.RUPTURA_SAFE_DISTANCE
                        && AraxxorHelpers.distanceToBoss(tile, centre) >= 1,
                Comparator.<SceneTile>comparingInt(tile -> AraxxorHelpers.inMeleeRange(tile, centre) ? 0 : 1)
                        .thenComparingInt(player::distanceTo));
        if (away == null) {
            return HOLD;
        }
        log.info("[araxxor] ruptura at {} is {} tiles away — stepping {} -> {}", rupturaTile, distance, player, away);
        AraxxorHelpers.walkTo(ctx, away);
        return CLICKED;
    }

    // =============================================================================================
    // Araxytes (range switch)
    // =============================================================================================

    /**
     * Mirrorback first, then acidic: range setup on, shoot it once it's in crossbow range with line of
     * sight (or has stopped moving — an acidic attacks from beyond our range). No target: melee gear back on.
     */
    private Result araxytes(int tick) {
        if (ctx.isAcidDripActive(tick)) {
            return null;
        }
        NPC target = araxyteTarget();
        Rs2InventorySetup wanted = target != null ? ctx.getRangeSetup() : ctx.getMeleeSetup();
        if (AraxxorHelpers.needsSwitch(wanted)) {
            if (tick - lastSwitchTick <= CLICK_PENDING_TICKS) {
                return HOLD; // the wield is still landing
            }
            log.info("[araxxor] switching to the {} setup", target != null ? "range" : "melee");
            AraxxorHelpers.switchTo(wanted);
            lastSwitchTick = tick;
            return CLICKED;
        }
        if (target == null) {
            return null;
        }
        if (AraxxorHelpers.isInteractingWith(target) || tick - lastMinionAttackTick <= CLICK_PENDING_TICKS) {
            return HOLD; // shooting it: don't attack Araxxor
        }
        int id = target == ctx.getMirrorback() ? AraxxorConstants.MIRRORBACK_ID : AraxxorConstants.ACIDIC_ID;
        boolean attacked = AraxxorHelpers.attack(id);
        if (attacked) {
            lastMinionAttackTick = tick;
        }
        log.info("[araxxor] attacking the {} -> {}", id == AraxxorConstants.MIRRORBACK_ID ? "mirrorback" : "acidic", attacked);
        return CLICKED;
    }

    private NPC araxyteTarget() {
        if (ctx.getRangeSetup() == null) {
            if (!warnedNoRangeSetup && (ctx.getMirrorback() != null || ctx.getAcidic() != null)) {
                log.warn("[araxxor] no range switch setup configured — leaving araxytes alone");
                warnedNoRangeSetup = true;
            }
            return null;
        }
        NPC live = config.killMirrorback() && alive(ctx.getMirrorback()) ? ctx.getMirrorback()
                : config.killAcidic() && alive(ctx.getAcidic()) ? ctx.getAcidic() : null;
        if (live == null) {
            return null;
        }
        if (ctx.minionStopped(live, AraxxorHelpers.tick(), MINION_STOPPED_TICKS)) {
            return live;
        }
        boolean rangeOn = !AraxxorHelpers.needsSwitch(ctx.getRangeSetup());
        int range = AraxxorConstants.RANGED_ATTACK_RANGE + (rangeOn ? RANGE_SLACK : 0);
        return AraxxorHelpers.canShootFrom(AraxxorHelpers.playerTile(), live, range) ? live : null;
    }

    /**
     * Between araxytes: stand on the side of Araxxor nearest the next mirrorback/acidic — the one walking at
     * us, else the next egg to hatch — so the crossbow reaches it the moment it's out (user, 2026-12-08).
     * Only when it gains {@value #REPOSITION_MIN_GAIN}+ tiles, at most once per
     * {@value #REPOSITION_COOLDOWN_TICKS} ticks. A ruptura egg is left to {@link #ruptura}.
     */
    private Result araxyteSide(int tick, SceneTile player, SceneTile centre) {
        if (ctx.getRangeSetup() == null || ctx.isEnraged() || ctx.getRuptura() != null
                || ctx.isAcidDripActive(tick) || ctx.isAcidBallActive(tick)
                || tick - ctx.getAcidDripCastTick() <= DRIP_PREP_TICKS
                || tick - lastRepositionTick < REPOSITION_COOLDOWN_TICKS || Rs2Player.isMoving()) {
            return null;
        }
        SceneTile focus = nextAraxyte();
        if (focus == null) {
            return null;
        }
        Set<SceneTile> danger = ctx.dangerTiles(tick, AraxxorConstants.CLEAVE_LAND_TICKS);
        SceneTile spot = AraxxorHelpers.findTile(centre, AraxxorConstants.ARAXXOR_HALF_SIZE + 1, danger,
                tile -> besideBoss(tile, centre),
                Comparator.<SceneTile>comparingInt(tile -> tile.distanceTo(focus)).thenComparingInt(player::distanceTo));
        if (spot == null || player.distanceTo(focus) - spot.distanceTo(focus) < REPOSITION_MIN_GAIN) {
            return null;
        }
        lastRepositionTick = tick;
        log.info("[araxxor] next araxyte at {} — moving to that side of Araxxor {} -> {}", focus, player, spot);
        AraxxorHelpers.walkTo(ctx, spot);
        return CLICKED;
    }

    // =============================================================================================
    // Acid Ball fight: home tiles
    // =============================================================================================

    /**
     * An Acid Ball fight: the first araxyte is an acidic (before any hatch: the next egg is green). The
     * specials follow the first egg's colour (green -> Acid Ball, red -> Acid Drip).
     */
    private boolean acidBallFight() {
        Integer first = ctx.getFirstHatchId();
        if (first != null) {
            return first == AraxxorConstants.ACIDIC_ID;
        }
        Map.Entry<SceneTile, Integer> egg = nextEgg();
        return egg != null && egg.getValue() == AraxxorConstants.EGG_GREEN_ID;
    }

    /**
     * The user's Acid Ball setup: stand on tile 3 or 5 (of 7, west to east) of his south side. The ball rolls
     * from his centre toward the nearest of 8 directions and is 3 wide (centre +-1: tiles 3-5), so from there
     * it always rolls straight south down the same line; the dodge is 2 tiles out (3 -> 1, 5 -> 7) and
     * afterwards we come back. Home tile pooled / blocked -> the other one, then the same tiles on another
     * side (nearest first). Not while enraged.
     */
    private Result acidBallHome(int tick, SceneTile player, SceneTile centre) {
        if (ctx.isEnraged() || ctx.getRuptura() != null || ctx.isAcidBallActive(tick)
                || tick - lastRepositionTick < REPOSITION_COOLDOWN_TICKS || Rs2Player.isMoving()) {
            return null;
        }
        Set<SceneTile> danger = ctx.dangerTiles(tick, AraxxorConstants.CLEAVE_LAND_TICKS);
        int[][] order = homeOrder(player, centre);
        for (int[] home : order) {
            if (homeTile(centre, home[0], home[1]).equals(player)) {
                homeSide = home[0];
                homeSign = home[1];
                return null; // on a home tile
            }
        }
        for (int[] home : order) {
            SceneTile tile = homeTile(centre, home[0], home[1]);
            if (danger.contains(tile) || !AraxxorHelpers.walkable(tile)) {
                continue;
            }
            homeSide = home[0];
            homeSign = home[1];
            lastRepositionTick = tick;
            log.info("[araxxor] acid ball fight — to home tile {} ({} side, tile {}) from {}", tile,
                    SIDE_NAMES[home[0]], home[1] < 0 ? 3 : 5, player);
            AraxxorHelpers.walkTo(ctx, tile);
            return CLICKED;
        }
        return null;
    }

    private static final String[] SIDE_NAMES = {"south", "west", "north", "east"};

    /** Our home first, then its twin on the same side, then the other sides' tiles nearest first (south first). */
    private int[][] homeOrder(SceneTile player, SceneTile centre) {
        int side = homeSide >= 0 ? homeSide : 0;
        int sign = homeSide >= 0 ? homeSign : -1;
        List<int[]> rest = new ArrayList<>();
        for (int s = 0; s < 4; s++) {
            if (s != side) {
                rest.add(new int[]{s, -1});
                rest.add(new int[]{s, 1});
            }
        }
        rest.sort(Comparator.comparingInt(h -> player.distanceTo(homeTile(centre, h[0], h[1]))));
        int[][] order = new int[2 + rest.size()][];
        order[0] = new int[]{side, sign};
        order[1] = new int[]{side, -sign};
        for (int i = 0; i < rest.size(); i++) {
            order[i + 2] = rest.get(i);
        }
        return order;
    }

    /** Tile 3 (sign -1) or 5 (sign +1) of a side: one off his centre line, in melee range. */
    private static SceneTile homeTile(SceneTile centre, int side, int sign) {
        int out = AraxxorConstants.ARAXXOR_HALF_SIZE + 1;
        switch (side) {
            case 0: return centre.offset(sign, -out);
            case 1: return centre.offset(-out, sign);
            case 2: return centre.offset(sign, out);
            default: return centre.offset(out, sign);
        }
    }

    /**
     * On a home tile (one off his centre line, in melee range): the tile 2 further out along the side —
     * out of the ball's 3-wide line whichever neighbouring direction it picks. Null if not on one / blocked.
     */
    private SceneTile homeDodgeTile(SceneTile player, SceneTile centre) {
        int out = AraxxorConstants.ARAXXOR_HALF_SIZE + 1;
        int dx = player.getX() - centre.getX();
        int dy = player.getY() - centre.getY();
        SceneTile tile;
        if (Math.abs(dy) == out && Math.abs(dx) == 1) {
            tile = player.offset(2 * dx, 0);
        } else if (Math.abs(dx) == out && Math.abs(dy) == 1) {
            tile = player.offset(0, 2 * dy);
        } else {
            return null;
        }
        return ctx.getAcidPools().contains(tile) || !AraxxorHelpers.walkable(tile) ? null : tile;
    }

    /** In melee range on one of his sides (not a diagonal corner, which can't be meleed from). */
    private static boolean besideBoss(SceneTile tile, SceneTile centre) {
        int half = AraxxorConstants.ARAXXOR_HALF_SIZE;
        int ax = Math.abs(tile.getX() - centre.getX());
        int ay = Math.abs(tile.getY() - centre.getY());
        return (ax == half + 1 && ay <= half) || (ay == half + 1 && ax <= half);
    }

    /** The live mirrorback/acidic we want dead, else the next egg if it holds one; null for a ruptura egg. */
    private SceneTile nextAraxyte() {
        SceneTile live = AraxxorHelpers.npcTile(config.killMirrorback() ? ctx.getMirrorback() : null);
        if (live == null) {
            live = AraxxorHelpers.npcTile(config.killAcidic() ? ctx.getAcidic() : null);
        }
        if (live != null) {
            return live;
        }
        Map.Entry<SceneTile, Integer> egg = nextEgg();
        if (egg == null) {
            return null;
        }
        int id = egg.getValue();
        boolean wanted = (id == AraxxorConstants.EGG_WHITE_ID && config.killMirrorback())
                || (id == AraxxorConstants.EGG_GREEN_ID && config.killAcidic());
        return wanted ? egg.getKey() : null;
    }

    /**
     * The egg that hatches next: they hatch clockwise round the lair, the first one south-east (2026-12-08:
     * SE, S, SW, W, NW, N, NE — one every 42 ticks). Null until the egg ring is known.
     */
    private Map.Entry<SceneTile, Integer> nextEgg() {
        SceneTile middle = ctx.eggRingMiddle();
        if (middle == null) {
            return null;
        }
        SceneTile last = ctx.getLastHatchTile();
        double from = last != null ? degrees(middle, last) : FIRST_HATCH_FROM_DEGREES;
        Map.Entry<SceneTile, Integer> best = null;
        double bestTurn = Double.MAX_VALUE;
        for (Map.Entry<SceneTile, Integer> egg : ctx.getEggs().entrySet()) {
            double turn = ((from - degrees(middle, egg.getKey())) % 360 + 360) % 360; // clockwise
            if (turn == 0) {
                turn = 360;
            }
            if (turn < bestTurn) {
                bestTurn = turn;
                best = egg;
            }
        }
        return best;
    }

    private static double degrees(SceneTile from, SceneTile to) {
        return Math.toDegrees(Math.atan2(to.getY() - from.getY(), to.getX() - from.getX()));
    }

    private static boolean alive(NPC npc) {
        return npc != null && Boolean.TRUE.equals(Microbot.getClientThread().invoke((Supplier<Boolean>) () -> !npc.isDead()));
    }

    // =============================================================================================
    // Attack
    // =============================================================================================

    /**
     * Not attacking Araxxor -> attack him. The only waits: a dodge step still walking (the click would cancel
     * it), the drip step-back letting him walk onto the pools, and standing on acid (handled above).
     */
    private Result attackBoss(int tick, NPC boss, SceneTile player) {
        if (AraxxorHelpers.isInteractingWith(boss) || tick < ctx.getHoldAttackUntilTick()
                || tick - ctx.getLastAttackTick() <= CLICK_PENDING_TICKS) {
            return null;
        }
        if (Rs2Player.isMoving() && tick - ctx.getLastMoveTick() <= 1) {
            return null; // let the step we just clicked land
        }
        if (AraxxorHelpers.needsSwitch(ctx.getMeleeSetup())) {
            return null; // araxytes() puts melee back on first
        }
        boolean attacked = AraxxorHelpers.attack(AraxxorConstants.ARAXXOR_ID);
        if (attacked) {
            ctx.setLastAttackTick(tick);
        }
        log.info("[araxxor] attack Araxxor from {} -> {}", player, attacked);
        return CLICKED;
    }

    // =============================================================================================
    // Thrall
    // =============================================================================================

    /**
     * Greater > Superior > Lesser ghost. Up/down comes from the chat messages (the resurrection-active varbit
     * got stuck at 1 after teleporting out, so Rs2Thrall.isActive() can't be used).
     */
    private Result thrall(int tick) {
        if (!config.summonThrall() || ctx.isEnraged() || tick - lastThrallTick < THRALL_RETRY_TICKS
                || tick <= ctx.getThrallUntilTick()
                || Microbot.getVarbitValue(VarbitID.ARCEUUS_RESURRECTION_COOLDOWN) != 0) {
            return null;
        }
        lastThrallTick = tick;
        for (Rs2Thrall ghost : GHOSTS_STRONGEST_FIRST) {
            if (ghost.hasRequirements() && Rs2Magic.hasRequiredRunes(ghost)) {
                boolean cast = Rs2Magic.cast(ghost);
                log.info("[araxxor] summoning {} -> {}", ghost, cast);
                return CLICKED;
            }
        }
        if (!thrallWarned) {
            thrallWarned = true;
            String why = Microbot.getVarbitValue(VarbitID.SPELLBOOK) != ARCEUUS_SPELLBOOK
                    ? "you're not on the Arceuus spellbook"
                    : "check the Book of the Dead, Magic level and runes";
            log.warn("[araxxor] can't summon a ghost thrall — {}", why);
            Microbot.log("Araxxor: can't summon a thrall — " + why + ".");
        }
        return null;
    }

    // =============================================================================================
    // Sustain
    // =============================================================================================

    /** Eat / prayer potion at the configured thresholds. */
    private Result sustain(int tick) {
        if (tick - lastSustainTick < SUSTAIN_COOLDOWN_TICKS) {
            return null;
        }
        if (Rs2Player.getHealthPercentage() <= config.eatAtPercent() && hasFood()) {
            return eat(tick, "eat");
        }
        return prayerPotion(tick);
    }

    /** Prayer potion at the configured threshold (potions don't delay attacks, unlike food). */
    private Result prayerPotion(int tick) {
        if (tick - lastSustainTick < SUSTAIN_COOLDOWN_TICKS) {
            return null;
        }
        if (Rs2Player.getBoostedSkillLevel(Skill.PRAYER) <= config.drinkPrayerAt() && hasPotion(Rs2Potion.getPrayerPotionsVariants())) {
            lastSustainTick = tick;
            boolean drank = Rs2Player.drinkPrayerPotionAt(config.drinkPrayerAt());
            log.info("[araxxor] prayer potion (prayer {}) -> {}", Rs2Player.getBoostedSkillLevel(Skill.PRAYER), drank);
            return CLICKED;
        }
        return null;
    }

    private Result eat(int tick, String why) {
        lastSustainTick = tick;
        boolean ate = Rs2Player.useFood();
        log.info("[araxxor] {} (hp {}%) -> {}", why, (int) Rs2Player.getHealthPercentage(), ate);
        return CLICKED;
    }

    /** Anti-venom and combat potions (chugging barrel first) — lowest priority, never over an attack. */
    private Result potions(int tick) {
        if (tick - lastSustainTick < SUSTAIN_COOLDOWN_TICKS) {
            return null;
        }
        if (needsAntiVenom(tick) && hasPotion(Rs2Potion.getAntiVenomVariants())) {
            lastSustainTick = tick;
            lastVenomTick = tick;
            ctx.setVenomRefreshPending(false);
            Rs2ItemModel potion = potion(Rs2Potion.getAntiVenomVariants());
            boolean drank = potion != null && Rs2Inventory.interact(potion, "Drink");
            log.info("[araxxor] anti-venom ({}) -> {}", potion == null ? "?" : potion.getName(), drank);
            return CLICKED;
        }
        Rs2ItemModel combat = combatPotion(tick);
        if (combat == null) {
            return null;
        }
        lastSustainTick = tick;
        boolean drank = Rs2Inventory.interact(combat, "Drink");
        if (drank && combat.getId() == AraxxorConstants.CHUGGING_BARREL_ID) {
            barrelDrinkTick = tick;
            barrelBoostBefore = meleeBoostSum();
        }
        log.info("[araxxor] combat potion ({}) -> {}", combat.getName(), drank);
        return CLICKED;
    }

    private boolean needsAntiVenom(int tick) {
        return ctx.isVenomRefreshPending()
                || (!Rs2Player.hasAntiVenomActive() && tick - lastVenomTick > VENOM_RECHECK_TICKS);
    }

    /**
     * The carried potion that re-boosts the most melee stats whose boost dropped below the configured
     * margin; a usable chugging barrel (super attack/strength/defence) wins ties. Null if none is low.
     */
    private Rs2ItemModel combatPotion(int tick) {
        int repot = config.repotBoostBelow();
        if (repot <= 0) {
            return null;
        }
        checkBarrelDrink(tick);
        Rs2ItemModel best = null;
        int bestCovered = 0;
        if (barrelUsable()) {
            bestCovered = lowStats(MELEE_STATS, repot);
            best = bestCovered > 0 ? Rs2Inventory.get(AraxxorConstants.CHUGGING_BARREL_ID) : null;
        }
        for (Object[] entry : COMBAT_POTIONS) {
            int covered = lowStats((Skill[]) entry[1], repot);
            if (covered > bestCovered) {
                Rs2ItemModel potion = potion(Arrays.asList((String) entry[0]));
                if (potion != null) {
                    best = potion;
                    bestCovered = covered;
                }
            }
        }
        return best;
    }

    private static int lowStats(Skill[] skills, int repot) {
        int low = 0;
        for (Skill skill : skills) {
            if (Rs2Player.getBoostedSkillLevel(skill) - Rs2Player.getRealSkillLevel(skill) < repot) {
                low++;
            }
        }
        return low;
    }

    private static int meleeBoostSum() {
        int sum = 0;
        for (Skill skill : MELEE_STATS) {
            sum += Rs2Player.getBoostedSkillLevel(skill);
        }
        return sum;
    }

    /** A barrel drink that raised none of the melee stats means it's out of potions. */
    private void checkBarrelDrink(int tick) {
        if (barrelDrinkTick < 0 || tick - barrelDrinkTick < BARREL_CHECK_TICKS) {
            return;
        }
        if (meleeBoostSum() <= barrelBoostBefore) {
            barrelEmpty = true;
            log.warn("[araxxor] chugging barrel boosted nothing — treating it as empty until the next trip");
        }
        barrelDrinkTick = -1;
    }

    private boolean barrelUsable() {
        return !barrelEmpty && barrelDrinkTick < 0 && Rs2Inventory.hasItem(AraxxorConstants.CHUGGING_BARREL_ID)
                && !barrelContentsEmpty();
    }

    /** True only when the server sent the barrel's contents and they're empty; unknown counts as filled. */
    private static boolean barrelContentsEmpty() {
        return Microbot.getClientThread().runOnClientThreadOptional(() -> {
            ItemContainer contents = Microbot.getClient().getItemContainer(AraxxorConstants.CHUGGING_BARREL_INV);
            return contents != null && Arrays.stream(contents.getItems())
                    .noneMatch(item -> item.getId() > 0 && item.getQuantity() > 0);
        }).orElse(false);
    }

    private static boolean hasFood() {
        return !Rs2Inventory.getInventoryFood().isEmpty();
    }

    private static boolean hasPotion(java.util.List<String> names) {
        return potion(names) != null;
    }

    /** A dosed potion whose name starts with one of {@code names} (e.g. "Extended anti-venom+(3)"). */
    private static Rs2ItemModel potion(java.util.List<String> names) {
        for (Rs2ItemModel item : Rs2Inventory.all()) {
            String name = item.getName();
            if (name == null || !name.endsWith(")")) {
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
}
