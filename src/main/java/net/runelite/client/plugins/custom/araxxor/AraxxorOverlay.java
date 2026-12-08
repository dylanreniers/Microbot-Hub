package net.runelite.client.plugins.custom.araxxor;

import net.runelite.client.plugins.custom.araxxor.core.AraxxorContext;
import net.runelite.client.plugins.microbot.Microbot;
import net.runelite.client.ui.overlay.OverlayPanel;
import net.runelite.client.ui.overlay.OverlayPosition;
import net.runelite.client.ui.overlay.components.LineComponent;
import net.runelite.client.ui.overlay.components.TitleComponent;

import javax.inject.Inject;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Graphics2D;

/** Shows the loaded plugin version (to check a hot-reload took), the phase and the kill count. */
public class AraxxorOverlay extends OverlayPanel {

    private final AraxxorScript script;

    @Inject
    AraxxorOverlay(AraxxorPlugin plugin, AraxxorScript script) {
        super(plugin);
        this.script = script;
        setPosition(OverlayPosition.TOP_LEFT);
    }

    @Override
    public Dimension render(Graphics2D graphics) {
        try {
            panelComponent.setPreferredSize(new Dimension(160, 0));
            panelComponent.getChildren().add(TitleComponent.builder()
                    .text("Araxxor v" + AraxxorPlugin.version)
                    .color(Color.GREEN)
                    .build());
            AraxxorContext ctx = script.getContext();
            panelComponent.getChildren().add(LineComponent.builder()
                    .left("Phase")
                    .right(ctx.isEnraged() && ctx.getPhase() == AraxxorContext.Phase.FIGHT
                            ? "ENRAGED" : String.valueOf(ctx.getPhase()))
                    .build());
            panelComponent.getChildren().add(LineComponent.builder()
                    .left("Kills")
                    .right(String.valueOf(ctx.getKills()))
                    .build());
        } catch (Exception ex) {
            Microbot.logStackTrace(getClass().getSimpleName(), ex);
        }
        return super.render(graphics);
    }
}
