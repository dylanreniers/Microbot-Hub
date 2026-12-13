package net.runelite.client.plugins.custom.thrallsummoner;

import lombok.Getter;
import lombok.RequiredArgsConstructor;
import net.runelite.client.config.Config;
import net.runelite.client.config.ConfigGroup;
import net.runelite.client.config.ConfigItem;
import net.runelite.client.plugins.microbot.util.magic.thralls.Rs2Thrall;

@ConfigGroup("customthrallsummoner")
public interface ThrallSummonerConfig extends Config {

    @RequiredArgsConstructor
    @Getter
    enum Thrall {
        GHOST("Ghost (magic)", new Rs2Thrall[]{
                Rs2Thrall.GREATER_GHOST, Rs2Thrall.SUPERIOR_GHOST, Rs2Thrall.LESSER_GHOST}),
        SKELETON("Skeleton (ranged)", new Rs2Thrall[]{
                Rs2Thrall.GREATER_SKELETON, Rs2Thrall.SUPERIOR_SKELETON, Rs2Thrall.LESSER_SKELETON}),
        ZOMBIE("Zombie (melee)", new Rs2Thrall[]{
                Rs2Thrall.GREATER_ZOMBIE, Rs2Thrall.SUPERIOR_ZOMBIE, Rs2Thrall.LESSER_ZOMBIE});

        private final String displayName;
        /** Strongest tier first: we summon the best one we have the level and runes for. */
        private final Rs2Thrall[] tiersStrongestFirst;

        @Override
        public String toString() {
            return displayName;
        }
    }

    @ConfigItem(
            keyName = "thrall",
            name = "Thrall",
            description = "Which thrall to keep up while in combat. Summons the strongest tier you can cast "
                    + "(Greater > Superior > Lesser). Needs the Arceuus spellbook and a Book of the Dead.",
            position = 0
    )
    default Thrall thrall() {
        return Thrall.GHOST;
    }
}
