package net.runelite.client.plugins.custom.degrime;

import com.google.inject.Provides;
import net.runelite.client.config.ConfigManager;
import net.runelite.client.plugins.Plugin;
import net.runelite.client.plugins.PluginDescriptor;
import net.runelite.client.plugins.UnderDevelopment;
import net.runelite.client.plugins.microbot.PluginConstants;

import javax.inject.Inject;

@PluginDescriptor(
        name = "Degrime (Custom)",
        description = "Cleans the selected grimy herbs from your bank with the Degrime spell (Arceuus).",
        tags = {"degrime", "herblore", "herbs", "arceuus", "magic", "custom"},
        authors = {"Dylan"},
        version = DegrimePlugin.version,
        minClientVersion = "2.0.13",
        cardUrl = "",
        iconUrl = "",
        enabledByDefault = PluginConstants.DEFAULT_ENABLED,
        isExternal = PluginConstants.IS_EXTERNAL
)
@UnderDevelopment
public class DegrimePlugin extends Plugin {

    public static final String version = "1.0.0";

    @Inject
    private DegrimeConfig config;
    @Inject
    private DegrimeScript script;

    @Provides
    DegrimeConfig provideConfig(ConfigManager configManager) {
        return configManager.getConfig(DegrimeConfig.class);
    }

    @Override
    protected void startUp() {
        script.run(config);
    }

    @Override
    protected void shutDown() {
        script.shutdown();
    }
}
