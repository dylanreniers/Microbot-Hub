package net.runelite.client.plugins.custom.araxxorrecorder;

import net.runelite.client.config.Config;
import net.runelite.client.config.ConfigGroup;
import net.runelite.client.config.ConfigItem;

@ConfigGroup("customaraxxorrecorder")
public interface AraxxorRecorderConfig extends Config {

    @ConfigItem(
            keyName = "recordEverywhere",
            name = "Record everywhere",
            description = "Record game events even when no Araxxor/araxyte is loaded (menu clicks are always recorded)",
            position = 0
    )
    default boolean recordEverywhere() {
        return false;
    }

    @ConfigItem(
            keyName = "tickSnapshots",
            name = "Per-tick snapshots",
            description = "Write a line every tick with player/boss/araxyte positions, animations and HP",
            position = 1
    )
    default boolean tickSnapshots() {
        return true;
    }

    @ConfigItem(
            keyName = "objects",
            name = "Object spawns",
            description = "Record game/ground object spawns and despawns (acid pools, eggs, webs)",
            position = 2
    )
    default boolean objects() {
        return true;
    }

    @ConfigItem(
            keyName = "varbits",
            name = "Varbit changes",
            description = "Record varbit/varp changes (noisy, but can expose enrage/special-attack state)",
            position = 3
    )
    default boolean varbits() {
        return true;
    }
}
