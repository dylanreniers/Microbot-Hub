package net.runelite.client.plugins.custom.prayerhelper;

import com.google.inject.Provides;
import net.runelite.api.Client;
import net.runelite.api.Player;
import net.runelite.api.Projectile;
import net.runelite.api.events.GameTick;
import net.runelite.client.config.ConfigManager;
import net.runelite.client.eventbus.Subscribe;
import net.runelite.client.events.ConfigChanged;
import net.runelite.client.plugins.Plugin;
import net.runelite.client.plugins.PluginDescriptor;
import net.runelite.client.plugins.UnderDevelopment;
import net.runelite.client.plugins.microbot.PluginConstants;
import net.runelite.client.plugins.microbot.util.prayer.Rs2Prayer;
import net.runelite.client.plugins.microbot.util.prayer.Rs2PrayerEnum;

import javax.inject.Inject;
import java.util.HashMap;
import java.util.Map;

/**
 * Switches the protection prayer to match the next projectile that will hit the local player.
 *
 * Projectile Override does not recolour a projectile — it spawns a replacement with the chosen boss's
 * projectile id (aimed at the same actor) and kills the original. So with an NPC overridden to "Leviathan",
 * the projectile in the scene really is 2489 (magic, blue) / 2487 (ranged, green), and we key off that id.
 *
 * Runs on the client thread (onGameTick): no logging here, it can deadlock via GameChatAppender.
 */
@PluginDescriptor(
        name = "Prayer Helper (Custom)",
        description = "Turns on the protection prayer matching incoming projectiles "
                + "(e.g. Projectile Override's Leviathan blue = magic, green = ranged).",
        tags = {"prayer", "protection", "projectile", "pvm", "custom"},
        authors = {"Dylan"},
        version = PrayerHelperPlugin.version,
        minClientVersion = "2.0.13",
        cardUrl = "",
        iconUrl = "",
        enabledByDefault = PluginConstants.DEFAULT_ENABLED,
        isExternal = PluginConstants.IS_EXTERNAL
)
@UnderDevelopment
public class PrayerHelperPlugin extends Plugin {

    public static final String version = "1.0.0";

    /** The varbit only flips once the server applies the click; re-clicking before then toggles it back off. */
    private static final int PRAYER_PENDING_TICKS = 2;

    @Inject
    private Client client;
    @Inject
    private PrayerHelperConfig config;

    private final Map<Integer, Rs2PrayerEnum> prayerByProjectile = new HashMap<>();
    private Rs2PrayerEnum pendingPrayer;
    private int pendingPrayerTick = -1;

    @Provides
    PrayerHelperConfig provideConfig(ConfigManager configManager) {
        return configManager.getConfig(PrayerHelperConfig.class);
    }

    @Override
    protected void startUp() {
        loadProjectileIds();
        pendingPrayer = null;
        pendingPrayerTick = -1;
    }

    @Override
    protected void shutDown() {
        prayerByProjectile.clear();
        pendingPrayer = null;
    }

    @Subscribe
    public void onConfigChanged(ConfigChanged event) {
        if ("customprayerhelper".equals(event.getGroup())) {
            loadProjectileIds();
        }
    }

    @Subscribe
    public void onGameTick(GameTick event) {
        Rs2PrayerEnum desired = nextIncomingPrayer();
        if (desired == null || Rs2Prayer.isOutOfPrayer() || Rs2Prayer.isPrayerActive(desired)) {
            return;
        }
        int tick = client.getTickCount();
        if (desired == pendingPrayer && tick - pendingPrayerTick <= PRAYER_PENDING_TICKS) {
            return;
        }
        Rs2Prayer.toggle(desired);
        pendingPrayer = desired;
        pendingPrayerTick = tick;
    }

    /** Prayer for the tracked projectile aimed at us that lands first, or null when none is in flight. */
    private Rs2PrayerEnum nextIncomingPrayer() {
        Player local = client.getLocalPlayer();
        if (local == null || prayerByProjectile.isEmpty()) {
            return null;
        }
        Rs2PrayerEnum best = null;
        int bestEndCycle = Integer.MAX_VALUE;
        for (Projectile projectile : client.getProjectiles()) {
            if (projectile.getRemainingCycles() <= 0 || projectile.getTargetActor() != local) {
                continue;
            }
            Rs2PrayerEnum prayer = prayerByProjectile.get(projectile.getId());
            if (prayer != null && projectile.getEndCycle() < bestEndCycle) {
                best = prayer;
                bestEndCycle = projectile.getEndCycle();
            }
        }
        return best;
    }

    private void loadProjectileIds() {
        prayerByProjectile.clear();
        addIds(config.magicProjectileIds(), Rs2PrayerEnum.PROTECT_MAGIC);
        addIds(config.rangedProjectileIds(), Rs2PrayerEnum.PROTECT_RANGE);
        addIds(config.meleeProjectileIds(), Rs2PrayerEnum.PROTECT_MELEE);
    }

    private void addIds(String csv, Rs2PrayerEnum prayer) {
        if (csv == null) {
            return;
        }
        for (String part : csv.split(",")) {
            String trimmed = part.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            try {
                prayerByProjectile.put(Integer.parseInt(trimmed), prayer);
            } catch (NumberFormatException ignored) {
                // skip junk entries
            }
        }
    }
}
