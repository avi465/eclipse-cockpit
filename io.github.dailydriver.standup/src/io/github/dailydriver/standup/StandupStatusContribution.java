package io.github.dailydriver.standup;

import org.eclipse.jface.layout.GridDataFactory;
import org.eclipse.jface.layout.GridLayoutFactory;
import org.eclipse.swt.SWT;
import org.eclipse.swt.events.MouseAdapter;
import org.eclipse.swt.events.MouseEvent;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Label;
import org.eclipse.ui.IWorkbenchWindow;
import org.eclipse.ui.menus.WorkbenchWindowControlContribution;

/**
 * Clickable status bar item opening the Daily Standup Recap (Alt+T).
 */
public class StandupStatusContribution extends WorkbenchWindowControlContribution {

    public StandupStatusContribution() {
        super();
    }

    public StandupStatusContribution(String id) {
        super(id);
    }

    @Override
    protected Control createControl(Composite parent) {
        Composite container = new Composite(parent, SWT.NONE);
        GridLayoutFactory.fillDefaults().margins(6, 0).applyTo(container);

        Label label = new Label(container, SWT.CENTER);
        label.setText("Standup Recap");
        label.setToolTipText("Open Daily Standup Recap (Alt+T)");
        label.setCursor(parent.getDisplay().getSystemCursor(SWT.CURSOR_HAND));
        GridDataFactory.fillDefaults().align(SWT.CENTER, SWT.CENTER).grab(true, true).applyTo(label);

        label.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseUp(MouseEvent e) {
                IWorkbenchWindow window = getWorkbenchWindow();
                if (window != null) {
                    StandupRecapDialog.openDialog(window);
                }
            }
        });

        return container;
    }
}
