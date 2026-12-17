package net.runelite.client.plugins.custom.araxxor;

import com.google.inject.Provides;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.ActorSpotAnim;
import net.runelite.api.ChatMessageType;
import net.runelite.api.Client;
import net.runelite.api.GameState;
import net.runelite.api.GraphicsObject;
import net.runelite.api.NPC;
import net.runelite.api.Player;
import net.runelite.api.Skill;
import net.runelite.api.events.AnimationChanged;
import net.runelite.api.events.ChatMessage;
import net.runelite.api.events.GameObjectDespawned;
import net.runelite.api.events.GameObjectSpawned;
import net.runelite.api.events.GameStateChanged;
import net.runelite.api.events.GameTick;
import net.runelite.api.events.GraphicsObjectCreated;
import net.runelite.api.events.HitsplatApplied;
import net.runelite.api.events.NpcChanged;
import net.runelite.api.events.NpcDespawned;
import net.runelite.api.events.NpcSpawned;
import net.runelite.api.events.OverheadTextChanged;
import net.runelite.client.config.ConfigManager;
import net.runelite.client.ui.overlay.OverlayManager;
import net.runelite.client.eventbus.Subscribe;
import net.runelite.client.events.ConfigChanged;
import net.runelite.client.plugins.Plugin;
import net.runelite.client.plugins.PluginDescriptor;
import net.runelite.client.plugins.UnderDevelopment;
import net.runelite.client.plugins.custom.araxxor.core.AraxxorContext;
import net.runelite.client.plugins.custom.araxxor.core.SceneTile;
import net.runelite.client.plugins.custom.araxxor.constants.AraxxorConstants;
import net.runelite.client.plugins.microbot.PluginConstants;

import javax.inject.Inject;
import java.util.HashSet;
import java.util.Set;

/**
 * Custom Araxxor killer (melee, Protect from Melee camped). Fight: re-attack, step off acid every tick of
 * Acid Drip, avoid pools and acidic death splatters, step under the enraged cleave, lure rupturas under the
 * boss, kill mirrorbacks/acidics with the range-switch setup, thrall, eat/drink. Between kills:
 * harvest/destroy + loot; low supplies -> house tablet -> POH pool -> Drakan's medallion -> bank -> lair;
 * slayer task done -> POH -> Ver Sinhaza -> stop.
 * <p>
 * All {@code @Subscribe} handlers run on the client thread and are kept LOG-FREE (Microbot's
 * GameChatAppender can deadlock the game loop when logging there) and click-free; they only update the
 * context, which the script's loop acts on.
 */
@PluginDescriptor(
        name = "Araxxor (Custom)",
        description = "Custom build: melee Araxxor with acid dodging, ruptura luring, range-switch minions",
        tags = {"araxxor", "boss", "slayer", "spider", "microbot", "custom"},
        version = AraxxorPlugin.version,
        minClientVersion = "2.0.13",
        cardUrl = "",
        iconUrl = "",
        enabledByDefault = PluginConstants.DEFAULT_ENABLED,
        isExternal = PluginConstants.IS_EXTERNAL
)
@Slf4j
@UnderDevelopment
public class AraxxorPlugin extends Plugin {

    public static final String version = "1.9.0";

    @Inject
    private Client client;
    @Inject
    private AraxxorScript script;
    @Inject
    private OverlayManager overlayManager;
    @Inject
    private AraxxorOverlay overlay;
    @Inject
    private AraxxorSpecialOverlay specialOverlay;

    @Provides
    AraxxorConfig provideConfig(ConfigManager configManager) {
        return configManager.getConfig(AraxxorConfig.class);
    }

    private AraxxorContext ctx() {
        return script.getContext();
    }

    @Override
    protected void startUp() {
        overlayManager.add(overlay);
        overlayManager.add(specialOverlay);
        script.run();
    }

    @Override
    protected void shutDown() {
        overlayManager.remove(overlay);
        overlayManager.remove(specialOverlay);
        script.shutdown();
    }

    /** A setup picked in the config while running takes effect at once (it was only read at start). */
    @Subscribe
    public void onConfigChanged(ConfigChanged event) {
        if (AraxxorConfig.GROUP.equals(event.getGroup())
                && ("meleeSetup".equals(event.getKey()) || "rangeSetup".equals(event.getKey()))) {
            script.reloadSetups();
        }
    }

    // ---- NPCs -------------------------------------------------------------------------------

    @Subscribe
    public void onNpcSpawned(NpcSpawned event) {
        if (event.getNpc().getId() == AraxxorConstants.ACID_BALL_NPC) {
            onAcidBallSpawned(event.getNpc());
            return;
        }
        trackNpc(event.getNpc());
    }

    @Subscribe
    public void onNpcChanged(NpcChanged event) {
        NPC npc = event.getNpc();
        if (npc == ctx().getBoss() && npc.getId() != AraxxorConstants.ARAXXOR_ID) {
            ctx().setBoss(null);
        }
        trackNpc(npc);
    }

    @Subscribe
    public void onNpcDespawned(NpcDespawned event) {
        NPC npc = event.getNpc();
        AraxxorContext ctx = ctx();
        if (npc == ctx.getBoss()) {
            record("araxxor despawned");
            ctx.setBoss(null);
        } else if (npc == ctx.getMirrorback()) {
            ctx.setMirrorback(null);
            record("mirrorback gone");
        } else if (npc == ctx.getAcidic()) {
            ctx.setAcidic(null);
            record("acidic gone");
        } else if (npc == ctx.getRuptura()) {
            ctx.setRuptura(null);
            ctx.setRupturaRanFrom(null);
            ctx.setRupturaExplodeTick(-100);
            record("ruptura gone");
        } else if (npc.getId() == AraxxorConstants.ARAXXOR_CORPSE_ID) {
            ctx.setCorpsePresent(false);
        } else if (isEgg(npc.getId())) {
            ctx.getEggs().remove(SceneTile.of(npc.getLocalLocation()));
        } else if (npc.getId() == AraxxorConstants.ACID_BALL_NPC) {
            // It hit the wall; its splatter tiles (gfx 2923) and trail pools take over from the band.
            ctx.setAcidBallUntilTick(-1);
            record("acid ball gone");
        }
    }

    private void trackNpc(NPC npc) {
        AraxxorContext ctx = ctx();
        switch (npc.getId()) {
            case AraxxorConstants.ARAXXOR_ID:
                if (ctx.getBoss() != npc) {
                    ctx.resetFight();
                    ctx.setBoss(npc);
                    record("araxxor spawned at " + SceneTile.of(npc.getLocalLocation()));
                }
                break;
            case AraxxorConstants.ARAXXOR_CORPSE_ID:
                if (!ctx.isCorpsePresent()) {
                    ctx.setBoss(null);
                    ctx.setCorpsePresent(true);
                    record("araxxor corpse appeared — kill done");
                }
                break;
            case AraxxorConstants.MIRRORBACK_ID:
                if (ctx.getMirrorback() != npc) {
                    ctx.setMirrorback(npc);
                    onHatch(npc, "mirrorback");
                }
                break;
            case AraxxorConstants.ACIDIC_ID:
                if (ctx.getAcidic() != npc) {
                    ctx.setAcidic(npc);
                    onHatch(npc, "acidic");
                }
                break;
            case AraxxorConstants.RUPTURA_ID:
                if (ctx.getRuptura() != npc) {
                    ctx.setRuptura(npc);
                    ctx.setRupturaExplodeTick(-100);
                    onHatch(npc, "ruptura");
                }
                break;
            case AraxxorConstants.EGG_WHITE_ID:
            case AraxxorConstants.EGG_RED_ID:
            case AraxxorConstants.EGG_GREEN_ID:
                SceneTile egg = SceneTile.of(npc.getLocalLocation());
                if (egg != null) {
                    ctx.getEggs().put(egg, npc.getId());
                    ctx.getEggRing().add(egg);
                }
                break;
            default:
                break;
        }
    }

    /** An araxyte came out of its egg: the next egg to hatch is the next one clockwise from here. */
    private void onHatch(NPC npc, String name) {
        SceneTile tile = SceneTile.of(npc.getLocalLocation());
        if (tile != null) {
            ctx().setLastHatchTile(tile);
            ctx().setLastHatchTick(client.getTickCount());
            if (ctx().getFirstHatchId() == null) {
                ctx().setFirstHatchId(npc.getId());
            }
            ctx().getEggRing().add(tile);
        }
        record(name + " hatched at " + tile);
    }

    private static boolean isEgg(int id) {
        return id == AraxxorConstants.EGG_WHITE_ID || id == AraxxorConstants.EGG_RED_ID
                || id == AraxxorConstants.EGG_GREEN_ID;
    }

    // ---- Boss signals -------------------------------------------------------------------------

    @Subscribe
    public void onAnimationChanged(AnimationChanged event) {
        AraxxorContext ctx = ctx();
        int animation = event.getActor().getAnimation();
        if (event.getActor() == client.getLocalPlayer()) {
            if (animation != -1 && !AraxxorConstants.PLAYER_NON_ATTACK_ANIMS.contains(animation)) {
                ctx.setPlayerSwingTick(client.getTickCount());
            }
        } else if (event.getActor() == ctx.getBoss()) {
            switch (animation) {
                case AraxxorConstants.ANIM_MELEE:
                case AraxxorConstants.ANIM_RANGED_MAGIC:
                    ctx.setBossAttackTick(client.getTickCount());
                    ctx.setRegularAttackCount(ctx.getRegularAttackCount() + 1);
                    record("boss regular attack #" + ctx.getRegularAttackCount());
                    break;
                case AraxxorConstants.ANIM_ACID_DRIP:
                    onSpecial();
                    ctx.setAcidDripCastTick(client.getTickCount());
                    record("acid drip incoming");
                    break;
                case AraxxorConstants.ANIM_ACID_SPLATTER:
                    onSpecial();
                    record("acid splatter incoming");
                    break;
                case AraxxorConstants.ANIM_ACID_BALL:
                    onSpecial();
                    onAcidBallCast();
                    break;
                case AraxxorConstants.ANIM_ENRAGE_1:
                case AraxxorConstants.ANIM_ENRAGE_2:
                    if (!ctx.isEnraged()) {
                        ctx.setEnraged(true);
                        record("araxxor enraged");
                    }
                    break;
                case AraxxorConstants.ANIM_CLEAVE:
                    onCleave();
                    break;
                case AraxxorConstants.ANIM_DEATH:
                    ctx.setDying(true);
                    record("araxxor dying");
                    break;
                default:
                    break;
            }
        } else if (event.getActor() == ctx.getRuptura() && animation == AraxxorConstants.ARAXYTE_EXPLODE_ANIM) {
            ctx.setRupturaExplodeTick(client.getTickCount());
            record("ruptura exploding at " + SceneTile.of(event.getActor().getLocalLocation()));
        }
    }

    /** A special replaces his attack and restarts the count to the next one (the special countdown). */
    private void onSpecial() {
        AraxxorContext ctx = ctx();
        ctx.setBossAttackTick(client.getTickCount());
        ctx.setLastSpecialTick(client.getTickCount());
        ctx.setRegularAttackCount(0);
    }

    /**
     * Acid Ball cast: the ball rolls from Araxxor straight at us in one of 8 directions — diagonals too (it
     * spawned on his south-east corner and rolled diagonally onto us, 2026-11-27 16:10). Provisional band
     * toward our position until the ball spawns and shows its real direction; near a 45-degree boundary
     * both candidate directions count as danger.
     */
    private void onAcidBallCast() {
        ctx().setAcidBallCastTick(client.getTickCount());
        Player me = client.getLocalPlayer();
        SceneTile centre = ctx().getBoss() == null ? null : SceneTile.of(ctx().getBoss().getLocalLocation());
        SceneTile player = me == null ? null : SceneTile.of(me.getLocalLocation());
        if (centre == null || player == null) {
            return;
        }
        double angle = Math.toDegrees(Math.atan2(player.getY() - centre.getY(), player.getX() - centre.getX()));
        int octant = (int) Math.round(angle / 45.0);
        int[] dir = octantDirection(octant);
        Set<SceneTile> band = acidBallBand(centre, dir[0], dir[1]);
        double offBoundary = Math.abs(angle - octant * 45.0); // 0 = dead on a direction, 22.5 = on a boundary
        if (offBoundary > AMBIGUOUS_DEGREES) {
            int[] neighbour = octantDirection(angle > octant * 45.0 ? octant + 1 : octant - 1);
            band.addAll(acidBallBand(centre, neighbour[0], neighbour[1]));
        }
        setAcidBall(centre, dir[0], dir[1], band);
        record("acid ball cast — player " + player + " boss " + centre + " -> provisional direction ("
                + dir[0] + "," + dir[1] + ")" + (offBoundary > AMBIGUOUS_DEGREES ? " + neighbour" : ""));
    }

    /** The ball spawned: its offset from Araxxor's centre gives the exact direction (diagonals included). */
    private void onAcidBallSpawned(NPC ball) {
        SceneTile centre = ctx().getBossCentre();
        SceneTile at = SceneTile.of(ball.getLocalLocation());
        if (centre == null || at == null) {
            return;
        }
        int dx = Integer.signum(at.getX() - centre.getX());
        int dy = Integer.signum(at.getY() - centre.getY());
        if (dx == 0 && dy == 0) {
            return; // spawned on his centre: keep the provisional band
        }
        setAcidBall(centre, dx, dy, acidBallBand(centre, dx, dy));
        record("acid ball rolling from " + at + " direction (" + dx + "," + dy + ")");
    }

    private void setAcidBall(SceneTile centre, int dx, int dy, Set<SceneTile> band) {
        ctx().setAcidBallTiles(band);
        ctx().setAcidBallDirX(dx);
        ctx().setAcidBallDirY(dy);
        ctx().setAcidBallOrigin(centre);
        ctx().setAcidBallUntilTick(client.getTickCount() + AraxxorConstants.ACID_BALL_MAX_TICKS);
    }

    /** Within this many degrees of a 45-degree boundary the provisional band covers both directions. */
    private static final double AMBIGUOUS_DEGREES = 12.0;

    /** Unit step for octant n (0 = east, counter-clockwise in scene coords: 2 = north, 4 = west, 6 = south). */
    private static int[] octantDirection(int octant) {
        double radians = Math.toRadians(Math.floorMod(octant, 8) * 45.0);
        return new int[]{(int) Math.round(Math.cos(radians)), (int) Math.round(Math.sin(radians))};
    }

    /** Every tile the 3x3 ball covers rolling from Araxxor's centre outward in direction (dx, dy). */
    private static Set<SceneTile> acidBallBand(SceneTile centre, int dx, int dy) {
        Set<SceneTile> band = new HashSet<>();
        if (dx == 0 && dy == 0) {
            return band;
        }
        int w = AraxxorConstants.ACID_BALL_HALF_WIDTH;
        for (int k = 0; k <= AraxxorConstants.ACID_BALL_REACH; k++) {
            for (int a = -w; a <= w; a++) {
                for (int b = -w; b <= w; b++) {
                    band.add(centre.offset(k * dx + a, k * dy + b));
                }
            }
        }
        return band;
    }

    @Subscribe
    public void onOverheadTextChanged(OverheadTextChanged event) {
        if (event.getActor() == ctx().getBoss()
                && AraxxorConstants.CLEAVE_SHOUT.equals(event.getOverheadText())) {
            onCleave();
        }
    }

    /**
     * The cleave hits a 1x3 line through our tile, perpendicular to the boss (both lines when we're on his
     * diagonal), 2 ticks later. Fed by both the shout and the animation; the tick check keeps it idempotent.
     */
    /** Signals of the same cleave within this many ticks are one cleave (real ones are 4 ticks apart). */
    private static final int CLEAVE_DEDUPE_TICKS = 3;

    private void onCleave() {
        AraxxorContext ctx = ctx();
        int tick = client.getTickCount();
        // The animation and the "Skree!" text of ONE cleave can arrive a tick apart; cleaves are 4 ticks apart.
        // Counting the second as a new cleave restarted the enrage cycle and swallowed its attack click.
        if (tick - ctx.getCleaveTick() < CLEAVE_DEDUPE_TICKS) {
            return;
        }
        Player me = client.getLocalPlayer();
        NPC boss = ctx.getBoss();
        SceneTile player = me == null ? null : SceneTile.of(me.getLocalLocation());
        SceneTile centre = boss == null ? null : SceneTile.of(boss.getLocalLocation());
        if (player == null || centre == null) {
            return;
        }
        int outX = Math.max(Math.abs(player.getX() - centre.getX()) - AraxxorConstants.ARAXXOR_HALF_SIZE, 0);
        int outY = Math.max(Math.abs(player.getY() - centre.getY()) - AraxxorConstants.ARAXXOR_HALF_SIZE, 0);
        Set<SceneTile> tiles = new HashSet<>();
        tiles.add(player);
        if (outX > 0 || outY == 0) { // east/west of him (or under him): the line runs north-south
            tiles.add(player.offset(0, 1));
            tiles.add(player.offset(0, -1));
        }
        if (outY > 0 || outX == 0) { // north/south of him: the line runs east-west
            tiles.add(player.offset(1, 0));
            tiles.add(player.offset(-1, 0));
        }
        ctx.setCleaveTiles(tiles);
        ctx.setCleaveTick(tick);
        if (!ctx.isEnraged()) {
            ctx.setEnraged(true); // only an enraged Araxxor cleaves (backstop for a missed enrage animation)
            record("araxxor enraged (first cleave)");
        }
        record("cleave! player " + player + " boss " + centre + " -> danger " + tiles);
    }

    @Subscribe
    public void onChatMessage(ChatMessage event) {
        String message = event.getMessage();
        if (message.contains(AraxxorConstants.THRALL_SUMMONED)) {
            // Lasts 0.6s (one tick) per Magic level.
            ctx().setThrallUntilTick(client.getTickCount() + client.getRealSkillLevel(Skill.MAGIC));
            record("thrall up");
            return;
        }
        if (message.contains(AraxxorConstants.THRALL_GONE)) {
            ctx().setThrallUntilTick(-1);
            record("thrall gone");
            return;
        }
        if (event.getType() != ChatMessageType.GAMEMESSAGE) {
            return;
        }
        if (message.contains(AraxxorConstants.ACID_DRIP_MESSAGE)) {
            ctx().setAcidDripUntilTick(client.getTickCount() + AraxxorConstants.ACID_DRIP_TICKS);
            record("acid drip on us");
        } else if (message.contains(AraxxorConstants.VENOM_WEARING_OFF)) {
            ctx().setVenomRefreshPending(true);
        }
    }

    @Subscribe
    public void onHitsplatApplied(HitsplatApplied event) {
        if (ctx().getPhase() == AraxxorContext.Phase.FIGHT && event.getActor() == client.getLocalPlayer()
                && event.getHitsplat().getAmount() > 0) {
            Player me = client.getLocalPlayer();
            SceneTile tile = SceneTile.of(me.getLocalLocation());
            record("hit " + event.getHitsplat().getAmount() + " type=" + event.getHitsplat().getHitsplatType()
                    + " at " + tile + (ctx().getAcidPools().contains(tile) ? " (on acid)" : "")
                    + " hp " + client.getBoostedSkillLevel(Skill.HITPOINTS) + "/" + client.getRealSkillLevel(Skill.HITPOINTS));
        }
    }

    // ---- Acid ---------------------------------------------------------------------------------

    @Subscribe
    public void onGameObjectSpawned(GameObjectSpawned event) {
        if (event.getGameObject().getId() == AraxxorConstants.ACID_POOL_OBJECT) {
            ctx().getAcidPools().add(SceneTile.of(event.getGameObject().getLocalLocation()));
        }
    }

    @Subscribe
    public void onGameObjectDespawned(GameObjectDespawned event) {
        if (event.getGameObject().getId() == AraxxorConstants.ACID_POOL_OBJECT) {
            ctx().getAcidPools().remove(SceneTile.of(event.getGameObject().getLocalLocation()));
        }
    }

    @Subscribe
    public void onGraphicsObjectCreated(GraphicsObjectCreated event) {
        GraphicsObject go = event.getGraphicsObject();
        if (go.getId() == AraxxorConstants.SPLATTER_WARNING_GFX && go.getLocation() != null) {
            ctx().getSplatterTiles().put(SceneTile.of(go.getLocation()),
                    client.getTickCount() + AraxxorConstants.SPLATTER_WARNING_TICKS);
        }
    }

    // ---- Per tick ---------------------------------------------------------------------------

    @Subscribe
    public void onGameTick(GameTick event) {
        AraxxorContext ctx = ctx();
        int tick = client.getTickCount();
        if (ctx.getBoss() == null) {
            bootstrapNpcs();
        }

        NPC boss = ctx.getBoss();
        Player me = client.getLocalPlayer();
        if (boss != null) {
            ctx.setBossCentre(SceneTile.of(boss.getLocalLocation()));
            ctx.setEngaged(me != null && me.getInteracting() == boss);
            int ratio = boss.getHealthRatio();
            int scale = boss.getHealthScale();
            if (ratio >= 0 && scale > 0) {
                ctx.setBossHp(Math.round(AraxxorConstants.ARAXXOR_MAX_HP * (float) ratio / scale));
            }
        } else {
            ctx.setEngaged(false);
        }

        // Acid Drip is on us while the spotanim shows (backs up the chat message).
        if (me != null && me.getSpotAnims() != null) {
            for (ActorSpotAnim spotAnim : me.getSpotAnims()) {
                if (spotAnim.getId() == AraxxorConstants.ACID_DRIP_PLAYER_SPOTANIM) {
                    ctx.setAcidDripUntilTick(Math.max(ctx.getAcidDripUntilTick(), tick + 1));
                }
            }
        }
        ctx.getSplatterTiles().values().removeIf(until -> until < tick);
        trackMinionMovement(ctx, ctx.getMirrorback(), tick);
        trackMinionMovement(ctx, ctx.getAcidic(), tick);
        ctx.getMinionTiles().keySet().removeIf(npc -> npc != ctx.getMirrorback() && npc != ctx.getAcidic());
        ctx.getMinionMovedTick().keySet().removeIf(npc -> npc != ctx.getMirrorback() && npc != ctx.getAcidic());
    }

    /** Records when an araxyte last changed tile (its hatch counts as a move: it stands still while hatching). */
    private static void trackMinionMovement(AraxxorContext ctx, NPC npc, int tick) {
        if (npc == null) {
            return;
        }
        SceneTile now = SceneTile.of(npc.getLocalLocation());
        SceneTile before = ctx.getMinionTiles().put(npc, now);
        if (before == null) {
            ctx.getMinionMovedTick().put(npc, tick + HATCH_TICKS);
        } else if (!before.equals(now)) {
            ctx.getMinionMovedTick().put(npc, tick);
        }
    }

    /** An araxyte's hatch animation, during which it doesn't move yet. */
    private static final int HATCH_TICKS = 2;

    /** Plugin started mid-fight: no spawn events fired, so pick up what's already in the scene. */
    private void bootstrapNpcs() {
        for (NPC npc : client.getTopLevelWorldView().npcs()) {
            if (npc != null) {
                trackNpc(npc);
            }
        }
    }

    @Subscribe
    public void onGameStateChanged(GameStateChanged event) {
        GameState state = event.getGameState();
        if (state == GameState.LOADING) {
            // Scene rebuilt (teleport, tunnel): scene coordinates of the old pools no longer mean anything,
            // and the thrall doesn't follow us.
            ctx().clearArena();
            ctx().setThrallUntilTick(-1);
        } else if (state == GameState.HOPPING || state == GameState.LOGIN_SCREEN) {
            ctx().resetFight();
            ctx().clearArena();
        }
    }

    /** Log-free from the client thread: queued with the tick, logged by DiagnosticsAction. */
    private void record(String event) {
        ctx().getEventLog().offer("t=" + client.getTickCount() + " " + event);
    }
}
