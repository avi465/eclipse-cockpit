package com.cockpit.eclipse.commandpalette;

import org.eclipse.core.commands.AbstractHandler;
import org.eclipse.core.commands.ExecutionEvent;
import org.eclipse.core.commands.ExecutionException;
import org.eclipse.ui.IWorkbenchWindow;
import org.eclipse.ui.handlers.HandlerUtil;

/**
 * Handler for Ctrl+Shift+P / Alt+P: toggles the Command Palette popup.
 */
public class OpenCommandPaletteHandler extends AbstractHandler {

    @Override
    public Object execute(ExecutionEvent event) throws ExecutionException {
        IWorkbenchWindow window = HandlerUtil.getActiveWorkbenchWindow(event);
        if (window != null) {
            CommandPalettePopup.toggle(window);
        }
        return null;
    }
}
