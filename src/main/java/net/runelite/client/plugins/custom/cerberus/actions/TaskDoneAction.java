package net.runelite.client.plugins.custom.cerberus.actions;

import lombok.extern.slf4j.Slf4j;
import net.runelite.client.plugins.custom.cerberus.CerberusPlugin;
import net.runelite.client.plugins.microbot.Microbot;
import net.runelite.client.plugins.microbot.util.player.Rs2Player;
import net.runelite.client.plugins.microbot.util.prayer.Rs2Prayer;

import static net.runelite.client.plugins.microbot.util.Global.sleepUntil;

/**
 * Slayer task finished (the last kill's loot is picked up): ring of dueling to Ferox Enclave, log out and
 * stop the plugin. Blocking, like the restock trip. If the teleport fails we still log out — idling in the
 * lair is worse than logging out there.
 */
@Slf4j
public class TaskDoneAction implements CerberusAction {

    private static final int LOGOUT_TIMEOUT_MS = 10_000;

    @Override
    public int order() {
        return 790;
    }

    @Override
    public String key() {
        return "task-done";
    }

    @Override
    public boolean needsExecution(CerberusState state) {
        return state.context().getPhase() == CerberusContext.Phase.TASK_DONE;
    }

    @Override
    public Object execute(CerberusState state) {
        log.info("[cerberus] slayer task complete — teleporting to Ferox Enclave and logging out");
        Rs2Prayer.disableAllPrayers();
        if (!RestockAction.teleportToFerox()) {
            log.warn("[cerberus] Ferox teleport failed — logging out where we are");
        }
        Rs2Player.logout();
        boolean loggedOut = sleepUntil(() -> !Microbot.isLoggedIn(), LOGOUT_TIMEOUT_MS);
        log.info("[cerberus] logged out: {} — stopping the plugin", loggedOut);
        Microbot.log("Cerberus: slayer task complete — logged out at Ferox Enclave.");
        state.context().setPhase(CerberusContext.Phase.STOPPED);
        Microbot.stopPlugin(CerberusPlugin.class);
        return loggedOut;
    }
}
