package com.harpoon.eclipse;

import org.eclipse.core.commands.AbstractHandler;
import org.eclipse.core.commands.ExecutionEvent;
import org.eclipse.core.commands.ExecutionException;
import org.eclipse.ui.IWorkbenchWindow;
import org.eclipse.ui.handlers.HandlerUtil;

import com.harpoon.eclipse.HarpoonManager.JumpResult;

/**
 * Command handler for jumping directly to Harpoon Slots 1-5 (Alt+1..Alt+5).
 */
public class JumpToSlotHandler extends AbstractHandler {

    public static final String PARAM_SLOT = "com.harpoon.eclipse.params.slot";

    @Override
    public Object execute(ExecutionEvent event) throws ExecutionException {
        IWorkbenchWindow window = HandlerUtil.getActiveWorkbenchWindow(event);
        if (window == null) {
            return null;
        }

        String slotParam = event.getParameter(PARAM_SLOT);
        if (slotParam == null || slotParam.isBlank()) {
            throw new ExecutionException("Missing required Harpoon slot parameter.");
        }

        int slot;
        try {
            slot = Integer.parseInt(slotParam.trim());
        } catch (NumberFormatException e) {
            throw new ExecutionException("Invalid Harpoon slot parameter: " + slotParam, e);
        }

        if (slot < 1 || slot > HarpoonManager.MAX_SLOTS) {
            throw new ExecutionException("Harpoon slot out of range (1-5): " + slot);
        }

        jumpAndNotify(slot, window);
        return null;
    }

    /**
     * Jumps to {@code slot} and surfaces status line notifications on failure or empty slots.
     */
    public static void jumpAndNotify(int slot, IWorkbenchWindow window) {
        JumpResult result = HarpoonManager.getInstance().jumpToSlot(slot, window);
        switch (result.getStatus()) {
            case JUMPED -> {
                // Focused editor and status indicator update provide immediate visual feedback.
            }
            case SLOT_EMPTY -> Activator.notifyUser(window,
                    "Harpoon: Slot " + slot + " is empty. Press Alt+A in an editor to pin.", false);
            case PROJECT_CLOSED, FILE_MISSING, OPEN_FAILED -> Activator.notifyUser(window,
                    "Harpoon: " + result.getDetail(), true);
        }
    }
}
