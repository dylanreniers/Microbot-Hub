package net.runelite.client.plugins.custom.lizardmanshaman;

import net.runelite.client.config.Config;
import net.runelite.client.config.ConfigGroup;
import net.runelite.client.config.ConfigItem;
import net.runelite.client.config.ConfigSection;
import net.runelite.client.config.Range;
import net.runelite.client.plugins.microbot.inventorysetups.InventorySetup;

@ConfigGroup("customlizardmanshaman")
public interface LizardmanShamanConfig extends Config {

    @ConfigSection(
            name = "Trip",
            description = "Restocking",
            position = 0
    )
    String tripSection = "trip";

    @ConfigSection(
            name = "Sustain",
            description = "Eating and potion thresholds",
            position = 1
    )
    String sustainSection = "sustain";

    @ConfigSection(
            name = "Fight",
            description = "Special attack and dodging",
            position = 2
    )
    String fightSection = "fight";

    @ConfigSection(
            name = "Loot",
            description = "What to pick up",
            position = 3
    )
    String lootSection = "loot";

    @ConfigItem(
            keyName = "inventorySetup",
            name = "Inventory setup",
            description = "Gear and inventory loaded at the Farming Guild bank. A trip starts after a kill is "
                    + "looted once food, prayer potions, or antipoison (with under a minute of immunity) run out: "
                    + "house teleport (tablet, construction cape or spell) → pool → jewellery box to the Farming "
                    + "Guild → bank → walk back → Protect from Missiles → Mystical barrier.",
            section = tripSection,
            position = 0
    )
    default InventorySetup inventorySetup() {
        return null;
    }

    @ConfigItem(
            keyName = "eatAtPercent",
            name = "Eat at HP %",
            description = "Eat when hitpoints drop to this percentage. Out of food at this HP = restock right away.",
            section = sustainSection,
            position = 0
    )
    @Range(min = 10, max = 95)
    default int eatAtPercent() {
        return 50;
    }

    @ConfigItem(
            keyName = "prayerPotionAt",
            name = "Drink prayer at",
            description = "Drink a prayer potion at or below this many prayer points. "
                    + "Out of prayer potions at this level = restock right away.",
            section = sustainSection,
            position = 1
    )
    @Range(min = 1, max = 99)
    default int prayerPotionAt() {
        return 20;
    }

    @ConfigItem(
            keyName = "rangingRedrinkBoost",
            name = "Re-drink ranging at boost",
            description = "Drink a ranging potion when the Ranged boost falls to this many levels or less.",
            section = sustainSection,
            position = 2
    )
    @Range(min = 0, max = 20)
    default int rangingRedrinkBoost() {
        return 3;
    }

    @ConfigItem(
            keyName = "curePoison",
            name = "Cure poison",
            description = "Drink an antidote/antipoison when poisoned (Shayzien (5) blocks the acid, "
                    + "but the ranged attack can still poison).",
            section = sustainSection,
            position = 3
    )
    default boolean curePoison() {
        return true;
    }

    @ConfigItem(
            keyName = "useSpecialAttack",
            name = "Use special attack",
            description = "Spec the shaman we're fighting when there's enough energy (e.g. the blowpipe).",
            section = fightSection,
            position = 0
    )
    default boolean useSpecialAttack() {
        return true;
    }

    @ConfigItem(
            keyName = "specEnergy",
            name = "Spec energy %",
            description = "Special attack energy the weapon's spec costs.",
            section = fightSection,
            position = 1
    )
    @Range(min = 10, max = 100)
    default int specEnergy() {
        return 50;
    }

    @ConfigItem(
            keyName = "spawnSafeDistance",
            name = "Spawn safe distance",
            description = "How far to stand from a spawn when it explodes. We only move once its fuse "
                    + "starts (3 ticks before the blast). The blast is 3x3, so 2 is just clear of it.",
            section = fightSection,
            position = 2
    )
    @Range(min = 2, max = 4)
    default int spawnSafeDistance() {
        return 2;
    }

    @ConfigItem(
            keyName = "showOverlay",
            name = "Show danger tiles",
            description = "Draw jump landing zones, spawn danger and the dodge tile.",
            section = fightSection,
            position = 3
    )
    default boolean showOverlay() {
        return true;
    }

    @ConfigItem(
            keyName = "lootNames",
            name = "Loot items",
            description = "Comma-separated item names to pick up (partial, case-insensitive match).",
            section = lootSection,
            position = 0
    )
    default String lootNames() {
        return "Dragon warhammer, Xeric's talisman, Shaman mask, Death rune, Law rune, Nature rune, "
                + "Ranarr seed, Snapdragon seed, Torstol seed";
    }

    @ConfigItem(
            keyName = "alchItems",
            name = "Items to alch",
            description = "Comma-separated item names (partial, case-insensitive) to pick up and high-alch "
                    + "between kills. Needs nature/fire runes (rune pouch). Alchs mid-fight only when the "
                    + "inventory is full.",
            section = lootSection,
            position = 1
    )
    default String alchItems() {
        return "";
    }
}
