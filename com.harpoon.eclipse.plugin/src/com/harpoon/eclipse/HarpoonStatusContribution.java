package com.harpoon.eclipse;

import java.util.OptionalInt;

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

import com.harpoon.eclipse.HarpoonManager.HarpoonChangeListener;

/**
 * Status bar contribution item displaying the active file's Harpoon slot index
 * (e.g. {@code [H:1]}) whenever a pinned file is focused.
 */
public class HarpoonStatusContribution extends WorkbenchWindowControlContribution {

    private Composite container;
    private Label badgeLabel;
    private HarpoonChangeListener changeListener;

    public HarpoonStatusContribution() {
        super();
    }

    public HarpoonStatusContribution(String id) {
        super(id);
    }

    @Override
    protected Control createControl(Composite parent) {
        container = new Composite(parent, SWT.NONE);
        GridLayoutFactory.fillDefaults().margins(4, 0).applyTo(container);

        badgeLabel = new Label(container, SWT.CENTER);
        badgeLabel.setCursor(parent.getDisplay().getSystemCursor(SWT.CURSOR_HAND));
        GridDataFactory.fillDefaults().align(SWT.CENTER, SWT.CENTER).grab(true, true).applyTo(badgeLabel);

        badgeLabel.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseUp(MouseEvent e) {
                IWorkbenchWindow window = getWorkbenchWindow();
                if (window != null) {
                    HarpoonQuickPopup.toggle(window);
                }
            }
        });

        changeListener = this::refresh;
        HarpoonManager.getInstance().addChangeListener(changeListener);

        container.addDisposeListener(e -> detachListener());
        refresh();

        return container;
    }

    @Override
    public void dispose() {
        detachListener();
        super.dispose();
    }

    private void detachListener() {
        if (changeListener != null) {
            HarpoonManager.getInstance().removeChangeListener(changeListener);
            changeListener = null;
        }
    }

    private void refresh() {
        if (container == null || container.isDisposed() || badgeLabel == null || badgeLabel.isDisposed()) {
            return;
        }

        IWorkbenchWindow window = getWorkbenchWindow();
        OptionalInt activeSlot = window != null
                ? HarpoonManager.getInstance().getActiveEditorSlot(window)
                : OptionalInt.empty();

        if (activeSlot.isPresent()) {
            int slot = activeSlot.getAsInt();
            badgeLabel.setText("[H:" + slot + "]");
            badgeLabel.setToolTipText("Eclipse Harpoon: Pinned to Slot " + slot + " (Click or Alt+E for Quick Menu)");
            container.setVisible(true);
            badgeLabel.setVisible(true);
        } else {
            badgeLabel.setText("");
            badgeLabel.setToolTipText(null);
            container.setVisible(false);
            badgeLabel.setVisible(false);
        }

        updateTrimLayout(activeSlot.isPresent());
    }

    private void updateTrimLayout(boolean visible) {
        container.layout(true, true);
        Composite parent = container.getParent();
        if (parent instanceof ToolBar toolBar) {
            int targetWidth = 0;
            if (visible) {
                Point preferred = container.computeSize(SWT.DEFAULT, SWT.DEFAULT);
                targetWidth = Math.max(44, preferred.x + 6);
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
