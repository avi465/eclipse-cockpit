package io.github.dailydriver.breakpoints;

import org.eclipse.core.commands.AbstractHandler;
import org.eclipse.core.commands.ExecutionEvent;
import org.eclipse.core.commands.ExecutionException;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.jface.dialogs.InputDialog;
import org.eclipse.jface.window.Window;
import org.eclipse.ui.IWorkbenchWindow;
import org.eclipse.ui.handlers.HandlerUtil;

import io.github.dailydriver.breakpoints.BreakpointController.BreakpointProfile;

/**
 * Handles Breakpoint Profile commands (quick switcher popup, save profile, restore all, mute all).
 */
public class BreakpointProfileHandler extends AbstractHandler {

    public static final String CMD_TOGGLE_POPUP = "io.github.dailydriver.breakpoints.toggleProfilePopup";
    public static final String CMD_SAVE_PROFILE = "io.github.dailydriver.breakpoints.saveProfile";
    public static final String CMD_RESTORE_ALL = "io.github.dailydriver.breakpoints.restoreAll";
    public static final String CMD_MUTE_ALL = "io.github.dailydriver.breakpoints.muteAll";

    @Override
    public Object execute(ExecutionEvent event) throws ExecutionException {
        IWorkbenchWindow window = HandlerUtil.getActiveWorkbenchWindow(event);
        if (window == null) {
            return null;
        }

        String cmdId = event.getCommand() != null ? event.getCommand().getId() : CMD_TOGGLE_POPUP;
        BreakpointController controller = BreakpointController.getInstance();

        try {
            switch (cmdId) {
                case CMD_SAVE_PROFILE -> promptAndSaveProfile(window);
                case CMD_RESTORE_ALL -> {
                    int enabled = controller.restoreAllBreakpoints();
                    Activator.notifyUser(window, "Breakpoints: Restored " + enabled + " breakpoint(s).", false);
                }
                case CMD_MUTE_ALL -> {
                    int muted = controller.muteAllBreakpoints();
                    Activator.notifyUser(window, "Breakpoints: Muted " + muted + " breakpoint(s).", false);
                }
                default -> BreakpointProfilePopup.toggle(window);
            }
        } catch (CoreException e) {
            Activator.logError("Breakpoint profile action failed", e);
            Activator.notifyUser(window, "Breakpoint action failed: " + e.getMessage(), true);
        }
        return null;
    }

    public static void promptAndSaveProfile(IWorkbenchWindow window) {
        InputDialog dialog = new InputDialog(
                window.getShell(),
                "Save Breakpoint Profile",
                "Enter a name for the currently enabled breakpoints (e.g. \"Auth Flow\"):",
                "",
                input -> (input == null || input.trim().isEmpty()) ? "Profile name is required." : null);

        if (dialog.open() != Window.OK) {
            return;
        }
        try {
            BreakpointProfile saved = BreakpointController.getInstance().saveCurrentProfile(dialog.getValue());
            Activator.notifyUser(window,
                    "Saved profile '" + saved.name() + "' (" + saved.specs().size() + " breakpoints).", false);
        } catch (CoreException | IllegalArgumentException e) {
            Activator.logError("Failed to save breakpoint profile", e);
            Activator.notifyUser(window, "Failed to save profile: " + e.getMessage(), true);
        }
    }
}
