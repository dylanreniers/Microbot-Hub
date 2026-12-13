package net.runelite.client.plugins.custom.cerberus.actions;

import lombok.extern.slf4j.Slf4j;
import net.runelite.api.coords.WorldPoint;
import net.runelite.client.plugins.custom.cerberus.constants.CerberusConstants;
import net.runelite.client.plugins.microbot.Microbot;
import net.runelite.client.plugins.microbot.api.tileobject.models.Rs2TileObjectModel;

import java.util.Comparator;
import java.util.function.Supplier;

/**
 * The flame wall across the lair entrance ({@link CerberusConstants#LAIR_FLAMES_ID}). While it burns,
 * walking can't get from the entrance to Cerberus — the only way through is the flames' "Quick Pass".
 */
@Slf4j
final class LairFlames {

    private LairFlames() {
    }

    /**
     * The nearest flame tile lying strictly between {@code from} and {@code to} on the north-south axis
     * (the wall runs east-west across the room), or null when no burning flames block that walk.
     */
    static Rs2TileObjectModel blocking(WorldPoint from, WorldPoint to) {
        if (from == null || to == null) {
            return null;
        }
        int minY = Math.min(from.getY(), to.getY());
        int maxY = Math.max(from.getY(), to.getY());
        return Microbot.getClientThread().invoke((Supplier<Rs2TileObjectModel>) () -> Microbot.getRs2TileObjectCache()
                .query().withId(CerberusConstants.LAIR_FLAMES_ID).toList().stream()
                .filter(f -> f.getWorldLocation().getY() > minY && f.getWorldLocation().getY() < maxY)
                .min(Comparator.comparingInt(f -> f.getWorldLocation().distanceTo(from)))
                .orElse(null));
    }

    /** Click "Quick Pass" on the flames. Returns false when the option isn't there (or the click failed). */
    static boolean quickPass(Rs2TileObjectModel flames) {
        String action = flames.findAction(CerberusConstants.LAIR_FLAMES_ACTION);
        if (action == null) {
            log.warn("[cerberus] flames at {} have no '{}' option", flames.getWorldLocation(),
                    CerberusConstants.LAIR_FLAMES_ACTION);
            return false;
        }
        log.info("[cerberus] flames block the way — '{}' at {}", action, flames.getWorldLocation());
        return flames.click(action);
    }
}
