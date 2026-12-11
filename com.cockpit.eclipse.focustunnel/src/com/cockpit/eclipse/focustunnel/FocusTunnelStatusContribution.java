package com.cockpit.eclipse.focustunnel;

import org.eclipse.jface.layout.GridDataFactory;
import org.eclipse.jface.layout.GridLayoutFactory;
import org.eclipse.swt.SWT;
import org.eclipse.swt.events.MouseAdapter;
import org.eclipse.swt.events.MouseEvent;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.ToolBar;
import org.eclipse.swt.widgets.ToolItem;
import org.eclipse.ui.IEditorPart;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.IWorkbenchWindow;
import org.eclipse.ui.menus.WorkbenchWindowControlContribution;

import com.cockpit.eclipse.focustunnel.FocusTunnelController.TunnelStateListener;

/**
 * Status bar badge indicating when Focus Tunnel Mode is active on the current Java editor.
 */
public class FocusTunnelStatusContribution extends WorkbenchWindowControlContribution {

    private Composite container;
    private Label badge;
    private TunnelStateListener listener;

    public FocusTunnelStatusContribution() {
        super();
    }

    public FocusTunnelStatusContribution(String id) {
        super(id);
    }

    @Override
    protected Control createControl(Composite parent) {
        container = new Composite(parent, SWT.NONE);
        GridLayoutFactory.fillDefaults().margins(4, 0).applyTo(container);

        badge = new Label(container, SWT.CENTER);
        badge.setCursor(parent.getDisplay().getSystemCursor(SWT.CURSOR_HAND));
        GridDataFactory.fillDefaults().align(SWT.CENTER, SWT.CENTER).grab(true, true).applyTo(badge);

        badge.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseUp(MouseEvent e) {
                IWorkbenchWindow window = getWorkbenchWindow();
                IWorkbenchPage page = window != null ? window.getActivePage() : null;
                IEditorPart editor = page != null ? page.getActiveEditor() : null;
                if (window != null && editor != null) {
                    FocusTunnelController.getInstance().toggle(editor, window);
                }
            }
        });

        listener = this::refresh;
        FocusTunnelController.getInstance().addListener(listener);
        container.addDisposeListener(e -> detach());
        refresh();
        return container;
    }

    @Override
    public void dispose() {
        detach();
        super.dispose();
    }

    private void detach() {
        if (listener != null) {
            FocusTunnelController.getInstance().removeListener(listener);
            listener = null;
        }
    }

    private void refresh() {
        if (container == null || container.isDisposed() || badge == null || badge.isDisposed()) {
            return;
        }
        IWorkbenchWindow window = getWorkbenchWindow();
        IWorkbenchPage page = window != null ? window.getActivePage() : null;
        IEditorPart editor = page != null ? page.getActiveEditor() : null;
        String scope = FocusTunnelController.getInstance().getActiveScopeLabel(editor);
        boolean active = (scope != null);

        if (active) {
            badge.setText("[Tunnel: " + scope + "]");
            badge.setToolTipText("Focus Tunnel Active (" + scope + ") — Click or Alt+F to restore");
            container.setVisible(true);
            badge.setVisible(true);
        } else {
            badge.setText("");
            badge.setToolTipText(null);
            container.setVisible(false);
            badge.setVisible(false);
        }

        container.layout(true, true);
        Composite parent = container.getParent();
        if (parent instanceof ToolBar tb) {
            int width = 0;
            if (active) {
                Point sz = container.computeSize(SWT.DEFAULT, SWT.DEFAULT);
                width = Math.max(85, sz.x + 8);
            }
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
