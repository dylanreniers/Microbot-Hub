package net.runelite.client.plugins.custom.araxxor.actions;

import net.runelite.client.plugins.custom.actions.ActionState;
import net.runelite.client.plugins.custom.actions.ScriptState;
import net.runelite.client.plugins.custom.araxxor.AraxxorConfig;
import net.runelite.client.plugins.microbot.Microbot;

import java.util.ArrayList;
import java.util.List;

/**
 * Araxxor's {@link ScriptState}: the per-tick {@link ActionState} list plus the durable
 * {@link AraxxorContext} and live {@link AraxxorConfig} every action needs.
 */
public class AraxxorState implements ScriptState {

    private final AraxxorContext context;
    private final AraxxorConfig config;
    private final List<ActionState> actionStates = new ArrayList<>();

    public AraxxorState(AraxxorContext context, AraxxorConfig config) {
        this.context = context;
        this.config = config;
    }

    public AraxxorContext context() {
        return context;
    }

    public AraxxorConfig config() {
        return config;
    }

    /** True while fighting in the lair (boss alive, FIGHT phase). */
    public boolean fighting() {
        return context.getPhase() == AraxxorContext.Phase.FIGHT && context.isFightActive();
    }

    /** Enraged and using the walk-under method: {@link EnrageAction} owns movement and attacking. */
    public boolean walkUnder() {
        return fighting() && context.isEnraged()
                && config.enrageMethod() == AraxxorConfig.EnrageMethod.WALK_UNDER;
    }

    /** Claims this game tick's single click slot (see {@link AraxxorContext#claimClick}). */
    public boolean claimClick() {
        return context.claimClick(Microbot.getClient().getTickCount());
    }

    @Override
    public List<ActionState> actionStates() {
        return actionStates;
    }
}
