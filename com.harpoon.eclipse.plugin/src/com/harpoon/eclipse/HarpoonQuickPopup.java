package com.harpoon.eclipse;

import java.util.List;
import java.util.OptionalInt;

import org.eclipse.jface.dialogs.PopupDialog;
import org.eclipse.jface.layout.GridDataFactory;
import org.eclipse.jface.layout.GridLayoutFactory;
import org.eclipse.swt.SWT;
import org.eclipse.swt.events.KeyAdapter;
import org.eclipse.swt.events.KeyEvent;
import org.eclipse.swt.events.MouseAdapter;
import org.eclipse.swt.events.MouseEvent;
import org.eclipse.swt.graphics.Color;
import org.eclipse.swt.graphics.Font;
import org.eclipse.swt.graphics.FontData;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.graphics.Rectangle;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Monitor;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swt.widgets.Table;
import org.eclipse.swt.widgets.TableColumn;
import org.eclipse.swt.widgets.TableItem;
import org.eclipse.ui.IWorkbenchWindow;

import com.harpoon.eclipse.HarpoonManager.HarpoonChangeListener;
import com.harpoon.eclipse.HarpoonManager.HarpoonEntry;

/**
 * Lightweight, keyboard-first JFace PopupDialog centered in the workbench displaying
 * Harpoon Slots 1-5 with filename, workspace-relative path, and project name.
 */
public class HarpoonQuickPopup extends PopupDialog {

    private static final String TITLE_TEXT = "Eclipse Harpoon";
    private static final String FOOTER_HINT =
            "1-5 / Enter: Jump   |   Del / Backspace: Unpin   |   Shift+Up/Down: Move   |   Esc: Close";

    private static HarpoonQuickPopup activePopup;

    private final IWorkbenchWindow window;
    private Table table;
    private Font boldFont;
    private HarpoonChangeListener changeListener;

    private HarpoonQuickPopup(IWorkbenchWindow window) {
        super(window.getShell(),
                PopupDialog.INFOPOPUPRESIZE_SHELLSTYLE,
                true,
                false,
                false,
                false,
                false,
                TITLE_TEXT,
                FOOTER_HINT);
        this.window = window;
    }

    /**
     * Opens the quick menu if closed, or closes it if already open.
     */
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

        HarpoonQuickPopup popup = new HarpoonQuickPopup(window);
        activePopup = popup;
        popup.open();
    }

    @Override
    public boolean close() {
        if (changeListener != null) {
            HarpoonManager.getInstance().removeChangeListener(changeListener);
            changeListener = null;
        }
        if (activePopup == this) {
            activePopup = null;
        }
        return super.close();
    }

    @Override
    protected Point getInitialSize() {
        return new Point(700, 265);
    }

    @Override
    protected Point getInitialLocation(Point initialSize) {
        Shell parentShell = getParentShell();
        Rectangle referenceBounds;
        Monitor monitor;

        if (parentShell != null && !parentShell.isDisposed()) {
            referenceBounds = parentShell.getBounds();
            monitor = parentShell.getMonitor();
        } else {
            Display display = Display.getCurrent() != null ? Display.getCurrent() : Display.getDefault();
            monitor = display.getPrimaryMonitor();
            referenceBounds = monitor.getClientArea();
        }

        int x = referenceBounds.x + (referenceBounds.width - initialSize.x) / 2;
        int y = referenceBounds.y + (referenceBounds.height - initialSize.y) / 2;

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
        GridLayoutFactory.fillDefaults().margins(4, 4).applyTo(container);

        table = new Table(container, SWT.SINGLE | SWT.FULL_SELECTION | SWT.V_SCROLL | SWT.H_SCROLL);
        table.setHeaderVisible(true);
        table.setLinesVisible(false);
        GridDataFactory.fillDefaults().grab(true, true).applyTo(table);

        createColumn("Slot", 58);
        createColumn("File", 180);
        createColumn("Path", 310);
        createColumn("Project", 130);

        initBoldFont();
        populateTable(resolveInitialSelectionIndex());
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

    private void createColumn(String title, int width) {
        TableColumn col = new TableColumn(table, SWT.LEFT);
        col.setText(title);
        col.setWidth(width);
        col.setResizable(true);
    }

    private void initBoldFont() {
        Font baseFont = table.getFont();
        FontData[] fontData = baseFont.getFontData();
        for (FontData fd : fontData) {
            fd.setStyle(fd.getStyle() | SWT.BOLD);
        }
        boldFont = new Font(table.getDisplay(), fontData);
        table.addDisposeListener(e -> {
            if (boldFont != null && !boldFont.isDisposed()) {
                boldFont.dispose();
                boldFont = null;
            }
        });
    }

    private int resolveInitialSelectionIndex() {
        HarpoonManager manager = HarpoonManager.getInstance();
        OptionalInt activeSlot = manager.getActiveEditorSlot(window);
        if (activeSlot.isPresent()) {
            return activeSlot.getAsInt() - 1;
        }
        HarpoonEntry[] entries = manager.getSlotsSnapshot();
        for (int i = 0; i < entries.length; i++) {
            if (entries[i] != null) {
                return i;
            }
        }
        return 0;
    }

    private void populateTable(int selectIndex) {
        if (table == null || table.isDisposed()) {
            return;
        }
        table.setRedraw(false);
        try {
            table.removeAll();
            HarpoonManager manager = HarpoonManager.getInstance();
            HarpoonEntry[] entries = manager.getSlotsSnapshot();
            int activeSlot = manager.getActiveEditorSlot(window).orElse(-1);

            Display display = table.getDisplay();
            Color mutedColor = display.getSystemColor(SWT.COLOR_TITLE_INACTIVE_FOREGROUND);

            for (int i = 0; i < HarpoonManager.MAX_SLOTS; i++) {
                int slotNum = i + 1;
                HarpoonEntry entry = entries[i];
                TableItem item = new TableItem(table, SWT.NONE);
                boolean isActive = (slotNum == activeSlot);

                if (entry == null) {
                    item.setText(new String[] {
                            "[" + slotNum + "]",
                            "<empty>",
                            "",
                            ""
                    });
                    item.setForeground(mutedColor);
                } else {
                    String pathDisplay = entry.getWorkspaceRelativeDisplayPath();
                    boolean unavailable = false;
                    if (!entry.isProjectOpen()) {
                        pathDisplay += "  [Closed Project]";
                        unavailable = true;
                    } else if (!entry.exists()) {
                        pathDisplay += "  [Missing]";
                        unavailable = true;
                    }

                    item.setText(new String[] {
                            (isActive ? "* " : "  ") + "[" + slotNum + "]",
                            entry.getFileName(),
                            pathDisplay,
                            entry.getProjectName()
                    });

                    if (isActive && boldFont != null && !boldFont.isDisposed()) {
                        item.setFont(boldFont);
                    } else if (unavailable) {
                        item.setForeground(mutedColor);
                    }
                }
            }

            int clampedSelection = Math.max(0, Math.min(selectIndex, HarpoonManager.MAX_SLOTS - 1));
            table.setSelection(clampedSelection);
        } finally {
            table.setRedraw(true);
        }
    }

    private void attachListeners() {
        changeListener = () -> {
            if (table != null && !table.isDisposed()) {
                int currentSelection = Math.max(0, table.getSelectionIndex());
                populateTable(currentSelection);
            }
        };
        HarpoonManager.getInstance().addChangeListener(changeListener);

        table.addKeyListener(new KeyAdapter() {
            @Override
            public void keyPressed(KeyEvent e) {
                if (handleKeyEvent(e)) {
                    e.doit = false;
                }
            }
        });

        table.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseDoubleClick(MouseEvent e) {
                int idx = table.getSelectionIndex();
                if (idx >= 0) {
                    jumpAndClose(idx + 1);
                }
            }
        });
    }

    private boolean handleKeyEvent(KeyEvent e) {
        // Alt+E toggles popup closed
        if ((e.stateMask & SWT.ALT) != 0
                && (e.character == 'e' || e.character == 'E' || e.keyCode == 'e')) {
            close();
            return true;
        }

        // Alt+A pins active file directly from inside popup
        if ((e.stateMask & SWT.ALT) != 0
                && (e.character == 'a' || e.character == 'A' || e.keyCode == 'a')) {
            HarpoonManager.getInstance().pinActiveEditor(window);
            return true;
        }

        if (e.keyCode == SWT.ESC) {
            close();
            return true;
        }

        // Direct 1-5 number or keypad jump (when no modifier key is pressed)
        int directSlot = resolveDigitSlot(e);
        if (directSlot > 0) {
            jumpAndClose(directSlot);
            return true;
        }

        int selectedIdx = table.getSelectionIndex();
        if (selectedIdx < 0) {
            selectedIdx = 0;
        }
        int selectedSlot = selectedIdx + 1;

        if (e.keyCode == SWT.CR || e.keyCode == SWT.KEYPAD_CR) {
            jumpAndClose(selectedSlot);
            return true;
        }

        if (e.keyCode == SWT.DEL || e.keyCode == SWT.BS) {
            HarpoonManager.getInstance().unpinSlot(selectedSlot);
            populateTable(selectedIdx);
            return true;
        }

        if ((e.stateMask & SWT.SHIFT) != 0 && e.keyCode == SWT.ARROW_UP) {
            if (HarpoonManager.getInstance().moveSlotUp(selectedSlot)) {
                populateTable(Math.max(0, selectedIdx - 1));
            }
            return true;
        }

        if ((e.stateMask & SWT.SHIFT) != 0 && e.keyCode == SWT.ARROW_DOWN) {
            if (HarpoonManager.getInstance().moveSlotDown(selectedSlot)) {
                populateTable(Math.min(HarpoonManager.MAX_SLOTS - 1, selectedIdx + 1));
            }
            return true;
        }

        return false;
    }

    private static int resolveDigitSlot(KeyEvent e) {
        if ((e.stateMask & (SWT.CTRL | SWT.ALT | SWT.COMMAND)) != 0) {
            return -1;
        }
        if (e.character >= '1' && e.character <= '5') {
            return e.character - '0';
        }
        if (e.keyCode >= SWT.KEYPAD_1 && e.keyCode <= SWT.KEYPAD_5) {
            return (e.keyCode - SWT.KEYPAD_1) + 1;
        }
        return -1;
    }

    private void jumpAndClose(int slot) {
        close();
        JumpToSlotHandler.jumpAndNotify(slot, window);
    }
}
