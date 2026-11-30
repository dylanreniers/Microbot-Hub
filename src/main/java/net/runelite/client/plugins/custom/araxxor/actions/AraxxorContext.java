package net.runelite.client.plugins.custom.araxxor.actions;

import lombok.Getter;
import lombok.Setter;
import net.runelite.api.NPC;
import net.runelite.client.plugins.microbot.util.Rs2InventorySetup;

import java.util.HashSet;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * Durable state of the Araxxor loop, shared across ticks. The plugin's {@code @Subscribe} handlers (client
 * thread) write the boss / araxyte / acid / cleave state; the action pipeline (script thread) reads it.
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

    // --- Acid ---
    private final Set<SceneTile> acidPools = ConcurrentHashMap.newKeySet();
    /** Acidic death-splatter warning tiles -> the tick the warning expires. */
    private final Map<SceneTile, Integer> splatterTiles = new ConcurrentHashMap<>();
    /** Acid Drip is dripping pools under us until this tick. */
    private volatile int acidDripUntilTick = -1;
    /** Tick Araxxor started the Acid Drip animation; the drip lands ~4 ticks later. */
    private volatile int acidDripCastTick = -100;

    // --- Acid Ball ---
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
    private volatile int lastSustainTick = -100;
    /** Chat warned the anti-venom is wearing off: drink a dose on the next sustain pass. */
    private volatile boolean venomRefreshPending;
    /** Tick of the last movement click; attack waits a tick after a dodge so it doesn't cancel the walk. */
    private volatile int lastMoveTick = -100;
    /** Tick of the last attack click on Araxxor: a move after it means we must click him again. */
    private volatile int lastAttackTick = -100;
    /** No attack click before this tick (after the drip step-back he must walk onto the pools first). */
    private volatile int holdAttackUntilTick = -100;

    /** Tick-stamped events from the client-thread handlers, logged off-thread by DiagnosticsAction. */
    private final Queue<String> eventLog = new ConcurrentLinkedQueue<>();

    private int lastClickTick = -1;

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

    /** True once the araxyte hasn't moved for {@code ticks} ticks (it reached the spot it attacks from). */
    public boolean minionStopped(NPC npc, int tick, int ticks) {
        Integer moved = npc == null ? null : minionMovedTick.get(npc);
        return moved != null && tick - moved >= ticks;
    }

    public boolean isAcidBallActive(int tick) {
        return tick <= acidBallUntilTick;
    }

    /** Claims this tick's single click slot; false if something already clicked this tick. */
    public synchronized boolean claimClick(int tick) {
        if (lastClickTick == tick) {
            return false;
        }
        lastClickTick = tick;
        return true;
    }

    /** Records a click that must happen regardless (protection prayer). */
    public synchronized void markClick(int tick) {
        lastClickTick = tick;
    }

    /** Clears everything tied to one Araxxor fight. Pools stay: they outlive the kill in the same lair. */
    public void resetFight() {
        boss = null;
        bossCentre = null;
        bossHp = -1;
        enraged = false;
        engaged = false;
        corpsePresent = false;
        mirrorback = null;
        acidic = null;
        ruptura = null;
        rupturaRanFrom = null;
        minionTiles.clear();
        minionMovedTick.clear();
        acidDripUntilTick = -1;
        acidDripCastTick = -100;
        acidBallTiles = new HashSet<>();
        acidBallUntilTick = -1;
        cleaveTick = -100;
        cleaveTiles = new HashSet<>();
    }

    /** Leaving the lair (scene reload): its pools and splatter warnings are gone. */
    public void clearArena() {
        acidPools.clear();
        splatterTiles.clear();
    }

    public void reset() {
        resetFight();
        clearArena();
        phase = Phase.STARTING;
        kills = 0;
        directToLair = false;
        lastSustainTick = -100;
        venomRefreshPending = false;
        lastMoveTick = -100;
        lastAttackTick = -100;
        holdAttackUntilTick = -100;
        synchronized (this) {
            lastClickTick = -1;
        }
    }
}
