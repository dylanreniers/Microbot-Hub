package net.runelite.client.plugins.custom.karambwancooker;

import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.MenuAction;
import net.runelite.api.Point;
import net.runelite.api.coords.LocalPoint;
import net.runelite.api.gameval.ItemID;
import net.runelite.api.widgets.ComponentID;
import net.runelite.api.widgets.Widget;
import net.runelite.client.plugins.microbot.Microbot;
import net.runelite.client.plugins.microbot.Script;
import net.runelite.client.plugins.microbot.api.tileobject.models.Rs2TileObjectModel;
import net.runelite.client.plugins.microbot.util.bank.Rs2Bank;
import net.runelite.client.plugins.microbot.util.inventory.Rs2Inventory;
import net.runelite.client.plugins.microbot.util.inventory.Rs2ItemModel;
import net.runelite.client.plugins.microbot.util.keyboard.Rs2Keyboard;
import net.runelite.client.plugins.microbot.util.menu.NewMenuEntry;
import net.runelite.client.plugins.microbot.util.misc.Rs2UiHelper;

import java.awt.Rectangle;
import java.awt.Shape;
import java.awt.event.KeyEvent;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import java.util.function.BooleanSupplier;

/**
 * 1-tick karambwan cooking. Space is pressed continuously on a background thread. The tick the cook dialog
 * opens, the next space press cooks one karambwan, and right after it we use a raw karambwan on the range
 * again, which cancels the rest of the batch and makes the server re-open the dialog next tick.
 *
 * <p>We always use the <b>last</b> raw karambwan in the inventory: a space press cooks the <i>first</i> raw
 * one, so the last stays raw until it is the only one left. The cursor only hops between that one slot and
 * the range (put the inventory right on top of the range), and we never re-read the inventory mid-chain,
 * which lags a tick behind the server. Instead we count down: each dialog + space cooks exactly one.
 *
 * <p>When no raw karambwans are left: open the nearest bank, deposit all, withdraw all raw karambwans and
 * close it. Stops when the bank has no raw karambwans left.
 */
@Slf4j
public class KarambwanCookerScript extends Script {

    private static final int RAW_KARAMBWAN = ItemID.TBWT_RAW_KARAMBWAN;
    private static final String ACTION_COOK = "Cook";
    /** Max wait for the dialog after a use-on-range before we restart the chain. */
    private static final long DIALOG_TIMEOUT_MS = 1_800;
    /** Max wait for a space press that started after the dialog opened. */
    private static final long SPACE_TIMEOUT_MS = 400;
    /** keyPress sends the KEY_TYPED at its start; give it this long to reach the client before we click. */
    private static final long SPACE_LEAD_MS = 20;

    @Getter
    private int cooked = 0;
    @Getter
    private String status = "Starting";

    /** Rolling average of the time between consecutive cook dialogs, i.e. ms per karambwan. */
    @Getter
    private long avgCycleMs = 0;
    /** Dialogs that didn't show up in time after a use-on-range (chain restarted). */
    @Getter
    private int missedDialogs = 0;
    private long lastDialogAt = 0;

    /** {@code System.nanoTime()} when the cook dialog last opened. */
    private volatile long dialogAtNanos = 0;

    private KarambwanCookerConfig config;
    private Rs2TileObjectModel range;

    /** Runs the space spammer, see {@link #spamSpace()}. */
    private ExecutorService keyExecutor;
    /** Only spam space while cooking, never with the bank open. */
    private volatile boolean spamSpace = false;
    /** {@code System.nanoTime()} at the start of the latest space press. */
    private volatile long spaceStartNanos = 0;

    /** Bumped on the client thread every time the cook dialog opens; guarded by {@code dialogLock}. */
    private final Object dialogLock = new Object();
    private int dialogOpens = 0;
    private int dialogOpensSeen = 0;

    /** True while a use-on-range is in flight and we're waiting for its dialog. */
    private boolean awaitingDialog = false;
    /** The raw karambwan we keep using (last raw slot, snapshotted at chain start). */
    private Rs2ItemModel lastRaw;
    /** Raw karambwans left in the inventory, counted down per dialog instead of re-read (that lags). */
    private int rawLeft = 0;

    public boolean run(KarambwanCookerConfig config) {
        this.config = config;
        cooked = 0;
        avgCycleMs = 0;
        missedDialogs = 0;
        lastDialogAt = 0;
        awaitingDialog = false;
        spamSpace = false;
        keyExecutor = Executors.newSingleThreadExecutor();
        keyExecutor.submit(this::spamSpace);
        mainScheduledFuture = scheduledExecutorService.scheduleWithFixedDelay(() -> {
            try {
                if (!super.run() || !Microbot.isLoggedIn()) {
                    spamSpace = false;
                    return;
                }

                if (!Rs2Inventory.hasItem(RAW_KARAMBWAN)) {
                    spamSpace = false;
                    awaitingDialog = false;
                    bank();
                    return;
                }

                if (Rs2Bank.isOpen()) {
                    spamSpace = false;
                    Rs2Bank.closeBank();
                    sleepUntil(() -> !Rs2Bank.isOpen(), 1_800);
                    return;
                }

                spamSpace = true;
                cookOne();
            } catch (Exception ex) {
                log.error("[karambwancooker] error during loop", ex);
            }
        }, 0, 50, TimeUnit.MILLISECONDS);
        return true;
    }

    /** Background loop: press space back to back while {@link #spamSpace} is set. */
    private void spamSpace() {
        while (!Thread.currentThread().isInterrupted()) {
            try {
                if (spamSpace) {
                    spaceStartNanos = System.nanoTime();
                    Rs2Keyboard.keyPress(KeyEvent.VK_SPACE);
                } else {
                    Thread.sleep(20);
                }
            } catch (InterruptedException ex) {
                return;
            } catch (Exception ex) {
                log.error("[karambwancooker] space spammer error", ex);
            }
        }
    }

    /** Called from the plugin's {@code WidgetLoaded} handler (client thread): never log or block here. */
    void onDialogOpened() {
        dialogAtNanos = System.nanoTime();
        synchronized (dialogLock) {
            dialogOpens++;
            dialogLock.notifyAll();
        }
    }

    private int dialogOpens() {
        synchronized (dialogLock) {
            return dialogOpens;
        }
    }

    /** Blocks until the dialog has opened more than {@code seen} times, without polling delay. */
    private boolean waitForDialog(int seen, long timeoutMs) {
        long deadline = System.currentTimeMillis() + timeoutMs;
        synchronized (dialogLock) {
            while (dialogOpens <= seen) {
                long left = deadline - System.currentTimeMillis();
                if (left <= 0) {
                    return false;
                }
                try {
                    dialogLock.wait(left);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    return false;
                }
            }
            return true;
        }
    }

    private void cookOne() {
        if (range == null) {
            range = Microbot.getRs2TileObjectCache().query().withAction(ACTION_COOK).nearestOnClientThread();
            if (range == null) {
                status = "No range found";
                return;
            }
        }

        status = "Cooking";

        if (!awaitingDialog) {
            // Start (or restart) the chain from a fresh inventory read.
            List<Rs2ItemModel> raws = Rs2Inventory.all(item -> item.getId() == RAW_KARAMBWAN);
            if (raws.isEmpty()) {
                return;
            }
            rawLeft = raws.size();
            lastRaw = raws.stream().max((a, b) -> Integer.compare(a.getSlot(), b.getSlot())).get();
            dialogOpensSeen = dialogOpens();
            lastDialogAt = 0;
            awaitingDialog = selectRaw() && clickRange();
            if (awaitingDialog) {
                selectRaw();
            }
            return;
        }

        if (!waitForDialog(dialogOpensSeen, DIALOG_TIMEOUT_MS)) {
            // Missed tick or misclick: start a fresh chain next pass.
            missedDialogs++;
            log.info("[karambwancooker] no dialog after using slot {} (counted {} raw left, inventory says {}, selected slot {})",
                    lastRaw.getSlot(), rawLeft, Rs2Inventory.count(RAW_KARAMBWAN), Rs2Inventory.getSelectedItemIndex());
            awaitingDialog = false;
            return;
        }
        dialogOpensSeen = dialogOpens();
        long dialogAt = dialogAtNanos;
        long now = System.currentTimeMillis();
        if (lastDialogAt > 0) {
            long cycle = now - lastDialogAt;
            avgCycleMs = avgCycleMs == 0 ? cycle : (avgCycleMs * 9 + cycle) / 10;
        }
        lastDialogAt = now;

        // Normally already selected right after the previous range click; this is only the fallback.
        if (!selectRaw()) {
            awaitingDialog = false;
            return;
        }

        // The spammer's next press cooks one. Wait for a press that started after the dialog opened, so it
        // reaches the client ahead of our use-on-range in the same tick.
        waitFast(() -> spaceStartNanos > dialogAt
                && System.nanoTime() - spaceStartNanos >= SPACE_LEAD_MS * 1_000_000, SPACE_TIMEOUT_MS);
        cooked++;
        rawLeft--;

        if (rawLeft <= 0) {
            // That was the last one: let it leave the inventory so we don't re-use it, then bank.
            awaitingDialog = false;
            waitFast(() -> !Rs2Inventory.hasItem(RAW_KARAMBWAN), 1_800);
            return;
        }

        awaitingDialog = clickRange();
        // Re-select straight away: selecting is client-side only (no packet), so it can happen while we
        // wait for the next dialog instead of inside the tick.
        if (awaitingDialog) {
            selectRaw();
        }
    }

    /**
     * Select {@link #lastRaw} ("Use"). The menu entries are built here in one client-thread read instead of
     * going through {@code Rs2Inventory.use} / {@code range.click()}, which each make several extra
     * client-thread round trips (tab switch, bank/shop checks, camera and reachability checks).
     */
    private boolean selectRaw() {
        int slot = lastRaw.getSlot();
        if (Rs2Inventory.getSelectedItemIndex() == slot) {
            return true;
        }
        Object[] click = Microbot.getClientThread().runOnClientThreadOptional(() -> {
            Widget inventory = Microbot.getClient().getWidget(ComponentID.INVENTORY_CONTAINER);
            if (inventory == null || inventory.getChildren() == null) {
                return null;
            }
            for (Widget child : inventory.getChildren()) {
                if (child != null && child.getIndex() == slot && child.getItemId() == RAW_KARAMBWAN && !child.isHidden()) {
                    NewMenuEntry use = new NewMenuEntry()
                            .option("Use")
                            .target(lastRaw.getName())
                            .param0(slot)
                            .param1(ComponentID.INVENTORY_CONTAINER)
                            .opcode(MenuAction.WIDGET_TARGET.getId())
                            .identifier(-1)
                            .itemId(RAW_KARAMBWAN);
                    return new Object[]{use, shrink(child.getBounds())};
                }
            }
            return null;
        }).orElse(null);
        if (click == null) {
            return false;
        }
        send((NewMenuEntry) click[0], (Rectangle) click[1]);
        return waitFast(() -> Rs2Inventory.getSelectedItemIndex() == slot, 600);
    }

    /** Use the selected karambwan on the range. The selection must already be registered, or the click
     *  falls back to the range's own "Cook" option. */
    private boolean clickRange() {
        Object[] click = Microbot.getClientThread().runOnClientThreadOptional(() -> {
            Shape clickbox = range.getClickbox();
            LocalPoint lp = range.getLocalLocation();
            if (clickbox == null || lp == null || range.getWorldView() == null) {
                return null;
            }
            int param0 = lp.getSceneX() - (range.sizeX() > 1 ? range.sizeX() / 2 : 0);
            int param1 = lp.getSceneY() - (range.sizeY() > 1 ? range.sizeY() / 2 : 0);
            NewMenuEntry onRange = new NewMenuEntry()
                    .option("Use")
                    .target(range.getName())
                    .param0(param0)
                    .param1(param1)
                    .opcode(MenuAction.WIDGET_TARGET_ON_GAME_OBJECT.getId())
                    .identifier(range.getId())
                    .itemId(-1)
                    .setWorldViewId(range.getWorldView().getId())
                    .gameObject(range);
            return new Object[]{onRange, clickbox.getBounds()};
        }).orElse(null);
        if (click == null) {
            return false;
        }
        send((NewMenuEntry) click[0], (Rectangle) click[1]);
        return true;
    }

    /**
     * Instant clicks jump the cursor. Otherwise the cursor flicks there along a short eased curve in about
     * {@code flickMs} and clicks where it lands. Microbot's own trajectories have no speed setting and take
     * a few hundred ms, which alone blows the 600ms tick.
     */
    private void send(NewMenuEntry entry, Rectangle area) {
        if (config.instantClicks()) {
            Microbot.doInvokeQuick(entry, area);
            return;
        }
        Point target = Rs2UiHelper.getClickingPoint(area, true);
        flickTo(target.getX(), target.getY(), config.flickMs());
        Microbot.doInvokeQuick(entry, new Rectangle(target.getX(), target.getY(), 1, 1));
    }

    private static void flickTo(int tx, int ty, int durationMs) {
        java.awt.Point from = Microbot.getMouse().getMousePosition();
        if (from == null || durationMs <= 0) {
            return;
        }
        double dx = tx - from.x;
        double dy = ty - from.y;
        double dist = Math.hypot(dx, dy);
        if (dist < 3) {
            return;
        }
        int steps = Math.max(4, Math.min(12, durationMs / 8));
        long stepNanos = durationMs * 1_000_000L / steps;
        // Slight sideways bow so it isn't a ruler-straight line.
        double bow = ThreadLocalRandom.current().nextDouble(-0.12, 0.12) * dist;
        double nx = -dy / dist;
        double ny = dx / dist;
        for (int i = 1; i <= steps; i++) {
            double t = (double) i / steps;
            double ease = t * t * (3 - 2 * t);
            double side = Math.sin(Math.PI * t) * bow;
            int x = (int) Math.round(from.x + dx * ease + nx * side);
            int y = (int) Math.round(from.y + dy * ease + ny * side);
            Microbot.getMouse().move(i == steps ? tx : x, i == steps ? ty : y);
            LockSupport.parkNanos(stepNanos);
        }
    }

    /** Keep the click point off the slot's edge. */
    private static Rectangle shrink(Rectangle r) {
        return new Rectangle(r.x + 4, r.y + 4, Math.max(1, r.width - 8), Math.max(1, r.height - 8));
    }

    /** Tight 10ms poll: {@code sleepUntil} polls every ~40-320ms, too coarse inside a 600ms tick. */
    private static boolean waitFast(BooleanSupplier condition, long timeoutMs) {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            if (condition.getAsBoolean()) {
                return true;
            }
            try {
                Thread.sleep(10);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return condition.getAsBoolean();
    }

    private void bank() {
        long bankStart = System.currentTimeMillis();
        status = "Banking";
        if (!Rs2Bank.isOpen()) {
            if (!Rs2Bank.openBank() || !sleepUntil(Rs2Bank::isOpen, 5_000)) {
                return;
            }
        }

        if (!Rs2Inventory.isEmpty()) {
            // depositAll already blocks until the inventory changes.
            if (!Rs2Bank.depositAll()) {
                return;
            }
        }

        if (!Rs2Bank.hasItem(RAW_KARAMBWAN)) {
            status = "Out of raw karambwans";
            Microbot.showMessage("Karambwan cooker: no raw karambwans left in the bank.");
            shutdown();
            return;
        }

        Rs2Bank.withdrawAll(RAW_KARAMBWAN);
        if (sleepUntil(() -> Rs2Inventory.hasItem(RAW_KARAMBWAN), 2_400)) {
            Rs2Bank.closeBank();
            sleepUntil(() -> !Rs2Bank.isOpen(), 1_800);
            log.info("[karambwancooker] bank trip took {}ms", System.currentTimeMillis() - bankStart);
        }
    }

    @Override
    public void shutdown() {
        spamSpace = false;
        super.shutdown();
        if (keyExecutor != null) {
            keyExecutor.shutdownNow();
            keyExecutor = null;
        }
    }
}
