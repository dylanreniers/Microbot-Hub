package net.runelite.client.plugins.custom.lizardmanshaman;

import net.runelite.api.Client;
import net.runelite.api.Perspective;
import net.runelite.api.coords.LocalPoint;
import net.runelite.api.coords.WorldPoint;
import net.runelite.client.ui.overlay.Overlay;
import net.runelite.client.ui.overlay.OverlayLayer;
import net.runelite.client.ui.overlay.OverlayPosition;
import net.runelite.client.ui.overlay.OverlayUtil;

import javax.inject.Inject;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Graphics2D;
import java.awt.Polygon;

/** Danger tiles (jump zones + spawn range) in red and the dodge tile in green, plus the status above us. */
public class LizardmanShamanOverlay extends Overlay {

    private static final Color DANGER = new Color(255, 60, 60, 160);
    private static final Color DODGE = new Color(60, 255, 90, 200);

    private final Client client;
    private final LizardmanShamanPlugin plugin;
    private final LizardmanShamanConfig config;

    @Inject
    LizardmanShamanOverlay(Client client, LizardmanShamanPlugin plugin, LizardmanShamanConfig config) {
        this.client = client;
        this.plugin = plugin;
        this.config = config;
        setPosition(OverlayPosition.DYNAMIC);
        setLayer(OverlayLayer.ABOVE_SCENE);
    }

    @Override
    public Dimension render(Graphics2D graphics) {
        LizardmanShamanScript script = plugin.getScript();
        if (!config.showOverlay() || script == null) {
            return null;
        }
        for (WorldPoint tile : script.getDangerTiles()) {
            drawTile(graphics, tile, DANGER);
        }
        WorldPoint dodge = script.getDodgeTarget();
        if (dodge != null) {
            drawTile(graphics, dodge, DODGE);
        }
        if (client.getLocalPlayer() != null) {
            net.runelite.api.Point text = client.getLocalPlayer()
                    .getCanvasTextLocation(graphics, script.getStatus(), 240);
            if (text != null) {
                OverlayUtil.renderTextLocation(graphics, text, script.getStatus(), Color.WHITE);
            }
        }
        return null;
    }

    private void drawTile(Graphics2D graphics, WorldPoint tile, Color color) {
        LocalPoint local = LocalPoint.fromWorld(client.getTopLevelWorldView(), tile);
        if (local == null) {
            return;
        }
        Polygon poly = Perspective.getCanvasTilePoly(client, local);
        if (poly != null) {
            OverlayUtil.renderPolygon(graphics, poly, color);
        }
    }
}
