package net.runelite.client.plugins.custom.thrallsummoner;

import com.google.inject.Provides;
import net.runelite.api.Client;
import net.runelite.api.GameState;
import net.runelite.api.Skill;
import net.runelite.api.events.ChatMessage;
import net.runelite.api.events.GameStateChanged;
import net.runelite.client.config.ConfigManager;
import net.runelite.client.eventbus.Subscribe;
import net.runelite.client.plugins.Plugin;
import net.runelite.client.plugins.PluginDescriptor;
import net.runelite.client.plugins.UnderDevelopment;
import net.runelite.client.plugins.microbot.PluginConstants;

import javax.inject.Inject;

/**
 * Generic thrall upkeep: while in combat, summons the configured thrall whenever none is up.
 *
 * Event handlers run on the client thread: no logging there, it can deadlock via GameChatAppender.
 */
@PluginDescriptor(
        name = "Thrall Summoner (Custom)",
        description = "Keeps a thrall up while you're in combat (Arceuus spellbook). Ghost by default.",
        tags = {"thrall", "arceuus", "magic", "pvm", "custom"},
        authors = {"Dylan"},
        version = ThrallSummonerPlugin.version,
        minClientVersion = "2.0.13",
        cardUrl = "",
        iconUrl = "",
        enabledByDefault = PluginConstants.DEFAULT_ENABLED,
        isExternal = PluginConstants.IS_EXTERNAL
)
@UnderDevelopment
public class ThrallSummonerPlugin extends Plugin {

    public static final String version = "1.0.0";

    /** "You resurrect a greater ghostly thrall." */
    private static final String THRALL_SUMMONED = "You resurrect a";
    private static final String THRALL_GONE = "thrall returns to the grave";

    @Inject
    private Client client;
    @Inject
    private ThrallSummonerConfig config;
    @Inject
    private ThrallSummonerScript script;

    @Provides
    ThrallSummonerConfig provideConfig(ConfigManager configManager) {
        return configManager.getConfig(ThrallSummonerConfig.class);
    }

    @Override
    protected void startUp() {
        script.run(config);
    }

    @Override
    protected void shutDown() {
        script.shutdown();
    }

    @Subscribe
    public void onChatMessage(ChatMessage event) {
        String message = event.getMessage();
        if (message.contains(THRALL_SUMMONED)) {
            // Lasts 0.6s (one tick) per Magic level.
            script.setThrallUntilTick(client.getTickCount() + client.getRealSkillLevel(Skill.MAGIC));
        } else if (message.contains(THRALL_GONE)) {
            script.setThrallUntilTick(-1);
        }
    }

    @Subscribe
    public void onGameStateChanged(GameStateChanged event) {
        GameState state = event.getGameState();
        // Teleport / hop / logout: the thrall doesn't follow us.
        if (state == GameState.LOADING || state == GameState.HOPPING || state == GameState.LOGIN_SCREEN) {
            script.setThrallUntilTick(-1);
        }
    }
}
