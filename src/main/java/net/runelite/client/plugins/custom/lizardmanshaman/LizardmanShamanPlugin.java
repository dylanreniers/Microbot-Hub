package net.runelite.client.plugins.custom.lizardmanshaman;

import com.google.inject.Provides;
import lombok.Getter;
import net.runelite.api.Client;
import net.runelite.api.NPC;
import net.runelite.api.Player;
import net.runelite.api.events.AnimationChanged;
import net.runelite.client.config.ConfigManager;
import net.runelite.client.eventbus.Subscribe;
import net.runelite.client.plugins.Plugin;
import net.runelite.client.plugins.PluginDescriptor;
import net.runelite.client.plugins.UnderDevelopment;
import net.runelite.client.plugins.microbot.PluginConstants;
import net.runelite.client.ui.overlay.OverlayManager;

import javax.inject.Inject;

@PluginDescriptor(
        name = "Lizardman Shaman (Custom)",
        description = "Full Lizardman shaman trips in the temple: fights the room (dodges jumps and spawns, "
                + "prays, eats, drinks, specs, loots), then restocks via house pool, jewellery box to the "
                + "Farming Guild bank and back through the Mystical barrier.",
        tags = {"lizardman", "shaman", "temple", "molch", "dragon warhammer", "custom"},
        authors = {"Dylan"},
        version = LizardmanShamanPlugin.version,
        minClientVersion = "2.0.13",
        cardUrl = "",
        iconUrl = "",
        enabledByDefault = PluginConstants.DEFAULT_ENABLED,
        isExternal = PluginConstants.IS_EXTERNAL
)
@UnderDevelopment
public class LizardmanShamanPlugin extends Plugin {

    public static final String version = "2.1.0";

    private static final int ANIM_DEATH = 7196;

    @Inject
    private Client client;
    @Inject
    private LizardmanShamanConfig config;
    @Inject
    private OverlayManager overlayManager;
    @Inject
    private LizardmanShamanOverlay overlay;
    @Getter
    @Inject
    private LizardmanShamanScript script;

    @Provides
    LizardmanShamanConfig provideConfig(ConfigManager configManager) {
        return configManager.getConfig(LizardmanShamanConfig.class);
    }

    @Override
    protected void startUp() {
        overlayManager.add(overlay);
        script.run(config);
    }

    @Override
    protected void shutDown() {
        script.shutdown();
        overlayManager.remove(overlay);
    }

    /** Client thread: no logging here (GameChatAppender deadlock). The jump lands on the tile we're on NOW. */
    @Subscribe
    public void onAnimationChanged(AnimationChanged event) {
        if (!(event.getActor() instanceof NPC)) {
            return;
        }
        NPC npc = (NPC) event.getActor();
        Player local = client.getLocalPlayer();
        if (local == null) {
            return;
        }
        if (npc.getId() == LizardmanShamanScript.SPAWN_ID) {
            if (npc.getAnimation() == LizardmanShamanScript.ANIM_SPAWN_FUSE) {
                script.onSpawnFuse(npc.getIndex(), npc.getWorldLocation(), client.getTickCount());
            }
            return;
        }
        if (npc.getId() != LizardmanShamanScript.SHAMAN_ID) {
            return;
        }
        if (npc.getAnimation() == LizardmanShamanScript.ANIM_JUMP) {
            script.onJump(npc.getIndex(), local.getWorldLocation(), client.getTickCount());
        } else if (npc.getAnimation() == ANIM_DEATH
                && npc.getWorldLocation().distanceTo(local.getWorldLocation()) <= 10) {
            script.onShamanDeath(npc.getIndex(), client.getTickCount());
        }
    }
}
