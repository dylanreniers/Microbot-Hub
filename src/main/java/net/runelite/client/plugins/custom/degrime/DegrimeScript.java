package net.runelite.client.plugins.custom.degrime;

import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.Skill;
import net.runelite.client.plugins.microbot.Microbot;
import net.runelite.client.plugins.microbot.Script;
import net.runelite.client.plugins.microbot.globval.enums.InterfaceTab;
import net.runelite.client.plugins.microbot.util.bank.Rs2Bank;
import net.runelite.client.plugins.microbot.util.inventory.Rs2Inventory;
import net.runelite.client.plugins.microbot.util.magic.Rs2Magic;
import net.runelite.client.plugins.microbot.util.magic.Rs2Spells;
import net.runelite.client.plugins.microbot.util.player.Rs2Player;
import net.runelite.client.plugins.microbot.util.tabs.Rs2Tab;

import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

/**
 * Bank-stand Degrime loop: withdraw the selected grimy herbs, cast Degrime (cleans every grimy herb in the
 * inventory at once), deposit the clean herbs, repeat until the bank has none of the selected herbs left.
 * Runes stay in the inventory: we only ever deposit herbs.
 */
@Slf4j
public class DegrimeScript extends Script {

    @Getter
    private volatile int casts;

    public boolean run(DegrimeConfig config) {
        casts = 0;
        mainScheduledFuture = scheduledExecutorService.scheduleWithFixedDelay(() -> {
            try {
                if (!super.run() || !Microbot.isLoggedIn()) {
                    return;
                }
                List<DegrimeConfig.Herb> herbs = cleanableHerbs(config);
                if (herbs.isEmpty()) {
                    stop("no herbs selected that your Herblore level can clean");
                    return;
                }
                if (!Rs2Magic.canCast(Rs2Spells.DEGRIME)) {
                    stop("can't cast Degrime — check the Arceuus spellbook, 70 Magic and Earth/Nature runes");
                    return;
                }

                if (hasGrimy(herbs)) {
                    degrime(herbs);
                } else {
                    restock(herbs);
                }
            } catch (Exception ex) {
                log.error("[degrime] loop error", ex);
            }
        }, 0, 600, TimeUnit.MILLISECONDS);
        return true;
    }

    /** Selected herbs we have the Herblore level for (Degrime leaves the others grimy). */
    private List<DegrimeConfig.Herb> cleanableHerbs(DegrimeConfig config) {
        int herblore = Microbot.getClient().getRealSkillLevel(Skill.HERBLORE);
        return config.herbs().stream()
                .filter(herb -> herb.getLevel() <= herblore)
                .sorted()
                .collect(Collectors.toList());
    }

    private void degrime(List<DegrimeConfig.Herb> herbs) {
        if (Rs2Bank.isOpen()) {
            Rs2Bank.closeBank();
            sleepUntil(() -> !Rs2Bank.isOpen(), 2000);
            return;
        }
        if (!Rs2Magic.cast(Rs2Spells.DEGRIME)) {
            return;
        }
        if (sleepUntil(() -> !hasGrimy(herbs), 3000)) {
            casts++;
            log.info("[degrime] cast #{}", casts);
        }
        Rs2Tab.switchTo(InterfaceTab.INVENTORY);
    }

    private void restock(List<DegrimeConfig.Herb> herbs) {
        if (!Rs2Bank.isOpen()) {
            Rs2Bank.openBank();
            sleepUntil(Rs2Bank::isOpen, 5000);
            return;
        }
        for (DegrimeConfig.Herb herb : DegrimeConfig.Herb.values()) {
            if (Rs2Inventory.hasItem(herb.getCleanId())) {
                Rs2Bank.depositAll(herb.getCleanId());
                sleepUntil(() -> !Rs2Inventory.hasItem(herb.getCleanId()), 2000);
            }
        }
        for (DegrimeConfig.Herb herb : herbs) {
            if (Rs2Inventory.isFull()) {
                break;
            }
            if (Rs2Bank.hasItem(herb.getGrimyId())) {
                Rs2Bank.withdrawAll(herb.getGrimyId());
                sleepUntil(() -> Rs2Inventory.hasItem(herb.getGrimyId()), 2000);
            }
        }
        if (!hasGrimy(herbs)) {
            stop("no selected grimy herbs left in the bank — done after " + casts + " casts");
        }
    }

    private boolean hasGrimy(List<DegrimeConfig.Herb> herbs) {
        return herbs.stream().anyMatch(herb -> Rs2Inventory.hasItem(herb.getGrimyId()));
    }

    private void stop(String reason) {
        log.info("[degrime] stopping: {}", reason);
        Microbot.showMessage("Degrime: " + reason + ".");
        shutdown();
    }
}
