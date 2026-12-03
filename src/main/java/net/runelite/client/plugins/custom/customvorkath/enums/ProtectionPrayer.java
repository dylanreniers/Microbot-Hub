package net.runelite.client.plugins.custom.customvorkath.enums;

import lombok.Getter;
import lombok.RequiredArgsConstructor;
import net.runelite.client.plugins.microbot.util.prayer.Rs2PrayerEnum;

@Getter
@RequiredArgsConstructor
public enum ProtectionPrayer {
    PROTECT_FROM_MISSILES("Protect from Missiles", Rs2PrayerEnum.PROTECT_RANGE),
    PROTECT_FROM_MAGIC("Protect from Magic", Rs2PrayerEnum.PROTECT_MAGIC);

    private final String displayName;
    private final Rs2PrayerEnum prayer;

    @Override
    public String toString() {
        return displayName;
    }
}
