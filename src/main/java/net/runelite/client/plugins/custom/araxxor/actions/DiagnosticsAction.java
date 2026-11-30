package net.runelite.client.plugins.custom.araxxor.actions;

import lombok.extern.slf4j.Slf4j;

/**
 * Logs the tick-stamped events the plugin's client-thread handlers queue (spawns, cleaves, acid drip,
 * hits on us). Logging happens here, off the client thread, because logging inside a handler can deadlock
 * the game loop through Microbot's GameChatAppender.
 */
@Slf4j
public class DiagnosticsAction implements AraxxorAction {

    @Override
    public int order() {
        return 0;
    }

    @Override
    public String key() {
        return "diagnostics";
    }

    @Override
    public boolean needsExecution(AraxxorState state) {
        return !state.context().getEventLog().isEmpty();
    }

    @Override
    public Object execute(AraxxorState state) {
        String event;
        while ((event = state.context().getEventLog().poll()) != null) {
            log.info("[araxxor] {}", event);
        }
        return null;
    }
}
