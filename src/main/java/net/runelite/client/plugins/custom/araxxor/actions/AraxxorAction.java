package net.runelite.client.plugins.custom.araxxor.actions;

import net.runelite.client.plugins.custom.actions.Action;

/**
 * An {@link Action} bound to {@link AraxxorState}. Every implementation in this package is
 * auto-discovered by the pipeline and run each tick in ascending {@link #order()}.
 */
public interface AraxxorAction extends Action<AraxxorState> {
}
