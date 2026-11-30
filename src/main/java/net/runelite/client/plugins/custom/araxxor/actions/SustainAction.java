package net.runelite.client.plugins.custom.araxxor.actions;

import lombok.extern.slf4j.Slf4j;
import net.runelite.api.Skill;
import net.runelite.client.plugins.custom.araxxor.constants.AraxxorConstants;
import net.runelite.client.plugins.microbot.util.inventory.Rs2Inventory;
import net.runelite.client.plugins.microbot.util.inventory.Rs2ItemModel;
import net.runelite.client.plugins.microbot.util.misc.Rs2Potion;
import net.runelite.client.plugins.microbot.util.player.Rs2Player;

/**
 * Eats, drinks prayer, keeps anti-venom up and re-pots combat stats while in the lair (also while waiting
 * for the respawn, so the first kill starts boosted). One eat/drink per
 * {@value AraxxorConstants#SUSTAIN_COOLDOWN_TICKS} ticks so a dose registers before the next; never on a
 * tick a dodge clicked.
 */
@Slf4j
public class SustainAction implements AraxxorAction {

    /** After an anti-venom dose, don't drink another for this long unless the game warns it's wearing off. */
    private static final int VENOM_RECHECK_TICKS = 50;

    private int lastVenomTick = -1000;

    @Override
    public int order() {
        return 300;
    }

    @Override
    public String key() {
        return "sustain";
    }

    @Override
    public boolean needsExecution(AraxxorState state) {
        AraxxorContext ctx = state.context();
        if (ctx.getPhase() != AraxxorContext.Phase.FIGHT || state.executed("dodge") || state.executed("ruptura")
                || AraxxorHelpers.tick() - ctx.getLastSustainTick() < AraxxorConstants.SUSTAIN_COOLDOWN_TICKS) {
            return false;
        }
        if (state.walkUnder() && !enrageAllows(state)) {
            return false;
        }
        return next(state) != null;
    }

    /**
     * During the walk-under enrage the cleave cycle owns ticks +0 (outside), +1 (attack) and +2 (under); +4 is
     * the next shout. Eat/drink only on +3 (or when no shout came for a while) — the earlier "+3 or later, or
     * HP below 35%" let a drink/eat take the attack tick (and the shout tick) every cycle, so the bot never
     * attacked. Critically low HP may eat (food only) on the attack tick.
     */
    private boolean enrageAllows(AraxxorState state) {
        int sinceShout = AraxxorHelpers.tick() - state.context().getCleaveTick();
        if (sinceShout == ENRAGE_FREE_TICK || sinceShout > ENRAGE_CYCLE) {
            return true;
        }
        return sinceShout == ENRAGE_ATTACK_TICK && "eat".equals(next(state))
                && Rs2Player.getHealthPercentage() <= ENRAGE_CRITICAL_HP_PERCENT;
    }

    private static final int ENRAGE_ATTACK_TICK = 1;
    private static final int ENRAGE_FREE_TICK = 3;
    private static final int ENRAGE_CYCLE = 4;
    private static final int ENRAGE_CRITICAL_HP_PERCENT = 25;

    @Override
    public Object execute(AraxxorState state) {
        String what = next(state);
        if (what == null || !state.claimClick()) {
            return null;
        }
        AraxxorContext ctx = state.context();
        ctx.setLastSustainTick(AraxxorHelpers.tick());
        boolean done;
        switch (what) {
            case "eat":
                done = Rs2Player.useFood();
                break;
            case "prayer":
                done = Rs2Player.drinkPrayerPotionAt(state.config().drinkPrayerAt());
                break;
            case "anti-venom":
                done = drink(Rs2Potion.getAntiVenomVariants().toArray(new String[0]));
                ctx.setVenomRefreshPending(false);
                lastVenomTick = AraxxorHelpers.tick();
                break;
            default:
                Rs2ItemModel combat = combatPotion(state);
                done = combat != null && Rs2Inventory.interact(combat, "Drink");
                what = combat == null ? what : "combat potion (" + combat.getName() + ")";
                break;
        }
        log.info("[araxxor] {} (hp {}%, prayer {}) -> {}", what, (int) Rs2Player.getHealthPercentage(),
                Rs2Player.getBoostedSkillLevel(Skill.PRAYER), done);
        return done;
    }

    /** What to consume next, most urgent first; null if nothing. */
    private String next(AraxxorState state) {
        if (Rs2Player.getHealthPercentage() <= state.config().eatAtPercent()
                && !Rs2Inventory.getInventoryFood().isEmpty()) {
            return "eat";
        }
        if (Rs2Player.getBoostedSkillLevel(Skill.PRAYER) <= state.config().drinkPrayerAt() && hasPrayerPotion()) {
            return "prayer";
        }
        if (needsAntiVenom(state.context()) && has(Rs2Potion.getAntiVenomVariants().toArray(new String[0]))) {
            return "anti-venom";
        }
        if (combatPotion(state) != null) {
            return "combat potion";
        }
        return null;
    }

    /** A combat potion and the melee stats it boosts. Divine and normal variants share a base name prefix
     *  only partly, so each is listed. */
    private static final Object[][] COMBAT_POTIONS = {
            {"Divine super combat potion", new Skill[]{Skill.ATTACK, Skill.STRENGTH, Skill.DEFENCE}},
            {"Super combat potion", new Skill[]{Skill.ATTACK, Skill.STRENGTH, Skill.DEFENCE}},
            {"Combat potion", new Skill[]{Skill.ATTACK, Skill.STRENGTH}},
            {"Divine super attack potion", new Skill[]{Skill.ATTACK}},
            {"Super attack", new Skill[]{Skill.ATTACK}},
            {"Attack potion", new Skill[]{Skill.ATTACK}},
            {"Divine super strength potion", new Skill[]{Skill.STRENGTH}},
            {"Super strength", new Skill[]{Skill.STRENGTH}},
            {"Strength potion", new Skill[]{Skill.STRENGTH}},
            {"Divine super defence potion", new Skill[]{Skill.DEFENCE}},
            {"Super defence", new Skill[]{Skill.DEFENCE}},
            {"Defence potion", new Skill[]{Skill.DEFENCE}},
    };

    /**
     * The carried combat potion that re-boosts the most melee stats whose boost dropped below the configured
     * margin (Attack, Strength and Defence each tracked on their own); null if none is low or none fits.
     */
    private static Rs2ItemModel combatPotion(AraxxorState state) {
        int repot = state.config().repotBoostBelow();
        if (repot <= 0) {
            return null;
        }
        Rs2ItemModel best = null;
        int bestCovered = 0;
        for (Object[] entry : COMBAT_POTIONS) {
            int covered = 0;
            for (Skill skill : (Skill[]) entry[1]) {
                if (Rs2Player.getBoostedSkillLevel(skill) - Rs2Player.getRealSkillLevel(skill) < repot) {
                    covered++;
                }
            }
            if (covered > bestCovered) {
                Rs2ItemModel potion = potion(new String[]{(String) entry[0]});
                if (potion != null) {
                    best = potion;
                    bestCovered = covered;
                }
            }
        }
        return best;
    }

    private boolean needsAntiVenom(AraxxorContext ctx) {
        if (ctx.isVenomRefreshPending()) {
            return true;
        }
        return !Rs2Player.hasAntiVenomActive() && AraxxorHelpers.tick() - lastVenomTick > VENOM_RECHECK_TICKS;
    }

    private static boolean hasPrayerPotion() {
        return has(Rs2Potion.getPrayerPotionsVariants().toArray(new String[0]));
    }

    private static boolean has(String[] names) {
        return potion(names) != null;
    }

    private static boolean drink(String[] names) {
        Rs2ItemModel potion = potion(names);
        return potion != null && Rs2Inventory.interact(potion, "Drink");
    }

    /** A dosed potion whose name starts with one of {@code names} (e.g. "Anti-venom+(3)"). */
    private static Rs2ItemModel potion(String[] names) {
        for (Rs2ItemModel item : Rs2Inventory.all()) {
            String name = item.getName();
            if (name == null || !name.endsWith(")")) {
                continue;
            }
            for (String base : names) {
                if (name.toLowerCase().startsWith(base.toLowerCase() + "(")) {
                    return item;
                }
            }
        }
        return null;
    }
}
