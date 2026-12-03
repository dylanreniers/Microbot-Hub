package net.runelite.client.plugins.custom.arrowmaker.enums;

import lombok.Getter;
import lombok.RequiredArgsConstructor;
import net.runelite.api.gameval.ItemID;

// Matched by id: name matching is "contains", so "ascension bolts" would also hit the tipped bolts
@Getter
@RequiredArgsConstructor
public enum AscensionTipping {
    DIAMOND_TIPPED_ASCENSION("diamond bolt tips", ItemID.XBOWS_BOLT_TIPS_DIAMOND, ItemID.ASCENSION_BOLTS),
    ONYX_TIPPED_ASCENSION("onyx bolt tips", ItemID.XBOWS_BOLT_TIPS_ONYX, ItemID.ASCENSION_BOLTS);

    private final String name;
    private final int item1;
    private final int item2;

    @Override
    public String toString() {
        return name;
    }
}
