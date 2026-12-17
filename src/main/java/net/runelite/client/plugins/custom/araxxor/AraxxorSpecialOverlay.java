package net.runelite.client.plugins.custom.araxxor;

import net.runelite.api.Client;
import net.runelite.api.Perspective;
import net.runelite.api.Player;
import net.runelite.api.coords.LocalPoint;
import net.runelite.client.plugins.custom.araxxor.core.AraxxorContext;
import net.runelite.client.plugins.custom.araxxor.core.SceneTile;
import net.runelite.client.ui.FontManager;
import net.runelite.client.ui.overlay.Overlay;
import net.runelite.client.ui.overlay.OverlayLayer;
import net.runelite.client.ui.overlay.OverlayPosition;
import net.runelite.client.ui.overlay.OverlayUtil;

import javax.inject.Inject;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.Polygon;

/**
 * Above the player: the next special and the ticks until it lands ("Acid Ball in 7"), Acid Ball big and
 * orange so there's time to get into position. While the ball rolls its path is drawn in red.
 */
public class AraxxorSpecialOverlay extends Overlay {

    /** The countdown turns red this many ticks before the special. */
    private static final int URGENT_TICKS = 6;
    private static final Color BALL = new Color(255, 140, 0);
    private static final Color URGENT = new Color(255, 60, 60);
    private static final Color CALM = new Color(255, 230, 120);
    private static final Color BAND = new Color(255, 60, 60, 110);
    /** Text height above the player's feet (same as the Lizardman Shaman status). */
    private static final int TEXT_HEIGHT = 240;

    private final Client client;
    private final AraxxorScript script;
    private final AraxxorConfig config;

    @Inject
    AraxxorSpecialOverlay(Client client, AraxxorScript script, AraxxorConfig config) {
        this.client = client;
        this.script = script;
        this.config = config;
        setPosition(OverlayPosition.DYNAMIC);
        setLayer(OverlayLayer.ABOVE_SCENE);
    }

    @Override
    public Dimension render(Graphics2D graphics) {
        AraxxorContext ctx = script.getContext();
        Player me = client.getLocalPlayer();
        if (!config.showSpecialCountdown() || me == null || ctx.getBoss() == null) {
            return null;
        }
        int tick = client.getTickCount();
        if (ctx.isAcidBallActive(tick)) {
            for (SceneTile tile : ctx.getAcidBallTiles()) {
                drawTile(graphics, tile);
            }
        }
        AraxxorContext.Special special = ctx.special();
        int ticks = ctx.ticksToSpecial(tick);
        if (special == null || ticks < 0) {
            return null;
        }
        boolean ball = special == AraxxorContext.Special.ACID_BALL;
        String text = ticks == 0 ? special.toString().toUpperCase() + "!" : special + " in " + ticks;
        Color color = ticks <= URGENT_TICKS ? URGENT : ball ? BALL : CALM;
        Font font = ball ? FontManager.getRunescapeBoldFont().deriveFont(Font.BOLD, 22f) : FontManager.getRunescapeBoldFont();
        Font before = graphics.getFont();
        graphics.setFont(font);
        net.runelite.api.Point at = me.getCanvasTextLocation(graphics, text, TEXT_HEIGHT);
        if (at != null) {
            OverlayUtil.renderTextLocation(graphics, at, text, color);
        }
        graphics.setFont(before);
        return null;
    }

    private void drawTile(Graphics2D graphics, SceneTile tile) {
        LocalPoint local = LocalPoint.fromScene(tile.getX(), tile.getY(), client.getTopLevelWorldView());
        Polygon poly = local == null ? null : Perspective.getCanvasTilePoly(client, local);
        if (poly != null) {
            OverlayUtil.renderPolygon(graphics, poly, BAND);
        }
    }
}
