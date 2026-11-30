package net.runelite.client.plugins.custom.araxxor.actions;

import lombok.extern.slf4j.Slf4j;
import net.runelite.api.NPC;
import net.runelite.client.plugins.custom.araxxor.constants.AraxxorConstants;
import net.runelite.client.plugins.microbot.util.inventory.Rs2Inventory;
import net.runelite.client.plugins.microbot.util.player.Rs2Player;

import java.util.Comparator;
import java.util.Set;

/**
 * Lures a ruptura araxyte under Araxxor (the user's method). It walks straight at us, so:
 * <ol>
 *   <li>when it hatches, pick the side of Araxxor OPPOSITE to it (along the axis it's furthest off on) and the
 *       end of that side toward it — e.g. ruptura south-east of him -> we stand north-east. Picked ONCE per
 *       ruptura: re-picking every tick flipped sides as it walked along his flank (south-east became
 *       "east") and sent us diagonally under him to the other side;</li>
 *   <li>keep attacking Araxxor while it comes; once it's {@value AraxxorConstants#RUPTURA_LURE_RUN_DISTANCE}
 *       tiles away ("touches" us), run {@value AraxxorConstants#RUPTURA_LURE_RUN_TILES} tiles straight BACK,
 *       away from it and him (it comes from the south -> run north). Attacking then waits until it has blown,
 *       or the attack click would walk us back into it.</li>
 * </ol>
 * Positioning yields to eating when HP is below the eat threshold (it once took the click slot every tick
 * at 45% HP and the next explosion killed us). While enraged with the walk-under method we stand under him
 * ourselves, so there it just steps away once the ruptura is within
 * {@value AraxxorConstants#RUPTURA_DANGER_DISTANCE} tiles.
 */
@Slf4j
public class RupturaAction implements AraxxorAction {

    /** The ruptura the side below was picked for. */
    private NPC lockedFor;
    /** Our side: north/south of him (true) or east/west (false), and the ruptura's direction signs at hatch. */
    private boolean northSouth;
    private int signX;
    private int signY;

    @Override
    public int order() {
        return 150;
    }

    @Override
    public String key() {
        return "ruptura";
    }

    @Override
    public boolean needsExecution(AraxxorState state) {
        AraxxorContext ctx = state.context();
        return state.config().lureRuptura() && state.fighting() && ctx.getRuptura() != null
                && !state.executed("dodge") && ctx.getLastMoveTick() != AraxxorHelpers.tick();
    }

    @Override
    public Object execute(AraxxorState state) {
        AraxxorContext ctx = state.context();
        NPC ruptura = ctx.getRuptura();
        SceneTile rupturaTile = AraxxorHelpers.npcTile(ruptura);
        SceneTile player = AraxxorHelpers.playerTile();
        SceneTile centre = ctx.getBossCentre();
        if (rupturaTile == null || player == null || centre == null) {
            return null;
        }
        Set<SceneTile> danger = ctx.dangerTiles(AraxxorHelpers.tick(), AraxxorConstants.CLEAVE_LAND_TICKS);
        int distance = player.distanceTo(rupturaTile);
        if (state.walkUnder()) {
            return distance <= AraxxorConstants.RUPTURA_DANGER_DISTANCE
                    ? stepAway(state, player, rupturaTile, centre, danger, distance) : null;
        }

        if (ruptura != lockedFor) {
            lockedFor = ruptura;
            int dx = rupturaTile.getX() - centre.getX();
            int dy = rupturaTile.getY() - centre.getY();
            northSouth = Math.abs(dy) >= Math.abs(dx);
            signX = Integer.signum(dx);
            signY = Integer.signum(dy);
            log.info("[araxxor] ruptura at {} (boss {}) — our side: {}", rupturaTile, centre,
                    northSouth ? (signY < 0 ? "north" : "south") : (signX < 0 ? "east" : "west"));
        }
        int half = AraxxorConstants.ARAXXOR_HALF_SIZE;

        if (distance <= AraxxorConstants.RUPTURA_LURE_RUN_DISTANCE) {
            if (ctx.getRupturaRanFrom() == ruptura && Rs2Player.isMoving()) {
                return null; // already running from this one
            }
            // Straight BACK, away from it and from Araxxor (user: it comes from the south -> run north).
            int runX = northSouth ? 0 : -(signX != 0 ? signX : 1);
            int runY = northSouth ? -(signY != 0 ? signY : 1) : 0;
            SceneTile run = player.offset(runX * AraxxorConstants.RUPTURA_LURE_RUN_TILES,
                    runY * AraxxorConstants.RUPTURA_LURE_RUN_TILES);
            if (danger.contains(run) || !AraxxorHelpers.walkable(run)) {
                ctx.setRupturaRanFrom(ruptura);
                return stepAway(state, player, rupturaTile, centre, danger, distance);
            }
            if (!state.claimClick()) {
                return null;
            }
            ctx.setRupturaRanFrom(ruptura);
            log.info("[araxxor] ruptura at {} is {} tiles away — running back {} -> {}",
                    rupturaTile, distance, player, run);
            AraxxorHelpers.walkTo(ctx, run);
            return run;
        }

        // Get in position (only while it's still well away, one click at a time, and not instead of eating).
        if (distance <= AraxxorConstants.RUPTURA_DANGER_DISTANCE || Rs2Player.isMoving() || shouldEatFirst(state)) {
            return null;
        }
        SceneTile spot = northSouth
                ? new SceneTile(centre.getX() + signX * half, centre.getY() - (signY != 0 ? signY : 1) * (half + 1))
                : new SceneTile(centre.getX() - (signX != 0 ? signX : 1) * (half + 1), centre.getY() + signY * half);
        if (player.distanceTo(spot) <= 1) {
            return null;
        }
        if (danger.contains(spot) || !AraxxorHelpers.walkable(spot)) {
            // Nearest clear melee tile on our side.
            int sideX = northSouth ? 0 : -(signX != 0 ? signX : 1);
            int sideY = northSouth ? -(signY != 0 ? signY : 1) : 0;
            spot = AraxxorHelpers.findTile(spot, half, danger,
                    tile -> AraxxorHelpers.inMeleeRange(tile, centre)
                            && (sideX == 0 || Integer.signum(tile.getX() - centre.getX()) == sideX)
                            && (sideY == 0 || Integer.signum(tile.getY() - centre.getY()) == sideY),
                    Comparator.comparingInt(player::distanceTo));
            if (spot == null || player.distanceTo(spot) <= 1) {
                return null;
            }
        }
        if (!state.claimClick()) {
            return null;
        }
        log.info("[araxxor] ruptura at {} — moving to our side of Araxxor {} -> {}", rupturaTile, player, spot);
        AraxxorHelpers.walkTo(ctx, spot);
        return spot;
    }

    private static boolean shouldEatFirst(AraxxorState state) {
        return Rs2Player.getHealthPercentage() <= state.config().eatAtPercent()
                && !Rs2Inventory.getInventoryFood().isEmpty();
    }

    /** Fallback: any tile at least {@value AraxxorConstants#RUPTURA_SAFE_DISTANCE} from it, in melee range if possible. */
    private Object stepAway(AraxxorState state, SceneTile player, SceneTile rupturaTile, SceneTile centre,
                            Set<SceneTile> danger, int distance) {
        SceneTile away = AraxxorHelpers.findTile(player, AraxxorConstants.RUPTURA_SAFE_DISTANCE, danger,
                tile -> tile.distanceTo(rupturaTile) >= AraxxorConstants.RUPTURA_SAFE_DISTANCE
                        && AraxxorHelpers.distanceToBoss(tile, centre) >= 1,
                Comparator.<SceneTile>comparingInt(tile -> AraxxorHelpers.inMeleeRange(tile, centre) ? 0 : 1)
                        .thenComparingInt(player::distanceTo));
        if (away == null || !state.claimClick()) {
            return null;
        }
        log.info("[araxxor] ruptura at {} is {} tiles away — stepping {} -> {}", rupturaTile, distance, player, away);
        AraxxorHelpers.walkTo(state.context(), away);
        return away;
    }
}
