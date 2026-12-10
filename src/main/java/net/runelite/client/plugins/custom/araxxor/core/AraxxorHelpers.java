package net.runelite.client.plugins.custom.araxxor.core;

import lombok.extern.slf4j.Slf4j;
import net.runelite.api.Client;
import net.runelite.api.CollisionData;
import net.runelite.api.CollisionDataFlag;
import net.runelite.api.MenuAction;
import net.runelite.api.NPC;
import net.runelite.api.Perspective;
import net.runelite.api.Player;
import net.runelite.api.Skill;
import net.runelite.api.WorldView;
import net.runelite.api.coords.LocalPoint;
import net.runelite.api.coords.WorldArea;
import net.runelite.api.coords.WorldPoint;
import net.runelite.api.widgets.ComponentID;
import net.runelite.api.widgets.Widget;
import net.runelite.client.plugins.custom.araxxor.constants.AraxxorConstants;
import net.runelite.client.plugins.microbot.Microbot;
import net.runelite.client.plugins.microbot.api.npc.models.Rs2NpcModel;
import net.runelite.client.plugins.microbot.globval.enums.InterfaceTab;
import net.runelite.client.plugins.microbot.inventorysetups.InventorySetupsItem;
import net.runelite.client.plugins.microbot.util.Rs2InventorySetup;
import net.runelite.client.plugins.microbot.util.inventory.Rs2Inventory;
import net.runelite.client.plugins.microbot.util.inventory.Rs2ItemModel;
import net.runelite.client.plugins.microbot.util.menu.NewMenuEntry;
import net.runelite.client.plugins.microbot.util.misc.Rs2UiHelper;
import net.runelite.client.plugins.microbot.util.tabs.Rs2Tab;
import net.runelite.client.plugins.microbot.util.walker.Rs2MiniMap;
import net.runelite.client.plugins.microbot.util.walker.Rs2Walker;

import java.awt.Polygon;
import java.awt.Rectangle;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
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

    private static volatile boolean useDirectMouse = false;

    public static void setDirectMouse(boolean direct) {
        useDirectMouse = direct;
    }

    public static void invoke(NewMenuEntry entry, Rectangle rectangle) {
        if (useDirectMouse) {
            Microbot.doInvokeQuick(entry, rectangle);
        } else {
            Microbot.doInvoke(entry, rectangle);
        }
    }

    /** Wields every piece of the setup's equipment that's in the inventory instantly via doInvokeQuick. */
    public static void switchTo(Rs2InventorySetup setup) {
        if (setup == null) {
            return;
        }
        if (Rs2Tab.getCurrentTab() != InterfaceTab.INVENTORY) {
            Rs2Tab.switchTo(InterfaceTab.INVENTORY);
        }
        for (InventorySetupsItem item : setup.getEquipmentItems()) {
            if (item != null && item.getId() > 0 && Rs2Inventory.hasItem(item.getId())) {
                quickWield(item.getId());
            }
        }
    }

    /** Instantly wields/wears an inventory item without mouse travel delay. */
    public static boolean quickWield(int itemId) {
        Rs2ItemModel item = Rs2Inventory.get(itemId);
        if (item == null) {
            return false;
        }
        return quickUseItem(item, "Wield") || quickUseItem(item, "Wear");
    }

    /** Interaction with an inventory item (Eat, Drink, Wield) via natural flick or direct click. */
    public static boolean quickUseItem(Rs2ItemModel item, String action) {
        if (item == null) {
            return false;
        }
        if (Rs2Tab.getCurrentTab() != InterfaceTab.INVENTORY) {
            Rs2Tab.switchTo(InterfaceTab.INVENTORY);
        }
        NewMenuEntry entry = Microbot.getClientThread().runOnClientThreadOptional(() -> {
            int slot = item.getSlot();
            Widget container = Microbot.getClient().getWidget(ComponentID.INVENTORY_CONTAINER);
            if (container == null || container.getChildren() == null) {
                return null;
            }
            Widget[] children = container.getChildren();
            if (slot < 0 || slot >= children.length || children[slot] == null) {
                return null;
            }
            Widget itemWidget = children[slot];
            String[] actions = itemWidget.getActions();
            if (actions == null) {
                return null;
            }
            int identifier = -1;
            for (int i = 0; i < actions.length; i++) {
                if (actions[i] != null && actions[i].equalsIgnoreCase(action)) {
                    identifier = i + 1;
                    break;
                }
            }
            if (identifier == -1) {
                return null;
            }
            return new NewMenuEntry()
                    .option(action)
                    .param0(slot)
                    .param1(ComponentID.INVENTORY_CONTAINER)
                    .opcode(MenuAction.CC_OP.getId())
                    .identifier(identifier)
                    .itemId(item.getId())
                    .target(item.getName() != null ? item.getName() : "");
        }).orElse(null);

        if (entry == null) {
            return false;
        }

        Rectangle bounds = Microbot.getClientThread().runOnClientThreadOptional(() -> {
            int slot = item.getSlot();
            Widget container = Microbot.getClient().getWidget(ComponentID.INVENTORY_CONTAINER);
            if (container != null && container.getChildren() != null && slot >= 0 && slot < container.getChildren().length) {
                Widget w = container.getChildren()[slot];
                return w != null ? w.getBounds() : null;
            }
            return null;
        }).orElse(new Rectangle(1, 1));

        invoke(entry, bounds != null ? bounds : new Rectangle(1, 1));
        return true;
    }

    /** True while we're attacking / walking to attack this NPC. Client thread read. */
    public static boolean isInteractingWith(NPC npc) {
        return npc != null && Boolean.TRUE.equals(Microbot.getClientThread().runOnClientThreadOptional(() -> {
            Player me = Microbot.getClient().getLocalPlayer();
            return me != null && me.getInteracting() == npc;
        }).orElse(false));
    }

    /** "Attack" on the specific NPC (smooth gamer curve by default, or direct click if configured). */
    public static boolean attack(NPC npc) {
        if (npc == null) {
            return false;
        }
        NewMenuEntry entry = Microbot.getClientThread().runOnClientThreadOptional(() -> {
            String name = npc.getName();
            return new NewMenuEntry()
                    .param0(0)
                    .param1(0)
                    .opcode(MenuAction.NPC_SECOND_OPTION.getId())
                    .identifier(npc.getIndex())
                    .itemId(-1)
                    .target(name != null ? name : "")
                    .actor(npc)
                    .option("Attack");
        }).orElse(null);
        if (entry == null) {
            return false;
        }
        Rectangle clickArea = Microbot.getClientThread().runOnClientThreadOptional(() -> {
            Rectangle rect = Rs2UiHelper.clearActorClickArea(npc, npc.getName());
            return rect != null ? rect : new Rectangle(1, 1);
        }).orElse(new Rectangle(1, 1));

        invoke(entry, clickArea != null ? clickArea : new Rectangle(1, 1));
        return true;
    }

    /** "Attack" on the nearest NPC with this id (direct click on nearest, bypassing reachability BFS). */
    public static boolean attack(int npcId) {
        return Boolean.TRUE.equals(Microbot.getClientThread().invoke((Supplier<Boolean>) () -> {
            Rs2NpcModel model = Microbot.getRs2NpcCache().query().withId(npcId).nearest();
            return model != null && model.click("Attack");
        }));
    }

    /** In melee range on one of his cardinal sides (not a diagonal corner, which can't be meleed from). */
    public static boolean besideBoss(SceneTile tile, SceneTile centre) {
        if (tile == null || centre == null) {
            return false;
        }
        int half = AraxxorConstants.ARAXXOR_HALF_SIZE;
        int ax = Math.abs(tile.getX() - centre.getX());
        int ay = Math.abs(tile.getY() - centre.getY());
        return (ax == half + 1 && ay <= half) || (ay == half + 1 && ax <= half);
    }

    /** Cardinally aligned with Araxxor at distance 1 or 2 (within halberd/attack range). */
    public static boolean besideBossOrOuter(SceneTile tile, SceneTile centre) {
        if (tile == null || centre == null) {
            return false;
        }
        int dist = distanceToBoss(tile, centre);
        return dist >= 1 && dist <= 2;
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

    /**
     * Whether the tile can be walked on (collision map). The flags array is fetched from the client thread once
     * per game tick: one hop per tile (each waits for a client frame, ~20 ms) made a drip-line search of 28
     * tiles take ~600 ms (2026-12-10 13:31 log).
     */
    public static boolean walkable(SceneTile tile) {
        if (Microbot.getClient().isClientThread()) {
            return isWalkable(tile);
        }
        int[][] flags = collisionFlags();
        if (flags == null || tile.getX() < 0 || tile.getY() < 0
                || tile.getX() >= flags.length || tile.getY() >= flags[tile.getX()].length) {
            return false;
        }
        return (flags[tile.getX()][tile.getY()] & CollisionDataFlag.BLOCK_MOVEMENT_FULL) == 0;
    }

    private static volatile int[][] flagsCache;
    private static volatile int flagsTick = -1;

    private static int[][] collisionFlags() {
        int tick = tick();
        if (flagsCache == null || flagsTick != tick) {
            flagsCache = Microbot.getClientThread().runOnClientThreadOptional(() -> {
                WorldView view = Microbot.getClient().getTopLevelWorldView();
                CollisionData[] maps = view.getCollisionMaps();
                return maps == null ? null : maps[view.getPlane()].getFlags();
            }).orElse(null);
            flagsTick = tick;
        }
        return flagsCache;
    }

    /**
     * Every skill's boosted and real level in one client-thread hop. Each Rs2Player level read is a hop of its
     * own: the combat-potion check alone made ~40 of them, so every idle fight pass took ~900 ms (2026-12-10).
     */
    public static Levels levels() {
        return Microbot.getClientThread().runOnClientThreadOptional(() -> {
            Client client = Microbot.getClient();
            return new Levels(client.getBoostedSkillLevels().clone(), client.getRealSkillLevels().clone());
        }).orElse(null);
    }

    /** A snapshot of skill levels, indexed like the client's arrays (by {@link Skill#ordinal()}). */
    public static final class Levels {
        private final int[] boosted;
        private final int[] real;

        private Levels(int[] boosted, int[] real) {
            this.boosted = boosted;
            this.real = real;
        }

        public int boosted(Skill skill) {
            return boosted[skill.ordinal()];
        }

        public int real(Skill skill) {
            return real[skill.ordinal()];
        }

        public int hpPercent() {
            int max = real(Skill.HITPOINTS);
            return max <= 0 ? 100 : boosted(Skill.HITPOINTS) * 100 / max;
        }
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
        ctx.setLastWalkFrom(playerTile());
        ctx.setLastWalkTarget(tile);
        Target target = Microbot.getClientThread().runOnClientThreadOptional(() -> canvasTarget(tile)).orElse(null);
        if (target != null) {
            NewMenuEntry entry = new NewMenuEntry()
                    .param0(target.x)
                    .param1(target.y)
                    .type(MenuAction.WALK)
                    .identifier(0)
                    .itemId(-1)
                    .option("Walk here");
            invoke(entry, new Rectangle(target.x, target.y, 1, 1));
            return;
        }

        // If off-screen, click minimap directly with invoke:
        Microbot.getClientThread().runOnClientThreadOptional(() -> {
            Client client = Microbot.getClient();
            WorldPoint minimap = WorldPoint.fromScene(client.getTopLevelWorldView(), tile.getX(), tile.getY(),
                    client.getTopLevelWorldView().getPlane());
            if (minimap != null) {
                net.runelite.api.Point miniPoint = Rs2MiniMap.worldToMinimap(minimap);
                if (miniPoint != null) {
                    NewMenuEntry entry = new NewMenuEntry()
                            .param0(miniPoint.getX())
                            .param1(miniPoint.getY())
                            .type(MenuAction.WALK)
                            .identifier(0)
                            .itemId(-1)
                            .option("Walk here");
                    invoke(entry, new Rectangle(miniPoint.getX(), miniPoint.getY(), 1, 1));
                }
            }
            return null;
        });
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
        if (local == null) {
            return null;
        }
        Rectangle viewport = new Rectangle(client.getViewportXOffset(), client.getViewportYOffset(),
                client.getViewportWidth(), client.getViewportHeight());

        // 1. Try 4-point tile polygon centre:
        Polygon poly = Perspective.getCanvasTilePoly(client, local);
        if (poly != null && poly.npoints == 4) {
            int cx = (poly.xpoints[0] + poly.xpoints[1] + poly.xpoints[2] + poly.xpoints[3]) / 4;
            int cy = (poly.ypoints[0] + poly.ypoints[1] + poly.ypoints[2] + poly.ypoints[3]) / 4;
            if (viewport.contains(cx, cy)) {
                return new Target(cx, cy);
            }
        }

        // 2. Direct 2D projection of tile centre:
        net.runelite.api.Point point = Perspective.localToCanvas(client, local, view.getPlane());
        if (point != null && viewport.contains(point.getX(), point.getY())) {
            return new Target(point.getX(), point.getY());
        }

        return null;
    }

    /**
     * Determines which cardinal side of the boss a tile is on (0 = South, 1 = West, 2 = North, 3 = East).
     */
    public static int getBossSide(SceneTile tile, SceneTile centre) {
        if (tile == null || centre == null) {
            return 0;
        }
        int half = AraxxorConstants.ARAXXOR_HALF_SIZE;
        int dx = tile.getX() - centre.getX();
        int dy = tile.getY() - centre.getY();
        if (dy <= -half - 1 && Math.abs(dy) >= Math.abs(dx)) return 0; // South
        if (dx <= -half - 1 && Math.abs(dx) >= Math.abs(dy)) return 1; // West
        if (dy >= half + 1 && Math.abs(dy) >= Math.abs(dx))  return 2; // North
        if (dx >= half + 1 && Math.abs(dx) >= Math.abs(dy))  return 3; // East
        return Math.abs(dy) >= Math.abs(dx) ? (dy < 0 ? 0 : 2) : (dx < 0 ? 1 : 3);
    }

    /**
     * Checks if a tile is one of the inner edge melee tiles of Araxxor (2nd to 6th tile along any 7x7 edge).
     * For Araxxor (7x7, centre cx, cy, half=3):
     * - South edge (cy - 4): x in [cx - 2, cx + 2]
     * - North edge (cy + 4): x in [cx - 2, cx + 2]
     * - West edge (cx - 4): y in [cy - 2, cy + 2]
     * - East edge (cx + 4): y in [cy - 2, cy + 2]
     */
    public static boolean isInnerBossEdge(SceneTile tile, SceneTile centre) {
        if (tile == null || centre == null) {
            return false;
        }
        int half = AraxxorConstants.ARAXXOR_HALF_SIZE;
        int cx = centre.getX();
        int cy = centre.getY();
        int x = tile.getX();
        int y = tile.getY();

        if (y == cy - half - 1 && x >= cx - 2 && x <= cx + 2) return true;
        if (y == cy + half + 1 && x >= cx - 2 && x <= cx + 2) return true;
        if (x == cx - half - 1 && y >= cy - 2 && y <= cy + 2) return true;
        if (x == cx + half + 1 && y >= cy - 2 && y <= cy + 2) return true;
        return false;
    }

    /**
     * Finds the closest clean inner edge tile (2nd to 6th tile along an edge) to {@code from},
     * excluding any tiles on {@code excludedSide} (0 = South, 1 = West, 2 = North, 3 = East).
     */
    public static SceneTile findClosestInnerBossEdge(SceneTile from, SceneTile centre, Set<SceneTile> danger, int excludedSide) {
        if (from == null || centre == null) {
            return null;
        }
        int half = AraxxorConstants.ARAXXOR_HALF_SIZE;
        int cx = centre.getX();
        int cy = centre.getY();
        List<SceneTile> innerTiles = new ArrayList<>(20);

        if (excludedSide != 0) { // South
            for (int offset = -2; offset <= 2; offset++) {
                innerTiles.add(new SceneTile(cx + offset, cy - half - 1));
            }
        }
        if (excludedSide != 1) { // West
            for (int offset = -2; offset <= 2; offset++) {
                innerTiles.add(new SceneTile(cx - half - 1, cy + offset));
            }
        }
        if (excludedSide != 2) { // North
            for (int offset = -2; offset <= 2; offset++) {
                innerTiles.add(new SceneTile(cx + offset, cy + half + 1));
            }
        }
        if (excludedSide != 3) { // East
            for (int offset = -2; offset <= 2; offset++) {
                innerTiles.add(new SceneTile(cx + half + 1, cy + offset));
            }
        }

        return innerTiles.stream()
                .filter(t -> (danger == null || !danger.contains(t)) && AraxxorHelpers.walkable(t))
                .min(Comparator.comparingInt(from::distanceTo))
                .orElse(null);
    }
}
