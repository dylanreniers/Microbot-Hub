package net.runelite.client.plugins.custom.araxxor;

import net.runelite.client.config.Config;
import net.runelite.client.config.ConfigGroup;
import net.runelite.client.config.ConfigItem;
import net.runelite.client.config.ConfigSection;
import net.runelite.client.config.Range;
import net.runelite.client.plugins.microbot.inventorysetups.InventorySetup;
import net.runelite.client.plugins.microbot.util.prayer.Rs2PrayerEnum;

@ConfigGroup(AraxxorConfig.GROUP)
public interface AraxxorConfig extends Config {

    String GROUP = "customaraxxor";

    enum OffensivePrayer {
        PIETY("Piety", Rs2PrayerEnum.PIETY),
        CHIVALRY("Chivalry", Rs2PrayerEnum.CHIVALRY),
        ULTIMATE_STRENGTH("Ultimate Strength", Rs2PrayerEnum.ULTIMATE_STRENGTH),
        NONE("None", null);

        private final String label;
        private final Rs2PrayerEnum prayer;

        OffensivePrayer(String label, Rs2PrayerEnum prayer) {
            this.label = label;
            this.prayer = prayer;
        }

        public Rs2PrayerEnum getPrayer() {
            return prayer;
        }

        @Override
        public String toString() {
            return label;
        }
    }

    enum FightMethod {
        SIDE_STEP("Side step (circle boss)"),
        STEP_UNDER("Step under");

        private final String label;

        FightMethod(String label) {
            this.label = label;
        }

        @Override
        public String toString() {
            return label;
        }
    }

    enum MouseStyle {
        NATURAL("Natural (Fast Gamer Curves)"),
        DIRECT("Direct (Instant Click)");

        private final String label;

        MouseStyle(String label) {
            this.label = label;
        }

        @Override
        public String toString() {
            return label;
        }
    }

    enum CorpseChoice {
        HARVEST("Harvest"),
        DESTROY("Destroy");

        private final String option;

        CorpseChoice(String option) {
            this.option = option;
        }

        public String getOption() {
            return option;
        }

        @Override
        public String toString() {
            return option;
        }
    }

    enum Mode {
        AUTO("Auto (whole kill)"),
        ASSISTED("Assisted (dodges only)");

        private final String label;

        Mode(String label) {
            this.label = label;
        }

        @Override
        public String toString() {
            return label;
        }
    }

    // ---- Mode ----

    @ConfigItem(
            keyName = "mode",
            name = "Mode",
            description = "Auto: the whole kill and the trips. Assisted: you fight; the plugin only steps off an "
                    + "Acid Splatter about to land on you and walks the Acid Drip line (then attacks Araxxor again "
                    + "if you were attacking him). No prayers, food, gear or trips in assisted mode.",
            position = 0
    )
    default Mode mode() {
        return Mode.AUTO;
    }

    @ConfigItem(
            keyName = "showSpecialCountdown",
            name = "Show special countdown",
            description = "Above your character: which special comes next and in how many ticks "
                    + "(Acid Ball in big orange text), and the Acid Ball's path while it rolls.",
            position = 1
    )
    default boolean showSpecialCountdown() {
        return true;
    }

    // ---- Setups ----

    @ConfigSection(name = "Setups", description = "Inventory setups", position = 0)
    String setupsSection = "setups";

    @ConfigItem(
            keyName = "meleeSetup",
            name = "Melee setup",
            description = "Main setup: worn while fighting Araxxor, and loaded at the Ver Sinhaza bank between trips. "
                    + "Carry Drakan's medallion and 'Teleport to house' tablets.",
            section = setupsSection,
            position = 0
    )
    default InventorySetup meleeSetup() {
        return null;
    }

    @ConfigItem(
            keyName = "rangeSetup",
            name = "Range switch setup",
            description = "Setup whose equipment (crossbow/ammo) is worn to kill mirrorbacks and acidics from range. "
                    + "Only its equipment is used.",
            section = setupsSection,
            position = 1
    )
    default InventorySetup rangeSetup() {
        return null;
    }

    // ---- Fight ----

    @ConfigSection(name = "Fight", description = "Fight behaviour", position = 1)
    String fightSection = "fight";

    @ConfigItem(
            keyName = "offensivePrayer",
            name = "Offensive prayer",
            description = "Kept on during the fight, next to Protect from Melee",
            section = fightSection,
            position = 0
    )
    default OffensivePrayer offensivePrayer() {
        return OffensivePrayer.PIETY;
    }

    @ConfigItem(
            keyName = "fightMethod",
            name = "Fight method",
            description = "Method for dealing with cleaves and enrage: Side step (circle around the boss with each attack) or Step under",
            section = fightSection,
            position = 1
    )
    default FightMethod fightMethod() {
        return FightMethod.SIDE_STEP;
    }

    @ConfigItem(
            keyName = "killMirrorback",
            name = "Kill mirrorbacks (range)",
            description = "Switch to the range setup and kill mirrorbacks (they reflect damage dealt to Araxxor)",
            section = fightSection,
            position = 2
    )
    default boolean killMirrorback() {
        return true;
    }

    @ConfigItem(
            keyName = "killAcidic",
            name = "Kill acidics (range)",
            description = "Switch to the range setup and kill acidic araxytes (their death splatter is dodged)",
            section = fightSection,
            position = 3
    )
    default boolean killAcidic() {
        return true;
    }

    @ConfigItem(
            keyName = "lureRuptura",
            name = "Lure rupturas under Araxxor",
            description = "Stand on the side of Araxxor opposite a ruptura; when it is 1 tile away, run along the side so it explodes under him",
            section = fightSection,
            position = 4
    )
    default boolean lureRuptura() {
        return true;
    }

    @ConfigItem(
            keyName = "summonThrall",
            name = "Summon thrall",
            description = "Keep a ghost thrall up (Arceuus spellbook)",
            section = fightSection,
            position = 5
    )
    default boolean summonThrall() {
        return true;
    }

    @ConfigItem(
            keyName = "mouseStyle",
            name = "Mouse movement style",
            description = "Natural uses fast, realistic human gamer mouse curves (~80ms flick) with zero teleportation. Direct uses instant clicks.",
            section = fightSection,
            position = 6
    )
    default MouseStyle mouseStyle() {
        return MouseStyle.NATURAL;
    }

    // ---- Sustain ----

    @ConfigSection(name = "Sustain", description = "Eating and drinking", position = 2)
    String sustainSection = "sustain";

    @Range(min = 10, max = 90)
    @ConfigItem(keyName = "eatAtPercent", name = "Eat at HP %", description = "Eat below this HP percentage",
            section = sustainSection, position = 0)
    default int eatAtPercent() {
        return 55;
    }

    @Range(min = 10, max = 90)
    @ConfigItem(keyName = "enrageEatAtPercent", name = "Enraged: eat at HP %",
            description = "While enraged, eat below this HP percentage instead. Every bite there costs one "
                    + "step-under attack (food delays the next swing), so keep it lower than the normal one",
            section = sustainSection, position = 1)
    default int enrageEatAtPercent() {
        return 40;
    }

    @Range(min = 10, max = 100)
    @ConfigItem(keyName = "betweenKillsEatToPercent", name = "Between kills: eat to HP %",
            description = "While waiting for Araxxor to respawn, eat until HP is at least this percentage",
            section = sustainSection, position = 1)
    default int betweenKillsEatToPercent() {
        return 80;
    }

    @Range(min = 5, max = 90)
    @ConfigItem(keyName = "drinkPrayerAt", name = "Drink prayer at", description = "Drink a prayer potion at or below these prayer points",
            section = sustainSection, position = 2)
    default int drinkPrayerAt() {
        return 25;
    }

    @Range(min = 0, max = 20)
    @ConfigItem(keyName = "repotBoostBelow", name = "Re-pot boost below +",
            description = "Re-drink combat potions when the Attack, Strength or Defence boost drops below this "
                    + "(super combat, or super attack/strength/defence separately; 0 = never)",
            section = sustainSection, position = 3)
    default int repotBoostBelow() {
        return 5;
    }

    // ---- Trip ----

    @ConfigSection(name = "Trip", description = "Between kills", position = 3)
    String tripSection = "trip";

    @ConfigItem(keyName = "corpseChoice", name = "Corpse", description = "Harvest (loot) or Destroy (2x pet chance, no loot)",
            section = tripSection, position = 0)
    default CorpseChoice corpseChoice() {
        return CorpseChoice.HARVEST;
    }

    @Range(min = 0, max = 28)
    @ConfigItem(keyName = "minFood", name = "Min food for a kill", description = "Leave to restock below this many food",
            section = tripSection, position = 1)
    default int minFood() {
        return 6;
    }

    @Range(min = 0, max = 40)
    @ConfigItem(keyName = "minPrayerDoses", name = "Min prayer doses for a kill",
            description = "Leave to restock below this many prayer/restore doses", section = tripSection, position = 2)
    default int minPrayerDoses() {
        return 6;
    }

    @Range(min = 0, max = 60)
    @ConfigItem(keyName = "escapeHpPercent", name = "Escape at HP %",
            description = "Mid-fight: teleport out (Drakan's medallion) below this HP when out of food (0 = never)",
            section = tripSection, position = 3)
    default int escapeHpPercent() {
        return 30;
    }

    @ConfigItem(keyName = "restockAtBank", name = "Restock at Ver Sinhaza bank",
            description = "Load the melee setup at the Ver Sinhaza bank on every trip",
            section = tripSection, position = 4)
    default boolean restockAtBank() {
        return true;
    }

    @ConfigItem(keyName = "stopWhenTaskDone", name = "Stop when task is done",
            description = "When the slayer task is finished: POH restore -> Ver Sinhaza -> stop the plugin",
            section = tripSection, position = 5)
    default boolean stopWhenTaskDone() {
        return true;
    }
}
