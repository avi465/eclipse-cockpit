package io.github.dailydriver.standup;

import java.time.LocalDate;
import java.util.List;

import org.eclipse.jface.dialogs.Dialog;
import org.eclipse.jface.dialogs.IDialogConstants;
import org.eclipse.jface.layout.GridDataFactory;
import org.eclipse.jface.layout.GridLayoutFactory;
import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.SashForm;
import org.eclipse.swt.dnd.Clipboard;
import org.eclipse.swt.dnd.TextTransfer;
import org.eclipse.swt.dnd.Transfer;
import org.eclipse.swt.events.SelectionAdapter;
import org.eclipse.swt.events.SelectionEvent;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swt.widgets.Table;
import org.eclipse.swt.widgets.TableColumn;
import org.eclipse.swt.widgets.TableItem;
import org.eclipse.swt.widgets.Text;
import org.eclipse.ui.IWorkbenchWindow;

import io.github.dailydriver.standup.StandupTracker.StandupEvent;

/**
 * Modal dialog displaying a chronological timeline of yesterday's and today's
 * work breadcrumbs alongside a copy-pasteable Markdown Standup Summary.
 */
public class StandupRecapDialog extends Dialog {

    private static StandupRecapDialog activeDialog;

    private Table timelineTable;
    private Text markdownText;
    private Text blockerInput;
    private Button yesterdayCheck;
    private Button todayCheck;
    private Button blockersCheck;
    private Button copyBtn;

    private StandupRecapDialog(Shell parentShell) {
        super(parentShell);
        setShellStyle(SWT.DIALOG_TRIM | SWT.RESIZE | SWT.APPLICATION_MODAL);
    }

    public static void openDialog(IWorkbenchWindow window) {
        if (window == null || window.getShell() == null || window.getShell().isDisposed()) {
            return;
        }
        if (activeDialog != null && activeDialog.getShell() != null && !activeDialog.getShell().isDisposed()) {
            activeDialog.getShell().forceActive();
            activeDialog.refreshData();
            return;
        }
        StandupRecapDialog dialog = new StandupRecapDialog(window.getShell());
        activeDialog = dialog;
        dialog.open();
    }

    @Override
    public boolean close() {
        if (activeDialog == this) {
            activeDialog = null;
        }
        return super.close();
    }

    @Override
    protected void configureShell(Shell newShell) {
        super.configureShell(newShell);
        newShell.setText("Daily Standup Recap — Breadcrumbs & Session Story");
    }

    @Override
    protected Point getInitialSize() {
        return new Point(880, 600);
    }

    @Override
    protected Control createDialogArea(Composite parent) {
        Composite root = (Composite) super.createDialogArea(parent);
        GridLayoutFactory.fillDefaults().margins(10, 10).spacing(8, 8).applyTo(root);

        Label subtitle = new Label(root, SWT.NONE);
        subtitle.setText("100% local activity breadcrumbs (file edits, Git branch/ticket context, JUnit runs, debug sessions)");
        GridDataFactory.fillDefaults().grab(true, false).applyTo(subtitle);

        SashForm sash = new SashForm(root, SWT.VERTICAL);
        GridDataFactory.fillDefaults().grab(true, true).applyTo(sash);

        // Top section: Chronological Timeline
        Composite timelinePanel = new Composite(sash, SWT.NONE);
        GridLayoutFactory.fillDefaults().margins(0, 0).spacing(4, 4).applyTo(timelinePanel);

        Label timelineLabel = new Label(timelinePanel, SWT.NONE);
        timelineLabel.setText("Chronological Timeline (Yesterday & Today):");

        timelineTable = new Table(timelinePanel, SWT.BORDER | SWT.SINGLE | SWT.FULL_SELECTION | SWT.V_SCROLL);
        timelineTable.setHeaderVisible(true);
        timelineTable.setLinesVisible(true);
        GridDataFactory.fillDefaults().grab(true, true).applyTo(timelineTable);

        createColumn(timelineTable, "Day", 85);
        createColumn(timelineTable, "Time", 65);
        createColumn(timelineTable, "Ticket / Branch", 190);
        createColumn(timelineTable, "Activity", 110);
        createColumn(timelineTable, "Details", 380);

        // Bottom section: Markdown Summary + Toggles
        Composite summaryPanel = new Composite(sash, SWT.NONE);
        GridLayoutFactory.fillDefaults().margins(0, 4).spacing(6, 6).applyTo(summaryPanel);

        Composite togglesRow = new Composite(summaryPanel, SWT.NONE);
        GridLayoutFactory.fillDefaults().numColumns(5).spacing(12, 4).applyTo(togglesRow);
        GridDataFactory.fillDefaults().grab(true, false).applyTo(togglesRow);

        yesterdayCheck = new Button(togglesRow, SWT.CHECK);
        yesterdayCheck.setText("Include Yesterday");
        yesterdayCheck.setSelection(true);

        todayCheck = new Button(togglesRow, SWT.CHECK);
        todayCheck.setText("Include Today");
        todayCheck.setSelection(true);

        blockersCheck = new Button(togglesRow, SWT.CHECK);
        blockersCheck.setText("Include Blockers");
        blockersCheck.setSelection(true);

        Label blockerLbl = new Label(togglesRow, SWT.NONE);
        blockerLbl.setText("Custom Blocker:");

        blockerInput = new Text(togglesRow, SWT.BORDER);
        blockerInput.setMessage("Optional blocker note...");
        GridDataFactory.fillDefaults().grab(true, false).applyTo(blockerInput);

        SelectionAdapter toggleListener = new SelectionAdapter() {
            @Override
            public void widgetSelected(SelectionEvent e) {
                refreshMarkdown();
            }
        };
        yesterdayCheck.addSelectionListener(toggleListener);
        todayCheck.addSelectionListener(toggleListener);
        blockersCheck.addSelectionListener(toggleListener);
        blockerInput.addModifyListener(e -> refreshMarkdown());

        markdownText = new Text(summaryPanel, SWT.BORDER | SWT.MULTI | SWT.V_SCROLL | SWT.H_SCROLL | SWT.WRAP);
        GridDataFactory.fillDefaults().grab(true, true).applyTo(markdownText);

        sash.setWeights(new int[] { 46, 54 });

        refreshData();
        return root;
    }

    @Override
    protected void createButtonsForButtonBar(Composite parent) {
        copyBtn = createButton(parent, IDialogConstants.CLIENT_ID, "Copy Markdown to Clipboard", true);
        copyBtn.addSelectionListener(new SelectionAdapter() {
            @Override
            public void widgetSelected(SelectionEvent e) {
                copyMarkdownToClipboard();
            }
        });

        Button refreshBtn = createButton(parent, IDialogConstants.CLIENT_ID + 1, "Refresh", false);
        refreshBtn.addSelectionListener(new SelectionAdapter() {
            @Override
            public void widgetSelected(SelectionEvent e) {
                refreshData();
            }
        });

        createButton(parent, IDialogConstants.CLOSE_ID, IDialogConstants.CLOSE_LABEL, false);
    }

    @Override
    protected void buttonPressed(int buttonId) {
        if (buttonId == IDialogConstants.CLOSE_ID) {
            close();
        }
    }

    private void refreshData() {
        populateTimeline();
        refreshMarkdown();
    }

    private void populateTimeline() {
        if (timelineTable == null || timelineTable.isDisposed()) {
            return;
        }
        LocalDate today = LocalDate.now();
        LocalDate yesterday = today.minusDays(1);

        List<StandupEvent> yesterdayEvents = StandupTracker.getInstance().getEventsForDate(yesterday);
        List<StandupEvent> todayEvents = StandupTracker.getInstance().getEventsForDate(today);

        timelineTable.setRedraw(false);
        try {
            timelineTable.removeAll();
            appendTimelineRows("Today", todayEvents);
            appendTimelineRows("Yesterday", yesterdayEvents);
        } finally {
            timelineTable.setRedraw(true);
        }
    }

    private void appendTimelineRows(String dayLabel, List<StandupEvent> events) {
        // Show most recent first within each day
        for (int i = events.size() - 1; i >= 0; i--) {
            StandupEvent ev = events.get(i);
            TableItem item = new TableItem(timelineTable, SWT.NONE);
            item.setText(new String[] {
                    dayLabel,
                    ev.formattedTime(),
                    ev.groupKey(),
                    ev.kind().name(),
                    ev.summary()
            });
        }
    }

    private void refreshMarkdown() {
        if (markdownText == null || markdownText.isDisposed()) {
            return;
        }
        String md = StandupTracker.getInstance().generateMarkdownSummary(
                yesterdayCheck.getSelection(),
                todayCheck.getSelection(),
                blockersCheck.getSelection(),
                blockerInput.getText());
        markdownText.setText(md);
    }

    private void copyMarkdownToClipboard() {
        if (markdownText == null || markdownText.isDisposed()) {
            return;
        }
        Clipboard clipboard = new Clipboard(getShell().getDisplay());
        try {
            clipboard.setContents(
                    new Object[] { markdownText.getText() },
                    new Transfer[] { TextTransfer.getInstance() });
            if (copyBtn != null && !copyBtn.isDisposed()) {
                copyBtn.setText("Copied!");
                getShell().getDisplay().timerExec(2000, () -> {
                    if (copyBtn != null && !copyBtn.isDisposed()) {
                        copyBtn.setText("Copy Markdown to Clipboard");
                    }
                });
            }
        } finally {
            clipboard.dispose();
        }
    }

    private static void createColumn(Table table, String title, int width) {
        TableColumn col = new TableColumn(table, SWT.LEFT);
        col.setText(title);
        col.setWidth(width);
        col.setResizable(true);
    }
}
