package com.cockpit.eclipse.workspaceguard;

import org.eclipse.jface.layout.GridDataFactory;
import org.eclipse.jface.layout.GridLayoutFactory;
import org.eclipse.swt.SWT;
import org.eclipse.swt.events.MouseAdapter;
import org.eclipse.swt.events.MouseEvent;
import org.eclipse.swt.graphics.Color;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.ToolBar;
import org.eclipse.swt.widgets.ToolItem;
import org.eclipse.ui.IWorkbenchWindow;
import org.eclipse.ui.menus.WorkbenchWindowControlContribution;

import com.cockpit.eclipse.workspaceguard.WorkspaceGuardManager.GuardChangeListener;
import com.cockpit.eclipse.workspaceguard.WorkspaceGuardManager.GuardState;

/**
 * Prominent Workspace & Branch Pill in the status bar (e.g., [workspace-orders | branch: main]).
 */
public class WorkspaceBranchPillContribution extends WorkbenchWindowControlContribution {

    private Composite container;
    private Label pillLabel;
    private GuardChangeListener listener;

    public WorkspaceBranchPillContribution() {
        super();
    }

    public WorkspaceBranchPillContribution(String id) {
        super(id);
    }

    @Override
    protected Control createControl(Composite parent) {
        container = new Composite(parent, SWT.NONE);
        GridLayoutFactory.fillDefaults().margins(6, 0).applyTo(container);

        pillLabel = new Label(container, SWT.CENTER);
        pillLabel.setCursor(parent.getDisplay().getSystemCursor(SWT.CURSOR_HAND));
        GridDataFactory.fillDefaults().align(SWT.CENTER, SWT.CENTER).grab(true, true).applyTo(pillLabel);

        pillLabel.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseUp(MouseEvent e) {
                IWorkbenchWindow window = getWorkbenchWindow();
                if (window != null) {
                    WorkspaceGuardPopup.toggle(window);
                }
            }
        });

        listener = this::refreshPill;
        WorkspaceGuardManager manager = WorkspaceGuardManager.getInstance();
        manager.addListener(listener);
        container.addDisposeListener(e -> detach());

        refreshPill(manager.getCurrentState());
        return container;
    }

    @Override
    public void dispose() {
        detach();
        super.dispose();
    }

    private void detach() {
        if (listener != null) {
            WorkspaceGuardManager.getInstance().removeListener(listener);
            listener = null;
        }
    }

    private void refreshPill(GuardState state) {
        if (container == null || container.isDisposed() || pillLabel == null || pillLabel.isDisposed()) {
            return;
        }
        pillLabel.setText(state.pillText());
        pillLabel.setToolTipText(
                "Workspace Color: " + state.resolvedHex()
                        + (state.protectedBranchActive() ? " (Protected Branch Warning)" : "")
                        + "\nClick or press Alt+Shift+W to configure");

        Color bg = WorkspaceGuardManager.getInstance().getCurrentBgColor();
        Color fg = WorkspaceGuardManager.getInstance().getCurrentFgColor();
        if (bg != null && !bg.isDisposed()) {
            container.setBackground(bg);
            pillLabel.setBackground(bg);
        }
        if (fg != null && !fg.isDisposed()) {
            container.setForeground(fg);
            pillLabel.setForeground(fg);
        }

        container.layout(true, true);
        Composite parent = container.getParent();
        if (parent instanceof ToolBar tb) {
            Point sz = container.computeSize(SWT.DEFAULT, SWT.DEFAULT);
            int width = Math.max(150, sz.x + 12);
            for (ToolItem item : tb.getItems()) {
                if (item.getControl() == container) {
                    item.setWidth(width);
                    break;
                }
            }
        }
        if (parent != null && !parent.isDisposed()) {
            Composite gp = parent.getParent();
            if (gp != null && !gp.isDisposed()) {
                gp.layout(true, true);
            } else {
                parent.layout(true, true);
            }
        }
    }
}
