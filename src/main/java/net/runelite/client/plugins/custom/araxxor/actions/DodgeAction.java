package net.runelite.client.plugins.custom.araxxor.actions;

import lombok.extern.slf4j.Slf4j;
import net.runelite.client.plugins.custom.araxxor.constants.AraxxorConstants;
import net.runelite.client.plugins.microbot.util.inventory.Rs2Inventory;
import net.runelite.client.plugins.microbot.util.player.Rs2Player;

import java.util.Comparator;
import java.util.Set;

/**
 * Keeps us off acid, in priority order:
 * <ol>
 *   <li><b>Enraged cleave</b> — on "Skree!" the 1x3 line through our tile gets hit 2 ticks later: step to
 *       the nearest tile outside it, preferably still in melee range (two tiles along the line).</li>
 *   <li><b>Acid Ball</b> — on the cast, leave the 3-wide strip the ball will roll down (Araxxor's centre
 *       row/column toward us); it spawns 2 ticks later right next to him.</li>
 *   <li><b>Acid Drip</b> — every tile we stand on during the drip becomes a pool, and standing on one a
 *       second tick hurts. The user's method: run off when he casts it, then ONE click to walk a straight
 *       line of up to 8 tiles along his side (1 tile/tick; one tick longer than the drip, or we stood still on
 *       its last pool — user, 2026-11-27). When it ends, step 1 tile
 *       back: he follows onto the pooled line and we have a clean side again. Falls back to a fresh tile
 *       every tick when there's no room for a line.</li>
 *   <li><b>Standing on danger</b> — a pool, or a tile an acidic's death splatter is about to cover.</li>
 * </ol>
 * Dodge tiles prefer staying in Araxxor's melee range: out of it he switches to magic, which Protect from
 * Melee doesn't block.
 */
@Slf4j
public class DodgeAction implements AraxxorAction {

    /** How far around us to look for a dodge tile. */
    private static final int SEARCH_RADIUS = 3;
    /** Acid Ball side-step: at least this many tiles off our spot (the ball is 3 wide). */
    private static final int ACID_BALL_SIDESTEP = 2;
    /** Acid Drip line: walk up to this many tiles, and don't bother with a line shorter than the minimum. */
    private static final int DRIP_LINE_MAX = 8;
    private static final int DRIP_LINE_MIN = 4;
    /** Window after the Acid Drip animation in which the drip is expected (it lands ~4 ticks after). */
    private static final int DRIP_PREP_TICKS = 6;
    /** Start the drip line this many ticks after the cast — one tick before the drip lands. */
    private static final int DRIP_LINE_LEAD = 3;

    private int lastDodgeTick = -100;
    /** The end of the current drip line (null when not walking one), and the side's outward direction. */
    private SceneTile dripLineEnd;
    /** No straight line fitted: step to a fresh tile every tick for this drip instead. */
    private boolean dripFallback;
    private int outX;
    private int outY;
    /** Run was on before we switched it off for the drip line (so it's restored afterwards). */
    private boolean restoreRun;

    @Override
    public int order() {
        return 100;
    }

    @Override
    public String key() {
        return "dodge";
    }

    @Override
    public boolean needsExecution(AraxxorState state) {
        if (!state.fighting()) {
            dripLineEnd = null;
            dripFallback = false;
            return false;
        }
        return AraxxorHelpers.tick() != lastDodgeTick && reason(state, AraxxorHelpers.playerTile()) != null;
    }

    @Override
    public Object execute(AraxxorState state) {
        AraxxorContext ctx = state.context();
        int tick = AraxxorHelpers.tick();
        SceneTile player = AraxxorHelpers.playerTile();
        SceneTile centre = ctx.getBossCentre();
        String reason = reason(state, player);
        if (reason == null || centre == null || !state.claimClick()) {
            return null;
        }
        lastDodgeTick = tick;
        switch (reason) {
            case "drip prep":
                restoreRun = true;
                log.info("[araxxor] acid drip cast — run off for the drip line");
                Rs2Player.toggleRunEnergy(false);
                return reason;
            case "drip line":
                return startDripLine(ctx, player, centre);
            case "acid ball":
                return dodgeAcidBall(ctx, player, centre);
            case "drip step back":
                return stepBack(ctx, player, centre);
            case "run back on":
                restoreRun = false;
                Rs2Player.toggleRunEnergy(true);
                return reason;
            default:
                return stepToSafeTile(ctx, reason, player, centre);
        }
    }

    /** Why we must act this tick, or null if we can stay. */
    private String reason(AraxxorState state, SceneTile player) {
        AraxxorContext ctx = state.context();
        if (player == null) {
            return null;
        }
        int tick = AraxxorHelpers.tick();
        if (state.walkUnder()) {
            return null; // EnrageAction owns movement while enraged (walk-under method)
        }
        // The cleave's tiles are fixed when it starts; moving off them before it lands is all that counts.
        if (tick - ctx.getCleaveTick() < AraxxorConstants.CLEAVE_LAND_TICKS && ctx.getCleaveTiles().contains(player)) {
            return "cleave";
        }
        if (ctx.isAcidBallActive(tick) && ctx.getAcidBallTiles().contains(player)) {
            return "acid ball";
        }
        int sinceCast = tick - ctx.getAcidDripCastTick();
        boolean dripDue = sinceCast >= DRIP_LINE_LEAD && sinceCast <= DRIP_PREP_TICKS;
        if (ctx.isAcidDripActive(tick) || dripDue) {
            if (dripLineEnd == null) {
                // Start walking a tick BEFORE the drip lands (cast +3; it lands at +4): starting on the
                // landing tick left us standing on our first pool every time.
                return "drip line";
            }
            if (!ctx.isAcidDripActive(tick) && Rs2Player.isMoving()) {
                return null;
            }
            if (dripFallback) {
                return "acid drip"; // no line: a fresh tile every tick
            }
            if (Rs2Player.isMoving()) {
                return null; // walking the line — one click, no re-clicks
            }
            // Line done (or the click was lost) while it still drips: fresh tile every tick for the rest.
            return player.equals(dripLineEnd) || tick - ctx.getLastMoveTick() > 2 ? "acid drip" : null;
        }
        if (dripLineEnd != null) {
            return "drip step back";
        }
        boolean dripExpected = tick - ctx.getAcidDripCastTick() <= DRIP_PREP_TICKS;
        if (dripExpected && Rs2Player.isRunEnabled()) {
            return "drip prep";
        }
        if (restoreRun && !dripExpected) {
            return "run back on"; // switched run off but no drip came
        }
        if (ctx.dangerTiles(tick, AraxxorConstants.CLEAVE_LAND_TICKS).contains(player)) {
            // Low HP: let SustainAction eat this tick (a pool is 4-5 a tick, food heals far more); step next tick.
            boolean eatFirst = Rs2Player.getHealthPercentage() <= state.config().eatAtPercent()
                    && !Rs2Inventory.getInventoryFood().isEmpty()
                    && tick - ctx.getLastSustainTick() >= AraxxorConstants.SUSTAIN_COOLDOWN_TICKS;
            return eatFirst ? null : "standing on acid";
        }
        return null;
    }

    /**
     * One walk click along Araxxor's side: the longest clear straight line (up to {@value #DRIP_LINE_MAX}
     * tiles) that stays in melee range. On a corner both sides are candidates. No line long enough -> the
     * fresh-tile-every-tick fallback.
     */
    private Object startDripLine(AraxxorContext ctx, SceneTile player, SceneTile centre) {
        int ox = Math.abs(player.getX() - centre.getX()) > AraxxorConstants.ARAXXOR_HALF_SIZE
                ? Integer.signum(player.getX() - centre.getX()) : 0;
        int oy = Math.abs(player.getY() - centre.getY()) > AraxxorConstants.ARAXXOR_HALF_SIZE
                ? Integer.signum(player.getY() - centre.getY()) : 0;
        Set<SceneTile> danger = ctx.dangerTiles(AraxxorHelpers.tick(), AraxxorConstants.CLEAVE_LAND_TICKS);

        SceneTile bestEnd = null;
        int bestLength = 0;
        int bestOutX = 0;
        int bestOutY = 0;
        // Candidate sides: east/west side (walk along y) and north/south side (walk along x).
        int[][] sides = {{ox, 0}, {0, oy}};
        for (int[] side : sides) {
            if (side[0] == 0 && side[1] == 0) {
                continue;
            }
            int alongX = side[1] != 0 ? 1 : 0; // north/south side -> walk along x
            int alongY = side[0] != 0 ? 1 : 0; // east/west side -> walk along y
            for (int sign = -1; sign <= 1; sign += 2) {
                int length = 0;
                for (int k = 1; k <= DRIP_LINE_MAX; k++) {
                    SceneTile tile = player.offset(sign * alongX * k, sign * alongY * k);
                    if (danger.contains(tile) || !AraxxorHelpers.inMeleeRange(tile, centre)
                            || !AraxxorHelpers.walkable(tile)) {
                        break;
                    }
                    length = k;
                }
                if (length > bestLength) {
                    bestLength = length;
                    bestEnd = player.offset(sign * alongX * length, sign * alongY * length);
                    bestOutX = side[0];
                    bestOutY = side[1];
                }
            }
        }
        if (bestEnd == null || bestLength < DRIP_LINE_MIN) {
            log.info("[araxxor] acid drip — no straight line along his side (best {}), stepping tile by tile", bestLength);
            dripLineEnd = player; // mark as handled so the tile-by-tile fallback takes over
            dripFallback = true;
            outX = ox;
            outY = oy;
            return stepToSafeTile(ctx, "acid drip", player, centre);
        }
        if (Rs2Player.isRunEnabled()) {
            restoreRun = true;
            Rs2Player.toggleRunEnergy(false);
        }
        dripLineEnd = bestEnd;
        outX = bestOutX;
        outY = bestOutY;
        log.info("[araxxor] acid drip — walking a {}-tile line {} -> {}", bestLength, player, bestEnd);
        AraxxorHelpers.walkTo(ctx, bestEnd);
        return bestEnd;
    }

    /** Drip over: one tile straight away from Araxxor so he walks onto the pooled line; run back on. */
    private Object stepBack(AraxxorContext ctx, SceneTile player, SceneTile centre) {
        SceneTile back = player.offset(outX, outY);
        dripLineEnd = null;
        dripFallback = false;
        if (restoreRun) {
            Rs2Player.toggleRunEnergy(true);
            restoreRun = false;
        }
        Set<SceneTile> danger = ctx.dangerTiles(AraxxorHelpers.tick(), AraxxorConstants.CLEAVE_LAND_TICKS);
        if ((outX == 0 && outY == 0) || danger.contains(back) || !AraxxorHelpers.walkable(back)) {
            log.info("[araxxor] acid drip over — can't step back from {}, staying", player);
            return null;
        }
        log.info("[araxxor] acid drip over — stepping back {} -> {} to drag Araxxor onto the pools", player, back);
        AraxxorHelpers.walkTo(ctx, back);
        // Let him walk onto the pooled line before re-attacking, or the attack walks us back onto it.
        ctx.setHoldAttackUntilTick(AraxxorHelpers.tick() + 2);
        return back;
    }

    /**
     * Acid Ball: the ball is 3 tiles wide, so step at least {@value #ACID_BALL_SIDESTEP} tiles sideways
     * (perpendicular to its roll), to the side we're already leaning to off its centre line — never just one
     * tile to the strip's edge. Prefers staying in melee range; falls back to the nearest safe tile.
     */
    private Object dodgeAcidBall(AraxxorContext ctx, SceneTile player, SceneTile centre) {
        int dirX = ctx.getAcidBallDirX();
        int dirY = ctx.getAcidBallDirY();
        SceneTile origin = ctx.getAcidBallOrigin();
        if ((dirX == 0 && dirY == 0) || (dirX != 0 && dirY != 0) || origin == null) {
            // Diagonal roll (or unknown): the nearest tile outside the 3-wide diagonal strip — sideways for a
            // diagonal is itself diagonal, which the generic search finds.
            return stepToSafeTile(ctx, "acid ball (diagonal)", player, centre);
        }
        // Sideways axis, and which side of the centre line we're on (0 = on it: try both).
        int perpX = dirY != 0 ? 1 : 0;
        int perpY = dirX != 0 ? 1 : 0;
        int offset = perpX != 0 ? player.getX() - origin.getX() : player.getY() - origin.getY();
        int preferred = offset != 0 ? Integer.signum(offset) : 1;
        Set<SceneTile> danger = ctx.dangerTiles(AraxxorHelpers.tick(), AraxxorConstants.CLEAVE_LAND_TICKS);
        SceneTile best = null;
        int bestScore = Integer.MAX_VALUE;
        for (int side : new int[]{preferred, -preferred}) {
            for (int k = ACID_BALL_SIDESTEP; k <= ACID_BALL_SIDESTEP + 2; k++) {
                SceneTile tile = player.offset(perpX * side * k, perpY * side * k);
                if (danger.contains(tile) || AraxxorHelpers.distanceToBoss(tile, centre) < 1
                        || !AraxxorHelpers.walkable(tile)) {
                    continue;
                }
                // Melee range first, then the side we lean to, then the shortest step.
                int score = (AraxxorHelpers.inMeleeRange(tile, centre) ? 0 : 100) + (side == preferred ? 0 : 10) + k;
                if (score < bestScore) {
                    bestScore = score;
                    best = tile;
                }
            }
        }
        if (best == null) {
            return stepToSafeTile(ctx, "acid ball", player, centre);
        }
        log.info("[araxxor] acid ball rolling ({},{}) — side-stepping {} -> {}", dirX, dirY, player, best);
        AraxxorHelpers.walkTo(ctx, best);
        return best;
    }

    private Object stepToSafeTile(AraxxorContext ctx, String reason, SceneTile player, SceneTile centre) {
        Set<SceneTile> danger = ctx.dangerTiles(AraxxorHelpers.tick(), AraxxorConstants.CLEAVE_LAND_TICKS);
        danger.add(player); // always move off the current tile
        SceneTile target = AraxxorHelpers.findTile(player, SEARCH_RADIUS, danger,
                tile -> AraxxorHelpers.distanceToBoss(tile, centre) >= 1,
                Comparator.<SceneTile>comparingInt(tile -> AraxxorHelpers.inMeleeRange(tile, centre) ? 0 : 1)
                        .thenComparingInt(player::distanceTo));
        if (target == null) {
            log.warn("[araxxor] {} at {} but no safe tile nearby", reason, player);
            return null;
        }
        log.info("[araxxor] {} — {} -> {}{}", reason, player, target,
                AraxxorHelpers.inMeleeRange(target, centre) ? "" : " (out of melee range)");
        AraxxorHelpers.walkTo(ctx, target);
        return target;
    }
}
