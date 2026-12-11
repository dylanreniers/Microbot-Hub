package net.runelite.client.plugins.custom.prayerhelper;

import net.runelite.client.config.Config;
import net.runelite.client.config.ConfigGroup;
import net.runelite.client.config.ConfigItem;

/**
 * Projectile ids per protection prayer. Defaults are the Leviathan projectiles that the Projectile Override
 * plugin swaps in (blue = magic, green = ranged), so any NPC overridden to "Leviathan" works out of the box.
 */
@ConfigGroup("customprayerhelper")
public interface PrayerHelperConfig extends Config {

    @ConfigItem(
            keyName = "magicProjectileIds",
            name = "Magic projectile ids",
            description = "Comma-separated projectile ids that switch to Protect from Magic. "
                    + "2489 = Leviathan magic (blue).",
            position = 0
    )
    default String magicProjectileIds() {
        return "2489";
    }

    @ConfigItem(
            keyName = "rangedProjectileIds",
            name = "Ranged projectile ids",
            description = "Comma-separated projectile ids that switch to Protect from Missiles. "
                    + "2487 = Leviathan ranged (green).",
            position = 1
    )
    default String rangedProjectileIds() {
        return "2487";
    }

    @ConfigItem(
            keyName = "meleeProjectileIds",
            name = "Melee projectile ids",
            description = "Comma-separated projectile ids that switch to Protect from Melee. "
                    + "2488 = Leviathan melee. Empty by default.",
            position = 2
    )
    default String meleeProjectileIds() {
        return "";
    }
}
