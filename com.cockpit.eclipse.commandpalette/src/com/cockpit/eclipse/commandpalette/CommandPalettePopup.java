package com.cockpit.eclipse.commandpalette;

import java.util.List;

import org.eclipse.jface.dialogs.PopupDialog;
import org.eclipse.jface.layout.GridDataFactory;
import org.eclipse.jface.layout.GridLayoutFactory;
import org.eclipse.jface.viewers.ColumnLabelProvider;
import org.eclipse.jface.viewers.ILazyContentProvider;
import org.eclipse.jface.viewers.TableViewer;
import org.eclipse.jface.viewers.TableViewerColumn;
import org.eclipse.swt.SWT;
import org.eclipse.swt.events.KeyAdapter;
import org.eclipse.swt.events.KeyEvent;
import org.eclipse.swt.events.MouseAdapter;
import org.eclipse.swt.events.MouseEvent;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.graphics.Rectangle;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Monitor;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swt.widgets.Table;
import org.eclipse.swt.widgets.Text;
import org.eclipse.ui.IWorkbenchWindow;

import com.cockpit.eclipse.commandpalette.PaletteIndexService.PaletteItem;

/**
 * Centered, borderless, keyboard-first Command Palette PopupDialog with live fuzzy filtering
 * over a virtual TableViewer displaying category badges, labels, paths, and shortcut hints.
 */
public class CommandPalettePopup extends PopupDialog {

    private static final String FOOTER_HINT =
            "Enter: Run / Open   |   Shift+Enter: Debug Launch   |   >: Commands   @: Files   |   Esc: Close";

    private static CommandPalettePopup activePopup;

    private final IWorkbenchWindow window;
    private final List<PaletteItem> allItems;
    private List<PaletteItem> filteredItems;

    private Text searchBox;
    private TableViewer tableViewer;

    private CommandPalettePopup(IWorkbenchWindow window) {
        super(window.getShell(),
                PopupDialog.INFOPOPUPRESIZE_SHELLSTYLE,
                true,
                false,
                false,
                false,
                false,
                null,
                FOOTER_HINT);
        this.window = window;
        this.allItems = PaletteIndexService.collectAllItems(window);
        this.filteredItems = PaletteIndexService.filterAndRank(allItems, "");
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
        CommandPalettePopup popup = new CommandPalettePopup(window);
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
        return new Point(760, 440);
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
        int y = bounds.y + Math.max(48, (bounds.height - initialSize.y) / 4);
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

        searchBox = new Text(container, SWT.SEARCH | SWT.ICON_CANCEL | SWT.BORDER);
        searchBox.setMessage("Type to fuzzy-search commands, files, run configs, Maven goals, or Git branches...");
        GridDataFactory.fillDefaults().grab(true, false).applyTo(searchBox);

        tableViewer = new TableViewer(
                container, SWT.VIRTUAL | SWT.SINGLE | SWT.FULL_SELECTION | SWT.V_SCROLL);
        Table table = tableViewer.getTable();
        table.setHeaderVisible(false);
        table.setLinesVisible(false);
        GridDataFactory.fillDefaults().grab(true, true).applyTo(table);

        createColumns();

        tableViewer.setUseHashlookup(true);
        tableViewer.setContentProvider(new ILazyContentProvider() {
            @Override
            public void updateElement(int index) {
                if (index >= 0 && index < filteredItems.size()) {
                    tableViewer.replace(filteredItems.get(index), index);
                }
            }
        });
        tableViewer.setItemCount(filteredItems.size());
        if (!filteredItems.isEmpty()) {
            table.setSelection(0);
        }

        attachListeners(table);
        return container;
    }

    @Override
    protected Control getFocusControl() {
        return searchBox;
    }

    @Override
    protected List<Control> getBackgroundColorExclusions() {
        List<Control> exclusions = super.getBackgroundColorExclusions();
        if (searchBox != null && !searchBox.isDisposed()) {
            exclusions.add(searchBox);
        }
        if (tableViewer != null && !tableViewer.getTable().isDisposed()) {
            exclusions.add(tableViewer.getTable());
        }
        return exclusions;
    }

    @Override
    protected List<Control> getForegroundColorExclusions() {
        List<Control> exclusions = super.getForegroundColorExclusions();
        if (searchBox != null && !searchBox.isDisposed()) {
            exclusions.add(searchBox);
        }
        if (tableViewer != null && !tableViewer.getTable().isDisposed()) {
            exclusions.add(tableViewer.getTable());
        }
        return exclusions;
    }

    private void createColumns() {
        TableViewerColumn badgeCol = new TableViewerColumn(tableViewer, SWT.LEFT);
        badgeCol.getColumn().setWidth(70);
        badgeCol.setLabelProvider(new ColumnLabelProvider() {
            @Override
            public String getText(Object element) {
                return element instanceof PaletteItem pi ? pi.category().badge() : "";
            }
        });

        TableViewerColumn labelCol = new TableViewerColumn(tableViewer, SWT.LEFT);
        labelCol.getColumn().setWidth(250);
        labelCol.setLabelProvider(new ColumnLabelProvider() {
            @Override
            public String getText(Object element) {
                return element instanceof PaletteItem pi ? pi.label() : "";
            }
        });

        TableViewerColumn detailCol = new TableViewerColumn(tableViewer, SWT.LEFT);
        detailCol.getColumn().setWidth(310);
        detailCol.setLabelProvider(new ColumnLabelProvider() {
            @Override
            public String getText(Object element) {
                return element instanceof PaletteItem pi ? pi.detail() : "";
            }
        });

        TableViewerColumn shortcutCol = new TableViewerColumn(tableViewer, SWT.RIGHT);
        shortcutCol.getColumn().setWidth(110);
        shortcutCol.setLabelProvider(new ColumnLabelProvider() {
            @Override
            public String getText(Object element) {
                return element instanceof PaletteItem pi ? pi.shortcut() : "";
            }
        });
    }

    private void attachListeners(Table table) {
        searchBox.addModifyListener(e -> {
            filteredItems = PaletteIndexService.filterAndRank(allItems, searchBox.getText());
            table.clearAll();
            tableViewer.setItemCount(filteredItems.size());
            if (!filteredItems.isEmpty()) {
                table.setSelection(0);
            }
        });

        KeyAdapter keyHandler = new KeyAdapter() {
            @Override
            public void keyPressed(KeyEvent e) {
                if (handleNavigationKey(e, table)) {
                    e.doit = false;
                }
            }
        };
        searchBox.addKeyListener(keyHandler);
        table.addKeyListener(keyHandler);

        table.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseDoubleClick(MouseEvent e) {
                executeSelected(false);
            }
        });
    }

    private boolean handleNavigationKey(KeyEvent e, Table table) {
        if (e.keyCode == SWT.ESC) {
            close();
            return true;
        }
        if (((e.stateMask & (SWT.CTRL | SWT.SHIFT)) == (SWT.CTRL | SWT.SHIFT)
                || (e.stateMask & SWT.ALT) != 0)
                && (e.character == 'p' || e.character == 'P' || e.keyCode == 'p')) {
            close();
            return true;
        }
        if (e.keyCode == SWT.ARROW_DOWN) {
            int count = filteredItems.size();
            if (count > 0) {
                int next = Math.min(count - 1, table.getSelectionIndex() + 1);
                table.setSelection(next);
                table.showSelection();
            }
            return true;
        }
        if (e.keyCode == SWT.ARROW_UP) {
            int count = filteredItems.size();
            if (count > 0) {
                int prev = Math.max(0, table.getSelectionIndex() - 1);
                table.setSelection(prev);
                table.showSelection();
            }
            return true;
        }
        if (e.keyCode == SWT.CR || e.keyCode == SWT.KEYPAD_CR) {
            boolean debugMode = (e.stateMask & SWT.SHIFT) != 0;
            executeSelected(debugMode);
            return true;
        }
        return false;
    }

    private void executeSelected(boolean debugMode) {
        Table table = tableViewer.getTable();
        int idx = table.getSelectionIndex();
        if (idx < 0 || idx >= filteredItems.size()) {
            return;
        }
        PaletteItem item = filteredItems.get(idx);
        close();
        if (debugMode && item.debugAction() != null) {
            item.debugAction().execute(window);
        } else if (item.runAction() != null) {
            item.runAction().execute(window);
        }
    }
}
