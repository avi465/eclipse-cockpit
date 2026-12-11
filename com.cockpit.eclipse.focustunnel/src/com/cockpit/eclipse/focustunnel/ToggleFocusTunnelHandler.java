package com.cockpit.eclipse.focustunnel;

import org.eclipse.core.commands.AbstractHandler;
import org.eclipse.core.commands.ExecutionEvent;
import org.eclipse.core.commands.ExecutionException;
import org.eclipse.ui.IEditorPart;
import org.eclipse.ui.IWorkbenchWindow;
import org.eclipse.ui.handlers.HandlerUtil;

/**
 * Handler for Alt+F: toggles Focus Tunnel Mode in the active Java editor.
 */
public class ToggleFocusTunnelHandler extends AbstractHandler {

    @Override
    public Object execute(ExecutionEvent event) throws ExecutionException {
        IWorkbenchWindow window = HandlerUtil.getActiveWorkbenchWindow(event);
        IEditorPart editor = HandlerUtil.getActiveEditor(event);
        if (window != null) {
            FocusTunnelController.getInstance().toggle(editor, window);
        }
        return null;
    }
}
