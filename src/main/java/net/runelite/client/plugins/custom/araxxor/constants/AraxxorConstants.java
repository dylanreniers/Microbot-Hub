package net.runelite.client.plugins.custom.araxxor.constants;

import net.runelite.api.coords.WorldPoint;
import net.runelite.api.gameval.InventoryID;
import net.runelite.api.gameval.ItemID;

import java.util.Set;

/**
 * Araxxor ids and timings, taken from the recorder logs + screen recordings of 2026-11-27 (two Acid Drip
 * fights; see the araxxorrecorder plugin). The lair is an instance: positions inside it are handled in
 * scene/local coordinates, never WorldPoints.
 */
public final class AraxxorConstants {

    private AraxxorConstants() {
    }

    // ---- NPCs ----
    public static final String ARAXXOR_NAME = "Araxxor";
    public static final int ARAXXOR_ID = 13668;
    public static final int ARAXXOR_CORPSE_ID = 13669;
    public static final int EGG_WHITE_ID = 13670;
    public static final int MIRRORBACK_ID = 13671;
    public static final int EGG_RED_ID = 13672;
    public static final int RUPTURA_ID = 13673;
    public static final int EGG_GREEN_ID = 13674;
    public static final int ACIDIC_ID = 13675;
    public static final int ARAXXOR_MAX_HP = 1020;
    /** Araxxor is 7x7; his local location is the centre tile, so the body spans centre +- this. */
    public static final int ARAXXOR_HALF_SIZE = 3;

    // ---- Araxxor animations ----
    public static final int ANIM_MELEE = 11480;
    /** Out-of-melee-range attack (magic against a melee-geared player), projectile 1622. */
    public static final int ANIM_RANGED_MAGIC = 11479;
    public static final int ANIM_ACID_DRIP = 11477;
    /** Acid splatter lob (warning gfx 2923 spawns on floor, pools land ~4 ticks later). */
    public static final int ANIM_ACID_SPLATTER = 11478;
    /** Acid Ball special (green south-east egg). */
    public static final int ANIM_ACID_BALL = 11476;
    public static final int ANIM_DEATH = 11481;
    public static final int ANIM_ENRAGE_1 = 11488;
    public static final int ANIM_ENRAGE_2 = 11489;
    /** Enraged cleave, same tick as the "Skree!" overhead. */
    public static final int ANIM_CLEAVE = 11487;
    public static final String CLEAVE_SHOUT = "Skree!";
    /** The cleave's damage (and its 1x3 acid pools) lands this many ticks after the shout. */
    public static final int CLEAVE_LAND_TICKS = 2;
    /** Our animations that are NOT a weapon swing: eat/drink, default block, bludgeon block (2026-12-08 log). */
    public static final Set<Integer> PLAYER_NON_ATTACK_ANIMS = Set.of(829, 424, 1156, 1666);

    // ---- Acid ----
    /** Acid pool game object, left by every special, the cleave and the acidic's death splatter. */
    public static final int ACID_POOL_OBJECT = 54148;
    /** On us while Acid Drip drips pools onto every tile we stand on (~7 ticks). */
    public static final int ACID_DRIP_PLAYER_SPOTANIM = 1626;
    public static final String ACID_DRIP_MESSAGE = "Araxxor covers you in venom";
    /** Acid Drip lasts ~7 ticks from the message; a little extra covers a missed spotanim read. */
    public static final int ACID_DRIP_TICKS = 8;
    /**
     * Acid Ball: an invisible 3x3 NPC that spawns 2 ticks after the animation just outside Araxxor, rolls
     * 2 tiles/tick in a straight line toward us in one of 8 directions (diagonals too: it spawned on his
     * corner and rolled diagonally onto us), hits the 3x3 around itself as it goes, drips a 1-wide pool trail on its centre line and splatters (gfx 2923)
     * where it hits the wall.
     */
    public static final int ACID_BALL_NPC = 13676;
    /** The ball's 3x3 body: centre line +- this. */
    public static final int ACID_BALL_HALF_WIDTH = 1;
    /** How far the band reaches from Araxxor's centre (the arena is ~25 tiles across). */
    public static final int ACID_BALL_REACH = 25;
    /** Fallback expiry if the ball's despawn is missed (it rolled for ~6-10 ticks in the recordings). */
    public static final int ACID_BALL_MAX_TICKS = 14;
    /** Specials: every 7th attack (6 regular attacks, 6 ticks apart, then the special) — 42 ticks apart... */
    public static final int BOSS_ATTACK_TICKS = 6;
    public static final int REGULAR_ATTACKS_PER_SPECIAL = 6;
    /** ...and an egg hatches 21 ticks before each one (recorder 2026-11-27: hatches T93/135, specials T114/156). */
    public static final int SPECIAL_AFTER_HATCH_TICKS = 21;
    /** Marks each tile of a death splatter (acidic araxyte, acid ball) ~4 ticks before the pools form. */
    public static final int SPLATTER_WARNING_GFX = 2923;
    public static final int SPLATTER_WARNING_TICKS = 6;

    // ---- Araxytes ----
    public static final int ARAXYTE_EXPLODE_ANIM = 11504;
    /** Step away once a ruptura gets this close (Chebyshev tiles): it detonates within ~2 tiles, and the
     *  damage falls off per tile (70 at 0, 49 at 1, 28 at 2, 7 at 3). At 3 we were still caught (49 hit,
     *  2026-11-27): it closes a tile while our step is still landing. */
    public static final int RUPTURA_DANGER_DISTANCE = 4;
    /** Protect from Melee back on this many ticks after a kill; he respawns ~22 ticks after it (2026-12-10). */
    public static final int RESPAWN_PRAYER_TICKS = 18;
    /** Where to step to: at least this far from the ruptura. */
    public static final int RUPTURA_SAFE_DISTANCE = 5;
    /** Lure (user's method): run back once the ruptura is this close. It starts exploding the tick it steps
     *  to 2 tiles from us and the damage lands the next tick (recorder 2026-12-06: T104 at 3, T105 at 2 +
     *  anim 11504, T106 hit 49). Clicking at 2 is a tick late (49, or 7 when one tile got away); clicking
     *  at 3 moves us 2 tiles on the same tick it steps in and sets itself off, so the blast misses. */
    public static final int RUPTURA_LURE_RUN_DISTANCE = 3;
    /** How far to run along the side when it's that close. */
    public static final int RUPTURA_LURE_RUN_TILES = 3;

    // ---- Lair / route ----
    public static final String LAIR_PROBE_NAME = "Egg";
    /** Ver Sinhaza, where Drakan's medallion lands. */
    public static final WorldPoint VER_SINHAZA = new WorldPoint(3649, 3230, 0);
    /** The Ver Sinhaza bank (where the user stood to bank). ~22 tiles south of the medallion landing spot —
     *  outside Rs2Bank.openBank()'s 20-tile object search, so walk here first. */
    public static final WorldPoint VER_SINHAZA_BANK = new WorldPoint(3651, 3208, 0);
    public static final String DRAKANS_MEDALLION = "Drakan's medallion";
    public static final String MEDALLION_VER_SINHAZA = "Ver Sinhaza";
    /** Cave entrance north-east of Darkmeyer ("Enter"). */
    public static final int CAVE_ENTRANCE_ID = 42594;
    public static final WorldPoint CAVE_ENTRANCE = new WorldPoint(3658, 3405, 0);
    /** Inside the cave, next to the web tunnel into the lair ("Squeeze-through"). */
    public static final int LAIR_TUNNEL_ID = 54161;
    public static final WorldPoint LAIR_TUNNEL_SPOT = new WorldPoint(3658, 9815, 0);
    public static final String HOUSE_TABLET = "Teleport to House";
    public static final String[] POH_POOLS = {
            "Ornate pool of Rejuvenation", "Fancy pool of Rejuvenation", "Pool of Rejuvenation",
            "Pool of Revitalisation", "Pool of Restoration"
    };

    /** Range-switch weapon (rune crossbow) attack range: araxytes are only shot once they're this close. */
    public static final int RANGED_ATTACK_RANGE = 7;

    // ---- Thrall ----
    /** "You resurrect a greater ghostly thrall." */
    public static final String THRALL_SUMMONED = "You resurrect a";
    public static final String THRALL_GONE = "thrall returns to the grave";

    // ---- Sustain ----
    public static final int SUSTAIN_COOLDOWN_TICKS = 3;
    public static final String VENOM_WEARING_OFF = "venom resistance is about to wear off";
    /** Chugging barrel (Mixology prepot device): "Drink" takes a dose of every potion loaded into it. */
    public static final int CHUGGING_BARREL_ID = ItemID.MM_PREPOT_DEVICE;
    /** The barrel's contents; null when the server hasn't sent it, empty when the barrel ran dry. */
    public static final int CHUGGING_BARREL_INV = InventoryID.PREPOT_DEVICE_INV;

    // ---- Misc ----
    /** Ticks to wait for a clicked prayer to show as active before clicking it again. */
    public static final int PRAYER_PENDING_TICKS = 2;
    public static final int LOOT_RANGE = 12;
}
