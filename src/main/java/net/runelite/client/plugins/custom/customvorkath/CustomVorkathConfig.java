package net.runelite.client.plugins.custom.customvorkath;

import net.runelite.client.config.Config;
import net.runelite.client.config.ConfigGroup;
import net.runelite.client.config.ConfigItem;
import net.runelite.client.config.ConfigSection;
import net.runelite.client.plugins.custom.customvorkath.enums.ProtectionPrayer;
import net.runelite.client.plugins.microbot.inventorysetups.InventorySetup;
import net.runelite.client.plugins.custom.customvorkath.enums.Teleport;

@ConfigGroup("customvorkath")
public interface CustomVorkathConfig extends Config {
    @ConfigItem(
            keyName = "guide",
            name = "How to use",
            description = "How to use this plugin",
            position = 0
    )
    default String GUIDE() {
        return "1. Make an inventory setup with the Inventory Setups plugin and pick it under Setups > Main setup\n" +
                "More information about inventory plugin: https://github.com/dillydill123/inventory-setups?tab=readme-ov-file#creating-a-new-setup\n" +
                "2. Optional: pick an acid phase setup and carry its gear in the main setup's inventory\n" +
                "3. Make sure to start at a bank";
    }

    @ConfigSection(
            name = "Setups",
            description = "Inventory setups",
            position = 1
    )
    String setupSection = "Setups";

    @ConfigItem(
            keyName = "mainSetup",
            name = "Main setup",
            description = "Setup loaded at the bank and worn for the regular phases. Read by name when the plugin starts, so later edits to it are picked up on the next start",
            position = 0,
            section = setupSection
    )
    default InventorySetup mainSetup() {
        return null;
    }

    @ConfigItem(
            keyName = "acidSetup",
            name = "Acid phase setup",
            description = "Optional, only used with the woox walk on. Only its equipment is used: worn for the acid phase (e.g. a fast weapon for the woox walk) and swapped back afterwards. Carry these items in the main setup's inventory. Ammo is never swapped",
            position = 1,
            section = setupSection
    )
    default InventorySetup acidSetup() {
        return null;
    }

    @ConfigSection(
            name = "Loot",
            description = "Loot",
            position = 3
    )
    String lootSection = "Loot";

    @ConfigSection(
            name = "Teleports",
            description = "Teleports",
            position = 4
    )
    String teleportSection = "Teleports";

    @ConfigSection(
            name = "POH",
            description = "POH",
            position = 5
    )
    String pohSection = "POH";

    @ConfigSection(
            name = "Prayers",
            description = "Prayers",
            position = 6
    )
    String prayerSection = "Prayers";

    @ConfigItem(
            keyName = "protectionPrayer",
            name = "Protection prayer",
            description = "Overhead prayer to use against Vorkath. Pick Protect from Magic when your setup handles his ranged attacks better than his magic ones",
            position = 0,
            section = prayerSection
    )
    default ProtectionPrayer protectionPrayer() {
        return ProtectionPrayer.PROTECT_FROM_MISSILES;
    }

    @ConfigSection(
            name = "Supplies",
            description = "Supplies",
            position = 8
    )
    String suppliesSection = "Supplies";

    @ConfigItem(
            keyName = "useAntiVenom",
            name = "Use anti-venom",
            description = "Drink anti-venom before the fight and leave when you run out. Turn off when you are protected another way, e.g. a Serpentine helm",
            position = 0,
            section = suppliesSection
    )
    default boolean useAntiVenom() {
        return true;
    }

    @ConfigSection(
            name = "Acid phase",
            description = "Acid phase",
            position = 7
    )
    String acidSection = "Acid phase";

    @ConfigItem(
            keyName = "wooxWalk",
            name = "Woox walk",
            description = "Stand at your weapon's max range during the fight, and in the acid phase alternate every tick between attacking (one step forward into range) and stepping back out of range. Needs a ranged weapon; falls back to the normal acid walk when the tiles don't fit",
            position = 0,
            section = acidSection
    )
    default boolean wooxWalk() {
        return false;
    }

    @ConfigItem(
            keyName = "attackAtRunEnds",
            name = "Attack at run ends",
            description = "Normal acid walk (woox walk off or not possible): attack once at each end of the run, then walk back. Only when the weapon reaches Vorkath from where you stand, so it never steps toward him",
            position = 1,
            section = acidSection
    )
    default boolean attackAtRunEnds() {
        return true;
    }

    @ConfigItem(
            keyName = "Teleport",
            name = "Teleport",
            description = "Choose your mode of Teleport",
            position = 0,
            section = teleportSection
    )
    default net.runelite.client.plugins.custom.customvorkath.enums.Teleport teleportMode()
    {
        return Teleport.VARROCK_TAB;
    }

    @ConfigItem(
            keyName = "Price of items to loot",
            name = "Price of items to loot",
            description = "Price of items to loot comma seperated",
            position = 0,
            section = lootSection
    )
    default int priceOfItemsToLoot()
    {
        return 5000;
    }

    @ConfigItem(
            keyName = "SellItemsAtXKills",
            name = "Sell items every X kills",
            description = "Sell items every X kills",
            position = 1,
            section = lootSection
    )
    default int SellItemsAtXKills()
    {
        return 15;
    }

    @ConfigItem(
            keyName = "ItemsToNotSell",
            name = "Items to not sell",
            description = "Items to not sell comma seperated",
            position = 2,
            section = lootSection
    )
    default String ItemsToNotSell()
    {
        return "item1,item2";
    }

    @ConfigItem(
            keyName = "KillsPerTrip",
            name = "KC per Trip",
            description = "kills per trip before banking(0 to disable it)",
            position = 1,
            section = lootSection
    )
    default int KillsPerTrip() {
        return 0;
    }

    @ConfigItem(
            keyName = "PohInRellekka",
            name = "POH in Rellekka",
            description = "Teleport to POH in Rellekka and exit via portal",
            position = 0,
            section = pohSection
    )
    default boolean pohInRellekka() {
    return false;
    }

    @ConfigItem(
            keyName = "RejuvenationPool",
            name = "Rejuvenation Pool",
            description = "Use POH rejuv Pool to restore stats",
            position = 1,
            section = pohSection
    )
    default boolean rejuvinationPool() {
        return false;
    }
}
