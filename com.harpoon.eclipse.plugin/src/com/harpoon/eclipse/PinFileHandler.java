package com.harpoon.eclipse;

import org.eclipse.core.commands.AbstractHandler;
import org.eclipse.core.commands.ExecutionEvent;
import org.eclipse.core.commands.ExecutionException;
import org.eclipse.core.resources.IFile;
import org.eclipse.ui.IEditorPart;
import org.eclipse.ui.IWorkbenchWindow;
import org.eclipse.ui.handlers.HandlerUtil;

import com.harpoon.eclipse.HarpoonManager.PinResult;

/**
 * Command handler for pinning, unpinning, and clearing Eclipse Harpoon slots.
 */
public class PinFileHandler extends AbstractHandler {

    public static final String CMD_PIN_FILE = "com.harpoon.eclipse.commands.pinFile";
    public static final String CMD_UNPIN_FILE = "com.harpoon.eclipse.commands.unpinFile";
    public static final String CMD_CLEAR_ALL = "com.harpoon.eclipse.commands.clearAll";
    public static final String PARAM_SLOT = "com.harpoon.eclipse.params.slot";

    @Override
    public Object execute(ExecutionEvent event) throws ExecutionException {
        IWorkbenchWindow window = HandlerUtil.getActiveWorkbenchWindow(event);
        if (window == null) {
            return null;
        }

        String commandId = event.getCommand() != null ? event.getCommand().getId() : CMD_PIN_FILE;
        HarpoonManager manager = HarpoonManager.getInstance();

        if (CMD_CLEAR_ALL.equals(commandId)) {
            int cleared = manager.clearAll();
            String msg = cleared > 0
                    ? "Harpoon: Cleared " + cleared + " pinned slot" + (cleared == 1 ? "" : "s") + "."
                    : "Harpoon: All slots are already empty.";
            Activator.notifyUser(window, msg, false);
            return null;
        }

        if (CMD_UNPIN_FILE.equals(commandId)) {
            IEditorPart editor = HarpoonManager.getActiveEditor(window);
            IFile file = HarpoonManager.extractFile(editor);
            if (file == null) {
                Activator.notifyUser(window, "Harpoon: No active workspace file to unpin.", true);
                return null;
            }
            int removedSlot = manager.unpinFile(file);
            if (removedSlot > 0) {
                Activator.notifyUser(window,
                        "Harpoon: Unpinned '" + file.getName() + "' from Slot " + removedSlot + ".", false);
            } else {
                Activator.notifyUser(window,
                        "Harpoon: '" + file.getName() + "' is not currently pinned.", false);
            }
            return null;
        }

        String slotParam = event.getParameter(PARAM_SLOT);
        PinResult result;
        if (slotParam != null && !slotParam.isBlank()) {
            int targetSlot = parseSlot(slotParam);
            result = manager.pinActiveEditorToSlot(window, targetSlot);
        } else {
            result = manager.pinActiveEditor(window);
        }

        reportPinResult(window, result);
        return null;
    }

    private static int parseSlot(String slotParam) throws ExecutionException {
        try {
            int slot = Integer.parseInt(slotParam.trim());
            if (slot < 1 || slot > HarpoonManager.MAX_SLOTS) {
                throw new ExecutionException("Invalid Harpoon slot: " + slot);
            }
            return slot;
        } catch (NumberFormatException e) {
            throw new ExecutionException("Invalid Harpoon slot parameter: " + slotParam, e);
        }
    }

    private static void reportPinResult(IWorkbenchWindow window, PinResult result) {
        switch (result.getStatus()) {
            case PINNED -> Activator.notifyUser(window,
                    "Harpoon: Pinned '" + result.getEntry().getFileName() + "' to Slot " + result.getSlot() + ".",
                    false);
            case MOVED_SLOT -> Activator.notifyUser(window,
                    "Harpoon: Moved '" + result.getEntry().getFileName() + "' to Slot " + result.getSlot() + ".",
                    false);
            case ALREADY_PINNED -> Activator.notifyUser(window,
                    "Harpoon: '" + result.getEntry().getFileName() + "' is already pinned in Slot "
                            + result.getSlot() + ".",
                    false);
            case SLOTS_FULL -> Activator.notifyUser(window,
                    "Harpoon: All " + HarpoonManager.MAX_SLOTS
                            + " slots are full. Press Alt+E to manage slots.",
                    true);
            case NO_ACTIVE_WORKSPACE_FILE -> Activator.notifyUser(window,
                    "Harpoon: Open a workspace file editor to pin it.",
                    true);
        }
    }
}
