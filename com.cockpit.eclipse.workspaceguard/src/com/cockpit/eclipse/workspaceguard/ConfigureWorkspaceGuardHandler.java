package com.cockpit.eclipse.workspaceguard;

import org.eclipse.core.commands.AbstractHandler;
import org.eclipse.core.commands.ExecutionEvent;
import org.eclipse.core.commands.ExecutionException;
import org.eclipse.ui.IWorkbenchWindow;
import org.eclipse.ui.handlers.HandlerUtil;

/**
 * Handler for Alt+Shift+W: opens the Workspace Color & Branch Guard configurator.
 */
public class ConfigureWorkspaceGuardHandler extends AbstractHandler {

    @Override
    public Object execute(ExecutionEvent event) throws ExecutionException {
        IWorkbenchWindow window = HandlerUtil.getActiveWorkbenchWindow(event);
        if (window != null) {
            WorkspaceGuardPopup.toggle(window);
        }
        return null;
    }
}
