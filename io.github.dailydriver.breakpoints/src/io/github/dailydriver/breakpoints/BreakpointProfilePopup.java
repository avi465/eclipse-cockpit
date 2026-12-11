package io.github.dailydriver.breakpoints;

import java.util.List;
import java.util.Objects;

import org.eclipse.core.runtime.CoreException;
import org.eclipse.jface.dialogs.PopupDialog;
import org.eclipse.jface.layout.GridDataFactory;
import org.eclipse.jface.layout.GridLayoutFactory;
import org.eclipse.swt.SWT;
import org.eclipse.swt.events.KeyAdapter;
import org.eclipse.swt.events.KeyEvent;
import org.eclipse.swt.events.MouseAdapter;
import org.eclipse.swt.events.MouseEvent;
import org.eclipse.swt.events.SelectionAdapter;
import org.eclipse.swt.events.SelectionEvent;
import org.eclipse.swt.graphics.Font;
import org.eclipse.swt.graphics.FontData;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.graphics.Rectangle;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Monitor;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swt.widgets.Table;
import org.eclipse.swt.widgets.TableColumn;
import org.eclipse.swt.widgets.TableItem;
import org.eclipse.ui.IWorkbenchWindow;

import io.github.dailydriver.breakpoints.BreakpointController.ApplyResult;
import io.github.dailydriver.breakpoints.BreakpointController.BreakpointProfile;
import io.github.dailydriver.breakpoints.BreakpointController.ProfileChangeListener;

/**
 * Lightweight, keyboard-first JFace PopupDialog (Alt+B) for switching, saving,
 * deleting, restoring, and muting Breakpoint Profiles.
 */
public class BreakpointProfilePopup extends PopupDialog {

    private static final String FOOTER =
            "Enter: Apply   |   S: Save Current   |   Del: Delete   |   R: Restore All   |   M: Mute All   |   Esc: Close";

    private static BreakpointProfilePopup activePopup;

    private final IWorkbenchWindow window;
    private Table table;
    private Font boldFont;
    private List<BreakpointProfile> currentProfiles = List.of();
    private ProfileChangeListener changeListener;

    private BreakpointProfilePopup(IWorkbenchWindow window) {
        super(window.getShell(),
                PopupDialog.INFOPOPUPRESIZE_SHELLSTYLE,
                true,
                false,
                false,
                false,
                false,
                "Breakpoint Profiles",
                FOOTER);
        this.window = window;
    }

    public static void toggle(IWorkbenchWindow window) {
        if (window == null) {
            return;
        }
        if (activePopup != null) {
            Shell shell = activePopup.getShell();
            if (shell != null && !shell.isDisposed()) {
                activePopup.close();
                activePopup = null;
                return;
            }
            activePopup = null;
        }
        BreakpointProfilePopup popup = new BreakpointProfilePopup(window);
        activePopup = popup;
        popup.open();
    }

    @Override
    public boolean close() {
        if (changeListener != null) {
            BreakpointController.getInstance().removeChangeListener(changeListener);
            changeListener = null;
        }
        if (activePopup == this) {
            activePopup = null;
        }
        return super.close();
    }

    @Override
    protected Point getInitialSize() {
        return new Point(560, 310);
    }

    @Override
    protected Point getInitialLocation(Point initialSize) {
        Shell parentShell = getParentShell();
        Rectangle bounds;
        Monitor monitor;
        if (parentShell != null && !parentShell.isDisposed()) {
            bounds = parentShell.getBounds();
            monitor = parentShell.getMonitor();
        } else {
            Display display = Display.getDefault();
            monitor = display.getPrimaryMonitor();
            bounds = monitor.getClientArea();
        }
        int x = bounds.x + (bounds.width - initialSize.x) / 2;
        int y = bounds.y + (bounds.height - initialSize.y) / 2;
        if (monitor != null) {
            Rectangle area = monitor.getClientArea();
            x = Math.max(area.x, Math.min(x, area.x + area.width - initialSize.x));
            y = Math.max(area.y, Math.min(y, area.y + area.height - initialSize.y));
        }
        return new Point(x, y);
    }

    @Override
    protected Control createDialogArea(Composite parent) {
        Composite container = (Composite) super.createDialogArea(parent);
        GridLayoutFactory.fillDefaults().margins(6, 6).spacing(4, 6).applyTo(container);

        Composite actionRow = new Composite(container, SWT.NONE);
        GridLayoutFactory.fillDefaults().numColumns(3).spacing(6, 0).applyTo(actionRow);
        GridDataFactory.fillDefaults().grab(true, false).applyTo(actionRow);

        Button saveBtn = new Button(actionRow, SWT.PUSH);
        saveBtn.setText("Save Current...");
        saveBtn.addSelectionListener(new SelectionAdapter() {
            @Override
            public void widgetSelected(SelectionEvent e) {
                close();
                BreakpointProfileHandler.promptAndSaveProfile(window);
            }
        });

        Button restoreBtn = new Button(actionRow, SWT.PUSH);
        restoreBtn.setText("Restore All");
        restoreBtn.addSelectionListener(new SelectionAdapter() {
            @Override
            public void widgetSelected(SelectionEvent e) {
                restoreAllAndClose();
            }
        });

        Button muteBtn = new Button(actionRow, SWT.PUSH);
        muteBtn.setText("Mute All");
        muteBtn.addSelectionListener(new SelectionAdapter() {
            @Override
            public void widgetSelected(SelectionEvent e) {
                muteAllAndClose();
            }
        });

        table = new Table(container, SWT.SINGLE | SWT.FULL_SELECTION | SWT.V_SCROLL);
        table.setHeaderVisible(true);
        table.setLinesVisible(false);
        GridDataFactory.fillDefaults().grab(true, true).applyTo(table);

        TableColumn nameCol = new TableColumn(table, SWT.LEFT);
        nameCol.setText("Profile");
        nameCol.setWidth(270);

        TableColumn countCol = new TableColumn(table, SWT.LEFT);
        countCol.setText("Breakpoints");
        countCol.setWidth(120);

        TableColumn stateCol = new TableColumn(table, SWT.LEFT);
        stateCol.setText("Status");
        stateCol.setWidth(130);

        initBoldFont();
        populateTable(0);
        attachListeners();

        return container;
    }

    @Override
    protected Control getFocusControl() {
        return table;
    }

    @Override
    protected List<Control> getBackgroundColorExclusions() {
        List<Control> exclusions = super.getBackgroundColorExclusions();
        if (table != null && !table.isDisposed()) {
            exclusions.add(table);
        }
        return exclusions;
    }

    @Override
    protected List<Control> getForegroundColorExclusions() {
        List<Control> exclusions = super.getForegroundColorExclusions();
        if (table != null && !table.isDisposed()) {
            exclusions.add(table);
        }
        return exclusions;
    }

    private void initBoldFont() {
        FontData[] data = table.getFont().getFontData();
        for (FontData fd : data) {
            fd.setStyle(fd.getStyle() | SWT.BOLD);
        }
        boldFont = new Font(table.getDisplay(), data);
        table.addDisposeListener(e -> {
            if (boldFont != null && !boldFont.isDisposed()) {
                boldFont.dispose();
                boldFont = null;
            }
        });
    }

    private void populateTable(int selectIdx) {
        if (table == null || table.isDisposed()) {
            return;
        }
        BreakpointController controller = BreakpointController.getInstance();
        currentProfiles = controller.getProfilesSnapshot();
        String activeName = controller.getActiveProfileName();

        table.setRedraw(false);
        try {
            table.removeAll();
            if (currentProfiles.isEmpty()) {
                TableItem empty = new TableItem(table, SWT.NONE);
                empty.setText(new String[] { "<No saved profiles yet — press S to save>", "", "" });
            } else {
                for (int i = 0; i < currentProfiles.size(); i++) {
                    BreakpointProfile p = currentProfiles.get(i);
                    boolean isActive = Objects.equals(p.name(), activeName);
                    TableItem item = new TableItem(table, SWT.NONE);
                    item.setText(new String[] {
                            p.name(),
                            String.valueOf(p.specs().size()),
                            isActive ? "Active" : ""
                    });
                    if (isActive && boldFont != null && !boldFont.isDisposed()) {
                        item.setFont(boldFont);
                        selectIdx = i;
                    }
                }
                table.setSelection(Math.max(0, Math.min(selectIdx, currentProfiles.size() - 1)));
            }
        } finally {
            table.setRedraw(true);
        }
    }

    private void attachListeners() {
        changeListener = () -> {
            if (table != null && !table.isDisposed()) {
                populateTable(Math.max(0, table.getSelectionIndex()));
            }
        };
        BreakpointController.getInstance().addChangeListener(changeListener);

        table.addKeyListener(new KeyAdapter() {
            @Override
            public void keyPressed(KeyEvent e) {
                if (handleKey(e)) {
                    e.doit = false;
                }
            }
        });

        table.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseDoubleClick(MouseEvent e) {
                applySelectedAndClose();
            }
        });
    }

    private boolean handleKey(KeyEvent e) {
        if ((e.stateMask & SWT.ALT) != 0 && (e.character == 'b' || e.character == 'B' || e.keyCode == 'b')) {
            close();
            return true;
        }
        if (e.keyCode == SWT.ESC) {
            close();
            return true;
        }
        if (e.keyCode == SWT.CR || e.keyCode == SWT.KEYPAD_CR) {
            applySelectedAndClose();
            return true;
        }
        if (e.keyCode == SWT.DEL || e.keyCode == SWT.BS) {
            int idx = table.getSelectionIndex();
            if (idx >= 0 && idx < currentProfiles.size()) {
                BreakpointController.getInstance().deleteProfile(currentProfiles.get(idx).name());
                populateTable(idx);
            }
            return true;
        }
        if ((e.stateMask & (SWT.CTRL | SWT.ALT | SWT.COMMAND)) == 0) {
            char ch = Character.toLowerCase(e.character);
            if (ch == 's') {
                close();
                BreakpointProfileHandler.promptAndSaveProfile(window);
                return true;
            }
            if (ch == 'r') {
                restoreAllAndClose();
                return true;
            }
            if (ch == 'm') {
                muteAllAndClose();
                return true;
            }
        }
        return false;
    }

    private void applySelectedAndClose() {
        int idx = table.getSelectionIndex();
        if (idx < 0 || idx >= currentProfiles.size()) {
            return;
        }
        BreakpointProfile profile = currentProfiles.get(idx);
        close();
        try {
            ApplyResult res = BreakpointController.getInstance().applyProfile(profile.name());
            Activator.notifyUser(window,
                    "Profile '" + profile.name() + "': enabled " + res.enabledCount()
                            + ", muted " + res.disabledCount()
                            + (res.missingCount() > 0 ? ", missing " + res.missingCount() : "") + ".",
                    false);
        } catch (CoreException e) {
            Activator.logError("Failed to apply breakpoint profile", e);
            Activator.notifyUser(window, "Failed to apply profile: " + e.getMessage(), true);
        }
    }

    private void restoreAllAndClose() {
        close();
        try {
            int count = BreakpointController.getInstance().restoreAllBreakpoints();
            Activator.notifyUser(window, "Breakpoints: Restored " + count + " breakpoint(s).", false);
        } catch (CoreException e) {
            Activator.notifyUser(window, "Failed to restore breakpoints: " + e.getMessage(), true);
        }
    }

    private void muteAllAndClose() {
        close();
        try {
            int count = BreakpointController.getInstance().muteAllBreakpoints();
            Activator.notifyUser(window, "Breakpoints: Muted " + count + " breakpoint(s).", false);
        } catch (CoreException e) {
            Activator.notifyUser(window, "Failed to mute breakpoints: " + e.getMessage(), true);
        }
    }
}
