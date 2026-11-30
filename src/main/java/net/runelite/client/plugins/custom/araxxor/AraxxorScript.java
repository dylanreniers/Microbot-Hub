package net.runelite.client.plugins.custom.araxxor;

import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import net.runelite.client.plugins.custom.actions.Action;
import net.runelite.client.plugins.custom.actions.ActionScript;
import net.runelite.client.plugins.custom.araxxor.actions.AraxxorAction;
import net.runelite.client.plugins.custom.araxxor.actions.AraxxorContext;
import net.runelite.client.plugins.custom.araxxor.actions.AraxxorHelpers;
import net.runelite.client.plugins.custom.araxxor.actions.AraxxorState;
import net.runelite.client.plugins.microbot.inventorysetups.InventorySetup;
import net.runelite.client.plugins.microbot.util.Rs2InventorySetup;
import net.runelite.client.plugins.microbot.util.prayer.Rs2Prayer;

import javax.inject.Inject;

/**
 * Araxxor's action-driven script: dodging, minions, sustain, attacking, and the between-kills loop
 * (corpse -> loot -> supply check -> POH/Ver Sinhaza trip). The plugin's client-thread handlers keep the
 * fight state in {@link AraxxorContext} up to date.
 */
@Slf4j
public class AraxxorScript extends ActionScript<AraxxorState> {

    @Inject
    private AraxxorConfig config;

    @Getter
    private final AraxxorContext context = new AraxxorContext();

    /** Set at the start of shutdown so in-flight/queued ticks do nothing. */
    private volatile boolean stopping;

    @Override
    protected Class<? extends Action<AraxxorState>> actionType() {
        return AraxxorAction.class;
    }

    @Override
    protected AraxxorState createState() {
        return new AraxxorState(context, config);
    }

    @Override
    protected void onInitialize() {
        log.info("Initializing Araxxor (Custom)");
        stopping = false;
        context.reset();
    }

    @Override
    public void tick() {
        if (stopping) {
            return;
        }
        if (context.getPhase() == AraxxorContext.Phase.STARTING) {
            resolveSetups();
            decideStartingPhase();
        }
        super.tick();
    }

    /**
     * Resolve the setups live by name (the config's snapshots go stale). Done on the first tick, NOT in
     * onInitialize: there mainScheduledFuture is still the previous run's cancelled future, and
     * Rs2InventorySetup.loadInventory() stops at its first withdrawal when its scheduler is cancelled.
     */
    private void resolveSetups() {
        context.setMeleeSetup(resolve(config.meleeSetup()));
        context.setRangeSetup(resolve(config.rangeSetup()));
        log.info("[araxxor] melee setup: {}, range setup: {}", name(config.meleeSetup()), name(config.rangeSetup()));
    }

    /** The setups were changed in the config while running: re-resolve them (no-op before the first tick). */
    public void reloadSetups() {
        if (stopping || context.getPhase() == AraxxorContext.Phase.STARTING) {
            return; // the first tick resolves them anyway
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
        // Runs BEFORE the tick loop is cancelled: make every further tick a no-op first.
        stopping = true;
        Rs2Prayer.disableAllPrayers();
        context.reset();
    }

    /** Cleave and acid dodges need to react within a game tick. */
    @Override
    public int getTickDelay() {
        return 50;
    }
}
