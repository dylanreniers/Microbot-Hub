package net.runelite.client.plugins.custom.abyssalsire.actions;

import lombok.extern.slf4j.Slf4j;
import net.runelite.api.Actor;
import net.runelite.api.Client;
import net.runelite.api.NPC;
import net.runelite.api.Perspective;
import net.runelite.api.MenuAction;
import net.runelite.api.WorldView;
import net.runelite.api.coords.LocalPoint;
import net.runelite.api.Skill;
import net.runelite.api.coords.WorldPoint;
import net.runelite.client.plugins.custom.abyssalsire.constants.SireConstants;
import net.runelite.client.plugins.microbot.Microbot;
import net.runelite.client.plugins.microbot.util.Rs2InventorySetup;
import net.runelite.client.plugins.microbot.util.inventory.Rs2Inventory;
import net.runelite.client.plugins.microbot.util.menu.NewMenuEntry;
import net.runelite.client.plugins.microbot.util.player.Rs2Player;
import net.runelite.client.plugins.microbot.util.poh.PohTeleports;
import net.runelite.client.plugins.microbot.util.walker.Rs2Walker;

import java.awt.Polygon;
import java.awt.Rectangle;
import java.awt.Shape;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

import static net.runelite.client.plugins.microbot.util.Global.sleep;
import static net.runelite.client.plugins.microbot.util.Global.sleepUntil;

/** Stateless combat/query helpers shared by more than one Abyssal Sire action. Single-use helpers
 *  live as private methods in the action that needs them. */
@Slf4j
public final class SireHelpers {

    private static final String HOUSE_TABLET = "Teleport to House";
    private static final int TELEPORT_TIMEOUT_MS = 20_000;

    private SireHelpers() {
    }

    /** Break a "Teleport to House" tablet and wait until we're inside the POH. True if we made it (or
     *  were already there); false if there's no tablet or the teleport didn't fire. Shared by the
     *  between-kills restock and the out-of-food emergency escape. */
    static boolean teleportToHouse() {
        if (PohTeleports.isInHouse()) {
            return true;
        }
        if (!Rs2Inventory.hasItem(HOUSE_TABLET)) {
            return false;
        }
        Rs2Inventory.interact(HOUSE_TABLET, "Break");
        if (!sleepUntil(PohTeleports::isInHouse, TELEPORT_TIMEOUT_MS)) {
            return false;
        }
        sleep(600, 1000);
        return true;
    }

    // ---- Gear ----

    /** The setup the current phase wants: range for phase 1 (barrage + respiratory), melee otherwise. */
    static Rs2InventorySetup desiredSetup(SireContext ctx) {
        switch (ctx.getPhase()) {
            case PHASE1:
                return ctx.getRangeSetup();
            case PHASE2:
            case PHASE3:
                return ctx.getMeleeSetup();
            default:
                return null;
        }
    }

    /** True when the current phase's gear is on (or there's no phase/setup); combat holds until then. */
    static boolean gearReady(SireContext ctx) {
        Rs2InventorySetup setup = desiredSetup(ctx);
        return setup == null || setup.doesEquipmentMatch();
    }

    // ---- Sire ----

    /** True if we're currently interacting with (attacking) the Sire. NOTE: lingers stale for a tick or
     *  two after a walk, so callers that just moved should force a fresh attack instead of trusting this. */
    static boolean isAttackingSire() {
        Actor interacting = Rs2Player.getInteracting();
        return interacting != null && SireConstants.SIRE_NAME.equalsIgnoreCase(interacting.getName());
    }

    /** Attack the Sire if we aren't already interacting with it. Uses the invoke+query+interact pattern. */
    static void attackSire() {
        if (isAttackingSire()) {
            return;
        }
        forceAttackSire();
    }

    /** Click Attack on the Sire unconditionally — used right after a reposition, where the interaction
     *  was broken by the walk but {@link Rs2Player#getInteracting()} can still read stale as the Sire. */
    static void forceAttackSire() {
        Microbot.getClientThread().invoke(
                () -> Microbot.getRs2NpcCache().query().withName(SireConstants.SIRE_NAME).interact("Attack"));
    }

    /** True if a consuming action ACTUALLY consumed something this tick (food/prayer/antidote). We check
     *  each action's RESULT, not merely that it ran: {@code executed("eat")} is true whenever HP is below
     *  the eat threshold, but food is on a 3-tick cooldown, so most of those ticks no bite happens. Using
     *  the result means we only hold the attack on real consume ticks — otherwise, with minions keeping
     *  HP low in phase 3, every tick looked like a consume and we never hit the boss. Attacking on the
     *  same tick as a real consume would clobber the click, so callers hold just that one tick. */
    static boolean consumedThisTick(SireState state) {
        return Boolean.TRUE.equals(state.result("eat"))
                || Boolean.TRUE.equals(state.result("drink-prayer"))
                || Boolean.TRUE.equals(state.result("anti-poison"));
    }

    // ---- Miasma pools ----

    /**
     * Tiles that currently have an active miasma pool, from the event-tracked map on the context. Each
     * pool is pruned once its GraphicsObject finishes or leaves the live scene, so a tile stays
     * "pooled" from spawn until the pool actually despawns (no per-tick flicker). Pruned here on the
     * tick thread since {@code finished()} must be read on the client thread.
     */
    static Set<WorldPoint> miasmaPools(SireContext ctx) {
        Set<WorldPoint> pools = Microbot.getClientThread().invoke(() -> {
            // finished() is set once when the spot-anim is done (despawns next frame) — the clean
            // despawn signal. Region changes that could orphan an entry are covered by context.reset().
            ctx.getMiasmaPools().keySet().removeIf(go -> go == null || go.finished());
            return new HashSet<>(ctx.getMiasmaPools().values());
        });
        return pools == null ? Collections.emptySet() : pools;
    }

    static boolean miasmaOn(Set<WorldPoint> pools, WorldPoint tile) {
        return tile != null && pools.contains(tile);
    }

    /** True if a miasma pool is on the player's current tile (only meaningful in phases 2/3). Used to
     *  make the dodge preempt everything else — including eating — so we vacate the pool immediately. */
    static boolean standingInMiasma(SireContext ctx) {
        if (ctx.getPhase() != SirePhase.PHASE2 && ctx.getPhase() != SirePhase.PHASE3) {
            return false;
        }
        WorldPoint me = playerLocation();
        return me != null && miasmaPools(ctx).contains(me);
    }

    // ---- Movement ----

    static WorldPoint playerLocation() {
        return Rs2Player.getWorldLocation();
    }

    static boolean atTile(WorldPoint tile) {
        WorldPoint pos = playerLocation();
        return pos != null && pos.equals(tile);
    }

    /** Walk toward {@code tile} if we're not on it and not already moving. Returns true if a step was issued. */
    static boolean walkTo(WorldPoint tile) {
        if (atTile(tile)) {
            return false;
        }
        if (!Rs2Player.isMoving()) {
            dodgeClick(tile);
            return true;
        }
        return false;
    }

    /** Re-click a pending dodge/escape walk only after this long without moving (a missed click). */
    private static final long WALK_RECLICK_MS = 600;
    /** Re-click after this long when the game is walking us to the WRONG tile (the click drifted). */
    private static final long WALK_CORRECT_MS = 300;

    /**
     * Click to walk to {@code tile} once and let the walk run: re-clicks only for a NEW target, when the
     * last click to this tile apparently missed (not moving, {@value #WALK_RECLICK_MS}ms on), or when the
     * game's walk destination is a different tile — the camera follows us while we move, so a click can
     * land on the neighbouring tile. Replaces per-tick spam-clicking in phase 3, where the repeated walk +
     * attack clicks fought each other. Safe to call from the client thread. Returns true once we're on
     * the tile (and clears the pending walk target).
     */
    public static boolean walkOnce(SireContext ctx, WorldPoint tile) {
        if (atTile(tile)) {
            if (tile.equals(ctx.getLastWalkTarget())) {
                ctx.setLastWalkTarget(null); // arrived — the dodge is complete
            }
            return true;
        }
        long now = System.currentTimeMillis();
        long sinceClick = now - ctx.getLastWalkMs();
        if (tile.equals(ctx.getLastWalkTarget())) {
            // Off course: the game is walking us to another tile (drifted click), or we're moving / still
            // locked onto the Sire without a walk destination — an earlier Attack is pulling us under it
            // (seen after the explosion stun swallowed our walk click and the attack resumed).
            WorldPoint dest = walkDestination();
            boolean offCourse = dest != null
                    ? !dest.equals(tile)
                    : Rs2Player.isMoving() || isAttackingSire();
            if (offCourse ? sinceClick < WALK_CORRECT_MS
                    : (Rs2Player.isMoving() || sinceClick < WALK_RECLICK_MS)) {
                return false; // already on our way there (or give the last click a moment to register)
            }
            if (offCourse) {
                log.info("[sire] walk to {} off course (dest={}, attacking={}) — re-clicking",
                        tile, dest, isAttackingSire());
            }
        }
        ctx.setLastWalkTarget(tile);
        ctx.setLastWalkMs(now);
        dodgeClick(tile);
        return false;
    }

    /** The tile the game is currently walking us to, or null when we're not walking anywhere. */
    static WorldPoint walkDestination() {
        Client client = Microbot.getClient();
        LocalPoint dest = client.getLocalDestinationLocation();
        return dest == null ? null : WorldPoint.fromLocal(client, dest);
    }

    /**
     * Click ONCE to walk to a dodge tile. Not {@code Rs2Walker.walkFastCanvas}: it polls to confirm the walk
     * started, a 2-tile dodge finishes before that poll so it reads as "missed", and it then clicks AGAIN on
     * the minimap (less precise) — one dodge became two clicks, and during the explosion that sent us a
     * step toward the Sire. Here: one quick "Walk here" at the tile centre, like the CG dodge. If an NPC
     * model (the Sire, a tentacle) covers the tile, a missed menu swap would run its "Attack" and walk us
     * under the Sire, so use a single minimap click instead (always a walk).
     */
    static void dodgeClick(WorldPoint tile) {
        DodgeTarget target = Microbot.getClientThread().runOnClientThreadOptional(() -> dodgeTarget(tile))
                .orElse(null);
        if (target == null || target.covered) {
            if (target != null) {
                log.info("[sire] dodge tile {} is under an NPC model — walked via the minimap", tile);
            }
            Rs2Walker.walkMiniMap(tile);
            return;
        }
        NewMenuEntry entry = new NewMenuEntry()
                .param0(target.x)
                .param1(target.y)
                .type(MenuAction.WALK)
                .identifier(0)
                .itemId(-1)
                .option("Walk here");
        Microbot.doInvokeQuick(entry, new Rectangle(target.x, target.y, 1, 1));
    }

    private static final class DodgeTarget {
        final int x;
        final int y;
        final boolean covered;

        DodgeTarget(int x, int y, boolean covered) {
            this.x = x;
            this.y = y;
            this.covered = covered;
        }
    }

    /** The tile's on-screen centre and whether an NPC model covers it, or null if it's off screen.
     *  Client thread only. */
    private static DodgeTarget dodgeTarget(WorldPoint tile) {
        Client client = Microbot.getClient();
        WorldView view = client.getTopLevelWorldView();
        LocalPoint local = LocalPoint.fromWorld(view, tile);
        if (local == null) {
            return null;
        }
        Polygon poly = Perspective.getCanvasTilePoly(client, local);
        if (poly == null || poly.npoints != 4) {
            return null;
        }
        int cx = (poly.xpoints[0] + poly.xpoints[1] + poly.xpoints[2] + poly.xpoints[3]) / 4;
        int cy = (poly.ypoints[0] + poly.ypoints[1] + poly.ypoints[2] + poly.ypoints[3]) / 4;
        Rectangle viewport = new Rectangle(client.getViewportXOffset(), client.getViewportYOffset(),
                client.getViewportWidth(), client.getViewportHeight());
        if (!viewport.contains(cx, cy)) {
            return null;
        }
        for (NPC npc : view.npcs()) {
            Shape hull = npc.getConvexHull();
            if (hull != null && hull.contains(cx, cy)) {
                return new DodgeTarget(cx, cy, true);
            }
        }
        return new DodgeTarget(cx, cy, false);
    }

    /** The explosion escape tile: A, or B if a pool is on A. */
    static WorldPoint explosionEscapeTile(Set<WorldPoint> pools) {
        return miasmaOn(pools, SireConstants.PHASE3_ESCAPE_A)
                ? SireConstants.PHASE3_ESCAPE_B
                : SireConstants.PHASE3_ESCAPE_A;
    }

    /** True while running from the explosion and not yet on an escape tile — consumable clicks must wait
     *  so they can't cancel the escape walk in the same click pass. */
    static boolean escapingExplosion(SireContext ctx) {
        return ctx.isExploding()
                && !atTile(SireConstants.PHASE3_ESCAPE_A)
                && !atTile(SireConstants.PHASE3_ESCAPE_B);
    }

    /** "current/max" hitpoints, for dodge/explosion logs. */
    public static String hp() {
        return Rs2Player.getBoostedSkillLevel(Skill.HITPOINTS) + "/" + Rs2Player.getRealSkillLevel(Skill.HITPOINTS);
    }

    /** Walk toward {@code tile} every tick, even while already moving — a "spam click" for urgent dodges
     *  (miasma / explosion) where we must react as fast as possible. Returns true once we're on it. */
    static boolean spamWalkTo(WorldPoint tile) {
        if (atTile(tile)) {
            return true;
        }
        dodgeClick(tile);
        return false;
    }
}
