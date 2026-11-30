package net.runelite.client.plugins.custom.araxxor.actions;

import lombok.extern.slf4j.Slf4j;
import net.runelite.api.NPC;
import net.runelite.client.plugins.custom.araxxor.constants.AraxxorConstants;
import net.runelite.client.plugins.microbot.Microbot;
import net.runelite.client.plugins.microbot.util.Rs2InventorySetup;

import java.util.Comparator;
import java.util.Set;
import java.util.function.Supplier;

/**
 * Enraged phase, step-under method (the user's guide clip). Standing UNDER Araxxor when he shouts "Skree!"
 * makes the cleave hit him and leaves one pool under him. A fixed schedule per cleave, by ticks since the
 * shout — one click each, once per cycle, nothing else can restart it:
 * <pre>
 *   +0  walk to a clean tile just OUTSIDE him (melee range, off the cleave line, not last cycle's)
 *   +1  ATTACK: Araxxor — or a spider already in crossbow range. If the gear doesn't match the target,
 *       this cycle's click is the gear switch instead and the attack comes next cycle.
 *   +2  walk to a clean tile UNDER him (1-2 deep, not last cycle's) — in place before the next shout
 *   +3  nothing
 *   +4… no new shout yet: get under him and wait
 * </pre>
 * Earlier versions decided this with interacting flags (skip/deadline/spider exceptions) and a duplicate
 * cleave signal restarted the cycle, swallowing the attack click — "under, out, under, never attacking".
 * A close ruptura is left to {@link RupturaAction} (it steps away).
 */
@Slf4j
public class EnrageAction implements AraxxorAction {

    private static final int STEP_OUTSIDE = 0;
    private static final int STEP_ATTACK = 1;
    private static final int STEP_UNDER = 2;
    private static final int CLEAVE_INTERVAL = 4;
    /** How deep under his body to stand at most (1 = the edge row inside him). */
    private static final int MAX_DEPTH = 2;
    /** Tiles around us to search for the next outside / under tile. */
    private static final int SEARCH = 3;

    /** The shout whose steps we're doing, and the highest step done for it (-1 = none). */
    private int cycleShout = -100;
    private int stepDone = -1;
    private int lastActionTick = -100;
    /** Last tiles used, so the next cycle picks different ones (their pools). */
    private SceneTile lastOutside;
    private SceneTile lastUnder;

    @Override
    public int order() {
        return 90;
    }

    @Override
    public String key() {
        return "enrage";
    }

    @Override
    public boolean needsExecution(AraxxorState state) {
        return state.walkUnder() && !state.executed("dodge") && AraxxorHelpers.tick() != lastActionTick
                && dueStep(state) != null;
    }

    @Override
    public Object execute(AraxxorState state) {
        AraxxorContext ctx = state.context();
        Integer step = dueStep(state);
        SceneTile player = AraxxorHelpers.playerTile();
        SceneTile centre = ctx.getBossCentre();
        if (step == null || player == null || centre == null || !state.claimClick()) {
            return null;
        }
        lastActionTick = AraxxorHelpers.tick();
        if (step <= STEP_UNDER) {
            stepDone = step; // once per cycle, even if the click below finds nothing to do
        }
        switch (step) {
            case STEP_OUTSIDE:
                return walk(ctx, "outside", outsideTile(state, player, centre), player, true);
            case STEP_ATTACK:
                return attack(state);
            default: // STEP_UNDER, or "get under" while waiting for a shout
                return walk(ctx, "under", underTile(ctx, player, centre), player, false);
        }
    }

    /** The step to click now, or null. Steps 0-2 go by ticks since the shout; later we just keep under. */
    private Integer dueStep(AraxxorState state) {
        AraxxorContext ctx = state.context();
        SceneTile player = AraxxorHelpers.playerTile();
        SceneTile centre = ctx.getBossCentre();
        if (player == null || centre == null || rupturaClose(ctx, player)) {
            return null;
        }
        if (ctx.getCleaveTick() != cycleShout) {
            cycleShout = ctx.getCleaveTick();
            stepDone = -1;
        }
        int sinceShout = AraxxorHelpers.tick() - cycleShout;
        if (sinceShout < CLEAVE_INTERVAL) {
            // Steps in order; a late pass catches up on the step for this tick only (never two clicks a tick).
            // Exception: a missed "outside" is still done at +1 instead of the attack — staying on the tile
            // the cleave is aimed at costs ~15 a cycle; one attack less costs little.
            int step = Math.min(sinceShout, STEP_UNDER);
            if (step == STEP_ATTACK && stepDone < STEP_OUTSIDE) {
                step = STEP_OUTSIDE;
            }
            return step > stepDone ? step : null;
        }
        // No shout yet (first one after the enrage, or a missed one): be under him and wait for it.
        boolean under = AraxxorHelpers.distanceToBoss(player, centre) == 0;
        return under || AraxxorHelpers.tick() - ctx.getLastMoveTick() <= 1 ? null : STEP_UNDER + 1;
    }

    /**
     * Click Araxxor — or the spider when one is in crossbow range with the crossbow on. Gear not matching the
     * target: this click switches instead (the attack follows next cycle).
     */
    private Object attack(AraxxorState state) {
        AraxxorContext ctx = state.context();
        NPC minion = MinionAction.pickTarget(state);
        if (minion != null && !AraxxorHelpers.canShootFrom(AraxxorHelpers.playerTile(), minion,
                AraxxorConstants.RANGED_ATTACK_RANGE)) {
            minion = null; // stopped but out of range: walking over to it would break the cleave cycle
        }
        Rs2InventorySetup wanted = minion != null ? ctx.getRangeSetup() : ctx.getMeleeSetup();
        if (AraxxorHelpers.needsSwitch(wanted)) {
            log.info("[araxxor] enrage: switching to the {} setup (attack next cycle)", minion != null ? "range" : "melee");
            AraxxorHelpers.switchTo(wanted);
            return "switch";
        }
        int id = minion == null ? AraxxorConstants.ARAXXOR_ID
                : minion == ctx.getMirrorback() ? AraxxorConstants.MIRRORBACK_ID : AraxxorConstants.ACIDIC_ID;
        Boolean attacked = Microbot.getClientThread().invoke((Supplier<Boolean>) () -> Microbot.getRs2NpcCache().query()
                .withId(id)
                .interact("Attack"));
        if (minion == null && Boolean.TRUE.equals(attacked)) {
            ctx.setLastAttackTick(AraxxorHelpers.tick());
        }
        log.info("[araxxor] enrage: attack {} -> {}", minion == null ? "Araxxor"
                : id == AraxxorConstants.MIRRORBACK_ID ? "the mirrorback" : "the acidic", attacked);
        return "attack";
    }

    private Object walk(AraxxorContext ctx, String what, SceneTile tile, SceneTile player, boolean outside) {
        if (tile == null) {
            log.warn("[araxxor] enrage: no clean {} tile near {}", what, player);
            return null;
        }
        if (outside) {
            lastOutside = tile;
        } else {
            lastUnder = tile;
        }
        log.info("[araxxor] enrage: {} {} -> {}", what, player, tile);
        AraxxorHelpers.walkTo(ctx, tile);
        return what;
    }

    /**
     * A clean tile right next to his body (melee range), off the cleave line, not last cycle's. With a
     * spider out: one we can shoot it from first. Then the shortest step.
     */
    private SceneTile outsideTile(AraxxorState state, SceneTile player, SceneTile centre) {
        AraxxorContext ctx = state.context();
        NPC minion = MinionAction.liveTarget(state);
        Set<SceneTile> avoid = ctx.dangerTiles(AraxxorHelpers.tick(), AraxxorConstants.CLEAVE_LAND_TICKS);
        return AraxxorHelpers.findTile(player, SEARCH, avoid,
                tile -> AraxxorHelpers.inMeleeRange(tile, centre) && !tile.equals(lastOutside),
                Comparator.<SceneTile>comparingInt(tile -> minion != null
                                && !AraxxorHelpers.canShootFrom(tile, minion, AraxxorConstants.RANGED_ATTACK_RANGE) ? 1 : 0)
                        .thenComparingInt(player::distanceTo));
    }

    /** A clean tile 1-{@value #MAX_DEPTH} tiles inside his body, not last cycle's; shortest step, shallowest. */
    private SceneTile underTile(AraxxorContext ctx, SceneTile player, SceneTile centre) {
        Set<SceneTile> pools = ctx.getAcidPools();
        return AraxxorHelpers.findTile(player, SEARCH, pools,
                tile -> AraxxorHelpers.distanceToBoss(tile, centre) == 0 && depth(tile, centre) <= MAX_DEPTH
                        && !tile.equals(lastUnder),
                Comparator.<SceneTile>comparingInt(player::distanceTo).thenComparingInt(tile -> depth(tile, centre)));
    }

    /** How many tiles inside his 7x7 body a tile is: 1 = the edge row, 4 = his centre. */
    private static int depth(SceneTile tile, SceneTile centre) {
        int half = AraxxorConstants.ARAXXOR_HALF_SIZE;
        int fromEdgeX = half - Math.abs(tile.getX() - centre.getX());
        int fromEdgeY = half - Math.abs(tile.getY() - centre.getY());
        return Math.min(fromEdgeX, fromEdgeY) + 1;
    }

    private static boolean rupturaClose(AraxxorContext ctx, SceneTile player) {
        NPC ruptura = ctx.getRuptura();
        if (ruptura == null) {
            return false;
        }
        SceneTile tile = AraxxorHelpers.npcTile(ruptura);
        return tile != null && player.distanceTo(tile) <= AraxxorConstants.RUPTURA_DANGER_DISTANCE;
    }
}
