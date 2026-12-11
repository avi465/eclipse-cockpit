package com.harpoon.eclipse;

import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.Status;
import org.eclipse.jface.action.IStatusLineManager;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.swt.widgets.Display;
import org.eclipse.ui.IEditorPart;
import org.eclipse.ui.IViewPart;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.IWorkbenchPart;
import org.eclipse.ui.IWorkbenchWindow;
import org.eclipse.ui.plugin.AbstractUIPlugin;
import org.osgi.framework.BundleContext;

/**
 * Bundle activator for Eclipse Harpoon.
 */
public class Activator extends AbstractUIPlugin {

    public static final String PLUGIN_ID = "com.harpoon.eclipse.plugin";

    private static final int STATUS_CLEAR_DELAY_MS = 3500;

    private static volatile Activator plugin;

    @Override
    public void start(BundleContext context) throws Exception {
        super.start(context);
        plugin = this;
        HarpoonManager.getInstance().initialize();
    }

    @Override
    public void stop(BundleContext context) throws Exception {
        try {
            HarpoonManager.getInstance().dispose();
        } finally {
            plugin = null;
            super.stop(context);
        }
    }

    /**
     * Returns the shared plugin instance.
     */
    public static Activator getDefault() {
        return plugin;
    }

    public static void logInfo(String message) {
        log(IStatus.INFO, message, null);
    }

    public static void logWarning(String message) {
        log(IStatus.WARNING, message, null);
    }

    public static void logError(String message, Throwable throwable) {
        log(IStatus.ERROR, message, throwable);
    }

    private static void log(int severity, String message, Throwable throwable) {
        Activator instance = plugin;
        if (instance != null) {
            instance.getLog().log(new Status(severity, PLUGIN_ID, message, throwable));
        }
    }

    /**
     * Displays a short feedback message in the active part's status line, falling back
     * to a non-blocking dialog only for errors when no status line is available.
     */
    public static void notifyUser(IWorkbenchWindow window, String message, boolean isError) {
        if (window == null || message == null) {
            return;
        }
        Display display = window.getShell() != null && !window.getShell().isDisposed()
                ? window.getShell().getDisplay()
                : Display.getDefault();
        if (display == null || display.isDisposed()) {
            return;
        }

        display.asyncExec(() -> {
            if (window.getShell() == null || window.getShell().isDisposed()) {
                return;
            }
            IStatusLineManager statusLine = resolveStatusLineManager(window);
            if (statusLine != null) {
                if (isError) {
                    statusLine.setErrorMessage(message);
                } else {
                    statusLine.setErrorMessage(null);
                    statusLine.setMessage(message);
                }
                display.timerExec(STATUS_CLEAR_DELAY_MS, () -> {
                    if (window.getShell() == null || window.getShell().isDisposed()) {
                        return;
                    }
                    IStatusLineManager current = resolveStatusLineManager(window);
                    if (current != null) {
                        if (isError) {
                            current.setErrorMessage(null);
                        } else {
                            current.setMessage(null);
                        }
                    }
                });
            } else if (isError) {
                MessageDialog.openInformation(window.getShell(), "Eclipse Harpoon", message);
            }
        });
    }

    private static IStatusLineManager resolveStatusLineManager(IWorkbenchWindow window) {
        IWorkbenchPage page = window.getActivePage();
        if (page == null) {
            return null;
        }
        IWorkbenchPart part = page.getActivePart();
        if (part instanceof IEditorPart editorPart) {
            return editorPart.getEditorSite().getActionBars().getStatusLineManager();
        }
        if (part instanceof IViewPart viewPart) {
            return viewPart.getViewSite().getActionBars().getStatusLineManager();
        }
        return null;
    }
}
