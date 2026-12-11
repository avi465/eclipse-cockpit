package io.github.dailydriver.standup;

import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.Status;
import org.eclipse.ui.plugin.AbstractUIPlugin;
import org.osgi.framework.BundleContext;

/**
 * Bundle activator for Daily-Driver Standup Recap.
 */
public class Activator extends AbstractUIPlugin {

    public static final String PLUGIN_ID = "io.github.dailydriver.standup";

    private static volatile Activator plugin;

    @Override
    public void start(BundleContext context) throws Exception {
        super.start(context);
        plugin = this;
        StandupTracker.getInstance().initialize();
    }

    @Override
    public void stop(BundleContext context) throws Exception {
        try {
            StandupTracker.getInstance().dispose();
        } finally {
            plugin = null;
            super.stop(context);
        }
    }

    public static Activator getDefault() {
        return plugin;
    }

    public static void logWarning(String message, Throwable t) {
        Activator instance = plugin;
        if (instance != null) {
            instance.getLog().log(new Status(IStatus.WARNING, PLUGIN_ID, message, t));
        }
    }

    public static void logError(String message, Throwable t) {
        Activator instance = plugin;
        if (instance != null) {
            instance.getLog().log(new Status(IStatus.ERROR, PLUGIN_ID, message, t));
        }
    }
}
