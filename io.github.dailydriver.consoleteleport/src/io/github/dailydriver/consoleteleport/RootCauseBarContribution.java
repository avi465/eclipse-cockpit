package io.github.dailydriver.consoleteleport;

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
import org.eclipse.ui.IWorkbenchWindow;
import org.eclipse.ui.menus.WorkbenchWindowControlContribution;

import io.github.dailydriver.consoleteleport.ConsoleTeleportManager.RootCauseInfo;
import io.github.dailydriver.consoleteleport.ConsoleTeleportManager.RootCauseListener;

/**
 * Compact status-bar Root-Cause Bar displaying the most recent extracted root cause
 * and deepest workspace stack frame (clickable or Alt+G to teleport).
 */
public class RootCauseBarContribution extends WorkbenchWindowControlContribution {

    private Composite container;
    private Label bannerLabel;
    private RootCauseListener listener;

    public RootCauseBarContribution() {
        super();
    }

    public RootCauseBarContribution(String id) {
        super(id);
    }

    @Override
    protected Control createControl(Composite parent) {
        container = new Composite(parent, SWT.NONE);
        GridLayoutFactory.fillDefaults().margins(6, 0).applyTo(container);

        bannerLabel = new Label(container, SWT.LEFT);
        bannerLabel.setForeground(parent.getDisplay().getSystemColor(SWT.COLOR_DARK_RED));
        bannerLabel.setCursor(parent.getDisplay().getSystemCursor(SWT.CURSOR_HAND));
        GridDataFactory.fillDefaults().align(SWT.FILL, SWT.CENTER).grab(true, true).applyTo(bannerLabel);

        bannerLabel.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseUp(MouseEvent e) {
                IWorkbenchWindow window = getWorkbenchWindow();
                if (window == null) {
                    return;
                }
                if (e.button == 3) {
                    ConsoleTeleportManager.getInstance().clearRootCause();
                } else {
                    ConsoleTeleportManager.getInstance().teleportToLatestRootCause(window);
                }
            }
        });

        listener = this::updateBanner;
        ConsoleTeleportManager.getInstance().addListener(listener);
        container.addDisposeListener(e -> detachListener());

        updateBanner(ConsoleTeleportManager.getInstance().getLatestRootCause());
        return container;
    }

    @Override
    public void dispose() {
        detachListener();
        super.dispose();
    }

    private void detachListener() {
        if (listener != null) {
            ConsoleTeleportManager.getInstance().removeListener(listener);
            listener = null;
        }
    }

    private void updateBanner(RootCauseInfo info) {
        if (container == null || container.isDisposed() || bannerLabel == null || bannerLabel.isDisposed()) {
            return;
        }
        boolean visible = (info != null);
        if (visible) {
            String text = info.formatBannerText();
            if (text.length() > 72) {
                text = text.substring(0, 69) + "...]";
            }
            bannerLabel.setText(text);
            bannerLabel.setToolTipText(info.formatFullDetail() + "\nLeft-click or Alt+G to teleport | Right-click to dismiss");
            container.setVisible(true);
            bannerLabel.setVisible(true);
        } else {
            bannerLabel.setText("");
            bannerLabel.setToolTipText(null);
            container.setVisible(false);
            bannerLabel.setVisible(false);
        }

        container.layout(true, true);
        Composite parent = container.getParent();
        if (parent instanceof ToolBar toolBar) {
            int targetWidth = 0;
            if (visible) {
                Point preferred = container.computeSize(SWT.DEFAULT, SWT.DEFAULT);
                targetWidth = Math.min(460, Math.max(180, preferred.x + 10));
            }
            for (ToolItem item : toolBar.getItems()) {
                if (item.getControl() == container) {
                    item.setWidth(targetWidth);
                    break;
                }
            }
        }
        if (parent != null && !parent.isDisposed()) {
            Composite grandParent = parent.getParent();
            if (grandParent != null && !grandParent.isDisposed()) {
                grandParent.layout(true, true);
            } else {
                parent.layout(true, true);
            }
        }
    }
}
