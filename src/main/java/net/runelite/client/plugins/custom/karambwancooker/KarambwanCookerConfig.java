package net.runelite.client.plugins.custom.karambwancooker;

import net.runelite.client.config.Config;
import net.runelite.client.config.ConfigGroup;
import net.runelite.client.config.ConfigItem;

@ConfigGroup("karambwancooker")
public interface KarambwanCookerConfig extends Config {

    @ConfigItem(
            keyName = "instantClicks",
            name = "Instant clicks",
            description = "Send the karambwan and range clicks without a mouse trajectory (the cursor jumps). "
                    + "Fastest, but less human-looking. Off: the cursor travels there, so keep the range "
                    + "close to the inventory on screen (camera angle/zoom) to fit each cycle in one tick.",
            position = 0
    )
    default boolean instantClicks() {
        return false;
    }

    @ConfigItem(
            keyName = "flickMs",
            name = "Mouse flick time (ms)",
            description = "With instant clicks off: how long the cursor takes to move to each click. "
                    + "Lower is faster; the karambwan-to-range hop has to fit inside one tick together with space.",
            position = 1
    )
    default int flickMs() {
        return 60;
    }
}
