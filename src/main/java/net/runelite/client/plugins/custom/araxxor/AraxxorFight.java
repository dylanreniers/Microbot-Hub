package net.runelite.client.plugins.custom.araxxor;

import lombok.extern.slf4j.Slf4j;
import net.runelite.api.ItemContainer;
import net.runelite.api.NPC;
import net.runelite.api.Skill;
import net.runelite.api.gameval.VarPlayerID;
import net.runelite.api.gameval.VarbitID;
import net.runelite.client.plugins.custom.araxxor.constants.AraxxorConstants;
import net.runelite.client.plugins.custom.araxxor.core.AraxxorContext;
import net.runelite.client.plugins.custom.araxxor.core.AraxxorHelpers;
import net.runelite.client.plugins.custom.araxxor.core.SceneTile;
import net.runelite.client.plugins.microbot.Microbot;
import net.runelite.client.plugins.microbot.globval.enums.InterfaceTab;
import net.runelite.client.plugins.microbot.util.Rs2InventorySetup;
import net.runelite.client.plugins.microbot.util.inventory.Rs2Inventory;
import net.runelite.client.plugins.microbot.util.inventory.Rs2ItemModel;
import net.runelite.client.plugins.microbot.util.magic.Rs2Magic;
import net.runelite.client.plugins.microbot.util.magic.thralls.Rs2Thrall;
import net.runelite.client.plugins.microbot.util.misc.Rs2Potion;
import net.runelite.client.plugins.microbot.util.player.Rs2Player;
import net.runelite.client.plugins.microbot.util.prayer.Rs2Prayer;
import net.runelite.client.plugins.microbot.util.prayer.Rs2PrayerEnum;
import net.runelite.client.plugins.microbot.util.tabs.Rs2Tab;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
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
 *   <li>ruptura within {@value #RUPTURA_ESCAPE_TRIGGER} tiles: run away from it (before anything, enraged too)</li>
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
    /** Enrage: the side-step click counts as landed this many ticks after it went out. */
    private static final int ENRAGE_STEP_DONE_TICKS = 2;
    /** A walk click that hasn't moved us off our tile after this many ticks is treated as unreachable. */
    private static final int STUCK_TICKS = 3; // 2 flagged real 1-tile steps that just landed late (15:04:20)
    /** ...and its target is avoided for this long. */
    private static final int STUCK_AVOID_TICKS = 20;
    /** Ruptura blast: tiles within this distance of it are hit (49 at 2 tiles, 7 at 3; 2026-12-08 recorder). */
    private static final int RUPTURA_BLAST_RADIUS = 4; // 49 at 3 tiles on 2026-12-10 14:35:01
    /** Specials land ~21 ticks after a hatch: no araxyte repositioning in this window after one (a reposition
     *  1 tick before the drip left us with no straight line, 2026-12-10 13:47:46). */
    private static final int SPECIAL_PREP_FROM = 15;
    private static final int SPECIAL_PREP_TO = 24;
    /** Acid Ball: the ball spawns this many ticks after the cast animation... */
    private static final int ACID_BALL_ROLL_DELAY_TICKS = 2;
    /** ...and the corner dodge owns movement at most this long after the cast. */
    private static final int ACID_BALL_WINDOW_TICKS = 10;
    /** Ruptura escape: run once a live ruptura is this close (it sets itself off at 2; a click lands ~1 tick late). */
    private static final int RUPTURA_ESCAPE_TRIGGER = 4;
    /** ...keeping on to a target at least this far from it (27-49 at 2-3 tiles)... */
    private static final int RUPTURA_ESCAPE_GAP = 5;
    /** ...within this many tiles of us. */
    private static final int RUPTURA_ESCAPE_RADIUS = 5;
    /** Drip still going at the line end: extend by up to this many tiles in one click. */
    private static final int DRIP_EXTEND_TILES = 4;
    /** Araxytes: look this far around us for a clean tile in crossbow range. */
    private static final int SHOOT_SEARCH_RADIUS = 6;
    /** A step this slow is named in the slow-pass log. */
    private static final long SLOW_STEP_MS = 40;
    /** One eat/drink per this many ticks so a dose registers before the next. */
    private static final int SUSTAIN_COOLDOWN_TICKS = AraxxorConstants.SUSTAIN_COOLDOWN_TICKS;
    /** How far around us to look for a dodge tile. */
    private static final int SEARCH_RADIUS = 3;
    /** Acid Ball side-step: at least this many tiles off our spot (the ball is 3 wide). */
    private static final int ACID_BALL_SIDESTEP = 2;
    /** Acid Drip line: WALK this many tiles in one click (user's method); shorter lines down to the minimum. */
    private static final int DRIP_LINE_LENGTH = 9; // 7 ended ~2 ticks before the drip did (2026-12-10 14:10-14:12)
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
    /** POISON varp at or above this = venomed (below 0 = immunity, 1..999999 = poisoned). */
    private static final int VENOMED_VARP = 1_000_000;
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
    /** Skill levels read once at the start of each pass (one client-thread hop instead of dozens). */
    private AraxxorHelpers.Levels levels;
    /** Steps of the current pass that took {@value #SLOW_STEP_MS}+ ms, for the script's slow-pass log. */
    private final StringBuilder slowSteps = new StringBuilder();
    private long stepStartMs;
    /** Walk targets a click couldn't reach (wall in the way) -> tick until which they're avoided. */
    private final Map<SceneTile, Integer> stuckUntil = new HashMap<>();
    /** The ruptura we ran from while its blast is still to come (null otherwise), read once per pass. */
    private SceneTile blastCentre;
    /** Where the current ruptura escape runs to (null when not escaping). */
    private SceneTile escapeTarget;
    /** The boss the per-fight state below belongs to. */
    private NPC fightBoss;
    /** Flagged after any action that interrupts combat (eating, drinking, gear switch, dodge) to re-engage immediately. */
    private boolean needsReattack = true;

    // prayers
    private Rs2PrayerEnum prayerPending;
    private int prayerPendingTick = -100;
    // sustain
    private int lastSustainTick = -100;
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
    private int rupturaSpawnSide = -1;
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
    private int stepUnderSide = -1;
    // pending clicks
    private int lastSwitchTick = -100;
    private int lastMinionAttackTick = -100;
    private int lastBallDodgeTick = -100;
    private boolean acidBallDodged = false;
    /** The Acid Ball cast we last dodged. */
    private int ballDodgeCast = -100;
    private int acidBallDodgeTick = -100;
    private SceneTile lastSeenTile;
    private int stillSinceTick = -100;
    private boolean sideStepClockwise = true;
    private int enrageWalkShout = -100;
    private int enrageAttackShout = -100;
    private SceneTile enrageTargetTile = null;
    // assisted mode
    /** This pass is an assisted one (the player fights; we only dodge). */
    private boolean assisted;
    /** The player was attacking Araxxor when our dodge started: attack him again once it's done. */
    private boolean assistWasAttacking;
    /** Our splatter step is walking: attack again once we stand on a clean tile. */
    private boolean assistReattackPending;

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
        rupturaSpawnSide = -1;
        lastSeenTile = null;
        enrageStartTick = -1;
        cycleShout = -100;
        shoutSeenTick = -100;
        enrageAttackTick = -1;
        enrageUnderNext = false;
        lastRepositionTick = -100;
        homeSide = -1;
        prayerPending = null;
        needsReattack = true;
        sideStepClockwise = true;
        enrageWalkShout = -100;
        enrageAttackShout = -100;
        enrageTargetTile = null;
        stepUnderSide = -1;
        acidBallDodged = false;
        acidBallDodgeTick = -100;
        ballDodgeCast = -100;
        stuckUntil.clear();
        escapeTarget = null;
        assistWasAttacking = false;
        assistReattackPending = false;
    }

    /** One pass; at most one click per game tick. */
    public void tick() {
        assisted = false;
        slowSteps.setLength(0);
        stepStartMs = System.currentTimeMillis();
        int tick = AraxxorHelpers.tick();
        if (tick == lastClickTick) {
            return;
        }
        levels = AraxxorHelpers.levels();
        if (levels == null) {
            return;
        }
        blastCentre = rupturaBlastPending(tick) ? AraxxorHelpers.npcTile(ctx.getRuptura()) : null;
        checkStuckWalk(tick);
        step("levels");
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

    /**
     * Assisted mode: the player fights, we only dodge — at most one click per game tick:
     * <ol>
     *   <li>Acid Drip: run off, walk the drip line a tick before it lands, attack again at its end</li>
     *   <li>a splatter warning (Acid Splatter, acidic death) under us while standing still: step to the
     *       nearest clean tile, attack again once there</li>
     * </ol>
     * The re-attacks only happen if the player was attacking Araxxor when the dodge started.
     */
    public void assistTick() {
        assisted = true;
        slowSteps.setLength(0);
        int tick = AraxxorHelpers.tick();
        if (tick == lastClickTick) {
            return;
        }
        NPC boss = ctx.getBoss();
        if (boss != fightBoss) {
            fightBoss = boss;
            resetFightState();
        }
        SceneTile player = AraxxorHelpers.playerTile();
        SceneTile centre = ctx.getBossCentre();
        if (boss == null || ctx.isDying() || player == null || centre == null) {
            return;
        }
        blastCentre = rupturaBlastPending(tick) ? AraxxorHelpers.npcTile(ctx.getRuptura()) : null;
        checkStuckWalk(tick);
        Result result = assist(tick, boss, player, centre);
        if (result == CLICKED) {
            lastClickTick = tick;
        }
    }

    private Result assist(int tick, NPC boss, SceneTile player, SceneTile centre) {
        if (ctx.isEnraged()) {
            return null; // no specials once enraged
        }
        int sinceDrip = tick - ctx.getAcidDripCastTick();
        if (sinceDrip >= 0 && sinceDrip <= DRIP_LINE_LEAD && dripLineCast != ctx.getAcidDripCastTick()
                && dripLineEnd == null) {
            assistWasAttacking = AraxxorHelpers.isInteractingWith(boss); // before the run toggle / line click
        }
        Result r = acidDrip(tick, player, centre);
        if (r != null) {
            return r;
        }
        if (onSplatter(tick, player) && !Rs2Player.isMoving() && !walkPending(tick, player)) {
            assistWasAttacking = AraxxorHelpers.isInteractingWith(boss);
            r = stepToSafeTile("acid splatter", player, centre);
            if (r == CLICKED) {
                assistReattackPending = true;
            }
            return r;
        }
        if (assistReattackPending && !walkPending(tick, player) && !Rs2Player.isMoving()) {
            assistReattackPending = false;
            if (!isTileDangerous(player) && !AraxxorHelpers.isInteractingWith(boss)) {
                log.info("[araxxor] assisted: splatter dodged at {} — attacking Araxxor again", player);
                return attackAfterDodge(tick);
            }
        }
        return null;
    }

    /** A live splatter warning (gfx 2923) on the tile: acid lands there in a few ticks. */
    private boolean onSplatter(int tick, SceneTile tile) {
        Integer until = ctx.getSplatterTiles().get(tile);
        return until != null && tick <= until;
    }

    /** The steps of the last pass that took {@value #SLOW_STEP_MS}+ ms, e.g. "araxytes 120ms, potions 380ms". */
    public String slowSteps() {
        return slowSteps.toString();
    }

    /** Ends the timing of one step of the pass (named if it was slow) and starts the next. */
    private void step(String name) {
        long now = System.currentTimeMillis();
        if (now - stepStartMs >= SLOW_STEP_MS) {
            slowSteps.append(slowSteps.length() == 0 ? "" : ", ").append(name).append(' ').append(now - stepStartMs).append("ms");
        }
        stepStartMs = now;
    }

    /**
     * Movement targets to avoid: pools, splatters, a pending cleave / acid ball, plus the blast round a ruptura
     * we ran from until its hit has landed (13:49:04 and 13:50:13: a drip step and a Skree step walked us back
     * next to one, 49 each), plus tiles a walk click couldn't reach.
     */
    private Set<SceneTile> danger(int tick) {
        Set<SceneTile> danger = ctx.dangerTiles(tick, AraxxorConstants.CLEAVE_LAND_TICKS);
        if (blastCentre != null) {
            for (int dx = -RUPTURA_BLAST_RADIUS; dx <= RUPTURA_BLAST_RADIUS; dx++) {
                for (int dy = -RUPTURA_BLAST_RADIUS; dy <= RUPTURA_BLAST_RADIUS; dy++) {
                    danger.add(blastCentre.offset(dx, dy));
                }
            }
        }
        stuckUntil.forEach((tile, until) -> {
            if (tick <= until) {
                danger.add(tile);
            }
        });
        return danger;
    }

    /** A live ruptura whose hit hasn't landed yet (it lands the tick after the explode anim). */
    private boolean rupturaBlastPending(int tick) {
        if (ctx.getRuptura() == null) {
            return false; // any live ruptura, not only one we ran from: never step toward an approaching one
        }
        int explode = ctx.getRupturaExplodeTick();
        return explode < 0 || tick <= explode + 1;
    }

    /**
     * From the Acid Ball cast until the ball is gone only the corner dodge moves us: the generic "standing on
     * danger" step (the ball's band counts as danger) clicked other tiles in between, so we never got clear
     * (2026-12-10 14:07:29 and 14:07:54: 16 and 15 damage). A real pool under us still gets stepped off.
     */
    private boolean acidBallOwnsMovement(int tick, SceneTile player) {
        int cast = ctx.getAcidBallCastTick();
        if (cast <= 0 || tick - cast > ACID_BALL_WINDOW_TICKS || onAcid(tick, player)) {
            return false;
        }
        return tick - cast <= ACID_BALL_ROLL_DELAY_TICKS || ctx.isAcidBallActive(tick);
    }

    /**
     * A walk click is still on its way to a clean target: no attack click (it stops the walk) and no new
     * safe-tile pick (2026-12-10 14:36:24-53: an acidic-attack click cancelled every step off the pools, ~30 s
     * on acid, ~50 HP).
     */
    private boolean walkPending(int tick, SceneTile player) {
        SceneTile target = ctx.getLastWalkTarget();
        // Only a pool / blast at the target cancels it — not the Acid Ball's provisional band, which covered
        // the dodge corner and let an attack click stop the dodge (15:19:12, 18 damage).
        return target != null && !target.equals(player) && tick - ctx.getLastMoveTick() <= STUCK_TICKS
                && !onAcid(tick, target) && !inBlast(target);
    }

    private boolean inBlast(SceneTile tile) {
        return blastCentre != null && tile != null && tile.distanceTo(blastCentre) <= RUPTURA_BLAST_RADIUS;
    }

    /**
     * A walk click that left us on the same tile {@value #STUCK_TICKS} ticks later went to an unreachable tile —
     * the safe-tile search only checks the tile itself, not walls between tiles (13:48:44-48: three clicks to
     * (54,53) by the cave wall, ~25 damage standing on our own pool). Avoid that target for a while.
     */
    private void checkStuckWalk(int tick) {
        SceneTile target = ctx.getLastWalkTarget();
        if (target == null || tick - ctx.getLastMoveTick() < STUCK_TICKS) {
            return;
        }
        ctx.setLastWalkTarget(null);
        SceneTile from = ctx.getLastWalkFrom();
        SceneTile now = AraxxorHelpers.playerTile();
        if (now != null && now.equals(from) && !now.equals(target)) {
            stuckUntil.put(target, tick + STUCK_AVOID_TICKS);
            log.info("[araxxor] walk click to {} didn't move us off {} — avoiding that tile for {} ticks",
                    target, now, STUCK_AVOID_TICKS);
        }
    }

    private int hpPercent() {
        return levels.hpPercent();
    }

    /** In the lair without a live boss (respawn / just entered): pre-boost, thrall, prayers, and position in melee range. */
    private Result waitForBoss(int tick) {
        // 1. Protect from Melee shortly before he respawns (~22 ticks after the kill) — not for the whole wait.
        Result r = ctx.getLastKillTick() > 0 && tick - ctx.getLastKillTick() < AraxxorConstants.RESPAWN_PRAYER_TICKS
                ? null : prayers(tick);
        if (r != null) {
            return r;
        }

        // 2. Thrall: Ensure Greater Ghost is ready before boss spawns!
        r = thrall(tick);
        if (r != null) {
            return r;
        }

        // 3. Food: top HP up between kills (user, 2026-12-10) — the next fight starts with a full bar.
        if (hpPercent() < config.betweenKillsEatToPercent() && hasFood()
                && tick - lastSustainTick >= SUSTAIN_COOLDOWN_TICKS) {
            return eat(tick, "between kills: topping up");
        }

        // 4. Potions: Pre-pot combat potion (refresh if boost < 15) and anti-venom before boss spawns!
        r = preCombatPotion(tick);
        if (r != null) {
            return r;
        }

        // 5. Positioning: Stand in melee range on Araxxor's spawn edge so he cannot ranged-attack on spawn!
        SceneTile player = AraxxorHelpers.playerTile();
        SceneTile spawnCentre = ctx.getBossCentre() != null ? ctx.getBossCentre()
                : (ctx.eggRingMiddle() != null ? ctx.eggRingMiddle() : new SceneTile(42, 57));
        if (player != null && !AraxxorHelpers.besideBoss(player, spawnCentre) && !Rs2Player.isMoving()) {
            SceneTile spawnMeleeTile = spawnCentre.offset(AraxxorConstants.ARAXXOR_HALF_SIZE + 1, 0);
            Set<SceneTile> danger = danger(tick);
            if (!danger.contains(spawnMeleeTile) && AraxxorHelpers.walkable(spawnMeleeTile)) {
                log.info("[araxxor] pre-spawn: positioning at boss melee spawn tile {} -> {}", player, spawnMeleeTile);
                AraxxorHelpers.walkTo(ctx, spawnMeleeTile);
                needsReattack = true;
                return CLICKED;
            }
        }

        r = sustain(tick);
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
            log.warn("[araxxor] {}% HP and out of food — escaping", hpPercent());
            ctx.setPhase(AraxxorContext.Phase.TRAVEL);
            return HOLD;
        }
        step("tiles");
        // A ruptura about to blow next to us beats everything: one tick late is a 49.
        Result r = rupturaEscape(tick, player);
        step("ruptura escape");
        if (r == HOLD) {
            Result other = prayers(tick);
            if (other == null) {
                other = escapeSustain(tick);
            }
            return other != null ? other : HOLD;
        }
        if (r == null) {
            r = prayers(tick);
            step("prayers");
        }
        // The run-back / prayer click owns this tick, enraged too: enrage() used to send a self-heal step
        // in the same pass, walking us back to the ruptura (2026-12-10 14:09:25 hit 28, 14:12:39 hit 59).
        if (r == CLICKED) {
            return r;
        }
        // Enrage phase owns the fight completely below: cleaves happen every 4 ticks.
        // It must never be hijacked by critical-HP eating on acid or minion range switching!
        if (ctx.isEnraged()) {
            return enrage(tick, boss, player, centre);
        }

        // --- Regular phase only below ---
        if (r == null && dripLineEnd == null && isTileDangerous(player) && standingStill(tick)
                && !acidBallOwnsMovement(tick, player) && !walkPending(tick, player)) {
            // A safe tile before food, always: eating on a pool just feeds the pool (2026-12-08: out of food).
            r = stepToSafeTile("standing on danger", player, centre);
        }
        if (r == null && !isTileDangerous(player) && hpPercent() <= CRITICAL_HP_PERCENT && hasFood()) {
            r = eat(tick, "critical HP");
        }
        step("safe tile");
        if (r == null) {
            r = dodge(tick, player, centre);
            step("dodge");
        }
        if (r == null) {
            r = ruptura(tick, player, centre);
            step("ruptura");
        }
        if (r == HOLD) {
            Result eat = sustain(tick);
            return eat != null ? eat : HOLD;
        }
        if (r == null) {
            r = sustain(tick);
            step("sustain");
        }
        if (r == null) {
            r = araxytes(tick);
            step("araxytes");
        }
        if (r == null) {
            r = thrall(tick); // one up as soon as he spawns, re-summoned all fight (user, 2026-12-08)
            step("thrall");
        }
        if (r == null) {
            r = acidBallFight() ? acidBallHome(tick, player, centre) : araxyteSide(tick, player, centre);
            step("positioning");
        }
        if (r == null) {
            r = attackBoss(tick, boss, player);
            step("attack");
        }
        if (r == null) {
            r = potions(tick);
            step("potions");
        }
        return r;
    }

    // =============================================================================================
    // Prayers / escape
    // =============================================================================================

    private boolean shouldEscape() {
        int escapeAt = config.escapeHpPercent();
        return escapeAt > 0 && hpPercent() <= escapeAt && !hasFood();
    }

    /** Protect from Melee first, then the offensive prayer. 1-arg toggle (the 2-arg one blocks up to 10s). */
    private Result prayers(int tick) {
        if (Rs2Prayer.isOutOfPrayer()) {
            return null;
        }
        Rs2PrayerEnum missing = null;
        boolean on = true;
        if (!Rs2Prayer.isPrayerActive(Rs2PrayerEnum.PROTECT_MELEE)) {
            missing = Rs2PrayerEnum.PROTECT_MELEE;
        } else {
            Rs2PrayerEnum offensive = config.offensivePrayer().getPrayer();
            if (offensive != null && Rs2Prayer.isPrayerActive(offensive) != offensiveWanted()) {
                missing = offensive;
                on = !Rs2Prayer.isPrayerActive(offensive);
            }
        }
        if (missing == null || (missing == prayerPending
                && tick - prayerPendingTick <= AraxxorConstants.PRAYER_PENDING_TICKS)) {
            return null;
        }
        log.info("[araxxor] prayer {}: {}", on ? "on" : "off", missing);
        Rs2Prayer.toggle(missing);
        prayerPending = missing;
        prayerPendingTick = tick;
        return CLICKED;
    }

    /**
     * Piety only while meleeing Araxxor: it was on all fight, ~4-5 prayer doses a kill (2026-12-10), too many for
     * 5 kills an inventory. Off with the crossbow on, while walking a drip line, and before he spawns. Not
     * dropped for short breaks (a ruptura escape): each flip costs a click.
     */
    private boolean offensiveWanted() {
        return ctx.getBoss() != null && !ctx.isDying() && dripLineEnd == null
                && !AraxxorHelpers.needsSwitch(ctx.getMeleeSetup());
    }

    // =============================================================================================
    // Enrage
    // =============================================================================================

    private Result enrage(int tick, NPC boss, SceneTile player, SceneTile centre) {
        if (config.fightMethod() == AraxxorConfig.FightMethod.SIDE_STEP) {
            return sideStepEnrage(tick, boss, player, centre);
        } else {
            return stepUnderEnrage(tick, boss, player, centre);
        }
    }

    /**
     * Side-step / Circle around the boss (matching the recorded flawless kill):
     * On each "Skree!" (cleave telegraphed):
     *   1. Immediately click Walk 2-3 tiles forward along the perimeter in the clockwise circle (out of the cleave).
     *   2. Attack Araxxor immediately once the dodge step lands.
     * The cleave lands 2 ticks later on the vacated tile, dealing 0 damage while its acid pool drops behind us.
     * Between cleaves, food/potions are used safely on clean tiles.
     * Fully self-healing: if an earlier cleave caused a mistake or pool, the bot immediately dashes forward
     * along the circle to clean ground on the very next shout, wiping the slate clean.
     */
    private Result sideStepEnrage(int tick, NPC boss, SceneTile player, SceneTile centre) {
        if (enrageStartTick < 0) {
            enrageStartTick = tick;
            log.info("[araxxor] enrage started (side-step / circle mode)");
            if (!Rs2Player.isRunEnabled()) {
                Rs2Player.toggleRunEnergy(true);
                return CLICKED;
            }
        }


        // Ensure melee gear is equipped:
        if (AraxxorHelpers.needsSwitch(ctx.getMeleeSetup())) {
            if (tick - lastSwitchTick <= CLICK_PENDING_TICKS) {
                return HOLD;
            }
            log.info("[araxxor] enrage: melee gear back on");
            AraxxorHelpers.switchTo(ctx.getMeleeSetup());
            lastSwitchTick = tick;
            needsReattack = true;
            return CLICKED;
        }

        int shout = ctx.getCleaveTick();

        // SELF-HEALING: whenever a new cleave shout occurs, start a fresh dodge cycle!
        if (shout > cycleShout) {
            cycleShout = shout;
            enrageTargetTile = null; // reset for fresh cleave
        }

        // Step 1: On "Skree!", immediately step 2-3 tiles along Araxxor's perimeter in the circle!
        // This clears the 1x3 cleave line before it lands at shout + 2:
        if (cycleShout > 0 && enrageWalkShout != cycleShout) {
            SceneTile nextStep = getSafeCircleTile(player, centre);
            if (inBlast(nextStep)) {
                nextStep = null; // a cleave (~15) beats a ruptura (49)
            }
            if (nextStep != null && !nextStep.equals(player)) {
                log.info("[araxxor] enrage circle: Skree! — side-stepping cleave {} -> {}", player, nextStep);
                AraxxorHelpers.walkTo(ctx, nextStep);
                enrageWalkShout = cycleShout;
                enrageTargetTile = nextStep;
                needsReattack = true;
                return CLICKED;
            } else {
                SceneTile forced = nextCircleTile(player, centre, 2, true);
                if (forced != null && !forced.equals(player) && !inBlast(forced)) {
                    log.info("[araxxor] enrage circle: forced fallback step {} -> {}", player, forced);
                    AraxxorHelpers.walkTo(ctx, forced);
                    enrageWalkShout = cycleShout;
                    enrageTargetTile = forced;
                    needsReattack = true;
                    return CLICKED;
                }
            }
        }

        // While moving to the dodge tile on the shout tick: let the walk step start.
        // Attacking on the shout tick while still on the old tile would cancel the dodge walk!
        if (enrageTargetTile != null && !player.equals(enrageTargetTile) && tick == enrageWalkShout) {
            return HOLD;
        }

        // Food first when low. Eating doesn't stop a walk and delays the next swing anyway, so it takes the
        // attack's tick and the attack goes out on the next one. It used to be the last branch and never ran:
        // 2026-12-10 13:36 died in enrage with Araxxor on 10 HP and 16 food left.
        if (hpPercent() <= config.enrageEatAtPercent() && hasFood() && tick - lastSustainTick >= SUSTAIN_COOLDOWN_TICKS) {
            return eat(tick, "enrage circle: eat");
        }

        // A ruptura we ran from hasn't blown yet: an attack click walks us back into the blast.
        if (rupturaPending()) {
            return isTileDangerous(player) ? selfHeal(player, centre) : null;
        }

        // Step 2: attack once the dodge step has landed. Attacking while still walking cancelled the step and
        // left us on the cleave line (13:33:24: stepped (41,52)->(40,54), stopped on (41,53)).
        boolean stepDone = enrageTargetTile == null || player.equals(enrageTargetTile)
                || tick - enrageWalkShout >= ENRAGE_STEP_DONE_TICKS;
        if (cycleShout > 0 && enrageAttackShout != cycleShout && stepDone) {
            enrageTargetTile = null;
            Result r = enrageAttack(tick, boss, player, centre, "attack");
            if (r != null) {
                enrageAttackShout = cycleShout;
                return r;
            }
        }

        // Re-attack Araxxor if needsReattack was flagged (e.g. after eating between cleaves):
        if (needsReattack && stepDone && !Rs2Player.isMoving() && AraxxorHelpers.besideBossOrOuter(player, centre)) {
            Result r = enrageAttack(tick, boss, player, centre, "re-attack");
            if (r != null) {
                return r;
            }
        }

        // SELF-HEALING: if currently standing on danger or acid (e.g. from a past mistake),
        // immediately dash forward along the circle to clean ground!
        if (isTileDangerous(player)) {
            Result r = selfHeal(player, centre);
            if (r != null) {
                return r;
            }
        }

        // Currently moving along the circle: let the step finish
        if (Rs2Player.isMoving() && tick - ctx.getLastMoveTick() <= 1) {
            return HOLD;
        }

        // Sip prayer potion on clean tile between cleaves if prayer is low:
        if (!isTileDangerous(player) && levels.boosted(Skill.PRAYER) <= config.drinkPrayerAt() && hasPotion(Rs2Potion.getPrayerPotionsVariants())
                && tick - lastSustainTick >= SUSTAIN_COOLDOWN_TICKS) {
            return prayerPotion(tick);
        }

        // Between cleaves on a clean tile: ensure we are actively attacking Araxxor!
        if (!isTileDangerous(player) && AraxxorHelpers.besideBossOrOuter(player, centre) && !AraxxorHelpers.isInteractingWith(boss)) {
            return enrageAttack(tick, boss, player, centre, "attack (not interacting)");
        }

        return null;
    }

    private Result selfHeal(SceneTile player, SceneTile centre) {
        SceneTile escapeTile = getSafeCircleTile(player, centre);
        if (escapeTile == null || escapeTile.equals(player) || inBlast(escapeTile)) {
            return null;
        }
        log.info("[araxxor] enrage self-heal: stepping off danger {} -> {}", player, escapeTile);
        AraxxorHelpers.walkTo(ctx, escapeTile);
        enrageTargetTile = escapeTile;
        needsReattack = true;
        return CLICKED;
    }

    /**
     * Attack from a melee tile. From the outer ring (2 out) the Attack click walks us in, straight onto
     * whatever pool is there (13:36:13-23: almost every hit "on acid"), so walk to a clean melee tile first
     * instead. None clean: no attack this cycle (null) — standing safe beats a swing.
     */
    private Result enrageAttack(int tick, NPC boss, SceneTile player, SceneTile centre, String what) {
        if (walkPending(tick, player) && !player.equals(enrageTargetTile)) {
            return null; // a step is still walking: the attack click would stop it on the old tile
        }
        if (AraxxorHelpers.distanceToBoss(player, centre) >= 2) {
            Set<SceneTile> danger = danger(tick);
            SceneTile in = AraxxorHelpers.findTile(player, 2, danger,
                    tile -> AraxxorHelpers.besideBoss(tile, centre) && !onAcid(tick, tile),
                    Comparator.comparingInt(player::distanceTo));
            if (in == null) {
                log.info("[araxxor] enrage circle: {} skipped — no clean melee tile next to {}", what, player);
                return null;
            }
            log.info("[araxxor] enrage circle: {} — stepping in to a clean melee tile {} -> {}", what, player, in);
            AraxxorHelpers.walkTo(ctx, in);
            enrageTargetTile = in;
            needsReattack = true;
            return CLICKED;
        }
        boolean attacked = AraxxorHelpers.attack(boss);
        if (attacked) {
            ctx.setLastAttackTick(tick);
            needsReattack = false;
        }
        log.info("[araxxor] enrage circle: {} Araxxor from {} -> {}", what, player, attacked);
        return CLICKED;
    }

    /**
     * Finds the next safe, clean tile along Araxxor's perimeter in the clockwise circle.
     * Always advances forward (never reverse into previous cleaves!).
     * Tests Layer 1 (direct perimeter, distance 1). If Layer 1 ahead runs out of space / is covered in acid,
     * moves back 1 tile to Layer 2 (distance 2) to create a clean outer circle around the boss!
     */
    private SceneTile getSafeCircleTile(SceneTile player, SceneTile centre) {
        Set<SceneTile> danger = danger(AraxxorHelpers.tick());
        int currentDist = AraxxorHelpers.distanceToBoss(player, centre);

        // If player is displaced beyond Layer 2 (e.g. knocked back), recover to nearest clean perimeter tile:
        if (!AraxxorHelpers.besideBossOrOuter(player, centre)) {
            SceneTile recoveryTile = AraxxorHelpers.findTile(player, 6, danger,
                    tile -> AraxxorHelpers.besideBossOrOuter(tile, centre) && !onAcid(AraxxorHelpers.tick(), tile),
                    Comparator.comparingInt(player::distanceTo));
            if (recoveryTile != null) {
                return recoveryTile;
            }
        }

        // 1. If currently on Layer 1, try advancing along Layer 1 first:
        if (currentDist <= 1) {
            for (int step = 2; step <= 5; step++) {
                SceneTile tile = nextCircleTile(player, centre, step, true, 1);
                if (!danger.contains(tile) && !onAcid(AraxxorHelpers.tick(), tile) && AraxxorHelpers.walkable(tile)) {
                    return tile;
                }
            }
        }

        // 2. If Layer 1 ahead is blocked by acid pools (ran out of direct space around the boss)
        // OR we are already on Layer 2:
        // Move back a tile to create an outer circle around the boss (Layer 2)!
        for (int step = 2; step <= 5; step++) {
            SceneTile tile = nextCircleTile(player, centre, step, true, 2);
            if (!danger.contains(tile) && !onAcid(AraxxorHelpers.tick(), tile) && AraxxorHelpers.walkable(tile)) {
                log.info("[araxxor] enrage circle: using outer circle (Layer 2) {} -> {}", player, tile);
                return tile;
            }
        }

        // Also check stepping straight back 1 tile to Layer 2 from current position:
        SceneTile straightBack = nextCircleTile(player, centre, 0, true, 2);
        if (!danger.contains(straightBack) && !onAcid(AraxxorHelpers.tick(), straightBack) && AraxxorHelpers.walkable(straightBack)) {
            log.info("[araxxor] enrage circle: stepping straight back to Layer 2 {} -> {}", player, straightBack);
            return straightBack;
        }

        // 3. If currently on Layer 2, check if Layer 1 has cleared up ahead:
        if (currentDist == 2) {
            for (int step = 2; step <= 5; step++) {
                SceneTile tile = nextCircleTile(player, centre, step, true, 1);
                if (!danger.contains(tile) && !onAcid(AraxxorHelpers.tick(), tile) && AraxxorHelpers.walkable(tile)) {
                    log.info("[araxxor] enrage circle: stepping back into inner circle (Layer 1) {} -> {}", player, tile);
                    return tile;
                }
            }
        }

        // 4. Fallback: find any clean tile beside Araxxor or on outer ring in attack range:
        SceneTile cleanAny = AraxxorHelpers.findTile(player, 5, danger,
                tile -> AraxxorHelpers.besideBossOrOuter(tile, centre) && !onAcid(AraxxorHelpers.tick(), tile),
                Comparator.comparingInt(player::distanceTo));
        if (cleanAny != null) {
            return cleanAny;
        }

        // Ultimate fallback: 2 tiles clockwise on Layer 2 (outer ring)
        return nextCircleTile(player, centre, 2, true, 2);
    }

    private SceneTile nextCircleTile(SceneTile player, SceneTile centre, int stepSize, boolean clockwise) {
        return nextCircleTile(player, centre, stepSize, clockwise, 1);
    }

    private SceneTile nextCircleTile(SceneTile player, SceneTile centre, int stepSize, boolean clockwise, int layer) {
        int half = AraxxorConstants.ARAXXOR_HALF_SIZE;
        int cx = centre.getX();
        int cy = centre.getY();
        int px = player.getX();
        int py = player.getY();

        int dx = px - cx;
        int dy = py - cy;

        // At layer L (L=1: 1 tile away; L=2: 2 tiles away):
        int edgeOffset = half + layer; // L=1 -> 4; L=2 -> 5
        int cornerSpan = half + (layer - 1); // L=1 -> 3; L=2 -> 4
        int minX = cx - cornerSpan;
        int maxX = cx + cornerSpan;
        int minY = cy - cornerSpan;
        int maxY = cy + cornerSpan;

        int edge;
        if (dy < -half && Math.abs(dy) >= Math.abs(dx)) {
            edge = 0; // South
        } else if (dx < -half && Math.abs(dx) >= Math.abs(dy)) {
            edge = 1; // West
        } else if (dy > half && Math.abs(dy) >= Math.abs(dx)) {
            edge = 2; // North
        } else if (dx > half && Math.abs(dx) >= Math.abs(dy)) {
            edge = 3; // East
        } else if (dy < 0) {
            edge = 0;
        } else {
            edge = 2;
        }

        int step = clockwise ? stepSize : -stepSize;

        switch (edge) {
            case 0: { // South edge (Y = cy - edgeOffset)
                int nextX = px - step;
                if (nextX >= minX && nextX <= maxX) {
                    return new SceneTile(nextX, cy - edgeOffset);
                } else if (nextX < minX) {
                    int overflow = minX - nextX;
                    return new SceneTile(cx - edgeOffset, Math.min(minY + overflow - 1, maxY));
                } else {
                    int overflow = nextX - maxX;
                    return new SceneTile(cx + edgeOffset, Math.min(minY + overflow - 1, maxY));
                }
            }
            case 1: { // West edge (X = cx - edgeOffset)
                int nextY = py + step;
                if (nextY >= minY && nextY <= maxY) {
                    return new SceneTile(cx - edgeOffset, nextY);
                } else if (nextY > maxY) {
                    int overflow = nextY - maxY;
                    return new SceneTile(Math.min(minX + overflow - 1, maxX), cy + edgeOffset);
                } else {
                    int overflow = minY - nextY;
                    return new SceneTile(Math.min(minX + overflow - 1, maxX), cy - edgeOffset);
                }
            }
            case 2: { // North edge (Y = cy + edgeOffset)
                int nextX = px + step;
                if (nextX >= minX && nextX <= maxX) {
                    return new SceneTile(nextX, cy + edgeOffset);
                } else if (nextX > maxX) {
                    int overflow = nextX - maxX;
                    return new SceneTile(cx + edgeOffset, Math.max(maxY - (overflow - 1), minY));
                } else {
                    int overflow = minX - nextX;
                    return new SceneTile(cx - edgeOffset, Math.max(maxY - (overflow - 1), minY));
                }
            }
            default: { // East edge (X = cx + edgeOffset)
                int nextY = py - step;
                if (nextY >= minY && nextY <= maxY) {
                    return new SceneTile(cx + edgeOffset, nextY);
                } else if (nextY < minY) {
                    int overflow = minY - nextY;
                    return new SceneTile(Math.max(maxX - (overflow - 1), minX), cy - edgeOffset);
                } else {
                    int overflow = nextY - maxY;
                    return new SceneTile(Math.max(maxX - (overflow - 1), minX), cy + edgeOffset);
                }
            }
        }
    }

    /**
     * Step-under (Desktop "Araxxor_step-under_cropped.mp4"): always wait {@value #ENRAGE_DEPTH} tiles under
     * him; on every "Skree!" click him (we step out and swing, the cleave lands on him), and as soon as the
     * swing is out walk back under. A 4-tick weapon then hits on every cleave (they're 4 ticks apart).
     */
    private Result stepUnderEnrage(int tick, NPC boss, SceneTile player, SceneTile centre) {
        if (enrageStartTick < 0) {
            enrageStartTick = tick;
            log.info("[araxxor] enrage started");
            if (!Rs2Player.isRunEnabled()) {
                Rs2Player.toggleRunEnergy(true); // in and out from under him every cycle
                return CLICKED;
            }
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
            boolean attacked = AraxxorHelpers.attack(boss);
            if (attacked) {
                ctx.setLastAttackTick(tick);
                needsReattack = false;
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
            if (swung && hpPercent() <= config.enrageEatAtPercent() && hasFood()) {
                enrageUnderNext = true;
                return eat(tick, "enrage: eat on the swing");
            }
        }
        if (tick - Math.max(cycleShout, enrageStartTick) > ENRAGE_NO_SHOUT_TICKS) {
            return null; // no shout coming: the normal list keeps us attacking
        }
        Set<SceneTile> danger = danger(tick);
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
        Set<SceneTile> danger = danger(AraxxorHelpers.tick());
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
     * then step 1 tile back out so he follows onto the pooled line. Otherwise: never stand on acid / a
     * splatter warning.
     */
    private Result dodge(int tick, SceneTile player, SceneTile centre) {
        // Acid Ball (Venom Blast) dodge: single click to outside corner upon cast:
        int ballCast = ctx.getAcidBallCastTick();
        // One dodge per cast. The old "already dodged" flag was only reset by the walk home, which never runs
        // when we're already on the home tile — the next ball wasn't dodged at all (15:19:37, 17 damage).
        if (ballCast > 0 && tick - ballCast <= 3 && ballCast != ballDodgeCast) {
            ballDodgeCast = ballCast;
            acidBallDodged = true;
            acidBallDodgeTick = tick;
            return dodgeAcidBall(player, centre);
        }
        Result drip = acidDrip(tick, player, centre);
        if (drip != null) {
            return drip;
        }
        if (ctx.dangerTiles(tick, AraxxorConstants.CLEAVE_LAND_TICKS).contains(player)) {
            if (!acidBallOwnsMovement(tick, player) && !walkPending(tick, player)) {
                return stepToSafeTile("standing on danger", player, centre); // never eat first: step off
            }
        }
        return null;
    }

    /** Acid Drip: run off at the cast, walk the line a tick before it lands, run back on after it. */
    private Result acidDrip(int tick, SceneTile player, SceneTile centre) {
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
        return null;
    }

    private static final int[][] CARDINAL_DIRS = {{0, 1}, {0, -1}, {1, 0}, {-1, 0}};
    /**
     * Drip line directions: cardinal first; the diagonals only when no cardinal line of {@value #DRIP_LINE_MIN}+
     * exists — still far better than tile-by-tile, which cost 20-30 HP three times on 2026-12-10.
     */
    private static final int[][] LINE_DIRS = {{0, 1}, {0, -1}, {1, 0}, {-1, 0}, {1, 1}, {1, -1}, {-1, 1}, {-1, -1}};

    /**
     * One walk click down the best cardinal line along Araxxor's perimeter of clean tiles.
     * Purely cardinal (North, South, East, West) — diagonals are never used as they leave pools that cannot be absorbed.
     * Lines hugging Araxxor's cardinal body edges are strongly prioritized so that a subsequent 1-tile drag step
     * causes Araxxor to advance onto the line, absorbing and clearing all pools while dealing heavy damage to himself.
     */
    private Result startDripLine(SceneTile player, SceneTile centre) {
        Set<SceneTile> danger = danger(AraxxorHelpers.tick());
        SceneTile focus = nextAraxyte();
        SceneTile rupturaTile = AraxxorHelpers.npcTile(ctx.getRuptura());
        SceneTile bestEnd = null;
        int bestLength = 0;
        int bestInMelee = -1;
        int bestScore = Integer.MIN_VALUE;
        boolean diagonal = false;
        for (int[] dir : LINE_DIRS) {
            boolean isDiagonal = dir[0] != 0 && dir[1] != 0;
            if (isDiagonal && bestLength >= DRIP_LINE_MIN) {
                break; // a cardinal line was found; diagonals are only the fallback
            }
            int dirX = dir[0];
            int dirY = dir[1];
            int length = 0;
            int inMelee = 0;
            for (int k = 1; k <= DRIP_LINE_LENGTH; k++) {
                SceneTile tile = player.offset(dirX * k, dirY * k);
                if (danger.contains(tile) || AraxxorHelpers.distanceToBoss(tile, centre) < 1
                        || nearRuptura(tile, rupturaTile) || !AraxxorHelpers.walkable(tile)) {
                    break;
                }
                length = k;
                if (AraxxorHelpers.besideBoss(tile, centre)) {
                    inMelee += 2;
                } else if (AraxxorHelpers.inMeleeRange(tile, centre)) {
                    inMelee += 1;
                }
            }
            if (length == 0 || (bestLength >= DRIP_LINE_MIN && length < DRIP_LINE_MIN)) {
                continue; // a too-short line must never beat a usable one on melee-range score
            }
            SceneTile end = player.offset(dirX * length, dirY * length);
            int toFocus = focus == null ? 0 : end.distanceTo(focus);
            int score = (inMelee * 10) + (length * 2) - (toFocus / 5);
            if (bestLength < DRIP_LINE_MIN && length >= DRIP_LINE_MIN) {
                bestScore = Integer.MIN_VALUE; // the first usable line beats any too-short one
            }
            if (score > bestScore) {
                diagonal = isDiagonal;
                bestScore = score;
                bestEnd = end;
                bestLength = length;
                bestInMelee = inMelee;
            }
        }
        if (bestEnd == null || bestLength < DRIP_LINE_MIN) {
            log.info("[araxxor] acid drip — no line from {} (best {}), stepping tile by tile", player, bestLength);
            dripLineEnd = player;
            dripFallback = true;
            return HOLD;
        }
        if (Rs2Player.isRunEnabled()) {
            restoreRun = true;
            Rs2Player.toggleRunEnergy(false);
        }
        dripLineEnd = bestEnd;
        log.info("[araxxor] acid drip — walking a {}-tile {} line {} -> {} ({} in melee range)", bestLength,
                diagonal ? "DIAGONAL" : "cardinal", player, bestEnd, bestInMelee);
        AraxxorHelpers.walkTo(ctx, bestEnd);
        return CLICKED;
    }

    /** Walking the line: nothing may cancel it. The exact instant it finishes, attack Araxxor! */
    private Result walkDripLine(int tick, SceneTile player, SceneTile centre, boolean dripping) {
        if (dripFallback) {
            if (dripping) {
                return stepToSafeTile("acid drip fallback", player, centre);
            }
            if (tick - ctx.getAcidDripCastTick() <= DRIP_PREP_TICKS) {
                return HOLD; // not landed yet
            }
            dripLineEnd = null;
            dripFallback = false;
            needsReattack = true;
            log.info("[araxxor] acid drip fallback done — attacking Araxxor immediately!");
            return attackAfterDodge(tick);
        }
        if (Rs2Player.isMoving() || tick - ctx.getLastMoveTick() <= 1) {
            return HOLD; // walking the line (or the click hasn't moved us yet)
        }
        if (dripping) {
            SceneTile extraStep = findCleanDripContinuation(player, centre);
            if (extraStep != null) {
                log.info("[araxxor] acid drip still dripping — extending line {} -> {}", player, extraStep);
                AraxxorHelpers.walkTo(ctx, extraStep);
                dripLineEnd = extraStep;
                return CLICKED;
            }
        }
        // Drip line is finished! Attack Araxxor immediately on this very tick:
        dripLineEnd = null;
        dripFallback = false;
        needsReattack = true;
        if (restoreRun) {
            restoreRun = false;
            Rs2Player.toggleRunEnergy(true);
        }
        log.info("[araxxor] acid drip line done at {} — attacking Araxxor immediately!", player);
        return attackAfterDodge(tick);
    }

    /** Attack Araxxor straight after our dodge — in assisted mode only if the player was attacking him. */
    private Result attackAfterDodge(int tick) {
        if (assisted && !assistWasAttacking) {
            return null;
        }
        boolean attacked = AraxxorHelpers.attack(ctx.getBoss());
        if (attacked) {
            ctx.setLastAttackTick(tick);
            needsReattack = false;
        }
        return CLICKED;
    }

    /**
     * Still dripping at the line end: one click up to {@value #DRIP_EXTEND_TILES} tiles along the longest clean
     * run (cardinal first). One tile at a time took 2-3 ticks per click on a fresh pool (15:04:19-23: 4 hits).
     */
    private SceneTile findCleanDripContinuation(SceneTile player, SceneTile centre) {
        Set<SceneTile> danger = danger(AraxxorHelpers.tick());
        SceneTile best = null;
        int bestLength = 0;
        for (int[] dir : LINE_DIRS) {
            int length = 0;
            for (int k = 1; k <= DRIP_EXTEND_TILES; k++) {
                SceneTile tile = player.offset(dir[0] * k, dir[1] * k);
                if (danger.contains(tile) || AraxxorHelpers.distanceToBoss(tile, centre) < 1
                        || !AraxxorHelpers.walkable(tile)) {
                    break;
                }
                length = k;
            }
            if (length > bestLength) {
                bestLength = length;
                best = player.offset(dir[0] * length, dir[1] * length);
            }
        }
        return best;
    }

    /**
     * Step to the outside corner to dodge the Venom Blast:
     * - If on Tile 3 (or left of centre): run to Tile 1 (outside corner).
     * - If on Tile 5 (or right of centre): run to Tile 7 (outside corner).
     * - Never run across the middle!
     * - If already on Tile 1 or Tile 7: hold position, we are already outside the 3-wide blast!
     */
    private Result dodgeAcidBall(SceneTile player, SceneTile centre) {
        if (!AraxxorHelpers.besideBoss(player, centre)) {
            // Not on a side tile (e.g. his diagonal corner): the corner rule doesn't apply — step off the ball's
            // band instead (14:33:52: held still on a corner, then walked into the ball for 16).
            return stepToSafeTile("venom blast (not on a side tile)", player, centre);
        }
        int half = AraxxorConstants.ARAXXOR_HALF_SIZE; // 3
        int out = half + 1; // 4
        int dx = player.getX() - centre.getX();
        int dy = player.getY() - centre.getY();

        SceneTile outsideCorner;
        if (Math.abs(dy) >= out) { // South or North side
            if (dx <= 0) {
                outsideCorner = new SceneTile(centre.getX() - half, player.getY()); // Tile 1 (West corner)
            } else {
                outsideCorner = new SceneTile(centre.getX() + half, player.getY()); // Tile 7 (East corner)
            }
        } else { // West or East side
            if (dy <= 0) {
                outsideCorner = new SceneTile(player.getX(), centre.getY() - half); // Tile 1 (South corner)
            } else {
                outsideCorner = new SceneTile(player.getX(), centre.getY() + half); // Tile 7 (North corner)
            }
        }

        // If we are already on the outside corner: HOLD! We are already outside the 3-wide blast!
        // NEVER run across the middle!
        if (player.equals(outsideCorner)) {
            return HOLD;
        }

        log.info("[araxxor] venom blast — running outward to corner {} -> {}", player, outsideCorner);
        AraxxorHelpers.walkTo(ctx, outsideCorner);
        needsReattack = true;
        return CLICKED;
    }

    /** True if the tile has acid pools, live splatter warnings, cleave line, or acid ball. */
    private boolean isTileDangerous(SceneTile tile) {
        if (tile == null) {
            return false;
        }
        int tick = AraxxorHelpers.tick();
        return ctx.dangerTiles(tick, AraxxorConstants.CLEAVE_LAND_TICKS).contains(tile)
                || onAcid(tick, tile);
    }

    /** On an acid pool or a live splatter warning (not a pending cleave: the enrage cycle owns those). */
    private boolean onAcid(int tick, SceneTile player) {
        Integer splatterUntil = ctx.getSplatterTiles().get(player);
        return ctx.getAcidPools().contains(player) || (splatterUntil != null && tick <= splatterUntil);
    }

    /** Our tile hasn't changed since the last tick and no walk click is still on its way. */
    private boolean standingStill(int tick) {
        return (tick - stillSinceTick >= 1 && tick - ctx.getLastMoveTick() >= 2) || !Rs2Player.isMoving();
    }

    /** The nearest clean tile off our current one, in melee range if possible (cardinal edge preferred). */
    private Result stepToSafeTile(String reason, SceneTile player, SceneTile centre) {
        Set<SceneTile> danger = danger(AraxxorHelpers.tick());
        danger.add(player);
        NPC minion = ctx.isEnraged() || assisted ? null : shootableMinion();
        SceneTile target = AraxxorHelpers.findTile(player, SEARCH_RADIUS, danger,
                tile -> AraxxorHelpers.distanceToBoss(tile, centre) >= 1,
                Comparator.<SceneTile>comparingInt(tile -> minion == null
                                || AraxxorHelpers.canShootFrom(tile, minion, AraxxorConstants.RANGED_ATTACK_RANGE) ? 0 : 1)
                        .thenComparingInt(tile -> poolsOnPath(player, tile, danger))
                        .thenComparingInt(tile -> AraxxorHelpers.besideBoss(tile, centre) ? 0 : 1)
                        .thenComparingInt(tile -> AraxxorHelpers.inMeleeRange(tile, centre) ? 0 : 1)
                        .thenComparingInt(player::distanceTo));
        if (target == null) {
            log.warn("[araxxor] {} at {} but no safe tile nearby", reason, player);
            return null;
        }
        log.info("[araxxor] {} — {} -> {}{}", reason, player, target,
                AraxxorHelpers.besideBoss(target, centre) ? " (melee edge)" : " (out of melee range)");
        AraxxorHelpers.walkTo(ctx, target);
        needsReattack = true;
        return CLICKED;
    }

    // =============================================================================================
    // Ruptura
    // =============================================================================================

    /**
     * Ruptura (exploding spider) positioning:
     * - We must NOT stand on the same side of the boss as Ruptura spawns/stands.
     * - If we are on any other side, standing between the 2nd and 6th tile along that edge is fine!
     *   We do NOT need to run to the opposite side of the boss.
     * - Only if we are on the SAME side as Ruptura (or not on an inner edge), step to the closest clean
     *   inner edge tile on an allowed side.
     */
    private Result ruptura(int tick, SceneTile player, SceneTile centre) {
        NPC ruptura = ctx.getRuptura();
        SceneTile rupturaTile = AraxxorHelpers.npcTile(ruptura);
        if (!config.lureRuptura() || rupturaTile == null) {
            return null;
        }
        if (ctx.getRupturaRanFrom() == ruptura) {
            return HOLD; // already stepped back for the explosion, wait for it to detonate
        }

        if (ruptura != rupturaLockedFor) {
            rupturaLockedFor = ruptura;
            rupturaSpawnSide = AraxxorHelpers.getBossSide(rupturaTile, centre);
            log.info("[araxxor] ruptura spawned on side: {}", sideName(rupturaSpawnSide));
        }

        int rupturaSide = rupturaSpawnSide != -1 ? rupturaSpawnSide : AraxxorHelpers.getBossSide(rupturaTile, centre);
        int playerSide = AraxxorHelpers.getBossSide(player, centre);

        // If we are NOT on the same side as ruptura, AND we are on an inner edge (2nd to 6th tile), AND not on danger:
        // We are completely fine! DO NOT RUN! Keep attacking Araxxor!
        if (playerSide != rupturaSide && AraxxorHelpers.isInnerBossEdge(player, centre) && !isTileDangerous(player)) {
            return null;
        }

        // If we ARE on the same side as ruptura, or not on an inner edge:
        // Move to the closest clean inner edge tile on a side different from ruptura:
        Set<SceneTile> danger = danger(tick);
        SceneTile target = AraxxorHelpers.findClosestInnerBossEdge(player, centre, danger, rupturaSide);
        if (target != null && !target.equals(player)) {
            log.info("[araxxor] ruptura on side {} — positioning on inner boss edge (not on same side) {} -> {}",
                    sideName(rupturaSide), player, target);
            AraxxorHelpers.walkTo(ctx, target);
            needsReattack = true;
            return CLICKED;
        }
        return null;
    }

    /**
     * Ruptura escape — beats everything, enraged or not (user, 2026-12-10, after a third enrage death to a
     * blast). Once a live ruptura that hasn't blown is within {@value #RUPTURA_ESCAPE_TRIGGER} tiles, run to the
     * nearby tile farthest from it (up to {@value #RUPTURA_ESCAPE_GAP}), away from it — a pool or cleave tile
     * only loses a tie. Until its hit has landed nothing else moves us: no Skree step, self-heal, drip line or
     * attack (each of those walked us back into it: 14:09:25 hit 28, 14:12:39 hit 59, 14:23:08 hit 27 + death).
     * It follows us, so if it closes in again we run again. HOLD lets prayers, run and food through.
     */
    private Result rupturaEscape(int tick, SceneTile player) {
        NPC ruptura = ctx.getRuptura();
        SceneTile rt = ruptura == null || !rupturaBlastPending(tick) ? null : AraxxorHelpers.npcTile(ruptura);
        if (rt == null) {
            escapeTarget = null;
            return null;
        }
        int distance = player.distanceTo(rt);
        if (distance > RUPTURA_ESCAPE_TRIGGER) {
            if (escapeTarget != null && distance > RUPTURA_ESCAPE_TRIGGER + 2) {
                escapeTarget = null; // well clear: fight on (attacks stay paused via rupturaPending())
            }
            return escapeTarget != null ? HOLD : null;
        }
        boolean onTheWay = escapeTarget != null && !player.equals(escapeTarget)
                && escapeTarget.distanceTo(rt) >= RUPTURA_ESCAPE_GAP - 1
                && tick - ctx.getLastMoveTick() <= STUCK_TICKS;
        if (onTheWay || (escapeTarget != null && tick - ctx.getLastMoveTick() <= CLICK_PENDING_TICKS)) {
            return HOLD;
        }
        Set<SceneTile> danger = danger(tick);
        int px = player.getX();
        int py = player.getY();
        SceneTile run = AraxxorHelpers.findTile(player, RUPTURA_ESCAPE_RADIUS, Collections.emptySet(),
                tile -> tile.distanceTo(rt) > distance
                        // away from it, never past it
                        && (tile.getX() - px) * (px - rt.getX()) + (tile.getY() - py) * (py - rt.getY()) >= 0
                        && !isStuck(tick, tile),
                // Far enough first, then next to Araxxor: out of melee range his ranged attack goes through
                // Protect from Melee (9-tile escapes cost 19 and 22, 15:20:24 / 15:27:57). Then farthest.
                Comparator.<SceneTile>comparingInt(tile -> tile.distanceTo(rt) >= RUPTURA_ESCAPE_GAP ? 0 : 1)
                        .thenComparingInt(tile -> AraxxorHelpers.besideBoss(tile, ctx.getBossCentre()) ? 0 : 1)
                        .thenComparingInt(tile -> -tile.distanceTo(rt))
                        .thenComparingInt(tile -> danger.contains(tile) ? 1 : 0)
                        .thenComparingInt(player::distanceTo));
        if (run == null) {
            log.warn("[araxxor] ruptura {} tiles away at {} and nowhere to run from {}", distance, rt, player);
            return null;
        }
        ctx.setRupturaRanFrom(ruptura);
        escapeTarget = run;
        log.info("[araxxor] ruptura escape: it's {} tiles away at {} — running {} -> {} ({} from it{})", distance, rt,
                player, run, run.distanceTo(rt), danger.contains(run) ? ", onto a pool" : "");
        AraxxorHelpers.walkTo(ctx, run);
        needsReattack = true;
        return CLICKED;
    }

    /** While escaping a ruptura: run on (2 tiles a tick; it walks 1), then food — neither stops the walk. */
    private Result escapeSustain(int tick) {
        if (!Rs2Player.isRunEnabled()) {
            log.info("[araxxor] ruptura escape: run on");
            Rs2Player.toggleRunEnergy(true);
            return CLICKED;
        }
        int eatAt = ctx.isEnraged() ? config.enrageEatAtPercent() : config.eatAtPercent();
        if (hpPercent() <= eatAt && hasFood() && tick - lastSustainTick >= SUSTAIN_COOLDOWN_TICKS) {
            return eat(tick, "ruptura escape: eat while running");
        }
        return null;
    }

    private boolean isStuck(int tick, SceneTile tile) {
        Integer until = stuckUntil.get(tile);
        return until != null && tick <= until;
    }

    /** We ran from a ruptura that hasn't blown yet: don't attack (the click walks us back into the blast). */
    private boolean rupturaPending() {
        NPC ruptura = ctx.getRuptura();
        return ruptura != null && ctx.getRupturaRanFrom() == ruptura;
    }

    /** Within 2 tiles of a live ruptura (a drip line through it walks us into the explosion). */
    private boolean nearRuptura(SceneTile tile, SceneTile rupturaTile) {
        return rupturaTile != null && tile.distanceTo(rupturaTile) <= 2;
    }

    private static String sideName(int side) {
        switch (side) {
            case 0: return "south";
            case 1: return "west";
            case 2: return "north";
            case 3: return "east";
            default: return "unknown";
        }
    }

    // =============================================================================================
    // Araxytes (range switch)
    // =============================================================================================

    /**
     * Mirrorback first, then acidic: range setup on, shoot it once it's in crossbow range with line of
     * sight (or has stopped moving — an acidic attacks from beyond our range). No target: melee gear back on.
     */
    private Result araxytes(int tick) {
        if (ctx.isAcidDripActive(tick) || ctx.isEnraged()) {
            return null;
        }
        NPC live = config.killMirrorback() && alive(ctx.getMirrorback()) ? ctx.getMirrorback()
                : config.killAcidic() && alive(ctx.getAcidic()) ? ctx.getAcidic() : null;
        Rs2InventorySetup wanted = live != null ? ctx.getRangeSetup() : ctx.getMeleeSetup();
        if (AraxxorHelpers.needsSwitch(wanted)) {
            if (tick - lastSwitchTick <= CLICK_PENDING_TICKS) {
                return HOLD; // the wield is still landing
            }
            log.info("[araxxor] switching to the {} setup", live != null ? "range" : "melee");
            AraxxorHelpers.switchTo(wanted);
            lastSwitchTick = tick;
            if (live == null) {
                needsReattack = true; // melee gear back on -> re-engage Araxxor
            }
            return CLICKED;
        }
        if (live == null) {
            return null;
        }
        if (ctx.getRangeSetup() == null) {
            araxyteTarget(live); // warns once
            return null;
        }
        SceneTile player = AraxxorHelpers.playerTile();
        if (player == null || tick - lastMinionAttackTick <= CLICK_PENDING_TICKS || walkPending(tick, player)) {
            return HOLD; // the attack / step is still landing
        }
        String name = live == ctx.getMirrorback() ? "mirrorback" : "acidic";
        boolean clean = !isTileDangerous(player);
        if (AraxxorHelpers.isInteractingWith(live) && clean) {
            return HOLD; // shooting it from a clean tile: don't attack anything else
        }
        // Shoot only from a clean tile that already reaches it. An attack from out of range walks us to it —
        // 15:07:27: from the end of a drip line, back along the whole line of pools, and the safe-tile steps
        // kept being pulled back onto it until we died. Step to a clean tile in range first, then shoot.
        if (!clean || !AraxxorHelpers.canShootFrom(player, live, AraxxorConstants.RANGED_ATTACK_RANGE)) {
            SceneTile spot = shootingTile(tick, player, live);
            if (spot != null) {
                log.info("[araxxor] {}: stepping to a clean tile in crossbow range {} -> {}", name, player, spot);
                AraxxorHelpers.walkTo(ctx, spot);
                return CLICKED;
            }
            if (!clean) {
                return stepToSafeTile("on acid with a " + name + " out", player, ctx.getBossCentre());
            }
            return HOLD; // out of reach from every clean tile near us: wait for it to come closer
        }
        NPC target = live;
        int id = target == ctx.getMirrorback() ? AraxxorConstants.MIRRORBACK_ID : AraxxorConstants.ACIDIC_ID;
        boolean attacked = AraxxorHelpers.attack(target);
        if (attacked) {
            lastMinionAttackTick = tick;
        }
        log.info("[araxxor] attacking the {} -> {}", id == AraxxorConstants.MIRRORBACK_ID ? "mirrorback" : "acidic", attacked);
        return CLICKED;
    }

    /**
     * The clean tile near us (out from under Araxxor) from which the crossbow reaches {@code minion} with line
     * of sight: fewest pools on the way there first, then nearest.
     */
    private SceneTile shootingTile(int tick, SceneTile player, NPC minion) {
        SceneTile centre = ctx.getBossCentre();
        Set<SceneTile> danger = danger(tick);
        return AraxxorHelpers.findTile(player, SHOOT_SEARCH_RADIUS, danger,
                tile -> !onAcid(tick, tile) && (centre == null || AraxxorHelpers.distanceToBoss(tile, centre) >= 1)
                        && AraxxorHelpers.canShootFrom(tile, minion, AraxxorConstants.RANGED_ATTACK_RANGE),
                // Next to Araxxor first: out of melee range his ranged attack goes through Protect from Melee
                // (shooting from (43,50) and (33,53) cost 17 and 20, 15:18:31 / 15:27:01).
                Comparator.<SceneTile>comparingInt(tile -> AraxxorHelpers.besideBoss(tile, centre) ? 0 : 1)
                        .thenComparingInt(tile -> poolsOnPath(player, tile, danger))
                        .thenComparingInt(player::distanceTo));
    }

    /** The mirrorback/acidic we'd shoot now (range setup configured), or null. */
    private NPC shootableMinion() {
        if (ctx.getRangeSetup() == null) {
            return null;
        }
        return config.killMirrorback() && alive(ctx.getMirrorback()) ? ctx.getMirrorback()
                : config.killAcidic() && alive(ctx.getAcidic()) ? ctx.getAcidic() : null;
    }

    private NPC araxyteTarget(NPC live) {
        if (ctx.getRangeSetup() == null) {
            if (!warnedNoRangeSetup && (ctx.getMirrorback() != null || ctx.getAcidic() != null)) {
                log.warn("[araxxor] no range switch setup configured — leaving araxytes alone");
                warnedNoRangeSetup = true;
            }
            return null;
        }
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
        int sinceHatch = tick - ctx.getLastHatchTick();
        if (sinceHatch >= SPECIAL_PREP_FROM && sinceHatch <= SPECIAL_PREP_TO) {
            return null; // a special is due: stay where a drip line / ball dodge can start from
        }
        // If we are already beside the boss in melee range, NEVER micro-position or twitch-move!
        if (AraxxorHelpers.besideBoss(player, centre)) {
            return null;
        }
        SceneTile focus = nextAraxyte();
        if (focus == null) {
            return null;
        }
        Set<SceneTile> danger = danger(tick);
        SceneTile spot = AraxxorHelpers.findTile(centre, AraxxorConstants.ARAXXOR_HALF_SIZE + 1, danger,
                tile -> AraxxorHelpers.besideBoss(tile, centre),
                Comparator.<SceneTile>comparingInt(tile -> tile.distanceTo(focus)).thenComparingInt(player::distanceTo));
        if (spot == null || player.distanceTo(focus) - spot.distanceTo(focus) < REPOSITION_MIN_GAIN) {
            return null;
        }
        lastRepositionTick = tick;
        log.info("[araxxor] next araxyte at {} — moving to that side of Araxxor {} -> {}", focus, player, spot);
        AraxxorHelpers.walkTo(ctx, spot);
        needsReattack = true;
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
     * Venom Blast rotation setup:
     * - We stay on the South side of the boss (near the middle).
     * - Every 6 regular attacks, Araxxor does the Venom Blast.
     * - By the 6th attack (regular attack count >= 4), we ensure we are on Tile 3 or Tile 5.
     * - After the venom blast has been shot, we immediately return from Tile 1/7 back to Tile 3/5.
     */
    private Result acidBallHome(int tick, SceneTile player, SceneTile centre) {
        if (ctx.isEnraged() || ctx.getRuptura() != null || Rs2Player.isMoving()) {
            return null;
        }

        // Lock onto South side (0) by default, or current side:
        if (homeSide < 0) {
            homeSide = 0; // Default to South side
        }

        SceneTile tile3 = homeTile(centre, homeSide, -1);
        SceneTile tile5 = homeTile(centre, homeSide, 1);

        // If we are already on Tile 3 or Tile 5, perfect!
        if (player.equals(tile3) || player.equals(tile5)) {
            return null;
        }

        // Return step: After the venom blast was shot and we dodged to the corner:
        if (acidBallDodged && acidBallDodgeTick > 0 && tick >= acidBallDodgeTick + 2
                && tick - ctx.getAcidBallCastTick() > ACID_BALL_ROLL_DELAY_TICKS && !ctx.isAcidBallActive(tick)) {
            acidBallDodged = false; // the ball is gone: walking home earlier walked into it

            int dx = player.getX() - centre.getX();
            int dy = player.getY() - centre.getY();
            SceneTile returnHome;
            if (homeSide == 0 || homeSide == 2) { // South or North
                returnHome = dx <= 0 ? tile3 : tile5;
            } else { // West or East
                returnHome = dy <= 0 ? tile3 : tile5;
            }

            log.info("[araxxor] venom blast passed — returning from corner to home tile {} -> {}", player, returnHome);
            AraxxorHelpers.walkTo(ctx, returnHome);
            needsReattack = true;
            return CLICKED;
        }

        // Pre-positioning: By the 6th attack (regular attack count >= 4):
        // Position onto Tile 3 or Tile 5 of our chosen side (South):
        if (ctx.getRegularAttackCount() >= 4) {
            Set<SceneTile> danger = danger(tick);
            List<SceneTile> options = new ArrayList<>(List.of(tile3, tile5));
            options.sort(Comparator.comparingInt(player::distanceTo));

            for (SceneTile target : options) {
                if (!danger.contains(target) && !onAcid(tick, target) && AraxxorHelpers.walkable(target)) {
                    log.info("[araxxor] approaching 6th attack — pre-positioning to home tile {} ({} side) from {}",
                            target, SIDE_NAMES[homeSide], player);
                    AraxxorHelpers.walkTo(ctx, target);
                    needsReattack = true;
                    return CLICKED;
                }
            }
        }

        return null;
    }

    private static final String[] SIDE_NAMES = {"south", "west", "north", "east"};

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

    /** In melee range on one of his sides (not a diagonal corner, which can't be meleed from). */
    private static boolean besideBoss(SceneTile tile, SceneTile centre) {
        return AraxxorHelpers.besideBoss(tile, centre);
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

    private Map.Entry<SceneTile, Integer> nextEgg() {
        return ctx.nextEgg();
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
        if (boss == null) {
            return null;
        }
        if (AraxxorHelpers.needsSwitch(ctx.getMeleeSetup())) {
            return null; // araxytes() puts melee back on first
        }
        if (tick == ctx.getLastAttackTick()) {
            return null;
        }

        // If we are actively walking a drip line, a step, or running from ruptura, let the walk complete:
        if (dripLineEnd != null || rupturaPending() || walkPending(tick, player)) {
            return null;
        }

        boolean inMelee = AraxxorHelpers.besideBoss(player, ctx.getBossCentre());
        boolean interacting = AraxxorHelpers.isInteractingWith(boss);

        // We attack if:
        // 1. needsReattack was flagged (after eating, drinking, gear switch, drip, or completing a dodge)
        // 2. We are not interacting with Araxxor
        // 3. We are out of melee range and standing still
        boolean shouldAttack = needsReattack || !interacting || (!inMelee && !Rs2Player.isMoving());
        if (!shouldAttack) {
            return null;
        }

        boolean attacked = AraxxorHelpers.attack(boss);
        if (attacked) {
            ctx.setLastAttackTick(tick);
            needsReattack = false;
        }
        log.info("[araxxor] attack Araxxor from {} (inMelee={}, interacting={}, reattack={}) -> {}",
                player, inMelee, interacting, needsReattack, attacked);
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
                if (cast) {
                    Rs2Tab.switchTo(InterfaceTab.INVENTORY);
                    needsReattack = true;
                }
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

    /** Eat / prayer potion at the configured thresholds (never on dangerous tiles). */
    private Result sustain(int tick) {
        if (tick - lastSustainTick < SUSTAIN_COOLDOWN_TICKS) {
            return null;
        }
        SceneTile player = AraxxorHelpers.playerTile();
        // NEVER eat on a dangerous tile! Must step off to a clean tile first!
        if (isTileDangerous(player)) {
            return null;
        }
        if (hpPercent() <= config.eatAtPercent() && hasFood()) {
            return eat(tick, "eat");
        }
        return prayerPotion(tick);
    }

    /** Prayer potion at the configured threshold (potions don't delay attacks, unlike food). */
    private Result prayerPotion(int tick) {
        if (tick - lastSustainTick < SUSTAIN_COOLDOWN_TICKS) {
            return null;
        }
        SceneTile player = AraxxorHelpers.playerTile();
        if (isTileDangerous(player)) {
            return null;
        }
        if (levels.boosted(Skill.PRAYER) <= config.drinkPrayerAt()) {
            Rs2ItemModel pot = potion(Rs2Potion.getPrayerPotionsVariants());
            if (pot != null) {
                lastSustainTick = tick;
                boolean drank = AraxxorHelpers.quickUseItem(pot, "Drink");
                if (drank) {
                    needsReattack = true;
                }
                log.info("[araxxor] prayer potion (prayer {}) -> {}", levels.boosted(Skill.PRAYER), drank);
                return CLICKED;
            }
        }
        return null;
    }

    private Result eat(int tick, String why) {
        lastSustainTick = tick;
        List<Rs2ItemModel> foods = Rs2Inventory.getInventoryFood();
        boolean ate = false;
        if (!foods.isEmpty()) {
            Rs2ItemModel food = foods.get(0);
            ate = AraxxorHelpers.quickUseItem(food, "Eat") || AraxxorHelpers.quickUseItem(food, "Drink");
        }
        if (ate) {
            needsReattack = true;
        }
        log.info("[araxxor] {} (hp {}%) -> {}", why, hpPercent(), ate);
        return CLICKED;
    }

    /** Anti-venom and combat potions (chugging barrel first) — lowest priority, never over an attack. */
    private Result potions(int tick) {
        if (tick - lastSustainTick < SUSTAIN_COOLDOWN_TICKS) {
            return null;
        }
        if (needsAntiVenom(tick) && hasPotion(Rs2Potion.getAntiVenomVariants())) {
            lastSustainTick = tick;
            ctx.setLastVenomTick(tick);
            ctx.setVenomRefreshPending(false);
            Rs2ItemModel potion = potion(Rs2Potion.getAntiVenomVariants());
            boolean drank = potion != null && AraxxorHelpers.quickUseItem(potion, "Drink");
            if (drank) {
                needsReattack = true;
            }
            log.info("[araxxor] anti-venom ({}) -> {}", potion == null ? "?" : potion.getName(), drank);
            return CLICKED;
        }
        Rs2ItemModel combat = combatPotion(tick);
        if (combat == null) {
            return null;
        }
        lastSustainTick = tick;
        boolean drank = AraxxorHelpers.quickUseItem(combat, "Drink");
        if (drank) {
            needsReattack = true;
            if (combat.getId() == AraxxorConstants.CHUGGING_BARREL_ID) {
                barrelDrinkTick = tick;
                barrelBoostBefore = meleeBoostSum();
            }
        }
        log.info("[araxxor] combat potion ({}) -> {}", combat.getName(), drank);
        return CLICKED;
    }

    private boolean needsAntiVenom(int tick) {
        if (ctx.isVenomRefreshPending()) {
            return true; // the game says it's wearing off
        }
        if (Microbot.getVarbitPlayerValue(VarPlayerID.POISON) >= VENOMED_VARP) {
            return true; // actually venomed
        }
        if (ctx.getLastVenomTick() > 0) {
            // A dose this trip (the cave-prep sip counts): only the "about to wear off" message triggers the next.
            // Rs2Player.hasAntiVenomActive() said no right after an Extended anti-venom+ dose, so it drank again
            // ~2 s into the first kill (14:41:57, 14:53:20) and again when a 5 min timer ran out (15:06:21).
            return false;
        }
        return !Rs2Player.hasAntiVenomActive();
    }

    private Result preCombatPotion(int tick) {
        if (tick - lastSustainTick < SUSTAIN_COOLDOWN_TICKS) {
            return null;
        }
        int repotThreshold = 15; // refresh to high boost before boss spawns
        Rs2ItemModel combat = combatPotion(tick, repotThreshold);
        if (combat == null) {
            return null;
        }
        lastSustainTick = tick;
        boolean drank = AraxxorHelpers.quickUseItem(combat, "Drink");
        if (drank) {
            needsReattack = true;
            if (combat.getId() == AraxxorConstants.CHUGGING_BARREL_ID) {
                barrelDrinkTick = tick;
                barrelBoostBefore = meleeBoostSum();
            }
        }
        log.info("[araxxor] pre-spawn combat potion ({}) -> {}", combat.getName(), drank);
        return CLICKED;
    }

    /**
     * The carried potion that re-boosts the most melee stats whose boost dropped below the configured
     * margin; a usable chugging barrel (super attack/strength/defence) wins ties. Null if none is low.
     */
    private Rs2ItemModel combatPotion(int tick) {
        return combatPotion(tick, config.repotBoostBelow());
    }

    private Rs2ItemModel combatPotion(int tick, int repot) {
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

    private int lowStats(Skill[] skills, int repot) {
        int low = 0;
        for (Skill skill : skills) {
            if (levels.boosted(skill) - levels.real(skill) < repot) {
                low++;
            }
        }
        return low;
    }

    private int meleeBoostSum() {
        int sum = 0;
        for (Skill skill : MELEE_STATS) {
            sum += levels.boosted(skill);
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
