package io.github.dailydriver.breakpoints;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import org.eclipse.core.runtime.CoreException;
import org.eclipse.jface.action.Action;
import org.eclipse.jface.action.ActionContributionItem;
import org.eclipse.jface.action.IAction;
import org.eclipse.jface.action.IContributionItem;
import org.eclipse.jface.action.Separator;
import org.eclipse.ui.IWorkbenchWindow;
import org.eclipse.ui.PlatformUI;
import org.eclipse.ui.actions.CompoundContributionItem;

import io.github.dailydriver.breakpoints.BreakpointController.ApplyResult;
import io.github.dailydriver.breakpoints.BreakpointController.BreakpointProfile;

/**
 * Dynamic menu contribution for the Debug/main toolbar dropdown and Run menu,
 * listing saved Breakpoint Profiles plus Restore All / Mute All / Save actions.
 */
public class BreakpointProfilesMenuContribution extends CompoundContributionItem {

    @Override
    protected IContributionItem[] getContributionItems() {
        BreakpointController controller = BreakpointController.getInstance();
        List<BreakpointProfile> profiles = controller.getProfilesSnapshot();
        String activeName = controller.getActiveProfileName();
        IWorkbenchWindow window = PlatformUI.getWorkbench().getActiveWorkbenchWindow();

        List<IContributionItem> items = new ArrayList<>();

        if (profiles.isEmpty()) {
            Action empty = new Action("No Saved Profiles") {
            };
            empty.setEnabled(false);
            items.add(new ActionContributionItem(empty));
        } else {
            for (BreakpointProfile profile : profiles) {
                boolean isActive = Objects.equals(profile.name(), activeName);
                Action applyAction = new Action(
                        profile.name() + " (" + profile.specs().size() + ")",
                        IAction.AS_CHECK_BOX) {
                    @Override
                    public void run() {
                        try {
                            ApplyResult res = controller.applyProfile(profile.name());
                            Activator.notifyUser(window,
                                    "Profile '" + profile.name() + "': enabled " + res.enabledCount()
                                            + ", muted " + res.disabledCount() + ".",
                                    false);
                        } catch (CoreException e) {
                            Activator.notifyUser(window, "Profile error: " + e.getMessage(), true);
                        }
                    }
                };
                applyAction.setChecked(isActive);
                items.add(new ActionContributionItem(applyAction));
            }
        }

        items.add(new Separator());

        items.add(new ActionContributionItem(new Action("Save Current as Profile...") {
            @Override
            public void run() {
                if (window != null) {
                    BreakpointProfileHandler.promptAndSaveProfile(window);
                }
            }
        }));

        items.add(new ActionContributionItem(new Action("Restore All Breakpoints") {
            @Override
            public void run() {
                try {
                    int n = controller.restoreAllBreakpoints();
                    Activator.notifyUser(window, "Breakpoints: Restored " + n + " breakpoint(s).", false);
                } catch (CoreException e) {
                    Activator.notifyUser(window, "Restore failed: " + e.getMessage(), true);
                }
            }
        }));

        items.add(new ActionContributionItem(new Action("Mute All Breakpoints") {
            @Override
            public void run() {
                try {
                    int n = controller.muteAllBreakpoints();
                    Activator.notifyUser(window, "Breakpoints: Muted " + n + " breakpoint(s).", false);
                } catch (CoreException e) {
                    Activator.notifyUser(window, "Mute failed: " + e.getMessage(), true);
                }
            }
        }));

        return items.toArray(IContributionItem[]::new);
    }
}
