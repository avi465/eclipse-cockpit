package com.cockpit.eclipse.workspaceguard;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.jface.dialogs.PopupDialog;
import org.eclipse.jface.layout.GridDataFactory;
import org.eclipse.jface.layout.GridLayoutFactory;
import org.eclipse.swt.SWT;
import org.eclipse.swt.events.SelectionAdapter;
import org.eclipse.swt.events.SelectionEvent;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.graphics.RGB;
import org.eclipse.swt.graphics.Rectangle;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.ColorDialog;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Monitor;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swt.widgets.Table;
import org.eclipse.swt.widgets.TableColumn;
import org.eclipse.swt.widgets.TableItem;
import org.eclipse.swt.widgets.Text;
import org.eclipse.ui.IWorkbenchWindow;

import com.cockpit.eclipse.workspaceguard.WorkspaceGuardManager.BranchColorRule;
import com.cockpit.eclipse.workspaceguard.WorkspaceGuardManager.GuardState;

/**
 * Lightweight popup configurator (Alt+Shift+W) for picking workspace accent colors,
 * toggling protected branch warnings, and defining per-branch color rules.
 */
public class WorkspaceGuardPopup extends PopupDialog {

    private static WorkspaceGuardPopup activePopup;

    private final IWorkbenchWindow window;
    private Label summaryLabel;
    private Button protectedCheck;
    private Table rulesTable;
    private Text patternInput;
    private Text hexInput;

    private final List<BranchColorRule> editableRules = new ArrayList<>();

    private WorkspaceGuardPopup(IWorkbenchWindow window) {
        super(window.getShell(),
                PopupDialog.INFOPOPUPRESIZE_SHELLSTYLE,
                true,
                false,
                false,
                false,
                false,
                "Workspace Color & Branch Guard",
                "Esc: Close   |   Changes persist per workspace");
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
        WorkspaceGuardPopup popup = new WorkspaceGuardPopup(window);
        activePopup = popup;
        popup.open();
    }

    @Override
    public boolean close() {
        if (activePopup == this) {
            activePopup = null;
        }
        return super.close();
    }

    @Override
    protected Point getInitialSize() {
        return new Point(560, 380);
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
        GridLayoutFactory.fillDefaults().margins(8, 8).spacing(6, 8).applyTo(container);

        WorkspaceGuardManager manager = WorkspaceGuardManager.getInstance();
        GuardState state = manager.getCurrentState();
        editableRules.addAll(state.branchRules());

        summaryLabel = new Label(container, SWT.NONE);
        summaryLabel.setText("Workspace: " + state.workspaceName()
                + (state.activeBranch().isEmpty() ? "" : "   |   Branch: " + state.activeBranch())
                + "   |   Active Color: " + state.resolvedHex());
        GridDataFactory.fillDefaults().grab(true, false).applyTo(summaryLabel);

        // Quick preset buttons + custom picker
        Composite presetRow = new Composite(container, SWT.NONE);
        GridLayoutFactory.fillDefaults().numColumns(7).spacing(4, 4).applyTo(presetRow);
        GridDataFactory.fillDefaults().grab(true, false).applyTo(presetRow);

        addPresetButton(presetRow, "Emerald", "#047857");
        addPresetButton(presetRow, "Cobalt", "#1D4ED8");
        addPresetButton(presetRow, "Teal", "#0F766E");
        addPresetButton(presetRow, "Indigo", "#4338CA");
        addPresetButton(presetRow, "Crimson", "#8B1E1E");

        Button pickColorBtn = new Button(presetRow, SWT.PUSH);
        pickColorBtn.setText("Pick...");
        pickColorBtn.addSelectionListener(new SelectionAdapter() {
            @Override
            public void widgetSelected(SelectionEvent e) {
                ColorDialog cd = new ColorDialog(getShell());
                cd.setRGB(WorkspaceGuardManager.parseHexRgb(manager.getCurrentState().resolvedHex()));
                RGB chosen = cd.open();
                if (chosen != null) {
                    manager.setCustomColorHex(WorkspaceGuardManager.rgbToHex(chosen));
                    refreshSummary();
                }
            }
        });

        Button autoHashBtn = new Button(presetRow, SWT.PUSH);
        autoHashBtn.setText("Auto-Hash");
        autoHashBtn.addSelectionListener(new SelectionAdapter() {
            @Override
            public void widgetSelected(SelectionEvent e) {
                manager.resetToAutoHash();
                refreshSummary();
            }
        });

        protectedCheck = new Button(container, SWT.CHECK);
        protectedCheck.setText("Protect main / master / release/* / prod* branches with crimson/amber warning");
        protectedCheck.setSelection(state.protectedGuardEnabled());
        protectedCheck.addSelectionListener(new SelectionAdapter() {
            @Override
            public void widgetSelected(SelectionEvent e) {
                manager.setProtectedGuardEnabled(protectedCheck.getSelection());
                refreshSummary();
            }
        });

        Label rulesHeader = new Label(container, SWT.NONE);
        rulesHeader.setText("Explicit Branch Pattern Rules (glob -> #RRGGBB):");

        rulesTable = new Table(container, SWT.BORDER | SWT.SINGLE | SWT.FULL_SELECTION | SWT.V_SCROLL);
        rulesTable.setHeaderVisible(true);
        rulesTable.setLinesVisible(true);
        GridDataFactory.fillDefaults().grab(true, true).applyTo(rulesTable);

        TableColumn patCol = new TableColumn(rulesTable, SWT.LEFT);
        patCol.setText("Branch Pattern");
        patCol.setWidth(290);

        TableColumn colCol = new TableColumn(rulesTable, SWT.LEFT);
        colCol.setText("Color Hex");
        colCol.setWidth(200);

        populateRulesTable();

        Composite addRow = new Composite(container, SWT.NONE);
        GridLayoutFactory.fillDefaults().numColumns(4).spacing(6, 0).applyTo(addRow);
        GridDataFactory.fillDefaults().grab(true, false).applyTo(addRow);

        patternInput = new Text(addRow, SWT.BORDER);
        patternInput.setMessage("e.g. feature/*");
        GridDataFactory.fillDefaults().grab(true, false).applyTo(patternInput);

        hexInput = new Text(addRow, SWT.BORDER);
        hexInput.setMessage("#0F766E");
        GridDataFactory.fillDefaults().hint(100, SWT.DEFAULT).applyTo(hexInput);

        Button addRuleBtn = new Button(addRow, SWT.PUSH);
        addRuleBtn.setText("Add Rule");
        addRuleBtn.addSelectionListener(new SelectionAdapter() {
            @Override
            public void widgetSelected(SelectionEvent e) {
                String pat = patternInput.getText().trim();
                String hex = hexInput.getText().trim();
                if (!pat.isEmpty() && WorkspaceGuardManager.isValidHex(hex)) {
                    editableRules.add(new BranchColorRule(pat, WorkspaceGuardManager.normalizeHex(hex)));
                    manager.setBranchRules(editableRules);
                    patternInput.setText("");
                    hexInput.setText("");
                    populateRulesTable();
                    refreshSummary();
                }
            }
        });

        Button removeRuleBtn = new Button(addRow, SWT.PUSH);
        removeRuleBtn.setText("Remove");
        removeRuleBtn.addSelectionListener(new SelectionAdapter() {
            @Override
            public void widgetSelected(SelectionEvent e) {
                int idx = rulesTable.getSelectionIndex();
                if (idx >= 0 && idx < editableRules.size()) {
                    editableRules.remove(idx);
                    manager.setBranchRules(editableRules);
                    populateRulesTable();
                    refreshSummary();
                }
            }
        });

        return container;
    }

    @Override
    protected List<Control> getBackgroundColorExclusions() {
        List<Control> exclusions = super.getBackgroundColorExclusions();
        if (rulesTable != null && !rulesTable.isDisposed()) {
            exclusions.add(rulesTable);
        }
        if (patternInput != null && !patternInput.isDisposed()) {
            exclusions.add(patternInput);
        }
        if (hexInput != null && !hexInput.isDisposed()) {
            exclusions.add(hexInput);
        }
        return exclusions;
    }

    @Override
    protected List<Control> getForegroundColorExclusions() {
        List<Control> exclusions = super.getForegroundColorExclusions();
        if (rulesTable != null && !rulesTable.isDisposed()) {
            exclusions.add(rulesTable);
        }
        if (patternInput != null && !patternInput.isDisposed()) {
            exclusions.add(patternInput);
        }
        if (hexInput != null && !hexInput.isDisposed()) {
            exclusions.add(hexInput);
        }
        return exclusions;
    }

    private void addPresetButton(Composite parent, String label, String hex) {
        Button btn = new Button(parent, SWT.PUSH);
        btn.setText(label);
        btn.addSelectionListener(new SelectionAdapter() {
            @Override
            public void widgetSelected(SelectionEvent e) {
                WorkspaceGuardManager.getInstance().setCustomColorHex(hex);
                refreshSummary();
            }
        });
    }

    private void populateRulesTable() {
        if (rulesTable == null || rulesTable.isDisposed()) {
            return;
        }
        rulesTable.removeAll();
        for (BranchColorRule r : editableRules) {
            TableItem item = new TableItem(rulesTable, SWT.NONE);
            item.setText(new String[] { r.pattern(), r.hexColor() });
        }
    }

    private void refreshSummary() {
        if (summaryLabel == null || summaryLabel.isDisposed()) {
            return;
        }
        GuardState state = WorkspaceGuardManager.getInstance().getCurrentState();
        summaryLabel.setText("Workspace: " + state.workspaceName()
                + (state.activeBranch().isEmpty() ? "" : "   |   Branch: " + state.activeBranch())
                + "   |   Active Color: " + state.resolvedHex());
    }
}
