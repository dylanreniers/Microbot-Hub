package net.runelite.client.plugins.custom.degrime;

import lombok.Getter;
import lombok.RequiredArgsConstructor;
import net.runelite.api.gameval.ItemID;
import net.runelite.client.config.Config;
import net.runelite.client.config.ConfigGroup;
import net.runelite.client.config.ConfigInformation;
import net.runelite.client.config.ConfigItem;

import java.util.EnumSet;
import java.util.Set;

@ConfigGroup("customdegrime")
@ConfigInformation(
        "▪ Cleans grimy herbs from your bank with the Degrime spell (Arceuus spellbook, 70 Magic).<br /><br />" +
                "▪ Stand at a bank with Earth + Nature runes in your inventory or rune pouch " +
                "(or an earth staff equipped).<br /><br />" +
                "▪ Herbs above your Herblore level are skipped. Stops when none of the selected herbs are left."
)
public interface DegrimeConfig extends Config {

    @RequiredArgsConstructor
    @Getter
    enum Herb {
        GUAM("Guam", 3, ItemID.UNIDENTIFIED_GUAM, ItemID.GUAM_LEAF),
        MARRENTILL("Marrentill", 5, ItemID.UNIDENTIFIED_MARENTILL, ItemID.MARENTILL),
        TARROMIN("Tarromin", 11, ItemID.UNIDENTIFIED_TARROMIN, ItemID.TARROMIN),
        HARRALANDER("Harralander", 20, ItemID.UNIDENTIFIED_HARRALANDER, ItemID.HARRALANDER),
        RANARR("Ranarr", 25, ItemID.UNIDENTIFIED_RANARR, ItemID.RANARR_WEED),
        TOADFLAX("Toadflax", 30, ItemID.UNIDENTIFIED_TOADFLAX, ItemID.TOADFLAX),
        IRIT("Irit", 40, ItemID.UNIDENTIFIED_IRIT, ItemID.IRIT_LEAF),
        AVANTOE("Avantoe", 48, ItemID.UNIDENTIFIED_AVANTOE, ItemID.AVANTOE),
        KWUARM("Kwuarm", 54, ItemID.UNIDENTIFIED_KWUARM, ItemID.KWUARM),
        SNAPDRAGON("Snapdragon", 59, ItemID.UNIDENTIFIED_SNAPDRAGON, ItemID.SNAPDRAGON),
        CADANTINE("Cadantine", 65, ItemID.UNIDENTIFIED_CADANTINE, ItemID.CADANTINE),
        LANTADYME("Lantadyme", 67, ItemID.UNIDENTIFIED_LANTADYME, ItemID.LANTADYME),
        DWARF_WEED("Dwarf weed", 70, ItemID.UNIDENTIFIED_DWARF_WEED, ItemID.DWARF_WEED),
        TORSTOL("Torstol", 75, ItemID.UNIDENTIFIED_TORSTOL, ItemID.TORSTOL);

        private final String displayName;
        /** Herblore level needed to clean it; Degrime leaves herbs above your level grimy. */
        private final int level;
        private final int grimyId;
        private final int cleanId;

        @Override
        public String toString() {
            return displayName;
        }
    }

    @ConfigItem(
            keyName = "herbs",
            name = "Herbs",
            description = "Grimy herbs to clean (ctrl/shift-click to select several)",
            position = 0
    )
    default Set<Herb> herbs() {
        return EnumSet.noneOf(Herb.class);
    }
}
