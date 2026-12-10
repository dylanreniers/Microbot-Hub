package net.runelite.client.plugins.custom.karambwancooker;

import com.google.inject.Provides;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.events.WidgetLoaded;
import net.runelite.api.gameval.InterfaceID;
import net.runelite.client.config.ConfigManager;
import net.runelite.client.eventbus.Subscribe;
import net.runelite.client.plugins.Plugin;
import net.runelite.client.plugins.PluginDescriptor;
import net.runelite.client.plugins.UnderDevelopment;
import net.runelite.client.plugins.microbot.PluginConstants;
import net.runelite.client.ui.overlay.OverlayManager;

import javax.inject.Inject;
import java.time.Instant;

@PluginDescriptor(
        name = "Karambwan 1-tick Cooker (Custom)",
        description = "1-tick cooks raw karambwans on the nearest range: use karambwan on range, press space "
                + "on the cook dialog, repeat. Banks (deposit all, withdraw all raw) when out of raw karambwans.",
        tags = {"cooking", "karambwan", "1-tick", "custom"},
        authors = {"Dylan"},
        version = KarambwanCookerPlugin.version,
        minClientVersion = "2.0.13",
        cardUrl = "",
        iconUrl = "",
        enabledByDefault = PluginConstants.DEFAULT_ENABLED,
        isExternal = PluginConstants.IS_EXTERNAL
)
@Slf4j
@UnderDevelopment
public class KarambwanCookerPlugin extends Plugin {

    public static final String version = "1.5.1";

    @Getter
    private Instant startTime;

    @Inject
    private KarambwanCookerConfig config;
    @Inject
    private OverlayManager overlayManager;
    @Inject
    private KarambwanCookerOverlay overlay;
    @Inject
    private KarambwanCookerScript script;

    @Provides
    KarambwanCookerConfig provideConfig(ConfigManager configManager) {
        return configManager.getConfig(KarambwanCookerConfig.class);
    }

    public KarambwanCookerScript getScript() {
        return script;
    }

    @Override
    protected void startUp() {
        startTime = Instant.now();
        if (overlayManager != null) {
            overlayManager.add(overlay);
        }
        script.run(config);
    }

    @Override
    protected void shutDown() {
        script.shutdown();
        startTime = null;
        if (overlayManager != null) {
            overlayManager.remove(overlay);
        }
    }

    @Subscribe
    public void onWidgetLoaded(WidgetLoaded event) {
        if (event.getGroupId() == InterfaceID.SKILLMULTI) {
            script.onDialogOpened();
        }
    }
}
