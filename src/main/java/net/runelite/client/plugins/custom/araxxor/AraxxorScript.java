package net.runelite.client.plugins.custom.araxxor;

import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import net.runelite.client.plugins.custom.araxxor.core.AraxxorContext;
import net.runelite.client.plugins.custom.araxxor.core.AraxxorHelpers;
import net.runelite.client.plugins.microbot.Microbot;
import net.runelite.client.plugins.microbot.ScriptPauseController;
import net.runelite.client.plugins.microbot.inventorysetups.InventorySetup;
import net.runelite.client.plugins.microbot.util.antiban.Rs2Antiban;
import net.runelite.client.plugins.microbot.util.antiban.Rs2AntibanSettings;
import net.runelite.client.plugins.microbot.util.antiban.enums.ActivityIntensity;
import net.runelite.client.plugins.microbot.util.input.InputArbiter;
import net.runelite.client.plugins.microbot.util.Rs2InventorySetup;
import net.runelite.client.plugins.microbot.util.prayer.Rs2Prayer;
import net.runelite.client.plugins.util.AbstractScript;

import javax.inject.Inject;
import java.util.concurrent.TimeUnit;

/**
 * The whole bot as one loop (every {@value #LOOP_MS} ms), dispatched by phase:
 * <pre>
 *   STARTING  -> resolve setups; in the lair ? FIGHT : TRAVEL
 *   FIGHT     -> corpse there ? {@link AraxxorTrip#postKill()} : {@link AraxxorFight#tick()}
 *   TRAVEL /
 *   FINISH    -> {@link AraxxorTrip#travel()} (blocking)
 *   STOPPED   -> nothing
 * </pre>
 * The plugin's client-thread handlers only record what happens (boss, araxytes, acid, shouts) in
 * {@link AraxxorContext}; every decision and click is made here.
 */
@Slf4j
public class AraxxorScript extends AbstractScript {

    private static final int LOOP_MS = 50;
    /** A gap this long between passes in the fight means Microbot held the script back. */
    private static final long PAUSE_LOG_MS = 1000;
    /** One pass taking this long means a click inside it blocked (a game tick is 600 ms). */
    private static final long SLOW_PASS_LOG_MS = 400;

    @Inject
    private AraxxorConfig config;

    @Getter
    private final AraxxorContext context = new AraxxorContext();

    private AraxxorFight fight;
    private AraxxorTrip trip;

    /** Set at the start of shutdown so in-flight/queued passes do nothing. */
    private volatile boolean stopping;
    /** Microbot's auto-run setting before we started (restored on shutdown). */
    private boolean autoRunBefore;
    private long lastPassEndMs;

    @Override
    public void initialize() {
        log.info("[araxxor] starting v{}", AraxxorPlugin.version);
        stopping = false;
        autoRunBefore = Microbot.enableAutoRunOn;
        InputArbiter.setDisabled(true);
        applyMouseSettings();
        context.reset();
        fight = new AraxxorFight(context, config);
        trip = new AraxxorTrip(context, config);
    }

    @Override
    public boolean run() {
        initialize();
        InputArbiter.setDisabled(true);
        mainScheduledFuture = scheduledExecutorService.scheduleWithFixedDelay(() -> {
            try {
                InputArbiter.setDisabled(true);
                if (!Microbot.isLoggedIn() || ScriptPauseController.isPaused()) {
                    return;
                }
                tick();
            } catch (Exception ex) {
                onException(ex);
                log.error("Exception during tick.", ex);
            }
        }, 0, getTickDelay(), TimeUnit.MILLISECONDS);
        return true;
    }

    @Override
    public void tick() {
        if (stopping) {
            return;
        }
        long start = System.currentTimeMillis();
        logGap(start);
        try {
            pass();
        } finally {
            logSlowPass(start);
        }
    }

    private void pass() {
        logEvents();
        applyMouseSettings();
        boolean assisted = assisted();
        // In the fight run is ours: auto-run (Script.run()) turned it back on 2-3 ticks after every Acid Drip
        // run-off, so the drip line was run at 2 pools a tick (2026-12-08 21:38 recorder, VARP 173).
        boolean fighting = assisted ? context.getBoss() != null : context.getPhase() == AraxxorContext.Phase.FIGHT;
        Microbot.enableAutoRunOn = autoRunBefore && !fighting;
        if (assisted) {
            // The player fights; we only dodge. No phases, trips or post-kill.
            fight.assistTick();
            return;
        }
        switch (context.getPhase()) {
            case STARTING:
                resolveSetups();
                decideStartingPhase();
                break;
            case FIGHT:
                if (context.isCorpsePresent() && context.getBoss() == null) {
                    trip.postKill();
                } else {
                    fight.tick();
                }
                break;
            case TRAVEL:
            case FINISH:
                fight.onTrip();
                trip.travel();
                break;
            default:
                break;
        }
    }

    /**
     * Two kinds of freeze, told apart in the log: Microbot not running us at all (it skips passes for ~1.8s
     * after real mouse/keyboard input, InputArbiter) vs. a pass of ours blocking (a natural-mouse click
     * through Rs2Inventory/Rs2Npc moves the cursor before it clicks). 2026-12-09 fights froze 1-4s at a time.
     */
    private void logGap(long start) {
        long gap = start - lastPassEndMs;
        if (lastPassEndMs > 0 && gap >= PAUSE_LOG_MS && gap < 60_000 && context.getPhase() == AraxxorContext.Phase.FIGHT) {
            long sinceInput = InputArbiter.millisSinceRealActivity();
            log.warn("[araxxor] script not run for {} ms{}", gap, sinceInput >= 0 && sinceInput < gap + 2000
                    ? " — mouse/keyboard input " + sinceInput + " ms ago (Microbot pauses scripts while you use the client)"
                    : "");
        }
    }

    private void logSlowPass(long start) {
        long now = System.currentTimeMillis();
        lastPassEndMs = now;
        if (now - start >= SLOW_PASS_LOG_MS && context.getPhase() == AraxxorContext.Phase.FIGHT) {
            String steps = fight == null ? "" : fight.slowSteps();
            log.warn("[araxxor] pass took {} ms ({})", now - start,
                    steps.isEmpty() ? "the action logged just before blocked" : "slow steps: " + steps);
        }
    }

    /** Events the client-thread handlers queued; logged here because logging there can deadlock the game. */
    private void logEvents() {
        String event;
        while ((event = context.getEventLog().poll()) != null) {
            log.info("[araxxor] {}", event);
        }
    }

    /**
     * Resolve the setups live by name (the config's snapshots go stale). Done on the first pass, NOT in
     * initialize(): there mainScheduledFuture is still the previous run's cancelled future, and
     * Rs2InventorySetup.loadInventory() stops at its first withdrawal when its scheduler is cancelled.
     */
    private void resolveSetups() {
        context.setMeleeSetup(resolve(config.meleeSetup()));
        context.setRangeSetup(resolve(config.rangeSetup()));
        log.info("[araxxor] melee setup: {}, range setup: {}", name(config.meleeSetup()), name(config.rangeSetup()));
    }

    /** The setups were changed in the config while running: re-resolve them (no-op before the first pass). */
    public void reloadSetups() {
        if (stopping || context.getPhase() == AraxxorContext.Phase.STARTING) {
            return;
        }
        resolveSetups();
    }

    private Rs2InventorySetup resolve(InventorySetup setup) {
        return setup == null ? null : new Rs2InventorySetup(setup.getName(), mainScheduledFuture);
    }

    private static String name(InventorySetup setup) {
        return setup == null ? "none" : "'" + setup.getName() + "'";
    }

    /** In the lair -> FIGHT; otherwise run the trip there first. */
    private void decideStartingPhase() {
        boolean inLair = AraxxorHelpers.inLair();
        AraxxorContext.Phase phase = inLair ? AraxxorContext.Phase.FIGHT : AraxxorContext.Phase.TRAVEL;
        if (!inLair) {
            // Already geared and stocked: skip the POH restore and the bank, go straight to Araxxor.
            Rs2InventorySetup melee = context.getMeleeSetup();
            boolean ready = melee != null && !AraxxorHelpers.needsSwitch(melee) && melee.doesInventoryMatch();
            context.setDirectToLair(ready);
            log.info("[araxxor] start: inventory {} the melee setup{}", ready ? "matches" : "doesn't match",
                    ready ? " — going straight to Araxxor" : " — restocking first");
        }
        log.info("[araxxor] start: in lair={} -> {}", inLair, phase);
        context.setPhase(phase);
    }

    @Override
    public void onShutdown() {
        // Runs BEFORE the loop is cancelled: make every further pass a no-op first.
        stopping = true;
        InputArbiter.setDisabled(false);
        Rs2AntibanSettings.dynamicIntensity = true;
        Rs2AntibanSettings.simulateMistakes = true;
        Rs2AntibanSettings.simulateFatigue = true;
        Microbot.enableAutoRunOn = autoRunBefore;
        if (!assisted()) {
            Rs2Prayer.disableAllPrayers(); // assisted: the player's prayers, not ours to turn off mid-fight
        }
        context.reset();
    }

    private boolean assisted() {
        return config.mode() == AraxxorConfig.Mode.ASSISTED;
    }

    /** Assisted: always direct clicks — a natural-mouse move would fight the player's own mouse. */
    private void applyMouseSettings() {
        boolean direct = assisted() || config.mouseStyle() == AraxxorConfig.MouseStyle.DIRECT;
        AraxxorHelpers.setDirectMouse(direct);
        if (!direct) {
            Rs2Antiban.setActivityIntensity(ActivityIntensity.EXTREME);
            Rs2AntibanSettings.simulateMistakes = false;
            Rs2AntibanSettings.simulateFatigue = false;
        }
    }

    @Override
    public int getTickDelay() {
        return LOOP_MS;
    }
}
