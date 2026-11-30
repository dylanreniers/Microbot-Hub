package net.runelite.client.plugins.custom.araxxorrecorder;

import com.google.inject.Provides;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.Actor;
import net.runelite.api.ActorSpotAnim;
import net.runelite.api.Client;
import net.runelite.api.GameObject;
import net.runelite.api.GameState;
import net.runelite.api.GraphicsObject;
import net.runelite.api.NPC;
import net.runelite.api.NPCComposition;
import net.runelite.api.ObjectComposition;
import net.runelite.api.Player;
import net.runelite.api.Prayer;
import net.runelite.api.Projectile;
import net.runelite.api.Scene;
import net.runelite.api.Skill;
import net.runelite.api.Tile;
import net.runelite.api.TileObject;
import net.runelite.api.coords.LocalPoint;
import net.runelite.api.coords.WorldPoint;
import net.runelite.api.events.AnimationChanged;
import net.runelite.api.events.ChatMessage;
import net.runelite.api.events.GameObjectDespawned;
import net.runelite.api.events.GameObjectSpawned;
import net.runelite.api.events.GameStateChanged;
import net.runelite.api.events.GameTick;
import net.runelite.api.events.GraphicChanged;
import net.runelite.api.events.GraphicsObjectCreated;
import net.runelite.api.events.GroundObjectDespawned;
import net.runelite.api.events.GroundObjectSpawned;
import net.runelite.api.events.HitsplatApplied;
import net.runelite.api.events.MenuOptionClicked;
import net.runelite.api.events.NpcChanged;
import net.runelite.api.events.NpcDespawned;
import net.runelite.api.events.NpcSpawned;
import net.runelite.api.events.OverheadTextChanged;
import net.runelite.api.events.ProjectileMoved;
import net.runelite.api.events.VarbitChanged;
import net.runelite.client.RuneLite;
import net.runelite.client.config.ConfigManager;
import net.runelite.client.eventbus.Subscribe;
import net.runelite.client.plugins.Plugin;
import net.runelite.client.plugins.PluginDescriptor;
import net.runelite.client.plugins.UnderDevelopment;
import net.runelite.client.plugins.microbot.PluginConstants;

import javax.inject.Inject;
import java.io.BufferedWriter;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.Collections;
import java.util.Queue;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Records everything happening around Araxxor so the kill plugin can be built from real ids: animations,
 * projectiles, spot anims, graphics objects, overhead text, hitsplats, NPC/object spawns, varbits, chat and
 * menu clicks, plus a per-tick snapshot of player/boss/araxyte state. Each session writes one file to
 * {@code ~/.runelite/araxxor-recorder/}.
 * <p>
 * All {@code @Subscribe} handlers run on the client thread and stay LOG-FREE (Microbot's GameChatAppender
 * can deadlock the game loop when logging there); they only queue lines, which a background thread writes.
 */
@PluginDescriptor(
        name = "Araxxor Recorder (Custom)",
        description = "Records Araxxor fight ids (animations, projectiles, graphics, objects) to a log file",
        tags = {"araxxor", "recorder", "debug", "ids", "custom"},
        version = AraxxorRecorderPlugin.version,
        minClientVersion = "2.0.13",
        cardUrl = "",
        iconUrl = "",
        enabledByDefault = PluginConstants.DEFAULT_ENABLED,
        isExternal = PluginConstants.IS_EXTERNAL
)
@Slf4j
@UnderDevelopment
public class AraxxorRecorderPlugin extends Plugin {

    public static final String version = "0.1.0";

    /** Araxxor, his corpse, and the three egg/araxyte pairs (wiki ids). Names are matched too. */
    private static final int ARAXXOR_ID_MIN = 13668;
    private static final int ARAXXOR_ID_MAX = 13675;
    /** Ticks after a scene load during which object spawns are the scene being built, not real spawns. */
    private static final int SCENE_LOAD_GRACE_TICKS = 2;
    /** Radius (tiles) of the one-off object dump written when the boss first appears. */
    private static final int SCENE_DUMP_RADIUS = 20;
    private static final File OUTPUT_DIR = new File(RuneLite.RUNELITE_DIR, "araxxor-recorder");
    private static final DateTimeFormatter FILE_TIME = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");
    private static final DateTimeFormatter LINE_TIME = DateTimeFormatter.ofPattern("HH:mm:ss.SSS");

    @Inject
    private Client client;
    @Inject
    private AraxxorRecorderConfig config;

    private final Queue<String> lines = new ConcurrentLinkedQueue<>();
    private ScheduledExecutorService writerExecutor;
    private File outputFile;

    // Client-thread only.
    private final Set<Projectile> seenProjectiles = Collections.newSetFromMap(new WeakHashMap<>());
    private int tick;
    private int objectGraceUntilTick = -1;
    private boolean active;

    @Provides
    AraxxorRecorderConfig provideConfig(ConfigManager configManager) {
        return configManager.getConfig(AraxxorRecorderConfig.class);
    }

    @Override
    protected void startUp() {
        OUTPUT_DIR.mkdirs();
        outputFile = new File(OUTPUT_DIR, "araxxor-" + LocalDateTime.now().format(FILE_TIME) + ".log");
        tick = 0;
        active = false;
        seenProjectiles.clear();
        writerExecutor = Executors.newSingleThreadScheduledExecutor();
        writerExecutor.scheduleWithFixedDelay(this::flush, 500, 500, TimeUnit.MILLISECONDS);
        log.info("[araxxor-recorder] writing to {}", outputFile.getAbsolutePath());
        record("recorder started v" + version);
    }

    @Override
    protected void shutDown() {
        record("recorder stopped");
        if (writerExecutor != null) {
            writerExecutor.shutdown();
            try {
                writerExecutor.awaitTermination(2, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            writerExecutor = null;
        }
        flush();
    }

    // ---- Tick snapshot ----------------------------------------------------------------------

    @Subscribe
    public void onGameTick(GameTick event) {
        tick++;
        boolean bossLoaded = false;
        for (NPC npc : client.getTopLevelWorldView().npcs()) {
            if (isAraxxorNpc(npc)) {
                bossLoaded = true;
                break;
            }
        }
        if (bossLoaded && !active) {
            record("=== araxxor/araxyte loaded — recording fight ===");
            dumpScene();
        } else if (!bossLoaded && active) {
            record("=== no araxxor/araxyte loaded ===");
        }
        active = bossLoaded;

        if (shouldRecord() && config.tickSnapshots()) {
            record(snapshot());
        }
    }

    private String snapshot() {
        Player me = client.getLocalPlayer();
        StringBuilder sb = new StringBuilder("SNAP player ").append(pos(me))
                .append(" anim=").append(me == null ? -1 : me.getAnimation())
                .append(" hp=").append(client.getBoostedSkillLevel(Skill.HITPOINTS))
                .append(" pray=").append(client.getBoostedSkillLevel(Skill.PRAYER))
                .append(" def=").append(client.getBoostedSkillLevel(Skill.DEFENCE))
                .append(" ovh=").append(activeOverhead());
        for (NPC npc : client.getTopLevelWorldView().npcs()) {
            if (isAraxxorNpc(npc)) {
                sb.append(" | ").append(describe(npc))
                        .append(" anim=").append(npc.getAnimation())
                        .append(" ori=").append(npc.getOrientation())
                        .append(" hr=").append(npc.getHealthRatio()).append('/').append(npc.getHealthScale())
                        .append(" int=").append(name(npc.getInteracting()));
            }
        }
        return sb.toString();
    }

    private String activeOverhead() {
        if (client.isPrayerActive(Prayer.PROTECT_FROM_MELEE)) {
            return "MELEE";
        }
        if (client.isPrayerActive(Prayer.PROTECT_FROM_MISSILES)) {
            return "MISSILES";
        }
        if (client.isPrayerActive(Prayer.PROTECT_FROM_MAGIC)) {
            return "MAGIC";
        }
        return "none";
    }

    /** One-off list of nearby named objects with their actions (entrances, webs, egg/corpse objects). */
    private void dumpScene() {
        Player me = client.getLocalPlayer();
        Scene scene = client.getTopLevelWorldView().getScene();
        if (me == null || scene == null) {
            return;
        }
        LocalPoint myLp = me.getLocalLocation();
        Tile[][] plane = scene.getTiles()[client.getTopLevelWorldView().getPlane()];
        for (Tile[] column : plane) {
            for (Tile tile : column) {
                if (tile == null || myLp == null
                        || tile.getLocalLocation().distanceTo(myLp) > SCENE_DUMP_RADIUS * 128) {
                    continue;
                }
                for (GameObject object : tile.getGameObjects()) {
                    if (object != null) {
                        dumpObject("game", object);
                    }
                }
                if (tile.getGroundObject() != null) {
                    dumpObject("ground", tile.getGroundObject());
                }
                if (tile.getWallObject() != null) {
                    dumpObject("wall", tile.getWallObject());
                }
                if (tile.getDecorativeObject() != null) {
                    dumpObject("deco", tile.getDecorativeObject());
                }
            }
        }
    }

    private void dumpObject(String kind, TileObject object) {
        ObjectComposition def = client.getObjectDefinition(object.getId());
        String name = def == null ? "null" : def.getName();
        if (name == null || "null".equals(name)) {
            return;
        }
        record("SCENE " + kind + " id=" + object.getId() + " name=" + name
                + " actions=" + Arrays.toString(def.getActions()) + " " + pos(object.getLocalLocation()));
    }

    // ---- NPCs -------------------------------------------------------------------------------

    @Subscribe
    public void onNpcSpawned(NpcSpawned event) {
        if (shouldRecord() || isAraxxorNpc(event.getNpc())) {
            record("NPC_SPAWN " + describe(event.getNpc()) + " actions=" + npcActions(event.getNpc().getId()));
        }
    }

    @Subscribe
    public void onNpcChanged(NpcChanged event) {
        if (shouldRecord() || isAraxxorNpc(event.getNpc())) {
            record("NPC_CHANGE " + event.getOld().getId() + " -> " + describe(event.getNpc())
                    + " actions=" + npcActions(event.getNpc().getId()));
        }
    }

    @Subscribe
    public void onNpcDespawned(NpcDespawned event) {
        if (shouldRecord() || isAraxxorNpc(event.getNpc())) {
            record("NPC_DESPAWN " + describe(event.getNpc()));
        }
    }

    // ---- Combat signals ---------------------------------------------------------------------

    @Subscribe
    public void onAnimationChanged(AnimationChanged event) {
        if (shouldRecord() && isRelevantActor(event.getActor())) {
            Actor actor = event.getActor();
            record("ANIM " + name(actor) + " -> " + actor.getAnimation() + " " + pos(actor)
                    + (actor instanceof NPC ? " ori=" + actor.getOrientation() : ""));
        }
    }

    @Subscribe
    public void onProjectileMoved(ProjectileMoved event) {
        Projectile p = event.getProjectile();
        if (!shouldRecord() || !seenProjectiles.add(p)) {
            return;
        }
        String target = p.getTargetActor() != null ? name(p.getTargetActor()) : "point";
        record("PROJECTILE id=" + p.getId() + " src=" + name(p.getSourceActor())
                + " srcPos=" + p.getSourcePoint() + " target=" + target + " targetPos=" + p.getTargetPoint()
                + " targetLocal=" + pos(p.getTarget())
                + " landsInTicks=" + String.format("%.1f", p.getRemainingCycles() / 30.0));
    }

    @Subscribe
    public void onGraphicChanged(GraphicChanged event) {
        Actor actor = event.getActor();
        if (!shouldRecord() || !isRelevantActor(actor)) {
            return;
        }
        StringBuilder ids = new StringBuilder();
        for (ActorSpotAnim spotAnim : actor.getSpotAnims()) {
            ids.append(spotAnim.getId()).append(' ');
        }
        record("SPOTANIM " + name(actor) + " -> [" + ids.toString().trim() + "] " + pos(actor));
    }

    @Subscribe
    public void onGraphicsObjectCreated(GraphicsObjectCreated event) {
        if (shouldRecord()) {
            GraphicsObject g = event.getGraphicsObject();
            record("GFX_OBJECT id=" + g.getId() + " " + pos(g.getLocation()));
        }
    }

    @Subscribe
    public void onOverheadTextChanged(OverheadTextChanged event) {
        if (shouldRecord() && isRelevantActor(event.getActor())) {
            record("OVERHEAD " + name(event.getActor()) + " says \"" + event.getOverheadText() + "\" "
                    + pos(event.getActor()));
        }
    }

    @Subscribe
    public void onHitsplatApplied(HitsplatApplied event) {
        if (shouldRecord() && isRelevantActor(event.getActor())) {
            record("HIT " + name(event.getActor()) + " amount=" + event.getHitsplat().getAmount()
                    + " type=" + event.getHitsplat().getHitsplatType() + " " + pos(event.getActor()));
        }
    }

    // ---- Objects ----------------------------------------------------------------------------

    @Subscribe
    public void onGameStateChanged(GameStateChanged event) {
        if (event.getGameState() == GameState.LOADING) {
            objectGraceUntilTick = tick + SCENE_LOAD_GRACE_TICKS;
        }
        record("GAMESTATE " + event.getGameState());
    }

    @Subscribe
    public void onGameObjectSpawned(GameObjectSpawned event) {
        recordObject("OBJ_SPAWN game", event.getGameObject());
    }

    @Subscribe
    public void onGameObjectDespawned(GameObjectDespawned event) {
        recordObject("OBJ_DESPAWN game", event.getGameObject());
    }

    @Subscribe
    public void onGroundObjectSpawned(GroundObjectSpawned event) {
        recordObject("OBJ_SPAWN ground", event.getGroundObject());
    }

    @Subscribe
    public void onGroundObjectDespawned(GroundObjectDespawned event) {
        recordObject("OBJ_DESPAWN ground", event.getGroundObject());
    }

    private void recordObject(String prefix, TileObject object) {
        if (!shouldRecord() || !config.objects() || tick <= objectGraceUntilTick) {
            return;
        }
        ObjectComposition def = client.getObjectDefinition(object.getId());
        record(prefix + " id=" + object.getId() + " name=" + (def == null ? "?" : def.getName())
                + " " + pos(object.getLocalLocation()));
    }

    // ---- Varbits, chat, menu ----------------------------------------------------------------

    @Subscribe
    public void onVarbitChanged(VarbitChanged event) {
        if (shouldRecord() && config.varbits()) {
            record(event.getVarbitId() == -1
                    ? "VARP " + event.getVarpId() + " = " + event.getValue()
                    : "VARBIT " + event.getVarbitId() + " = " + event.getValue());
        }
    }

    @Subscribe
    public void onChatMessage(ChatMessage event) {
        if (shouldRecord()) {
            record("CHAT " + event.getType() + " \"" + event.getMessage() + "\"");
        }
    }

    /** Always recorded: gives the ids of the tunnel, medallion teleport, corpse options, etc. */
    @Subscribe
    public void onMenuOptionClicked(MenuOptionClicked event) {
        record("CLICK option=\"" + event.getMenuOption() + "\" target=\"" + event.getMenuTarget()
                + "\" action=" + event.getMenuAction() + " id=" + event.getId() + " item=" + event.getItemId()
                + " p0=" + event.getParam0() + " p1=" + event.getParam1()
                + " player " + pos(client.getLocalPlayer()));
    }

    // ---- Helpers ----------------------------------------------------------------------------

    private boolean shouldRecord() {
        return active || config.recordEverywhere();
    }

    private static boolean isAraxxorNpc(NPC npc) {
        if (npc == null) {
            return false;
        }
        if (npc.getId() >= ARAXXOR_ID_MIN && npc.getId() <= ARAXXOR_ID_MAX) {
            return true;
        }
        String name = npc.getName();
        return name != null && name.toLowerCase().contains("arax");
    }

    private boolean isRelevantActor(Actor actor) {
        return actor == client.getLocalPlayer() || (actor instanceof NPC && isAraxxorNpc((NPC) actor));
    }

    private String npcActions(int id) {
        NPCComposition def = client.getNpcDefinition(id);
        return def == null ? "[]" : Arrays.toString(def.getActions());
    }

    private String describe(NPC npc) {
        return npc.getName() + "#" + npc.getId() + " " + pos(npc);
    }

    private String name(Actor actor) {
        if (actor == null) {
            return "null";
        }
        if (actor == client.getLocalPlayer()) {
            return "PLAYER";
        }
        return actor instanceof NPC ? actor.getName() + "#" + ((NPC) actor).getId() : "player:" + actor.getName();
    }

    private String pos(Actor actor) {
        return actor == null ? "pos=?" : pos(actor.getLocalLocation());
    }

    /**
     * World tile (instance-resolved) and scene tile. The lair is an instance, so steer by the scene
     * coords; the world tile shows where that is in the template. NPC positions are their centre tile.
     */
    private String pos(LocalPoint lp) {
        if (lp == null) {
            return "pos=?";
        }
        WorldPoint wp = WorldPoint.fromLocalInstance(client, lp);
        return "w=(" + wp.getX() + "," + wp.getY() + "," + wp.getPlane() + ")"
                + " s=(" + lp.getSceneX() + "," + lp.getSceneY() + ")";
    }

    private void record(String line) {
        lines.add(LocalTime.now().format(LINE_TIME) + " T" + tick + " " + line);
    }

    /** Runs on the writer thread (and once on shutdown). */
    private void flush() {
        if (lines.isEmpty() || outputFile == null) {
            return;
        }
        try (BufferedWriter writer = Files.newBufferedWriter(outputFile.toPath(), StandardCharsets.UTF_8,
                StandardOpenOption.CREATE, StandardOpenOption.APPEND)) {
            String line;
            while ((line = lines.poll()) != null) {
                writer.write(line);
                writer.newLine();
            }
        } catch (IOException e) {
            log.warn("[araxxor-recorder] could not write {}: {}", outputFile, e.getMessage());
        }
    }
}
