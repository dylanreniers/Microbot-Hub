package net.runelite.client.plugins.custom.araxxor.core;

import lombok.extern.slf4j.Slf4j;
import net.runelite.api.Client;
import net.runelite.api.CollisionData;
import net.runelite.api.CollisionDataFlag;
import net.runelite.api.MenuAction;
import net.runelite.api.NPC;
import net.runelite.api.Perspective;
import net.runelite.api.Player;
import net.runelite.api.WorldView;
import net.runelite.api.coords.LocalPoint;
import net.runelite.api.coords.WorldArea;
import net.runelite.api.coords.WorldPoint;
import net.runelite.client.plugins.custom.araxxor.constants.AraxxorConstants;
import net.runelite.client.plugins.microbot.Microbot;
import net.runelite.client.plugins.microbot.inventorysetups.InventorySetupsItem;
import net.runelite.client.plugins.microbot.util.Rs2InventorySetup;
import net.runelite.client.plugins.microbot.util.inventory.Rs2Inventory;
import net.runelite.client.plugins.microbot.util.menu.NewMenuEntry;
import net.runelite.client.plugins.microbot.util.walker.Rs2Walker;

import java.awt.Polygon;
import java.awt.Rectangle;
import java.util.Comparator;
import java.util.Set;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * Lair geometry, movement and clicks used by the fight loop and the trip. Everything is in scene
 * coordinates (the lair is an instance).
 */
@Slf4j
public final class AraxxorHelpers {

    private AraxxorHelpers() {
    }

    public static int tick() {
        return Microbot.getClient().getTickCount();
    }

    /**
     * In the lair instance: Araxxor, his corpse or an egg is loaded AND we're in an instance. The instance
     * check matters — the eggs are already visible (non-instanced) from the cave outside the web tunnel.
     */
    public static boolean inLair() {
        return Boolean.TRUE.equals(Microbot.getClientThread().invoke((Supplier<Boolean>) () ->
                Microbot.getClient().getTopLevelWorldView().isInstance()
                        && Microbot.getRs2NpcCache().query()
                        .withIds(AraxxorConstants.ARAXXOR_ID, AraxxorConstants.ARAXXOR_CORPSE_ID,
                                AraxxorConstants.EGG_WHITE_ID, AraxxorConstants.EGG_RED_ID, AraxxorConstants.EGG_GREEN_ID)
                        .nearest() != null));
    }

    /**
     * True when a piece of the setup's equipment is in the inventory, i.e. still has to be put on. Deliberately
     * not {@code Rs2InventorySetup.doesEquipmentMatch()}: that fails forever on degrading gear (Barrows ids
     * change with charges) and logs a warning to chat on every call.
     */
    public static boolean needsSwitch(Rs2InventorySetup setup) {
        if (setup == null) {
            return false;
        }
        for (InventorySetupsItem item : setup.getEquipmentItems()) {
            if (item != null && item.getId() > 0 && Rs2Inventory.hasItem(item.getId())) {
                return true;
            }
        }
        return false;
    }

    /** Wields every piece of the setup's equipment that's in the inventory. */
    public static void switchTo(Rs2InventorySetup setup) {
        for (InventorySetupsItem item : setup.getEquipmentItems()) {
            if (item != null && item.getId() > 0 && Rs2Inventory.hasItem(item.getId())) {
                Rs2Inventory.wield(item.getId());
            }
        }
    }

    /** True while we're attacking / walking to attack this NPC. Client thread read. */
    public static boolean isInteractingWith(NPC npc) {
        return npc != null && Boolean.TRUE.equals(Microbot.getClientThread().runOnClientThreadOptional(() -> {
            Player me = Microbot.getClient().getLocalPlayer();
            return me != null && me.getInteracting() == npc;
        }).orElse(false));
    }

    /** "Attack" on the nearest NPC with this id (cache query + interact on the client thread). */
    public static boolean attack(int npcId) {
        return Boolean.TRUE.equals(Microbot.getClientThread().invoke((Supplier<Boolean>) () -> Microbot.getRs2NpcCache().query()
                .withId(npcId)
                .interact("Attack")));
    }

    /** Our tile, read on the client thread. */
    public static SceneTile playerTile() {
        return Microbot.getClientThread().runOnClientThreadOptional(() -> {
            Player me = Microbot.getClient().getLocalPlayer();
            return me == null ? null : SceneTile.of(me.getLocalLocation());
        }).orElse(null);
    }

    /** An NPC's tile (its centre for big NPCs), read on the client thread; null once it's gone. */
    public static SceneTile npcTile(NPC npc) {
        if (npc == null) {
            return null;
        }
        return Microbot.getClientThread().runOnClientThreadOptional(() -> SceneTile.of(npc.getLocalLocation()))
                .orElse(null);
    }

    /** Tile distance from {@code tile} to Araxxor's 7x7 body: 0 = under him, 1 = in melee range. */
    public static int distanceToBoss(SceneTile tile, SceneTile centre) {
        int dx = Math.max(Math.abs(tile.getX() - centre.getX()) - AraxxorConstants.ARAXXOR_HALF_SIZE, 0);
        int dy = Math.max(Math.abs(tile.getY() - centre.getY()) - AraxxorConstants.ARAXXOR_HALF_SIZE, 0);
        return Math.max(dx, dy);
    }

    public static boolean inMeleeRange(SceneTile tile, SceneTile centre) {
        return tile != null && centre != null && distanceToBoss(tile, centre) == 1;
    }

    /**
     * The best tile within {@code radius} of {@code from}: walkable, not dangerous, accepted by
     * {@code filter}, minimal by {@code order}. Null if there is none.
     */
    public static SceneTile findTile(SceneTile from, int radius, Set<SceneTile> danger,
                                     Predicate<SceneTile> filter, Comparator<SceneTile> order) {
        return Microbot.getClientThread().runOnClientThreadOptional(() -> {
            SceneTile best = null;
            for (int dx = -radius; dx <= radius; dx++) {
                for (int dy = -radius; dy <= radius; dy++) {
                    SceneTile tile = from.offset(dx, dy);
                    if (danger.contains(tile) || !filter.test(tile) || !isWalkable(tile)) {
                        continue;
                    }
                    if (best == null || order.compare(tile, best) < 0) {
                        best = tile;
                    }
                }
            }
            return best;
        }).orElse(null);
    }

    /**
     * Whether a ranged attack from {@code tile} can reach {@code npc} without walking: within {@code range}
     * tiles and with line of sight. Client thread read; false if either is unknown.
     */
    public static boolean canShootFrom(SceneTile tile, NPC npc, int range) {
        if (tile == null || npc == null) {
            return false;
        }
        if (Microbot.getClient().isClientThread()) {
            return shootable(tile, npc, range); // e.g. from a findTile filter
        }
        return Boolean.TRUE.equals(Microbot.getClientThread().runOnClientThreadOptional(() -> shootable(tile, npc, range))
                .orElse(false));
    }

    /** Client thread only. */
    private static boolean shootable(SceneTile tile, NPC npc, int range) {
        WorldView view = Microbot.getClient().getTopLevelWorldView();
        WorldArea target = npc.getWorldArea();
        if (target == null) {
            return false;
        }
        WorldArea from = new WorldArea(WorldPoint.fromScene(view, tile.getX(), tile.getY(), view.getPlane()), 1, 1);
        return from.distanceTo(target) <= range && from.hasLineOfSightTo(view, target);
    }

    /** Whether the tile can be walked on (collision map), read on the client thread. */
    public static boolean walkable(SceneTile tile) {
        return Boolean.TRUE.equals(Microbot.getClientThread().runOnClientThreadOptional(() -> isWalkable(tile))
                .orElse(false));
    }

    /** Client thread only. */
    private static boolean isWalkable(SceneTile tile) {
        WorldView view = Microbot.getClient().getTopLevelWorldView();
        CollisionData[] maps = view.getCollisionMaps();
        if (maps == null || tile.getX() < 0 || tile.getY() < 0
                || tile.getX() >= view.getSizeX() || tile.getY() >= view.getSizeY()) {
            return false;
        }
        int flags = maps[view.getPlane()].getFlags()[tile.getX()][tile.getY()];
        return (flags & CollisionDataFlag.BLOCK_MOVEMENT_FULL) == 0;
    }

    /**
     * One forced "Walk here" (WALK menu entry) on the tile's on-screen centre. A WALK entry walks to the
     * tile under that point even when an NPC model covers it — which is most tiles next to/under Araxxor's
     * 7x7 body. The minimap is only the fallback for an off-screen tile: in the lair the minimap clicks
     * arrived as "Cancel" and never moved us (2026-11-27 recordings), which broke the walk-under and sent
     * dodges astray whenever his legs covered the dodge tile.
     */
    public static void walkTo(AraxxorContext ctx, SceneTile tile) {
        ctx.setLastMoveTick(tick());
        Target target = Microbot.getClientThread().runOnClientThreadOptional(() -> canvasTarget(tile)).orElse(null);
        if (target == null) {
            WorldPoint minimap = Microbot.getClientThread().runOnClientThreadOptional(() -> {
                Client client = Microbot.getClient();
                return WorldPoint.fromScene(client.getTopLevelWorldView(), tile.getX(), tile.getY(),
                        client.getTopLevelWorldView().getPlane());
            }).orElse(null);
            if (minimap != null) {
                Rs2Walker.walkMiniMap(minimap);
            }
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

    private static final class Target {
        final int x;
        final int y;

        Target(int x, int y) {
            this.x = x;
            this.y = y;
        }
    }

    /** The tile's on-screen centre; null if off screen. Client thread. */
    private static Target canvasTarget(SceneTile tile) {
        Client client = Microbot.getClient();
        WorldView view = client.getTopLevelWorldView();
        LocalPoint local = LocalPoint.fromScene(tile.getX(), tile.getY(), view);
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
        return new Target(cx, cy);
    }
}
