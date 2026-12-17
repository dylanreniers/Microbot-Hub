package net.runelite.client.plugins.custom.araxxor.core;

import lombok.Getter;
import lombok.Setter;
import net.runelite.api.NPC;
import net.runelite.client.plugins.custom.araxxor.constants.AraxxorConstants;
import net.runelite.client.plugins.microbot.util.Rs2InventorySetup;

import java.util.HashSet;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * Durable state of the Araxxor loop, shared across ticks. The plugin's {@code @Subscribe} handlers (client
 * thread) write the boss / araxyte / acid / cleave state; the script's loop (script thread) reads it.
 * Fields touched from both threads are {@code volatile} or concurrent.
 */
@Getter
@Setter
public class AraxxorContext {

    /**
     * STARTING: decided on the first tick (in the lair -> FIGHT, else TRAVEL). FIGHT: in the lair, fighting
     * or waiting for the respawn. POST_KILL: harvest/destroy the corpse and loot. TRAVEL: POH restore ->
     * Ver Sinhaza -> bank -> lair. FINISH: task done — POH restore -> Ver Sinhaza -> stop. STOPPED: a trip
     * step failed or the run is over; nothing runs until the plugin is restarted.
     */
    public enum Phase {STARTING, FIGHT, POST_KILL, TRAVEL, FINISH, STOPPED}

    private volatile Phase phase = Phase.STARTING;
    private volatile Rs2InventorySetup meleeSetup;
    private volatile Rs2InventorySetup rangeSetup;
    private volatile int kills;
    /** Started outside the lair already geared and stocked: the first trip skips the POH and the bank. */
    private volatile boolean directToLair;

    // --- Boss (client thread writes) ---
    /** Araxxor while alive (id 13668); null otherwise. */
    private volatile NPC boss;
    /** His centre tile, refreshed every tick (he moves while chasing). */
    private volatile SceneTile bossCentre;
    private volatile int bossHp = -1;
    private volatile boolean enraged;
    /** His death animation started: the kill is done, nothing more to do in the fight. */
    private volatile boolean dying;
    /** True while the client thread sees us interacting with Araxxor. */
    private volatile boolean engaged;
    /** The corpse appeared: the kill is done. */
    private volatile boolean corpsePresent;

    // --- Araxytes ---
    private volatile NPC mirrorback;
    private volatile NPC acidic;
    private volatile NPC ruptura;
    /** Per araxyte: the tile it was on last tick and the tick it last moved (or hatched) — to tell when it has
     *  stopped walking (an acidic attacks from beyond our crossbow range and never comes closer). */
    private final Map<NPC, SceneTile> minionTiles = new ConcurrentHashMap<>();
    private final Map<NPC, Integer> minionMovedTick = new ConcurrentHashMap<>();
    /** The ruptura we already ran back from (attacking waits until it's gone). */
    private volatile NPC rupturaRanFrom;
    /** Tick the current ruptura started exploding (anim); -100 while it hasn't. Its hit lands a tick later. */
    private volatile int rupturaExplodeTick = -100;
    /** Unhatched eggs: tile -> egg id. */
    private final Map<SceneTile, Integer> eggs = new ConcurrentHashMap<>();
    /** Every egg / hatch tile seen in this lair: the ring the eggs hatch round, clockwise. */
    private final Set<SceneTile> eggRing = ConcurrentHashMap.newKeySet();
    /** Where the last araxyte hatched; null before the first hatch of a kill. */
    private volatile SceneTile lastHatchTile;
    /** Tick of the last hatch; the next special comes ~21 ticks after it. */
    private volatile int lastHatchTick = -100;
    /** Id of this kill's first araxyte (acidic first = an Acid Ball fight); null before the first hatch. */
    private volatile Integer firstHatchId;

    // --- Acid ---
    private final Set<SceneTile> acidPools = ConcurrentHashMap.newKeySet();
    /** Acidic death-splatter warning tiles -> the tick the warning expires. */
    private final Map<SceneTile, Integer> splatterTiles = new ConcurrentHashMap<>();
    /** Acid Drip is dripping pools under us until this tick. */
    private volatile int acidDripUntilTick = -1;
    /** Tick Araxxor started the Acid Drip animation; the drip lands ~4 ticks later. */
    private volatile int acidDripCastTick = -100;

    // --- Specials ---
    /** Tick of Araxxor's last attack animation (regular or special) and of his last special. */
    private volatile int bossAttackTick = -100;
    private volatile int lastSpecialTick = -100;

    // --- Acid Ball ---
    private volatile int regularAttackCount = 0;
    private volatile int acidBallCastTick = -100;
    /** The band the rolling ball covers, and the tick it expires (cleared early when the ball despawns). */
    private volatile Set<SceneTile> acidBallTiles = new HashSet<>();
    private volatile int acidBallUntilTick = -1;
    /** The ball's rolling direction (one of x/y is 0; both 0 when unknown) and its centre line through the
     *  boss centre — the dodge steps sideways off that line. */
    private volatile int acidBallDirX;
    private volatile int acidBallDirY;
    private volatile SceneTile acidBallOrigin;

    // --- Enraged cleave ---
    /** Tick of the last "Skree!" (cleave start), and the tiles it covers (we can't stand there at +2). */
    private volatile int cleaveTick = -100;
    private volatile Set<SceneTile> cleaveTiles = new HashSet<>();

    // --- Thrall ---
    /** Our thrall is up until this tick (from the "You resurrect a ... thrall" message; it lasts 1 tick per
     *  Magic level). The client's resurrection-active varbit stays 1 without a thrall, so it can't be used. */
    private volatile int thrallUntilTick = -1;

    // --- Sustain / clicks ---
    /** Chat warned the anti-venom is wearing off: drink a dose on the next sustain pass. */
    private volatile boolean venomRefreshPending;
    /** Tick of the last movement click; attack waits a tick after a dodge so it doesn't cancel the walk. */
    private volatile int lastMoveTick = -100;
    /** Tick the last kill's corpse appeared (post-kill start); -1 before the first kill. */
    private volatile int lastKillTick = -1;
    /** Tick of the last anti-venom dose (cave prep or fight); the fight trusts it for a while. */
    private volatile int lastVenomTick = -1000;
    /** The last walk click: where it went and the tile we were on when it was sent (stuck-click detection). */
    private volatile SceneTile lastWalkTarget;
    private volatile SceneTile lastWalkFrom;
    /** Tick of the last attack click on Araxxor: a move after it means we must click him again. */
    private volatile int lastAttackTick = -100;
    /** No attack click before this tick (after the drip step-back he must walk onto the pools first). */
    private volatile int holdAttackUntilTick = -100;
    /** Tick our last weapon-swing animation started (enrage: back under once the attack is out). */
    private volatile int playerSwingTick = -100;

    /** Tick-stamped events from the client-thread handlers, logged off-thread by the script. */
    private final Queue<String> eventLog = new ConcurrentLinkedQueue<>();

    public boolean isFightActive() {
        return boss != null;
    }

    public boolean isAcidDripActive(int tick) {
        return tick <= acidDripUntilTick;
    }

    /** True while the cleave that started at {@link #cleaveTick} hasn't landed yet. */
    public boolean isCleavePending(int tick, int landTicks) {
        return tick - cleaveTick <= landTicks;
    }

    /** Tiles we must not stand on right now: pools, live splatter warnings and a pending cleave. */
    public Set<SceneTile> dangerTiles(int tick, int cleaveLandTicks) {
        Set<SceneTile> danger = new HashSet<>(acidPools);
        splatterTiles.forEach((tile, until) -> {
            if (tick <= until) {
                danger.add(tile);
            }
        });
        if (isCleavePending(tick, cleaveLandTicks)) {
            danger.addAll(cleaveTiles);
        }
        if (isAcidBallActive(tick)) {
            danger.addAll(acidBallTiles);
        }
        return danger;
    }

    /** The middle of the egg ring (its bounding box), or null until enough of it is known. */
    public SceneTile eggRingMiddle() {
        if (eggRing.size() < 3) {
            return null;
        }
        int minX = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE, minY = Integer.MAX_VALUE, maxY = Integer.MIN_VALUE;
        for (SceneTile tile : eggRing) {
            minX = Math.min(minX, tile.getX());
            maxX = Math.max(maxX, tile.getX());
            minY = Math.min(minY, tile.getY());
            maxY = Math.max(maxY, tile.getY());
        }
        return new SceneTile((minX + maxX) / 2, (minY + maxY) / 2);
    }

    /** True once the araxyte hasn't moved for {@code ticks} ticks (it reached the spot it attacks from). */
    public boolean minionStopped(NPC npc, int tick, int ticks) {
        Integer moved = npc == null ? null : minionMovedTick.get(npc);
        return moved != null && tick - moved >= ticks;
    }

    public boolean isAcidBallActive(int tick) {
        return tick <= acidBallUntilTick;
    }

    /** The special a fight uses, set by its first araxyte: mirrorback, ruptura, acidic. */
    public enum Special {
        ACID_SPLATTER("Acid Splatter"),
        ACID_DRIP("Acid Drip"),
        ACID_BALL("Acid Ball");

        private final String label;

        Special(String label) {
            this.label = label;
        }

        @Override
        public String toString() {
            return label;
        }
    }

    /** This fight's special: from the first araxyte, before any hatch from the egg that hatches first; null if unknown. */
    public Special special() {
        Integer first = firstHatchId;
        if (first == null) {
            Map.Entry<SceneTile, Integer> egg = nextEgg();
            first = egg == null ? null : egg.getValue();
        }
        if (first == null) {
            return null;
        }
        switch (first) {
            case AraxxorConstants.MIRRORBACK_ID:
            case AraxxorConstants.EGG_WHITE_ID:
                return Special.ACID_SPLATTER;
            case AraxxorConstants.RUPTURA_ID:
            case AraxxorConstants.EGG_RED_ID:
                return Special.ACID_DRIP;
            case AraxxorConstants.ACIDIC_ID:
            case AraxxorConstants.EGG_GREEN_ID:
                return Special.ACID_BALL;
            default:
                return null;
        }
    }

    /**
     * Ticks until the next special (0 = due now), or -1 when unknown (no attack seen yet, enraged: he only
     * cleaves). A hatch since the last special is the firm clock (special 21 ticks later); otherwise count his
     * attacks: the special is the 7th, 6 ticks after the 6th regular one.
     */
    public int ticksToSpecial(int tick) {
        if (boss == null || enraged || dying) {
            return -1;
        }
        int hatch = lastHatchTick;
        if (hatch > lastSpecialTick && hatch > 0) {
            return Math.max(0, hatch + AraxxorConstants.SPECIAL_AFTER_HATCH_TICKS - tick);
        }
        int attack = bossAttackTick;
        int count = regularAttackCount;
        if (attack < 0 || count > AraxxorConstants.REGULAR_ATTACKS_PER_SPECIAL) {
            return -1;
        }
        int due = attack + (AraxxorConstants.REGULAR_ATTACKS_PER_SPECIAL + 1 - count) * AraxxorConstants.BOSS_ATTACK_TICKS;
        return Math.max(0, due - tick);
    }

    /** Eggs hatch clockwise, the first one south-east: start the clockwise search just above SE (-45). */
    private static final double FIRST_HATCH_FROM_DEGREES = -22.5;

    /**
     * The egg that hatches next: they hatch clockwise round the lair, the first one south-east (2026-12-08:
     * SE, S, SW, W, NW, N, NE — one every 42 ticks). Null until the egg ring is known.
     */
    public Map.Entry<SceneTile, Integer> nextEgg() {
        SceneTile middle = eggRingMiddle();
        if (middle == null) {
            return null;
        }
        SceneTile last = lastHatchTile;
        double from = last != null ? degrees(middle, last) : FIRST_HATCH_FROM_DEGREES;
        Map.Entry<SceneTile, Integer> best = null;
        double bestTurn = Double.MAX_VALUE;
        for (Map.Entry<SceneTile, Integer> egg : eggs.entrySet()) {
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

    /** Clears everything tied to one Araxxor fight. Pools stay: they outlive the kill in the same lair. */
    public void resetFight() {
        boss = null;
        bossCentre = null;
        bossHp = -1;
        enraged = false;
        dying = false;
        engaged = false;
        corpsePresent = false;
        mirrorback = null;
        acidic = null;
        ruptura = null;
        rupturaRanFrom = null;
        rupturaExplodeTick = -100;
        lastHatchTile = null;
        lastHatchTick = -100;
        firstHatchId = null;
        playerSwingTick = -100;
        minionTiles.clear();
        minionMovedTick.clear();
        acidDripUntilTick = -1;
        acidDripCastTick = -100;
        acidBallTiles = new HashSet<>();
        acidBallUntilTick = -1;
        acidBallCastTick = -100;
        regularAttackCount = 0;
        bossAttackTick = -100;
        lastSpecialTick = -100;
        cleaveTick = -100;
        cleaveTiles = new HashSet<>();
    }

    /** Leaving the lair (scene reload): its pools and splatter warnings are gone. */
    public void clearArena() {
        acidPools.clear();
        splatterTiles.clear();
        eggs.clear();
        eggRing.clear();
    }

    public void reset() {
        resetFight();
        clearArena();
        phase = Phase.STARTING;
        kills = 0;
        directToLair = false;
        venomRefreshPending = false;
        lastMoveTick = -100;
        lastWalkTarget = null;
        lastWalkFrom = null;
        lastKillTick = -1;
        lastVenomTick = -1000;
        lastAttackTick = -100;
        holdAttackUntilTick = -100;
    }
}
