package io.github.dailydriver.consoleteleport;

import org.eclipse.core.commands.AbstractHandler;
import org.eclipse.core.commands.ExecutionEvent;
import org.eclipse.core.commands.ExecutionException;
import org.eclipse.ui.IWorkbenchWindow;
import org.eclipse.ui.handlers.HandlerUtil;

/**
 * Handler for Alt+G (Teleport to Latest Root Cause) and Clear Root-Cause Banner.
 */
public class TeleportToRootCauseHandler extends AbstractHandler {

    public static final String CMD_CLEAR = "io.github.dailydriver.consoleteleport.clear";

    @Override
    public Object execute(ExecutionEvent event) throws ExecutionException {
        IWorkbenchWindow window = HandlerUtil.getActiveWorkbenchWindow(event);
        String cmdId = event.getCommand() != null ? event.getCommand().getId() : "";
        if (CMD_CLEAR.equals(cmdId)) {
            ConsoleTeleportManager.getInstance().clearRootCause();
            return null;
        }
        if (window != null) {
            ConsoleTeleportManager.getInstance().teleportToLatestRootCause(window);
        }
        return null;
    }
}
