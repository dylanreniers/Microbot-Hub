package net.runelite.client.plugins.custom.araxxor.actions;

import lombok.extern.slf4j.Slf4j;
import net.runelite.client.plugins.custom.araxxor.AraxxorConfig;
import net.runelite.client.plugins.custom.araxxor.constants.AraxxorConstants;
import net.runelite.client.plugins.microbot.Microbot;
import net.runelite.client.plugins.microbot.util.dialogues.Rs2Dialogue;
import net.runelite.client.plugins.microbot.util.grounditem.LootingParameters;
import net.runelite.client.plugins.microbot.util.grounditem.Rs2GroundItem;
import net.runelite.client.plugins.microbot.util.inventory.Rs2Inventory;
import net.runelite.client.plugins.microbot.util.inventory.Rs2ItemModel;
import net.runelite.client.plugins.microbot.util.misc.Rs2Potion;
import net.runelite.client.plugins.microbot.util.player.Rs2Player;
import net.runelite.client.plugins.microbot.util.prayer.Rs2Prayer;
import net.runelite.client.plugins.microbot.util.skills.slayer.Rs2Slayer;

import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static net.runelite.client.plugins.microbot.util.Global.sleep;
import static net.runelite.client.plugins.microbot.util.Global.sleepUntil;

/**
 * After the kill, as one blocking sequence (nothing else needs to run between kills): prayers off ->
 * Harvest or Destroy the corpse (Destroy asks for confirmation) -> pick up what Harvest spilled on the floor
 * -> decide: slayer task done -> FINISH, supplies low -> TRAVEL, otherwise FIGHT (he respawns 15 ticks
 * after the corpse choice).
 */
@Slf4j
public class PostKillAction implements AraxxorAction {

    private static final Pattern DOSES = Pattern.compile("\\((\\d)\\)$");
    private static final int CORPSE_ATTEMPTS = 3;
    private static final int CORPSE_TIMEOUT_MS = 5_000;
    /** Harvest puts the loot in the inventory; only what doesn't fit lands on the floor. */
    private static final long LOOT_MAX_MS = 12_000;

    @Override
    public int order() {
        return 700;
    }

    @Override
    public String key() {
        return "post-kill";
    }

    @Override
    public boolean needsExecution(AraxxorState state) {
        AraxxorContext ctx = state.context();
        return ctx.getPhase() == AraxxorContext.Phase.FIGHT && ctx.isCorpsePresent() && ctx.getBoss() == null;
    }

    @Override
    public Object execute(AraxxorState state) {
        AraxxorContext ctx = state.context();
        ctx.setPhase(AraxxorContext.Phase.POST_KILL);
        ctx.setKills(ctx.getKills() + 1);
        log.info("[araxxor] kill #{} done", ctx.getKills());
        Rs2Prayer.disableAllPrayers();

        AraxxorConfig.CorpseChoice choice = state.config().corpseChoice();
        if (!useCorpse(ctx, choice)) {
            log.warn("[araxxor] couldn't {} the corpse — stopping", choice);
            ctx.setPhase(AraxxorContext.Phase.STOPPED);
            return "corpse-failed";
        }
        if (choice == AraxxorConfig.CorpseChoice.HARVEST) {
            loot();
        }

        AraxxorContext.Phase next = nextPhase(state);
        log.info("[araxxor] after kill #{}: {} food, {} prayer doses, task left {} -> {}", ctx.getKills(),
                Rs2Inventory.getInventoryFood().size(), prayerDoses(), Rs2Slayer.getSlayerTaskSize(), next);
        ctx.setPhase(next);
        return next;
    }

    private boolean useCorpse(AraxxorContext ctx, AraxxorConfig.CorpseChoice choice) {
        String option = choice.getOption();
        for (int attempt = 1; attempt <= CORPSE_ATTEMPTS && ctx.isCorpsePresent(); attempt++) {
            Boolean clicked = Microbot.getClientThread().invoke((Supplier<Boolean>) () -> Microbot.getRs2NpcCache().query()
                    .withId(AraxxorConstants.ARAXXOR_CORPSE_ID)
                    .interact(option));
            log.info("[araxxor] {} corpse (attempt {}) -> {}", option, attempt, clicked);
            if (choice == AraxxorConfig.CorpseChoice.DESTROY
                    && sleepUntil(Rs2Dialogue::isInDialogue, 3_000)) {
                // Confirmation prompt; the exact wording isn't recorded yet.
                Rs2Dialogue.clickOption("Yes", "Destroy");
            }
            if (sleepUntil(() -> !ctx.isCorpsePresent(), CORPSE_TIMEOUT_MS)) {
                return true;
            }
        }
        return !ctx.isCorpsePresent();
    }

    private void loot() {
        LootingParameters all = new LootingParameters(0, Integer.MAX_VALUE, AraxxorConstants.LOOT_RANGE, 1, 0,
                false, false, new String[0]);
        long deadline = System.currentTimeMillis() + LOOT_MAX_MS;
        sleep(1_200, 1_800); // let any overflow land
        while (System.currentTimeMillis() < deadline) {
            if (Rs2Inventory.isFull() && !Rs2Inventory.getInventoryFood().isEmpty()) {
                Rs2Player.eatAt(100, true);
                sleep(600, 900);
            }
            boolean looted = Rs2GroundItem.lootItemBasedOnValue(all);
            looted |= Rs2GroundItem.lootUntradables(all);
            looted |= Rs2GroundItem.lootCoins(all);
            if (!looted) {
                return;
            }
            sleep(600, 900);
        }
    }

    private AraxxorContext.Phase nextPhase(AraxxorState state) {
        if (state.config().stopWhenTaskDone() && !Rs2Slayer.hasSlayerTask()) {
            return AraxxorContext.Phase.FINISH;
        }
        if (Rs2Inventory.getInventoryFood().size() < state.config().minFood()
                || prayerDoses() < state.config().minPrayerDoses()) {
            return AraxxorContext.Phase.TRAVEL;
        }
        return AraxxorContext.Phase.FIGHT;
    }

    private static int prayerDoses() {
        int doses = 0;
        for (Rs2ItemModel item : Rs2Inventory.all()) {
            String name = item.getName();
            if (name == null) {
                continue;
            }
            for (String base : Rs2Potion.getPrayerPotionsVariants()) {
                if (name.toLowerCase().startsWith(base.toLowerCase() + "(")) {
                    Matcher m = DOSES.matcher(name);
                    doses += m.find() ? Integer.parseInt(m.group(1)) : 1;
                    break;
                }
            }
        }
        return doses;
    }
}
