package net.runelite.client.plugins.custom.araxxor;

import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import net.runelite.client.plugins.custom.araxxor.core.AraxxorContext;
import net.runelite.client.plugins.custom.araxxor.core.AraxxorHelpers;
import net.runelite.client.plugins.microbot.Microbot;
import net.runelite.client.plugins.microbot.inventorysetups.InventorySetup;
import net.runelite.client.plugins.microbot.util.Rs2InventorySetup;
import net.runelite.client.plugins.microbot.util.prayer.Rs2Prayer;
import net.runelite.client.plugins.util.AbstractScript;

import javax.inject.Inject;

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

    @Override
    public void initialize() {
        log.info("[araxxor] starting v{}", AraxxorPlugin.version);
        stopping = false;
        autoRunBefore = Microbot.enableAutoRunOn;
        context.reset();
        fight = new AraxxorFight(context, config);
        trip = new AraxxorTrip(context, config);
    }

    @Override
    public void tick() {
        if (stopping) {
            return;
        }
        logEvents();
        // In the fight run is ours: auto-run (Script.run()) turned it back on 2-3 ticks after every Acid Drip
        // run-off, so the drip line was run at 2 pools a tick (2026-12-08 21:38 recorder, VARP 173).
        Microbot.enableAutoRunOn = autoRunBefore && context.getPhase() != AraxxorContext.Phase.FIGHT;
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
        Microbot.enableAutoRunOn = autoRunBefore;
        Rs2Prayer.disableAllPrayers();
        context.reset();
    }

    @Override
    public int getTickDelay() {
        return LOOP_MS;
    }
}
